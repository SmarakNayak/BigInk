package com.github.gezimos.inkos.services

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.RequiresApi
import com.github.gezimos.common.CrashHandler
import com.github.gezimos.inkos.data.Prefs
import com.github.gezimos.inkos.helper.AppLocale
import com.github.gezimos.inkos.helper.utils.VibrationHelper
import java.lang.ref.WeakReference
import kotlin.math.abs

class ActionService : AccessibilityService() {

    private var windowManager: WindowManager? = null
    private var leftEdgeView: View? = null
    private var rightEdgeView: View? = null
    private var lastBackTimeMs: Long = 0L
    @Volatile private var isConnected: Boolean = false
    private var wfcIndicator: WfcStatusIndicator? = null
    private var appBlocker: AppBlockerController? = null

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLocale.wrapContext(base))
    }

    override fun onServiceConnected() {
        isConnected = true
        instance = WeakReference(this)
        windowManager = getSystemService(WindowManager::class.java)
        refreshEdgeOverlay()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            wfcIndicator = WfcStatusIndicator(this).also { it.start() }
        }
        appBlocker = AppBlockerController(this).also { it.start() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!isConnected) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) wfcIndicator?.onConfigurationChanged()
        val wm = windowManager ?: return
        val left = leftEdgeView
        val right = rightEdgeView
        if (left != null && right != null) {
            val (w, h, yOff) = computeStripGeometry(sideStripTopInsetPx())
            try {
                wm.updateViewLayout(left, buildEdgeParams(Gravity.TOP or Gravity.START, w, h, yOff))
                wm.updateViewLayout(right, buildEdgeParams(Gravity.TOP or Gravity.END, w, h, yOff))
            } catch (e: Exception) {
                Log.w(TAG, "Failed to update side edge overlay layout", e)
            }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isConnected = false
        removeEdgeOverlays()
        stopWfcIndicator()
        stopAppBlocker()
        instance = WeakReference(null)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isConnected = false
        removeEdgeOverlays()
        stopWfcIndicator()
        stopAppBlocker()
        super.onDestroy()
    }

    fun refreshEdgeOverlay() {
        if (!isConnected) return
        val enabled = try {
            Prefs(applicationContext).edgeSwipeBackEnabled
        } catch (_: Exception) {
            true
        }
        if (enabled) {
            attachEdgeOverlays()
        } else {
            removeEdgeOverlays()
        }
    }

    private fun computeStripGeometry(topInsetPx: Int): Triple<Int, Int, Int> {
        val dm = resources.displayMetrics
        val density = dm.density
        val stripWidthPx = (26f * density).toInt().coerceAtLeast(36)
        val bottomMarginPx = (24f * density).toInt().coerceAtLeast(36)
        val stripHeightPx = (dm.heightPixels - topInsetPx - bottomMarginPx).coerceAtLeast(240)
        return Triple(stripWidthPx, stripHeightPx, topInsetPx)
    }

    /**
     * Side strips start below the status bar area so they never sit over it: the top edge is
     * left entirely to Bigme's SystemUI, whose status bar opens Control Center (right half) and
     * notifications (left half) on touch.
     */
    private fun sideStripTopInsetPx(): Int =
        (32f * resources.displayMetrics.density).toInt().coerceAtLeast(56)

    private fun attachEdgeOverlays() {
        if (!isConnected) return
        if (leftEdgeView != null && rightEdgeView != null) return
        val wm = windowManager ?: getSystemService(WindowManager::class.java)?.also {
            windowManager = it
        } ?: return

        removeEdgeOverlays()

        val density = resources.displayMetrics.density
        val (stripWidthPx, stripHeightPx, yOffsetPx) = computeStripGeometry(sideStripTopInsetPx())

        try {
            val leftView = createEdgeView(isLeft = true, density = density)
            val rightView = createEdgeView(isLeft = false, density = density)

            wm.addView(leftView, buildEdgeParams(Gravity.TOP or Gravity.START, stripWidthPx, stripHeightPx, yOffsetPx))
            wm.addView(rightView, buildEdgeParams(Gravity.TOP or Gravity.END, stripWidthPx, stripHeightPx, yOffsetPx))

            leftEdgeView = leftView
            rightEdgeView = rightView
            edgeOverlayActive = true
            Log.d(TAG, "Attached side edge overlays (${stripWidthPx}x${stripHeightPx})")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to attach edge overlays", e)
            removeEdgeOverlays()
        }
    }

    private fun removeEdgeOverlays() {
        val wm = windowManager
        listOf(leftEdgeView, rightEdgeView).forEach { v ->
            v?.let {
                try { wm?.removeViewImmediate(it) } catch (_: Exception) {}
            }
        }
        leftEdgeView = null
        rightEdgeView = null
        edgeOverlayActive = false
    }

    private fun buildEdgeParams(
        gravity: Int,
        widthPx: Int,
        heightPx: Int,
        yOffsetPx: Int
    ): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            widthPx,
            heightPx,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            this.gravity = gravity
            this.x = 0
            this.y = yOffsetPx
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    /**
     * Touch handler shared by every edge strip. A strip only keeps a touch once it has become
     * that strip's gesture (back swipe). Anything else (a tap, long-press, sideways
     * drag) is recorded and replayed into the app underneath via dispatchGesture, so buttons
     * under a strip (e.g. the camera's flip button in the top-right) keep working.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun createGestureStrip(
        isGesture: (dx: Float, dy: Float) -> Boolean,
        runOnRelease: Boolean = false,
        onGesture: () -> Unit,
    ): View {
        return View(this).apply {
            var downX = 0f
            var downY = 0f
            var downTime = 0L
            var fired = false
            val xs = ArrayList<Float>()
            val ys = ArrayList<Float>()

            fun record(event: MotionEvent) {
                val offX = event.rawX - event.x
                val offY = event.rawY - event.y
                for (i in 0 until event.historySize) {
                    xs.add(event.getHistoricalX(0, i) + offX); ys.add(event.getHistoricalY(0, i) + offY)
                }
                xs.add(event.rawX); ys.add(event.rawY)
            }

            fun maybeFire(event: MotionEvent) {
                if (fired) return
                if (isGesture(event.rawX - downX, event.rawY - downY)) {
                    fired = true
                    if (!runOnRelease) onGesture()
                }
            }

            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        if (replaying) { replayBounced = true; return@setOnTouchListener true }
                        downX = event.rawX
                        downY = event.rawY
                        downTime = event.eventTime
                        fired = false
                        xs.clear(); ys.clear()
                        xs.add(downX); ys.add(downY)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (replaying) return@setOnTouchListener true
                        record(event)
                        maybeFire(event)
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (replaying) return@setOnTouchListener true
                        record(event)
                        maybeFire(event)
                        if (fired && runOnRelease) onGesture()
                        if (!fired) replayToApp(xs.toFloatArray(), ys.toFloatArray(), event.eventTime - downTime)
                        fired = false
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        fired = false
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun createEdgeView(isLeft: Boolean, density: Float): View {
        val triggerPx = 18f * density
        return createGestureStrip(
            isGesture = { dx, dy ->
                val inward = if (isLeft) dx else -dx
                inward >= triggerPx && inward > abs(dy) * 0.9f
            },
            onGesture = {
                val now = System.currentTimeMillis()
                if (now - lastBackTimeMs >= 220L) {
                    lastBackTimeMs = now
                    triggerEdgeHaptic()
                    val ok = try {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    } catch (e: Exception) {
                        Log.w(TAG, "GLOBAL_ACTION_BACK failed", e)
                        false
                    }
                    Log.i(TAG, "Edge back (left=$isLeft) -> $ok")
                }
            }
        )
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var replaying = false
    /** Set when our own replayed gesture lands back on a strip (untouchable flag not live yet). */
    private var replayBounced = false

    /** Make every strip see-through to touch, or restore it. */
    private fun setStripsTouchable(touchable: Boolean) {
        val wm = windowManager ?: return
        listOf(leftEdgeView, rightEdgeView).forEach { v ->
            val lp = v?.layoutParams as? WindowManager.LayoutParams ?: return@forEach
            lp.flags = if (touchable) {
                lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            } else {
                lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            try { wm.updateViewLayout(v, lp) } catch (_: Exception) {}
        }
    }


    /**
     * Re-inject a touch a strip swallowed but didn't use, so it reaches the app underneath.
     */
    private fun replayToApp(xs: FloatArray, ys: FloatArray, durationMs: Long) {
        if (xs.isEmpty()) return
        val path = Path().apply {
            moveTo(xs[0].coerceAtLeast(0f), ys[0].coerceAtLeast(0f))
            for (i in 1 until xs.size) lineTo(xs[i].coerceAtLeast(0f), ys[i].coerceAtLeast(0f))
        }
        injectPastStrips(listOf(REPLAY_INITIAL_DELAY_MS to stroke(path, durationMs)))
    }

    private fun stroke(path: Path, durationMs: Long): GestureDescription =
        GestureDescription.Builder()
            .addStroke(
                GestureDescription.StrokeDescription(
                    path, 0L, durationMs.coerceIn(1L, GestureDescription.getMaxGestureDuration())
                )
            )
            .build()

    /**
     * Dispatch gestures one after another (each after its delay) with every strip made
     * untouchable, so they land on whatever is below us instead of on the strips. WindowManager
     * publishes the untouchable flag to input asynchronously; if a step bounces back onto a
     * strip it is retried with a longer wait.
     */
    private fun injectPastStrips(steps: List<Pair<Long, GestureDescription>>, retryOnBounce: Boolean = true) {
        if (replaying || steps.isEmpty()) return
        replaying = true
        setStripsTouchable(false)

        val restore = Runnable {
            setStripsTouchable(true)
            replaying = false
            replayBounced = false
        }

        fun runStep(index: Int, attemptNo: Int) {
            replayBounced = false
            val ok = try {
                dispatchGesture(steps[index].second, object : GestureResultCallback() {
                    override fun onCompleted(g: GestureDescription?) {
                        when {
                            retryOnBounce && replayBounced && attemptNo < REPLAY_MAX_ATTEMPTS -> {
                                Log.d(TAG, "Injected step $index bounced onto strip, retry #${attemptNo + 1}")
                                mainHandler.postDelayed({ runStep(index, attemptNo + 1) }, REPLAY_RETRY_DELAY_MS * (attemptNo + 1))
                            }
                            index + 1 < steps.size ->
                                mainHandler.postDelayed({ runStep(index + 1, 1) }, steps[index + 1].first)
                            else -> mainHandler.postDelayed(restore, 40L)
                        }
                    }
                    override fun onCancelled(g: GestureDescription?) {
                        Log.w(TAG, "Injected step $index cancelled (real touch in progress?)")
                        mainHandler.post(restore)
                    }
                }, mainHandler)
            } catch (e: Exception) {
                Log.w(TAG, "Gesture injection failed", e)
                false
            }
            if (!ok) restore.run()
        }

        mainHandler.postDelayed({ runStep(0, 1) }, steps[0].first)
    }

    private fun triggerEdgeHaptic() {
        try {
            val prefs = Prefs(applicationContext)
            if (!prefs.hapticFeedback) return
            VibrationHelper.init(applicationContext, prefs)
            VibrationHelper.trigger(VibrationHelper.Effect.CLICK)
        } catch (_: Exception) {
            try {
                val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                } ?: return
                val ve = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                } else {
                    VibrationEffect.createOneShot(32L, VibrationEffect.DEFAULT_AMPLITUDE)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    vibrator.vibrate(
                        ve,
                        VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_TOUCH).build()
                    )
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(ve)
                }
            } catch (_: Exception) {}
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    fun lockScreen(): Boolean {
        CrashHandler.logUserAction("Lock Screen")
        return performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    fun showRecents(): Boolean {
        CrashHandler.logUserAction("Show Recents")
        return performGlobalAction(GLOBAL_ACTION_RECENTS)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    fun openQuickSettings(): Boolean {
        CrashHandler.logUserAction("Quick Settings")
        return openControlCenter()
    }

    /**
     * Bigme replaces the stock QS shade with its own Control Center. SystemUI opens it when the
     * status bar window gets a touch-down on its right half (StatusBarWindowView ->
     * content://com.xrz.sys.control.provider showMenuControl). That provider rejects callers not
     * signed like the platform, and GLOBAL_ACTION_QUICK_SETTINGS only reaches it while the status
     * bar is showing, so it silently does nothing on our home screen and in fullscreen apps.
     * Reproduce the native touch instead: reveal the status bar with an edge swipe if it is
     * hidden, then touch its right half.
     */
    private fun openControlCenter(): Boolean {
        if (!isBigmeControlCenterPresent()) return performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.62f
        val tapY = (6f * dm.density).coerceAtLeast(4f)
        val tap = stroke(Path().apply { moveTo(x, tapY) }, 40L)
        val steps = if (isStatusBarShowing()) {
            listOf(REPLAY_INITIAL_DELAY_MS to tap)
        } else {
            val reveal = stroke(Path().apply { moveTo(x, 0f); lineTo(x, 80f * dm.density) }, 100L)
            listOf(REPLAY_INITIAL_DELAY_MS to reveal, STATUS_BAR_REVEAL_WAIT_MS to tap)
        }
        // No bounce-retry here: the first touch usually already opened Control Center, and
        // repeating the swipe would land on the open dialog.
        injectPastStrips(steps, retryOnBounce = false)
        return true
    }

    private fun isBigmeControlCenterPresent(): Boolean = try {
        packageManager.getPackageInfo("com.xrz.sys.control", 0)
        true
    } catch (_: Exception) {
        false
    }

    /** Whether the system status bar is currently on screen (not hidden by a fullscreen app/us). */
    private fun isStatusBarShowing(): Boolean {
        val v = rightEdgeView ?: leftEdgeView ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val insets = v.rootWindowInsets ?: return false
        val visible = insets.isVisible(android.view.WindowInsets.Type.statusBars())
        Log.d(TAG, "statusBar visible=$visible")
        return visible
    }

    fun openPowerDialog(): Boolean {
        CrashHandler.logUserAction("Power Dialog")
        return performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
    }

    private fun stopWfcIndicator() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) wfcIndicator?.stop()
        wfcIndicator = null
    }

    private fun stopAppBlocker() {
        appBlocker?.stop()
        appBlocker = null
    }

    fun refreshAppBlocker() {
        if (!isConnected) return
        mainHandler.post { appBlocker?.refreshNow() }
    }

    fun liveAppBlockerSessionSeconds(): Long = appBlocker?.liveUnflushedSeconds() ?: 0L

    fun showAppBlockedOverlay(
        packageName: String,
        reason: com.github.gezimos.inkos.helper.AppBlockerPolicy.BlockReason
    ) {
        appBlocker?.showBlockedForLaunch(packageName, reason)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) wfcIndicator?.onAccessibilityEvent(event)
        appBlocker?.onAccessibilityEvent(event)
    }
    override fun onInterrupt() {}

    companion object {
        private const val TAG = "ActionService"
        private const val REPLAY_INITIAL_DELAY_MS = 32L
        private const val REPLAY_RETRY_DELAY_MS = 60L
        private const val REPLAY_MAX_ATTEMPTS = 4
        private const val STATUS_BAR_REVEAL_WAIT_MS = 350L
        private var instance: WeakReference<ActionService> = WeakReference(null)
        @Volatile
        private var edgeOverlayActive: Boolean = false

        fun instance(): ActionService? {
            return instance.get()
        }

        fun isEdgeOverlayActive(): Boolean = edgeOverlayActive
    }
}
