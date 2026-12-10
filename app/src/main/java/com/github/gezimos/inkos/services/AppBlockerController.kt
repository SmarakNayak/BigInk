package com.github.gezimos.inkos.services

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.github.gezimos.inkos.R
import com.github.gezimos.inkos.data.Prefs
import com.github.gezimos.inkos.helper.AppBlockerPolicy
import com.github.gezimos.inkos.helper.AppBlockerStore
import com.github.gezimos.inkos.helper.utils.VibrationHelper

/**
 * Real-time foreground session tracker and system-wide enforcer for BigInk's App & Website Blocker.
 *
 * Owned by [ActionService]. Counts active foreground seconds across all banlist apps and banlist
 * websites in a single shared daily pool, pauses when the screen turns off, and immediately kicks
 * back to Home with a clean e-ink Blocked overlay when quiet hours start or the daily limit hits.
 */
class AppBlockerController(private val service: AccessibilityService) {

    private val handler = Handler(Looper.getMainLooper())
    private val wm = service.getSystemService(WindowManager::class.java)
    private val powerManager = service.getSystemService(PowerManager::class.java)
    private val keyguardManager = service.getSystemService(KeyguardManager::class.java)

    private var started = false
    private var activeBannedPackage: String? = null
    private var activeBannedWebsite: String? = null
    private var activeBrowserPackage: String? = null
    private var lastFlushElapsedMs: Long = 0L
    private var lastKnownForegroundPackage: String? = null
    private var lastKickElapsedMs: Long = 0L

