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
 * Real-time foreground session tracker and system-wide enforcer for BigInk's App Blocker.
 *
 * Owned by [ActionService]. Counts active foreground seconds across all banlist apps in a shared
 * daily pool, pauses automatically when the screen turns off, and immediately kicks back to Home
 * with a clean e-ink Blocked overlay when quiet hours start or the daily limit is reached.
 */
class AppBlockerController(private val service: AccessibilityService) {

    private val handler = Handler(Looper.getMainLooper())
    private val wm = service.getSystemService(WindowManager::class.java)
    private val powerManager = service.getSystemService(PowerManager::class.java)
    private val keyguardManager = service.getSystemService(KeyguardManager::class.java)

    private var started = false
    private var activeBannedPackage: String? = null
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
        val pkg = activeBannedPackage ?: resolveTopApplicationPackage() ?: return@Runnable
        evaluatePackage(pkg, fromTimer = true)
    }

    private val periodicFlushRunnable = object : Runnable {
        override fun run() {
            if (!started || activeBannedPackage == null) return
            flushActiveSession()
            // Re-evaluate in case midnight rolled over or rules changed.
            val pkg = activeBannedPackage
            if (pkg != null) {
                evaluatePackage(pkg, fromTimer = true)
            }
            if (activeBannedPackage != null) {
                handler.postDelayed(this, PERIODIC_FLUSH_MS)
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
        dismissBlockedOverlay()
        try {
            service.unregisterReceiver(screenReceiver)
        } catch (_: Exception) {}
    }

    /** Returns unflushed seconds from an ongoing banlist session, if any. */
    fun liveUnflushedSeconds(): Long {
        if (activeBannedPackage == null || lastFlushElapsedMs <= 0L) return 0L
        val elapsedMs = (SystemClock.elapsedRealtime() - lastFlushElapsedMs).coerceAtLeast(0L)
        return elapsedMs / 1000L
    }

    /** Called when rules or snooze state change in Settings. */
    fun refreshNow() {
        if (!started) return
        flushActiveSession()
        val prefs = Prefs(service.applicationContext)
        if (!prefs.appBlockerEnabled) {
            stopTracking()
            dismissBlockedOverlay()
            return
        }
        val pkg = resolveTopApplicationPackage() ?: lastKnownForegroundPackage
        if (pkg != null) {
            evaluatePackage(pkg, fromTimer = false)
        } else {
            stopTracking()
        }
    }

    fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!started) return
        if (!isScreenInteractiveAndUnlocked()) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString()
                if (pkg != null && !isTransientPackage(pkg)) {
                    handleForegroundPackage(pkg)
                } else {
                    resolveTopApplicationPackage()?.let { handleForegroundPackage(it) }
                }
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                resolveTopApplicationPackage()?.let { handleForegroundPackage(it) }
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
            showBlockedOverlay(packageName, reason)
        }
    }

    private fun onScreenOff() {
        flushActiveSession()
        stopTracking()
    }

    private fun onScreenActive() {
        if (!started || !isScreenInteractiveAndUnlocked()) return
        val pkg = resolveTopApplicationPackage() ?: lastKnownForegroundPackage ?: return
        handleForegroundPackage(pkg)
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

    private fun handleForegroundPackage(packageName: String) {
        lastKnownForegroundPackage = packageName
        if (packageName == activeBannedPackage) {
            // Still in the same banned app; only re-evaluate if overlay is gone and no timer pending.
            return
        }
        // Switching away from any previously tracked banned app.
        if (activeBannedPackage != null) {
            flushActiveSession()
            stopTracking()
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
                enforceBlock(packageName, decision.reason, fromTimer)
            }
            is AppBlockerPolicy.Decision.Allowed -> {
                val prefs = Prefs(service.applicationContext)
                val isBanned = prefs.appBlockerEnabled && packageName in prefs.appBlockerPackages
                if (isBanned) {
                    startOrRescheduleTracking(packageName, decision)
                } else {
                    stopTracking()
                }
            }
        }
    }

    private fun startOrRescheduleTracking(
        packageName: String,
        allowed: AppBlockerPolicy.Decision.Allowed
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (activeBannedPackage != packageName) {
            activeBannedPackage = packageName
            lastFlushElapsedMs = nowElapsed
            Log.i(TAG, "Tracking banlist session: $packageName")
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
        val pkg = activeBannedPackage ?: return
        if (lastFlushElapsedMs <= 0L) return
        val nowElapsed = SystemClock.elapsedRealtime()
        val deltaSec = ((nowElapsed - lastFlushElapsedMs).coerceAtLeast(0L)) / 1000L
        if (deltaSec > 0L) {
            // Only count elapsed time against the daily pool when NOT currently snoozed
            // (or advance the flush marker regardless so post-snooze doesn't back-charge snooze time).
            val prefs = Prefs(service.applicationContext)
            val nowMs = System.currentTimeMillis()
            if (prefs.appBlockerSnoozeUntilMs <= nowMs) {
                val total = AppBlockerStore.addUsageSeconds(prefs, deltaSec, nowMs)
                Log.d(TAG, "Flushed +${deltaSec}s for $pkg -> total today ${total}s")
            }
            lastFlushElapsedMs += deltaSec * 1000L
        }
    }

    private fun stopTracking() {
        handler.removeCallbacks(enforceRunnable)
        handler.removeCallbacks(periodicFlushRunnable)
        activeBannedPackage = null
        lastFlushElapsedMs = 0L
    }

    private fun enforceBlock(
        packageName: String,
        reason: AppBlockerPolicy.BlockReason,
        fromTimer: Boolean
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!fromTimer && blockedOverlayView != null && (nowElapsed - lastKickElapsedMs) < 500L) {
            return
        }
        lastKickElapsedMs = nowElapsed
        Log.i(TAG, "Blocking $packageName ($reason)")
        triggerBlockHaptic()
        try {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        } catch (e: Exception) {
            Log.w(TAG, "GLOBAL_ACTION_HOME failed", e)
        }
        showBlockedOverlay(packageName, reason)
    }

    private fun showBlockedOverlay(packageName: String, reason: AppBlockerPolicy.BlockReason) {
        val windowManager = wm ?: return
        dismissBlockedOverlay()

        val prefs = Prefs(service.applicationContext)
        val bgColor = prefs.backgroundColor
        val textColor = prefs.textColor
        val appLabel = AppBlockerStore.resolveAppLabel(service, packageName)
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
            text = appLabel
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
        private val TRANSIENT_PACKAGES = setOf(
            "android",
            "com.android.systemui",
            "com.xrz.standby",
            "com.xrz.sys.control",
            "com.xrz.hoverballdemo",
        )
    }
}
