package com.github.gezimos.inkos.services

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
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

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLocale.wrapContext(base))
    }

    override fun onServiceConnected() {
        isConnected = true
        instance = WeakReference(this)
        windowManager = getSystemService(WindowManager::class.java)
        refreshEdgeOverlay()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!isConnected) return
        val wm = windowManager ?: return
        val left = leftEdgeView
        val right = rightEdgeView
        if (left != null && right != null) {
            val (w, h, yOff) = computeStripGeometry()
            try {
                wm.updateViewLayout(left, buildEdgeParams(Gravity.START or Gravity.CENTER_VERTICAL, w, h, yOff))
                wm.updateViewLayout(right, buildEdgeParams(Gravity.END or Gravity.CENTER_VERTICAL, w, h, yOff))
            } catch (e: Exception) {
                Log.w(TAG, "Failed to update edge back overlay layout", e)
            }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isConnected = false
        removeEdgeOverlays()
        instance = WeakReference(null)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isConnected = false
        removeEdgeOverlays()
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

    private fun computeStripGeometry(): Triple<Int, Int, Int> {
        val dm = resources.displayMetrics
        val density = dm.density
        val stripWidthPx = (22f * density).toInt().coerceAtLeast(28)
        val stripHeightPx = (dm.heightPixels * 0.58f).toInt().coerceAtLeast(220)
        val yOffsetPx = (dm.heightPixels * 0.08f).toInt()
        return Triple(stripWidthPx, stripHeightPx, yOffsetPx)
    }

    private fun attachEdgeOverlays() {
        if (!isConnected) return
        if (leftEdgeView != null && rightEdgeView != null) return
        val wm = windowManager ?: getSystemService(WindowManager::class.java)?.also {
            windowManager = it
        } ?: return

        removeEdgeOverlays()

        val density = resources.displayMetrics.density
        val (stripWidthPx, stripHeightPx, yOffsetPx) = computeStripGeometry()

        try {
            val leftView = createEdgeView(isLeft = true, density = density)
            val rightView = createEdgeView(isLeft = false, density = density)

            wm.addView(leftView, buildEdgeParams(Gravity.START or Gravity.CENTER_VERTICAL, stripWidthPx, stripHeightPx, yOffsetPx))
            wm.addView(rightView, buildEdgeParams(Gravity.END or Gravity.CENTER_VERTICAL, stripWidthPx, stripHeightPx, yOffsetPx))

            leftEdgeView = leftView
            rightEdgeView = rightView
            edgeOverlayActive = true
            Log.d(TAG, "Attached edge back overlays (${stripWidthPx}x${stripHeightPx})")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to attach edge back overlays", e)
            removeEdgeOverlays()
        }
    }

    private fun removeEdgeOverlays() {
        val wm = windowManager
        leftEdgeView?.let { v ->
            try { wm?.removeViewImmediate(v) } catch (_: Exception) {}
        }
        rightEdgeView?.let { v ->
            try { wm?.removeViewImmediate(v) } catch (_: Exception) {}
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
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            this.gravity = gravity
            this.x = 0
            this.y = yOffsetPx
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createEdgeView(isLeft: Boolean, density: Float): View {
        val triggerPx = 24f * density
        return View(this).apply {
            var downX = 0f
            var downY = 0f
            var fired = false

            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        fired = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!fired) {
                            val dx = event.rawX - downX
                            val dy = event.rawY - downY
                            val inward = if (isLeft) dx else -dx
                            if (inward >= triggerPx && inward > abs(dy) * 1.15f) {
                                fired = true
                                val now = System.currentTimeMillis()
                                if (now - lastBackTimeMs >= 220L) {
                                    lastBackTimeMs = now
                                    triggerBackHaptic()
                                    val ok = try {
                                        performGlobalAction(GLOBAL_ACTION_BACK)
                                    } catch (e: Exception) {
                                        Log.w(TAG, "GLOBAL_ACTION_BACK failed", e)
                                        false
                                    }
                                    Log.d(TAG, "Edge back (left=$isLeft) -> $ok")
                                }
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        fired = false
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun triggerBackHaptic() {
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
        return performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
    }

    fun openPowerDialog(): Boolean {
        CrashHandler.logUserAction("Power Dialog")
        return performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    companion object {
        private const val TAG = "ActionService"
        private var instance: WeakReference<ActionService> = WeakReference(null)
        @Volatile
        private var edgeOverlayActive: Boolean = false

        fun instance(): ActionService? {
            return instance.get()
        }

        fun isEdgeOverlayActive(): Boolean = edgeOverlayActive
    }
}
