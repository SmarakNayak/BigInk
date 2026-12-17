package com.github.gezimos.inkos.services

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import java.io.PrintWriter

/**
 * Counteracts Bigme's Recents (`com.android.settings/com.xrz.settings.task.RecentActivity`)
 * calling `forceStopPackageAsUser()` whenever a non-whitelisted app is swiped away or cleared.
 *
 * Force-stopping sets `ApplicationInfo.FLAG_STOPPED` (`stopped=true`), which makes Android drop
 * all incoming FCM push notifications until the user manually reopens the app. When
 * `ACTION_PACKAGE_RESTARTED` fires while Bigme's `RecentActivity` is (or was just) active, we
 * silently touch an exported, permissionless component of that package (bindService + immediate
 * unbind, explicit no-op broadcast with `FLAG_INCLUDE_STOPPED_PACKAGES`, or content provider
 * acquire + close). Android's ActivityManager immediately clears `stopped=false` in the
 * background without launching any UI or putting the app back into Recents.
 *
 * Manual Force Stop from Settings -> App Info is untouched because navigating to any other
 * `com.android.settings` screen immediately clears the Recents window grace period.
 */
class RecentsUnstopGuard(private val service: AccessibilityService) {

    enum class CandidateKind { SERVICE, RECEIVER, PROVIDER }

    data class Candidate(
        val kind: CandidateKind,
        val component: String,
        val priority: Int
    )

    internal class WindowTracker {
        var inRecentActivity: Boolean = false
            private set
        var lastRecentActivityMs: Long = 0L
            private set

        fun reset() {
            inRecentActivity = false
            lastRecentActivityMs = 0L
        }

        fun onWindowChanged(
            pkg: String,
            cls: String,
            nowMs: Long,
            recentsUiVisible: Boolean = false
        ) {
            if (pkg == BIGME_SETTINGS_PKG && (cls.startsWith(BIGME_RECENTS_PREFIX) || recentsUiVisible)) {
                inRecentActivity = true
                lastRecentActivityMs = nowMs
                return
            }
            if (pkg == BIGME_SETTINGS_PKG) {
                // Ignore non-Activity view/layout state updates emitted while still in RecentActivity.
                if (inRecentActivity && isViewClassName(cls)) {
                    lastRecentActivityMs = nowMs
                    return
                }
                // User opened another Settings screen (e.g. App Info -> Force Stop): clear grace.
                inRecentActivity = false
                lastRecentActivityMs = 0L
                return
            }
            if (inRecentActivity) {
                // Exiting RecentActivity (e.g. Clear All or swiping last card): keep short grace.
                inRecentActivity = false
                lastRecentActivityMs = nowMs
            }
        }

        fun shouldUnstopAt(nowMs: Long): Boolean =
            inRecentActivity || (lastRecentActivityMs > 0L && nowMs - lastRecentActivityMs <= RECENTS_GRACE_MS)
    }

    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    private var receiver: BroadcastReceiver? = null
    private val windowTracker = WindowTracker()
    private val recentUnstopped = ArrayDeque<String>()