    private var blockedOverlayView: View? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> onScreenOff()
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> onScreenActive()
            }
        }
    }

    private val enforceRunnable = Runnable {
        if (!started) return@Runnable
        flushActiveSession()
        val bannedSite = activeBannedWebsite
        if (bannedSite != null && activeBrowserPackage != null) {
            evaluateWebsite(bannedSite, fromTimer = true)
            return@Runnable
        }
        val pkg = activeBannedPackage ?: resolveTopApplicationPackage() ?: return@Runnable
        evaluatePackage(pkg, fromTimer = true)
    }

    private val periodicFlushRunnable = object : Runnable {
        override fun run() {
            if (!started || !isTrackingSession()) return
            flushActiveSession()
            val site = activeBannedWebsite
            val pkg = activeBannedPackage
            if (site != null && activeBrowserPackage != null) {
                evaluateWebsite(site, fromTimer = true)
            } else if (pkg != null) {
                evaluatePackage(pkg, fromTimer = true)
            }
            if (isTrackingSession()) {
                handler.postDelayed(this, PERIODIC_FLUSH_MS)
            }
        }
    }

    /**
     * Lightweight URL-bar poller active ONLY while a supported browser is in the foreground and
     * the website banlist is non-empty. Avoids subscribing globally to TYPE_WINDOW_CONTENT_CHANGED
     * (which would slow down SystemUI notification shade / Control Center dragging).
     */
    private val browserPollRunnable = object : Runnable {
        override fun run() {
            if (!started || activeBrowserPackage == null) return
            if (isScreenInteractiveAndUnlocked()) {
                checkActiveBrowserUrl()
            }
            if (activeBrowserPackage != null) {
                handler.postDelayed(this, BROWSER_POLL_MS)
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        try {
            ContextCompat.registerReceiver(service, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register screen receiver", e)
        }
        refreshNow()
    }

    fun stop() {
        started = false
        flushActiveSession()
        stopTracking()
        stopBrowserPolling()
        dismissBlockedOverlay()
        try {
            service.unregisterReceiver(screenReceiver)
        } catch (_: Exception) {}
    }

    private fun isTrackingSession(): Boolean =
        activeBannedPackage != null || activeBannedWebsite != null

    /** Returns unflushed seconds from an ongoing banlist app or website session, if any. */
    fun liveUnflushedSeconds(): Long {
        if (!isTrackingSession() || lastFlushElapsedMs <= 0L) return 0L
        val elapsedMs = (SystemClock.elapsedRealtime() - lastFlushElapsedMs).coerceAtLeast(0L)
        return elapsedMs / 1000L
    }

    /** Called when rules, banlists, or snooze state change in Settings. */
    fun refreshNow() {
        if (!started) return
        flushActiveSession()
        val prefs = Prefs(service.applicationContext)
        if (!prefs.appBlockerEnabled) {
            stopTracking()
            stopBrowserPolling()
            dismissBlockedOverlay()
            return
        }
        val pkg = resolveTopApplicationPackage() ?: lastKnownForegroundPackage
        if (pkg != null) {
            handleForegroundPackage(pkg, forceReevaluate = true)
        } else {
            stopTracking()
            stopBrowserPolling()
        }
    }

    fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!started) return
        if (!isScreenInteractiveAndUnlocked()) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString()
                if (pkg != null && !isTransientPackage(pkg)) {
                    handleForegroundPackage(pkg, forceReevaluate = false)
                } else {
                    resolveTopApplicationPackage()?.let { handleForegroundPackage(it, forceReevaluate = false) }
                }
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                resolveTopApplicationPackage()?.let { handleForegroundPackage(it, forceReevaluate = false) }
            }
        }
    }

    /**
     * Direct pre-launch block hook called by [MainViewModel.launchApp] so a banned app tapped
     * from BigInk never even flashes on screen before being blocked.
     */
    fun showBlockedForLaunch(packageName: String, reason: AppBlockerPolicy.BlockReason) {
        handler.post {
            if (!started) return@post
            triggerBlockHaptic()
            val label = AppBlockerStore.resolveAppLabel(service, packageName)
            showBlockedOverlay(label, reason)
        }
    }

    private fun onScreenOff() {
        flushActiveSession()
        stopTracking()
        stopBrowserPolling()
    }

    private fun onScreenActive() {
        if (!started || !isScreenInteractiveAndUnlocked()) return
        val pkg = resolveTopApplicationPackage() ?: lastKnownForegroundPackage ?: return
        handleForegroundPackage(pkg, forceReevaluate = true)
    }

    private fun isScreenInteractiveAndUnlocked(): Boolean {
        val interactive = try {
            powerManager?.isInteractive != false
        } catch (_: Exception) {
            true
        }
        val locked = try {
            keyguardManager?.isKeyguardLocked == true
        } catch (_: Exception) {
            false
        }
        return interactive && !locked
    }

    private fun handleForegroundPackage(packageName: String, forceReevaluate: Boolean) {
        val changed = packageName != lastKnownForegroundPackage
        lastKnownForegroundPackage = packageName

        if (!changed && !forceReevaluate) {
            if (packageName == activeBrowserPackage) {
                checkActiveBrowserUrl()
            }
            return
        }

        if (changed) {
            if (isTrackingSession()) {
                flushActiveSession()
                stopTracking()
            }
            if (activeBrowserPackage != null && activeBrowserPackage != packageName) {
                stopBrowserPolling()
            }
        }

        evaluatePackage(packageName, fromTimer = false)
    }

    private fun evaluatePackage(packageName: String, fromTimer: Boolean) {
        val nowMs = System.currentTimeMillis()
        val liveExtra = if (packageName == activeBannedPackage) liveUnflushedSeconds() else 0L
        val decision = AppBlockerStore.evaluateNow(
            context = service,
            packageName = packageName,
            nowMs = nowMs,
            extraLiveSeconds = liveExtra,
        )

        when (decision) {
            is AppBlockerPolicy.Decision.Blocked -> {
                stopTracking()
                stopBrowserPolling()
                val label = AppBlockerStore.resolveAppLabel(service, packageName)
                enforceBlock(label, decision.reason, isWebsite = false, fromTimer = fromTimer)
            }
            is AppBlockerPolicy.Decision.Allowed -> {
                val prefs = Prefs(service.applicationContext)
                val isBannedApp = prefs.appBlockerEnabled && packageName in prefs.appBlockerPackages
                if (isBannedApp) {
                    stopBrowserPolling()
                    startOrRescheduleTracking(packageName = packageName, websiteDomain = null, allowed = decision)
                } else {
                    if (activeBannedPackage != null) {
                        stopTracking()
                    }
                    // If this is a supported browser and website banlist is active, monitor its URL bar.
                    if (prefs.appBlockerEnabled &&
                        prefs.appBlockerWebsites.isNotEmpty() &&
                        BROWSER_URL_BAR_IDS.containsKey(packageName)
                    ) {
                        startBrowserPolling(packageName)
                    } else {
                        stopBrowserPolling()
                        if (activeBannedWebsite != null) {
                            flushActiveSession()
                            stopTracking()
                        }
                    }
                }
            }
        }
    }

    private fun startBrowserPolling(browserPackage: String) {
        val alreadyPolling = activeBrowserPackage == browserPackage
        activeBrowserPackage = browserPackage
        checkActiveBrowserUrl()
        if (!alreadyPolling && activeBrowserPackage == browserPackage) {
            handler.removeCallbacks(browserPollRunnable)
            handler.postDelayed(browserPollRunnable, BROWSER_POLL_MS)
        }
    }

    private fun stopBrowserPolling() {
        handler.removeCallbacks(browserPollRunnable)
        activeBrowserPackage = null
    }

    private fun checkActiveBrowserUrl() {
        val browserPkg = activeBrowserPackage ?: return
        val prefs = Prefs(service.applicationContext)
        val bannedSites = prefs.appBlockerWebsites
        if (!prefs.appBlockerEnabled || bannedSites.isEmpty()) {
            stopBrowserPolling()
            if (activeBannedWebsite != null) {
                flushActiveSession()
                stopTracking()
            }
            return
        }

        val urlRead = readBrowserUrlBar(browserPkg)
        when (urlRead) {
            is UrlBarResult.Focused -> {
                // User is actively typing in the address bar — don't interrupt mid-input.
                return
            }
            is UrlBarResult.Hidden -> {
                // Browser auto-hid its toolbar on scroll: retain any active banned-site session
                // and keep enforcing its timer rather than dropping tracking!
                val currentSite = activeBannedWebsite
                if (currentSite != null) {
                    evaluateWebsite(currentSite, fromTimer = false)
                }
                return
            }
            is UrlBarResult.Visible -> {
                val matched = AppBlockerPolicy.matchingBannedWebsite(urlRead.urlText, bannedSites)
                if (matched != null) {
                    evaluateWebsite(matched, fromTimer = false)
                } else if (activeBannedWebsite != null) {
                    // User navigated away to an allowed website.
                    flushActiveSession()
                    stopTracking()
                }
            }
        }
    }

    private fun evaluateWebsite(domain: String, fromTimer: Boolean) {
        val nowMs = System.currentTimeMillis()
        val liveExtra = if (activeBannedWebsite == domain) liveUnflushedSeconds() else 0L
        val config = AppBlockerStore.readConfig(service, nowMs, extraLiveSeconds = liveExtra)
        val decision = AppBlockerPolicy.evaluateWebsite(config, domain, nowMs)

        when (decision) {
            is AppBlockerPolicy.Decision.Blocked -> {
                flushActiveSession()
                stopTracking()
                stopBrowserPolling()
                enforceBlock(domain, decision.reason, isWebsite = true, fromTimer = fromTimer)
            }
            is AppBlockerPolicy.Decision.Allowed -> {
                startOrRescheduleTracking(packageName = null, websiteDomain = domain, allowed = decision)
            }
        }
    }

    private sealed interface UrlBarResult {
        data object Focused : UrlBarResult
        data object Hidden : UrlBarResult
        data class Visible(val urlText: String) : UrlBarResult
    }

    private fun readBrowserUrlBar(browserPackage: String): UrlBarResult {
        val candidateIds = BROWSER_URL_BAR_IDS[browserPackage] ?: return UrlBarResult.Hidden
        val root = findApplicationRoot(browserPackage) ?: return UrlBarResult.Hidden

        for (viewId in candidateIds) {
            val nodes = try {
                root.findAccessibilityNodeInfosByViewId(viewId)
            } catch (_: Exception) {
                null
            } ?: continue
            if (nodes.isEmpty()) continue
            val node = nodes[0]
            val focused = node.isFocused
            val text = node.text?.toString()?.trim().orEmpty()
            return if (focused) {
                UrlBarResult.Focused
            } else if (text.isNotEmpty()) {
                UrlBarResult.Visible(text)
            } else {
                UrlBarResult.Hidden
            }
        }
        return UrlBarResult.Hidden
    }

    private fun findApplicationRoot(targetPackage: String): AccessibilityNodeInfo? {
        val windows = try {
            service.windows
        } catch (_: Exception) {
            null
        }
        if (windows != null) {
            for (w in windows) {
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val root = try { w.root } catch (_: Exception) { null } ?: continue
                if (root.packageName?.toString() == targetPackage) {
                    return root
                }
            }
        }
        val activeRoot = try { service.rootInActiveWindow } catch (_: Exception) { null }
        return if (activeRoot?.packageName?.toString() == targetPackage) activeRoot else null
    }

    private fun startOrRescheduleTracking(
        packageName: String?,
        websiteDomain: String?,
        allowed: AppBlockerPolicy.Decision.Allowed,
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val sameTarget = (packageName != null && activeBannedPackage == packageName) ||
            (websiteDomain != null && activeBannedWebsite == websiteDomain)
        if (!sameTarget) {
            if (isTrackingSession()) flushActiveSession()
            activeBannedPackage = packageName
            activeBannedWebsite = websiteDomain
            lastFlushElapsedMs = nowElapsed
            Log.i(TAG, "Tracking banlist session: ${packageName ?: websiteDomain}")
        } else if (lastFlushElapsedMs <= 0L) {
            lastFlushElapsedMs = nowElapsed
        }

        handler.removeCallbacks(enforceRunnable)
        handler.removeCallbacks(periodicFlushRunnable)

        val delayMs = allowed.nextCheckDelayMs()
        if (delayMs != null) {
            handler.postDelayed(enforceRunnable, delayMs)
        }
        handler.postDelayed(periodicFlushRunnable, PERIODIC_FLUSH_MS)
    }

    private fun flushActiveSession() {
        val label = activeBannedPackage ?: activeBannedWebsite ?: return
        if (lastFlushElapsedMs <= 0L) return
        val nowElapsed = SystemClock.elapsedRealtime()
        val deltaSec = ((nowElapsed - lastFlushElapsedMs).coerceAtLeast(0L)) / 1000L
        if (deltaSec > 0L) {
            val prefs = Prefs(service.applicationContext)
            val nowMs = System.currentTimeMillis()
            if (prefs.appBlockerSnoozeUntilMs <= nowMs) {
                val total = AppBlockerStore.addUsageSeconds(prefs, deltaSec, nowMs)
                Log.d(TAG, "Flushed +${deltaSec}s for $label -> total today ${total}s")
            }
            lastFlushElapsedMs += deltaSec * 1000L
        }
    }

    private fun stopTracking() {
        handler.removeCallbacks(enforceRunnable)
        handler.removeCallbacks(periodicFlushRunnable)
        activeBannedPackage = null
        activeBannedWebsite = null
        lastFlushElapsedMs = 0L
    }

    private fun enforceBlock(
        displayLabel: String,
        reason: AppBlockerPolicy.BlockReason,
        isWebsite: Boolean,
        fromTimer: Boolean,
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!fromTimer && blockedOverlayView != null && (nowElapsed - lastKickElapsedMs) < 500L) {
            return
        }
        lastKickElapsedMs = nowElapsed
        Log.i(TAG, "Blocking $displayLabel (website=$isWebsite, reason=$reason)")
        triggerBlockHaptic()

        if (isWebsite) {
            // Back navigates off the banned page in the browser so Chrome isn't stuck on it next time,
            // then Home ensures the user is returned cleanly to the launcher.
            try { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) } catch (_: Exception) {}
            handler.postDelayed({
                try { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) } catch (_: Exception) {}
            }, 120L)
        } else {
            try {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            } catch (e: Exception) {
                Log.w(TAG, "GLOBAL_ACTION_HOME failed", e)
            }
        }
        showBlockedOverlay(displayLabel, reason)
    }

    private fun showBlockedOverlay(displayLabel: String, reason: AppBlockerPolicy.BlockReason) {
        val windowManager = wm ?: return
        dismissBlockedOverlay()

        val prefs = Prefs(service.applicationContext)
        val bgColor = prefs.backgroundColor
        val textColor = prefs.textColor
        val reasonText = AppBlockerStore.formatBlockReason(service, reason)
        val density = service.resources.displayMetrics.density
        val dp = { v: Int -> (v * density).toInt() }

        val root = object : FrameLayout(service) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    dismissAndGoHome()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            setBackgroundColor(bgColor)
            isFocusable = true
            isFocusableInTouchMode = true
            setPadding(dp(28), dp(48), dp(28), dp(48))
        }

        val card = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(32), dp(24), dp(28))
            background = GradientDrawable().apply {
                setColor(bgColor)
                setStroke(dp(2).coerceAtLeast(2), textColor)
                cornerRadius = dp(12).toFloat()
            }
        }

        val badge = TextView(service).apply {
            text = service.getString(R.string.app_blocker_overlay_badge)
            setTextColor(bgColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.14f
            setPadding(dp(12), dp(4), dp(12), dp(4))
            background = GradientDrawable().apply {
                setColor(textColor)
                cornerRadius = dp(6).toFloat()
            }
        }

        val titleView = TextView(service).apply {
            text = displayLabel
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(8))
        }

        val reasonView = TextView(service).apply {
            text = reasonText
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(16))
        }

        val hintView = TextView(service).apply {
            text = service.getString(R.string.app_blocker_overlay_hint)
            setTextColor(Color.argb(180, Color.red(textColor), Color.green(textColor), Color.blue(textColor)))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(28))
        }

        val goHomeBtn = TextView(service).apply {
            text = service.getString(R.string.app_blocker_go_home)
            setTextColor(bgColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(12), dp(28), dp(12))
            background = GradientDrawable().apply {
                setColor(textColor)
                cornerRadius = dp(8).toFloat()
            }
            setOnClickListener { dismissAndGoHome() }
        }

        card.addView(badge, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        card.addView(titleView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        card.addView(reasonView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        card.addView(hintView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        card.addView(goHomeBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        root.addView(
            card,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE
        ).apply {
            gravity = Gravity.CENTER
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }

        try {
            windowManager.addView(root, params)
            root.requestFocus()
            blockedOverlayView = root
        } catch (e: Exception) {
            Log.w(TAG, "Failed to show blocked overlay", e)
        }
    }

    private fun dismissAndGoHome() {
        dismissBlockedOverlay()
        try {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        } catch (_: Exception) {}
    }

    fun dismissBlockedOverlay() {
        val view = blockedOverlayView ?: return
        blockedOverlayView = null
        try {
            wm?.removeViewImmediate(view)
        } catch (_: Exception) {}
    }

    private fun resolveTopApplicationPackage(): String? {
        val windows = try {
            service.windows
        } catch (_: Exception) {
            return null
        } ?: return null

        var bestPkg: String? = null
        var bestLayer = Int.MIN_VALUE
        for (w in windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = try { w.root } catch (_: Exception) { null } ?: continue
            val pkg = root.packageName?.toString()
            if (pkg.isNullOrBlank() || isTransientPackage(pkg)) continue
            if (w.isFocused || w.layer >= bestLayer) {
                bestPkg = pkg
                bestLayer = w.layer
                if (w.isFocused) break
            }
        }
        return bestPkg
    }

    private fun isTransientPackage(pkg: String): Boolean {
        if (pkg in TRANSIENT_PACKAGES) return true
        val imePkg = currentImePackage()
        if (imePkg != null && pkg == imePkg) return true
        return false
    }

    private fun currentImePackage(): String? {
        return try {
            val ime = Settings.Secure.getString(
                service.contentResolver,
                Settings.Secure.DEFAULT_INPUT_METHOD
            )
            ime?.substringBefore('/')?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun triggerBlockHaptic() {
        try {
            val prefs = Prefs(service.applicationContext)
            if (!prefs.hapticFeedback) return
            VibrationHelper.init(service.applicationContext, prefs)
            VibrationHelper.trigger(VibrationHelper.Effect.CLICK)
        } catch (_: Exception) {}
    }

    companion object {
        private const val TAG = "AppBlocker"
        private const val PERIODIC_FLUSH_MS = 15_000L
        private const val BROWSER_POLL_MS = 1_000L

        private val TRANSIENT_PACKAGES = setOf(
            "android",
            "com.android.systemui",
            "com.xrz.standby",
            "com.xrz.sys.control",
            "com.xrz.hoverballdemo",
        )

        private val BROWSER_URL_BAR_IDS: Map<String, List<String>> = mapOf(
            "com.android.chrome" to listOf("com.android.chrome:id/url_bar"),
            "com.chrome.beta" to listOf("com.chrome.beta:id/url_bar"),
            "com.chrome.dev" to listOf("com.chrome.dev:id/url_bar"),
            "com.chrome.canary" to listOf("com.chrome.canary:id/url_bar"),
            "com.brave.browser" to listOf("com.brave.browser:id/url_bar"),
            "com.microsoft.emmx" to listOf("com.microsoft.emmx:id/url_bar"),
            "com.vivaldi.browser" to listOf("com.vivaldi.browser:id/url_bar"),
            "com.kiwibrowser.browser" to listOf("com.kiwibrowser.browser:id/url_bar"),
            "org.cromite.cromite" to listOf("org.cromite.cromite:id/url_bar"),
            "info.plateaukao.einkbro" to listOf("info.plateaukao.einkbro:id/url_bar", "info.plateaukao.einkbro:id/main_omnibox_input"),
            "com.opera.browser" to listOf("com.opera.browser:id/url_field"),
            "com.opera.mini.native" to listOf("com.opera.mini.native:id/url_field"),
            "com.duckduckgo.mobile.android" to listOf("com.duckduckgo.mobile.android:id/omnibarTextInput"),
            "org.mozilla.firefox" to listOf("org.mozilla.firefox:id/mozac_browser_toolbar_url_view"),
            "org.mozilla.fenix" to listOf("org.mozilla.fenix:id/mozac_browser_toolbar_url_view"),
            "org.mozilla.focus" to listOf("org.mozilla.focus:id/display_url"),
            "com.sec.android.app.sbrowser" to listOf("com.sec.android.app.sbrowser:id/location_bar_edit_text"),
        )
    }
}