    fun start() {
        if (started) return
        started = true
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (!started || intent?.action != Intent.ACTION_PACKAGE_RESTARTED) return
                val pkg = intent.data?.schemeSpecificPart ?: return
                onPackageRestarted(pkg)
            }
        }
        val filter = IntentFilter(Intent.ACTION_PACKAGE_RESTARTED).apply {
            addDataScheme("package")
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                service.registerReceiver(r, filter, Context.RECEIVER_EXPORTED)
            } else {
                service.registerReceiver(r, filter)
            }
            receiver = r
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register ACTION_PACKAGE_RESTARTED receiver", e)
        }
    }

    fun stop() {
        started = false
        handler.removeCallbacksAndMessages(null)
        receiver?.let {
            try { service.unregisterReceiver(it) } catch (_: Exception) {}
        }
        receiver = null
        windowTracker.reset()
    }

    fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!started || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: return
        val recentsUiVisible = pkg == BIGME_SETTINGS_PKG && isBigmeRecentsVisible()
        windowTracker.onWindowChanged(pkg, cls, SystemClock.uptimeMillis(), recentsUiVisible)
    }

    private fun isBigmeRecentsVisible(): Boolean {
        val root = try { service.rootInActiveWindow } catch (_: Exception) { null } ?: return false
        if (root.packageName?.toString() != BIGME_SETTINGS_PKG) return false
        return try {
            root.findAccessibilityNodeInfosByViewId(BIGME_RECENTS_CLEAR_ALL_ID)?.isNotEmpty() == true
        } catch (_: Exception) {
            false
        }
    }

    private fun onPackageRestarted(pkg: String) {
        if (pkg == service.packageName) return
        val now = SystemClock.uptimeMillis()
        if (!windowTracker.shouldUnstopAt(now) && !isBigmeRecentsVisible()) {
            Log.d(TAG, "Ignoring restart of $pkg (not from Bigme RecentActivity)")
            return
        }
        Log.i(TAG, "Bigme RecentActivity force-stopped $pkg; scheduling silent un-stop")
        handler.postDelayed({ attemptUnstop(pkg) }, UNSTOP_DELAY_MS)
    }

    fun attemptUnstop(pkg: String) {
        if (!isPackageStopped(pkg)) {
            Log.d(TAG, "$pkg is already not stopped")
            return
        }
        val candidates = findCandidates(pkg)
        if (candidates.isEmpty()) {
            Log.w(TAG, "No exported permissionless component found to un-stop $pkg")
            return
        }
        tryCandidate(pkg, candidates, 0)
    }

    private fun tryCandidate(pkg: String, candidates: List<Candidate>, index: Int) {
        if (!isPackageStopped(pkg)) {
            recordUnstop("$pkg -> OK")
            return
        }
        if (index >= candidates.size) {
            Log.w(TAG, "Exhausted ${candidates.size} candidates; $pkg still stopped")
            recordUnstop("$pkg -> STILL_STOPPED")
            return
        }
        val c = candidates[index]
        Log.i(TAG, "Trying ${c.kind} ${c.component} to un-stop $pkg")
        val invoked = when (c.kind) {
            CandidateKind.SERVICE -> invokeBindService(pkg, c.component)
            CandidateKind.RECEIVER -> invokeBroadcast(pkg, c.component)
            CandidateKind.PROVIDER -> invokeProvider(c.component)
        }
        val delay = if (invoked) VERIFY_DELAY_MS else 0L
        handler.postDelayed({
            if (!isPackageStopped(pkg)) {
                Log.i(TAG, "Silently un-stopped $pkg via ${c.kind} ${c.component}")
                recordUnstop("$pkg -> OK (${c.kind}:${c.component.substringAfterLast('.')})")
            } else {
                tryCandidate(pkg, candidates, index + 1)
            }
        }, delay)
    }

    private fun invokeBindService(pkg: String, serviceClass: String): Boolean {
        val intent = Intent(PING_ACTION).apply {
            component = ComponentName(pkg, serviceClass)
            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
        }
        var unbound = false
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (!unbound) {
                    unbound = true
                    try { service.unbindService(this) } catch (_: Exception) {}
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        return try {
            val bound = service.bindService(intent, conn, Context.BIND_AUTO_CREATE)
            if (!bound) {
                try { service.unbindService(conn) } catch (_: Exception) {}
            } else {
                handler.postDelayed({
                    if (!unbound) {
                        unbound = true
                        try { service.unbindService(conn) } catch (_: Exception) {}
                    }
                }, BIND_TIMEOUT_MS)
            }
            bound
        } catch (e: Exception) {
            Log.d(TAG, "bindService failed for $pkg/$serviceClass: ${e.message}")
            false
        }
    }

    private fun invokeBroadcast(pkg: String, receiverClass: String): Boolean {
        val intent = Intent(PING_ACTION).apply {
            component = ComponentName(pkg, receiverClass)
            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
        }
        return try {
            service.sendBroadcast(intent)
            true
        } catch (e: Exception) {
            Log.d(TAG, "sendBroadcast failed for $pkg/$receiverClass: ${e.message}")
            false
        }
    }

    private fun invokeProvider(authority: String): Boolean {
        return try {
            val client = service.contentResolver.acquireUnstableContentProviderClient(authority)
            if (client != null) {
                client.close()
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Log.d(TAG, "acquireUnstableContentProviderClient failed for $authority: ${e.message}")
            false
        }
    }

    fun isPackageStopped(pkg: String): Boolean {
        val info = try {
            service.packageManager.getApplicationInfo(pkg, 0)
        } catch (_: Exception) {
            return false
        }
        return (info.flags and ApplicationInfo.FLAG_STOPPED) != 0
    }

    fun findCandidates(pkg: String): List<Candidate> {
        val pm = service.packageManager
        val flags = PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS
        val pi = try {
            pm.getPackageInfo(pkg, flags)
        } catch (_: Exception) {
            return emptyList()
        }

        val out = mutableListOf<Candidate>()

        pi.services?.forEach { s ->
            if (s.exported && s.permission == null && isComponentEffectivelyEnabled(pm, pkg, s)) {
                scoreService(s.name)?.let { prio ->
                    out.add(Candidate(CandidateKind.SERVICE, s.name, prio))
                }
            }
        }

        pi.receivers?.forEach { r ->
            if (r.exported && r.permission == null && isComponentEffectivelyEnabled(pm, pkg, r)) {
                scoreReceiver(r.name)?.let { prio ->
                    out.add(Candidate(CandidateKind.RECEIVER, r.name, prio))
                }
            }
        }

        pi.providers?.forEach { p ->
            val auth = p.authority?.split(';')?.firstOrNull()?.takeIf { it.isNotBlank() }
            if (p.exported && p.readPermission == null && auth != null && isComponentEffectivelyEnabled(pm, pkg, p)) {
                out.add(Candidate(CandidateKind.PROVIDER, auth, 40))
            }
        }

        return out.sortedBy { it.priority }
    }

    private fun isComponentEffectivelyEnabled(pm: PackageManager, pkg: String, info: ComponentInfo): Boolean {
        val state = try {
            pm.getComponentEnabledSetting(ComponentName(pkg, info.name))
        } catch (_: Exception) {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        }
        return when (state) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> false
            else -> info.enabled
        }
    }

    private fun recordUnstop(entry: String) {
        if (recentUnstopped.size >= 20) recentUnstopped.removeFirst()
        recentUnstopped.addLast(entry)
    }

    fun dump(pw: PrintWriter, args: Array<out String>?) {
        pw.println("RecentsUnstopGuard:")
        pw.println("  started=$started inRecentActivity=${windowTracker.inRecentActivity} lastRecentActivityMs=${windowTracker.lastRecentActivityMs}")
        pw.println("  recentUnstopped=$recentUnstopped")
        if (args != null && args.size >= 2 && args[0] == "unstop") {
            val targetPkg = args[1]
            pw.println("  manual probe pkg=$targetPkg stoppedBefore=${isPackageStopped(targetPkg)}")
            val cands = findCandidates(targetPkg)
            pw.println("  candidates (${cands.size}):")
            cands.take(8).forEach { pw.println("    prio=${it.priority} ${it.kind} ${it.component}") }
            handler.post { attemptUnstop(targetPkg) }
            pw.println("  triggered attemptUnstop($targetPkg) on main thread")
            return
        }
        for (pkg in DIAGNOSTIC_PKGS) {
            val cands = findCandidates(pkg)
            if (cands.isNotEmpty() || isPackageStopped(pkg)) {
                val top = cands.firstOrNull()?.let { "${it.kind}:${it.component.substringAfterLast('.')}(p${it.priority})" } ?: "NONE"
                pw.println("  pkg=$pkg stopped=${isPackageStopped(pkg)} candidates=${cands.size} top=$top")
            }
        }
    }

    companion object {
        private const val TAG = "RecentsUnstopGuard"
        private const val BIGME_SETTINGS_PKG = "com.android.settings"
        private const val BIGME_RECENTS_PREFIX = "com.xrz.settings.task."
        private const val BIGME_RECENTS_CLEAR_ALL_ID = "com.android.settings:id/iv_clear_all"
        private const val PING_ACTION = "app.bigink.ACTION_UNSTOP_PING"

        internal fun isViewClassName(cls: String): Boolean =
            cls.startsWith("android.widget.") ||
                cls.startsWith("android.view.") ||
                cls.startsWith("androidx.")
        private const val RECENTS_GRACE_MS = 6_000L
        private const val UNSTOP_DELAY_MS = 150L
        private const val VERIFY_DELAY_MS = 200L
        private const val BIND_TIMEOUT_MS = 400L

        private val DIAGNOSTIC_PKGS = listOf(
            "com.facebook.orca",
            "org.thoughtcrime.securesms",
            "org.telegram.messenger",
            "com.microsoft.office.outlook",
            "com.whoop.android",
        )

        private val PREFERRED_SERVICE_TOKENS = listOf(
            "SyncAdapter",
            "Authenticator",
            "FirebaseMessaging",
            "GcmPush",
            "FcmReceive",
            "TokenSharing",
            "MetaData",
            "ModuleDependencies",
        )

        private val AVOID_SERVICE_TOKENS = listOf(
            "Call",
            "Playback",
            "Audio",
            "Media",
            "Music",
            "DirectReply",
            "LikeService",
            "TileService",
            "ConnectionService",
            "Vpn",
            "BringAppForeground",
            "Uploading",
            "Encoding",
            "Panic",
        )

        private val PREFERRED_RECEIVER_TOKENS = listOf(
            "AppMeasurementReceiver",
            "FirebaseInstanceIdReceiver",
            "LocaleChangedReceiver",
            "ProfileInstallReceiver",
            "ConstraintProxy",
        )

        private val AVOID_RECEIVER_TOKENS = listOf(
            "Call",
            "NotificationAction",
            "NotificationsAction",
            "DirectReply",
            "Like",
            "DeviceAdmin",
            "SmsReceiver",
            "Music",
            "Media",
            "CopyCode",
            "Boot",
            "Reboot",
            "Alarm",
            "Clear",
            "Panic",
            "Mute",
        )

        internal fun scoreService(name: String): Int? {
            if (AVOID_SERVICE_TOKENS.any { name.contains(it, ignoreCase = true) }) return null
            if (PREFERRED_SERVICE_TOKENS.any { name.contains(it, ignoreCase = true) }) return 10
            return 30
        }

        internal fun scoreReceiver(name: String): Int? {
            if (AVOID_RECEIVER_TOKENS.any { name.contains(it, ignoreCase = true) }) return null
            if (PREFERRED_RECEIVER_TOKENS.any { name.contains(it, ignoreCase = true) }) return 20
            return 35
        }
    }
}
