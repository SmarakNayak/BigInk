package com.github.gezimos.inkos.services

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telephony.AccessNetworkConstants
import android.telephony.NetworkRegistrationInfo
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.SurfaceControl
import android.view.SurfaceControlViewHost
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import androidx.core.graphics.PathParser

/**
 * Shows a "Wi-Fi calling" mark in the status bar while voice is carried over Wi-Fi.
 *
 * The carrier config for some SIMs (e.g. Vodafone AU) turns the stock status bar icon off, and
 * it can't be overridden on a user build. So we draw our own icon in an accessibility overlay
 * and place it by reading the live position of SystemUI's own icons (wifi_combo, mobile_combo,
 * battery) from the accessibility tree. It sits just left of the first of them and hides
 * whenever the status bar is hidden or the left-side notification icons grow into its spot.
 *
 * Wi-Fi calling is detected from the public ServiceState: a PS registration on the WLAN
 * transport (IWLAN/ePDG) in service. READ_PHONE_STATE is enough for that.
 */
@RequiresApi(Build.VERSION_CODES.S)
class WfcStatusIndicator(private val service: AccessibilityService) {

    private val handler = Handler(Looper.getMainLooper())
    private val wm = service.getSystemService(WindowManager::class.java)
    private var tm: TelephonyManager? = null
    private var callback: TelephonyCallback? = null

    private var view: IconView? = null
    /** Icon on screen, either state. */
    private var showIndicator = false
    /** Wi-Fi calling should work but isn't registered: draw the icon crossed out. */
    private var broken = false
    private var registered = false
    private var voiceSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val validatedWifi = mutableSetOf<Network>()
    private val markBroken = Runnable { brokenGraceOver = true; evaluate() }
    private var brokenGraceOver = false
    private var lastBounds: Rect? = null
    private var started = false
    private var statusBarWindowId = -1
    private var lastBarBounds: Rect? = null
    private var lastPlacementAt = 0L

    private val relayout = Runnable { updatePlacement() }
    /**
     * We deliberately don't subscribe to window-content events: having any service listen for
     * them makes SystemUI build an accessibility event for every view change, which slows the
     * notification shade / Control Center drag. Status bar icons rarely move, so a cheap recheck
     * (three id lookups) every [PLACEMENT_REFRESH_MS] catches what window events miss.
     */
    private val periodic = object : Runnable {
        private var ticks = 0
        override fun run() {
            if (++ticks * PLACEMENT_REFRESH_MS >= PERIODIC_MS) {
                ticks = 0
                refreshWfcState()
            }
            if (showIndicator && (attachedVisible || view?.visibility == View.VISIBLE)) scheduleRelayout()
            handler.postDelayed(this, PLACEMENT_REFRESH_MS)
        }
    }

    fun start() {
        if (started) return
        started = true
        registerTelephony()
        registerWifi()
        refreshWfcState()
        handler.postDelayed(periodic, PLACEMENT_REFRESH_MS)
    }

    fun stop() {
        started = false
        handler.removeCallbacksAndMessages(null)
        try {
            callback?.let { tm?.unregisterTelephonyCallback(it) }
        } catch (_: Exception) {}
        callback = null
        try {
            networkCallback?.let { service.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(it) }
        } catch (_: Exception) {}
        networkCallback = null
        validatedWifi.clear()
        removeView()
    }

    /**
     * Querying SystemUI's node tree runs on SystemUI's main thread, so only do it when the
     * status bar window itself changed. Window add/remove/move (status bar hidden, shade or
     * Control Center opened) is checked from the window list alone, which is answered by
     * system_server and costs SystemUI nothing.
     */
    fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!started || !showIndicator) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> onWindowsChanged()
            // A notification icon may have been added to / removed from the left side.
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> scheduleRelayout()
        }
    }

    fun onConfigurationChanged() {
        view?.updateColor()
        attachedIcon?.updateColor()
        scheduleRelayout()
    }

    // ---- Wi-Fi calling state -------------------------------------------------------------

    private fun registerTelephony() {
        val base = service.getSystemService(TelephonyManager::class.java) ?: return
        val subId = SubscriptionManager.getDefaultVoiceSubscriptionId()
        voiceSubId = subId
        val t = if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            base.createForSubscriptionId(subId)
        } else base
        tm = t
        val cb = object : TelephonyCallback(), TelephonyCallback.ServiceStateListener {
            override fun onServiceStateChanged(serviceState: ServiceState) {
                registered = isOnWifiCalling(serviceState)
                evaluate()
            }
        }
        try {
            t.registerTelephonyCallback(service.mainExecutor, cb)
            callback = cb
        } catch (e: SecurityException) {
            Log.w(TAG, "No READ_PHONE_STATE; Wi-Fi calling indicator disabled", e)
        } catch (e: Exception) {
            Log.w(TAG, "registerTelephonyCallback failed", e)
        }
    }

    /** Track Wi-Fi networks with working internet; Wi-Fi calling is only expected on one. */
    private fun registerWifi() {
        val cm = service.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val ok = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val changed = if (ok) validatedWifi.add(network) else validatedWifi.remove(network)
                if (changed) evaluate()
            }

            override fun onLost(network: Network) {
                if (validatedWifi.remove(network)) evaluate()
            }
        }
        try {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, cb, handler)
            networkCallback = cb
        } catch (e: Exception) {
            Log.w(TAG, "registerNetworkCallback failed; broken-state detection disabled", e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshWfcState() {
        val ss = try { tm?.serviceState } catch (_: Exception) { null } ?: return
        registered = isOnWifiCalling(ss)
        evaluate()
    }

    /**
     * Whether the user has Wi-Fi calling switched on for the voice SIM. Android's own API for
     * this needs a privileged permission; MediaTek mirrors the per-SIM switch into
     * persist.vendor.mtk.wfc.enable as a bitmask (bit n = SIM slot n), which apps can read.
     * Returns null when unknown (non-MediaTek, unreadable), and then nothing is shown as broken.
     */
    private fun wfcSwitchedOn(): Boolean? {
        val slot = SubscriptionManager.getSlotIndex(voiceSubId)
        if (slot < 0) return null
        val raw = try {
            ProcessBuilder("getprop", "persist.vendor.mtk.wfc.enable").start()
                .inputStream.bufferedReader().use { it.readText() }.trim()
        } catch (_: Exception) { "" }
        val mask = raw.toIntOrNull() ?: return null
        return mask and (1 shl slot) != 0
    }

    /**
     * Registered -> normal icon. Switched on + Wi-Fi with internet + still not registered after
     * [BROKEN_GRACE_MS] -> crossed-out icon (e.g. the carrier rejected registration with a 403
     * after a reboot; toggling airplane mode resets the radio). Anything else -> hidden.
     */
    private fun evaluate() {
        val expected = !registered && validatedWifi.isNotEmpty() && wfcSwitchedOn() == true
        if (!expected) {
            handler.removeCallbacks(markBroken)
            brokenGraceOver = false
        } else if (!brokenGraceOver && !handler.hasCallbacks(markBroken)) {
            handler.postDelayed(markBroken, BROKEN_GRACE_MS)
        }
        val newBroken = expected && brokenGraceOver
        setState(show = registered || newBroken, crossed = newBroken)
    }

    private fun setState(show: Boolean, crossed: Boolean) {
        if (crossed != broken) {
            broken = crossed
            view?.crossed = crossed
            attachedIcon?.crossed = crossed
        }
        if (show == showIndicator) return
        showIndicator = show
        Log.i(TAG, "indicator shown=$show crossed=$crossed (registered=$registered)")
        if (show) scheduleRelayout() else removeView()
    }

    private fun isOnWifiCalling(ss: ServiceState): Boolean =
        ss.networkRegistrationInfoList.any { nri ->
            nri.transportType == AccessNetworkConstants.TRANSPORT_TYPE_WLAN &&
                nri.domain and NetworkRegistrationInfo.DOMAIN_PS != 0 &&
                nri.isRegistered &&
                nri.accessNetworkTechnology == TelephonyManager.NETWORK_TYPE_IWLAN
        }

    // ---- Placement -----------------------------------------------------------------------

    /**
     * Re-place now unless we did so very recently; a burst of status bar changes (clock tick,
     * signal update, icons sliding in) then costs at most one tree query per [MIN_INTERVAL_MS].
     * A trailing pass after SystemUI's animations settle lands us on the final position.
     */
    private fun scheduleRelayout() {
        if (!showIndicator) return
        if (!handler.hasCallbacks(relayout)) {
            val wait = (lastPlacementAt + MIN_INTERVAL_MS - SystemClock.uptimeMillis()).coerceAtLeast(0L)
            handler.postDelayed(relayout, wait)
        }
        handler.removeCallbacks(settle)
        handler.postDelayed(settle, SETTLE_DELAY_MS)
    }

    private val settle = Runnable { updatePlacement() }

    /** Our own window's insets change the instant the status bar starts hiding/showing. */
    private fun onStatusBarVisibility(visible: Boolean) {
        if (isAttached()) return
        if (!visible) hideView() else scheduleRelayout()
    }

    /**
     * Cheap check run on every window change: hide straight away if the status bar window is
     * gone or something (notification shade, Control Center, a dialog) is drawn over our spot;
     * only re-query SystemUI when the status bar window appeared or moved.
     */
    private fun onWindowsChanged() {
        val state = readWindows()
        if (isAttached()) {
            // The status bar drops out of the window list while it's covered or hidden; our
            // surface goes with it, so only act if SystemUI replaced the window itself.
            val bar = state.bar ?: return
            val bounds = Rect().also { bar.getBoundsInScreen(it) }
            if (bar.id != attachedWindowId || bounds != lastBarBounds) {
                statusBarWindowId = bar.id
                lastBarBounds = bounds
                scheduleRelayout()
            }
            return
        }
        if (state.bar == null || state.covered) {
            hideView()
            statusBarWindowId = state.bar?.id ?: -1
            lastBarBounds = null
            return
        }
        val bounds = Rect().also { state.bar.getBoundsInScreen(it) }
        if (state.bar.id != statusBarWindowId || bounds != lastBarBounds || view?.visibility != View.VISIBLE) {
            statusBarWindowId = state.bar.id
            lastBarBounds = bounds
            scheduleRelayout()
        }
    }

    private class WindowsState(val bar: AccessibilityWindowInfo?, val covered: Boolean)

    /** Find SystemUI's status bar window and whether a higher window covers our spot. */
    private fun readWindows(): WindowsState {
        val windows = try { service.windows } catch (_: Exception) { emptyList() }
        val maxH = maxStatusBarHeight()
        val bar = windows.firstOrNull { w ->
            if (w.type != AccessibilityWindowInfo.TYPE_SYSTEM) return@firstOrNull false
            val r = Rect().also { w.getBoundsInScreen(it) }
            r.top <= 0 && r.height() in 1..maxH
        } ?: return WindowsState(null, false)
        val spot = lastBounds ?: Rect().also { bar.getBoundsInScreen(it) }
        val covered = windows.any { w ->
            w.id != bar.id &&
                w.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
                w.layer > bar.layer &&
                Rect().also { w.getBoundsInScreen(it) }.let { Rect.intersects(it, spot) }
        }
        return WindowsState(bar, covered)
    }

    private fun updatePlacement() {
        if (!showIndicator) return
        lastPlacementAt = SystemClock.uptimeMillis()
        val state = readWindows()
        // Attached: a hidden/covered status bar takes our surface with it; keep it as is.
        if (isAttached() && state.bar == null) return
        val target = computeTargetBounds(state)
        if (target == null) {
            hideView()
            return
        }
        showAt(target, state.bar)
    }

    /** Where our icon goes, or null if it shouldn't be shown right now. */
    private fun computeTargetBounds(state: WindowsState): Rect? {
        val barWindow = state.bar ?: return null
        if (state.covered && !canAttach()) return null
        statusBarWindowId = barWindow.id
        val bar = barWindow.root ?: return null
        if (bar.packageName != SYSTEMUI) return null

        // Size/vertical position from a regular icon (Wi-Fi), horizontal position from the left
        // edge of the whole right-hand group: VPN, alarm, Bluetooth etc. appear left of Wi-Fi,
        // so anchoring to Wi-Fi itself would put us on top of them.
        val icon = ANCHOR_IDS.firstNotNullOfOrNull { id -> findVisibleById(bar, id) } ?: return null
        if (icon.height() <= 0 || icon.bottom <= 0) return null
        val groupLeft = GROUP_IDS.firstNotNullOfOrNull { id -> findVisibleById(bar, id) }?.left
            ?.takeIf { it <= icon.left } ?: icon.left

        val density = service.resources.displayMetrics.density
        val size = icon.height()
        val gap = (3f * density).toInt()
        val right = groupLeft - gap
        val target = Rect(right - size, icon.top, right, icon.top + size)

        // Don't draw over the clock / notification icons. Their container wraps its content,
        // so one lookup gives how far they reach.
        val leftEdge = LEFT_SIDE_IDS.firstNotNullOfOrNull { id -> findVisibleById(bar, id) }?.right ?: 0
        if (leftEdge > target.left - gap) return null
        return target
    }

    private fun maxStatusBarHeight(): Int = (64f * service.resources.displayMetrics.density).toInt()

    private fun findVisibleById(root: AccessibilityNodeInfo, id: String): Rect? {
        val nodes = try { root.findAccessibilityNodeInfosByViewId("$SYSTEMUI:id/$id") } catch (_: Exception) { null }
        nodes?.forEach { n ->
            if (n.isVisibleToUser) {
                val r = Rect().also { n.getBoundsInScreen(it) }
                if (!r.isEmpty) return r
            }
        }
        return null
    }

    // ---- Overlay view --------------------------------------------------------------------

    // ---- Attached overlay (Android 14+) --------------------------------------------------
    //
    // Attaching our surface to SystemUI's status bar window makes it part of that window's
    // layer: it slides/hides with the status bar in the same frame, and anything drawn above
    // the status bar (shade, Control Center, dialogs) covers it with no reaction needed.

    private var attachFailed = false
    private var viewHost: SurfaceControlViewHost? = null
    private var surfacePackage: SurfaceControlViewHost.SurfacePackage? = null
    private var attachedSc: SurfaceControl? = null
    private var attachedWindowId = -1
    private var attachedSize = 0
    private var attachedVisible = false
    private var attachedOffset: Rect? = null
    private var attachedIcon: IconView? = null

    private fun canAttach() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !attachFailed

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun showAttached(bounds: Rect, barWindowId: Int, barBounds: Rect): Boolean {
        try {
            val size = bounds.width()
            if (attachedSc == null || attachedWindowId != barWindowId || attachedSize != size) {
                releaseAttached()
                val display = service.getSystemService(DisplayManager::class.java)
                    ?.getDisplay(Display.DEFAULT_DISPLAY) ?: return false
                val host = SurfaceControlViewHost(service, display, Binder())
                val icon = IconView(service).also { it.crossed = broken }
                host.setView(icon, size, size)
                val pkg = host.surfacePackage ?: run { host.release(); return false }
                val sc = pkg.surfaceControl ?: run { pkg.release(); host.release(); return false }
                SurfaceControl.Transaction().setLayer(sc, 1).setVisibility(sc, false).apply()
                service.attachAccessibilityOverlayToWindow(barWindowId, sc)
                viewHost = host
                surfacePackage = pkg
                attachedIcon = icon
                attachedSc = sc
                attachedWindowId = barWindowId
                attachedSize = size
                attachedVisible = false
                attachedOffset = null
            }
            val sc = attachedSc ?: return false
            val offset = Rect(bounds).apply { offset(-barBounds.left, -barBounds.top) }
            if (offset != attachedOffset || !attachedVisible) {
                SurfaceControl.Transaction()
                    .setPosition(sc, offset.left.toFloat(), offset.top.toFloat())
                    .setVisibility(sc, true)
                    .apply()
                attachedOffset = offset
                attachedVisible = true
            }
            lastBounds = Rect(bounds)
            return true
        } catch (e: Exception) {
            Log.w(TAG, "attachAccessibilityOverlayToWindow failed; using a floating overlay", e)
            attachFailed = true
            releaseAttached()
            return false
        }
    }

    private fun hideAttached() {
        val sc = attachedSc ?: return
        if (!attachedVisible) return
        try { SurfaceControl.Transaction().setVisibility(sc, false).apply() } catch (_: Exception) {}
        attachedVisible = false
    }

    private fun releaseAttached() {
        attachedSc?.let { sc ->
            try {
                SurfaceControl.Transaction()
                    .setVisibility(sc, false)
                    .reparent(sc, null)
                    .apply()
            } catch (_: Exception) {}
            try { sc.release() } catch (_: Exception) {}
        }
        try { surfacePackage?.release() } catch (_: Exception) {}
        try { viewHost?.release() } catch (_: Exception) {}
        surfacePackage = null
        viewHost = null
        attachedIcon = null
        attachedSc = null
        attachedWindowId = -1
        attachedVisible = false
        attachedOffset = null
    }

    // ---- Floating overlay (fallback) -----------------------------------------------------

    private fun showAt(bounds: Rect, bar: AccessibilityWindowInfo?) {
        if (canAttach()) {
            // Reuse the status bar window already resolved by updatePlacement(). Never fall
            // through to a floating overlay while attach mode is active, otherwise a transient
            // null bar spawns a second floating icon on top of the still-attached surface.
            if (bar == null) return
            val barBounds = Rect().also { bar.getBoundsInScreen(it) }
            if (showAttached(bounds, bar.id, barBounds)) {
                removeFloating()
                return
            }
            if (canAttach()) return
        }
        // Floating fallback and attached surface are strictly mutually exclusive.
        releaseAttached()
        val existing = view
        if (existing != null && bounds == lastBounds && existing.visibility == View.VISIBLE) return
        val lp = buildParams(bounds)
        try {
            if (existing == null) {
                val v = IconView(service).also { it.crossed = broken }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    var lastVisible: Boolean? = null
                    v.setOnApplyWindowInsetsListener { _, insets ->
                        val visible = insets.isVisible(WindowInsets.Type.statusBars())
                        if (visible != lastVisible) {
                            lastVisible = visible
                            onStatusBarVisibility(visible)
                        }
                        insets
                    }
                }
                wm?.addView(v, lp)
                view = v
            } else {
                existing.visibility = View.VISIBLE
                wm?.updateViewLayout(existing, lp)
            }
            lastBounds = Rect(bounds)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to show Wi-Fi calling indicator", e)
            removeView()
        }
    }

    private fun hideView() {
        hideAttached()
        view?.visibility = View.GONE
    }

    private fun removeFloating() {
        view?.let { try { wm?.removeViewImmediate(it) } catch (_: Exception) {} }
        view = null
    }

    private fun removeView() {
        handler.removeCallbacks(relayout)
        handler.removeCallbacks(settle)
        removeFloating()
        releaseAttached()
        lastBounds = null
    }

    /** Attached to the status bar window: z-order and status bar animations hide us for free. */
    private fun isAttached() = attachedSc != null

    private fun buildParams(b: Rect) = WindowManager.LayoutParams(
        b.width(),
        b.height(),
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = b.left
        y = b.top
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        title = "BigInkWfcIndicator"
    }

    /**
     * Handset with Wi-Fi arcs, drawn to match the size of SystemUI's own icons. [crossed] adds
     * a slash (Wi-Fi calling should work but isn't registered).
     */
    private class IconView(context: Context) : View(context) {
        var crossed = false
            set(value) {
                if (field == value) return
                field = value
                contentDescription = if (value) "Wi-Fi calling not working" else "Wi-Fi calling"
                invalidate()
            }

        private val handset = PathParser.createPathFromPathData(HANDSET_PATH)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        init {
            contentDescription = "Wi-Fi calling"
            updateColor()
        }

        fun updateColor() {
            val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val c = if (night) Color.WHITE else Color.BLACK
            fill.color = c
            stroke.color = c
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val s = minOf(width, height).toFloat()
            if (s <= 0f) return
            // Same inner padding as a 24dp material icon in a status bar slot.
            val inset = s * 0.16f
            val unit = (s - 2 * inset) / 24f
            canvas.save()
            canvas.translate((width - s) / 2f + inset, (height - s) / 2f + inset)
            canvas.scale(unit, unit)
            canvas.drawPath(handset, fill)
            // Wi-Fi arcs radiating up and to the right from a dot in the handset's empty
            // corner, i.e. the upper-right quadrant around (14.5, 9.5) in 24-unit space.
            val cx = 14.5f
            val cy = 9.5f
            stroke.strokeWidth = 1.7f
            for (radius in floatArrayOf(3.6f, 7f)) {
                val oval = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
                canvas.drawArc(oval, 270f, 90f, false, stroke)
            }
            canvas.drawCircle(cx, cy, 1.3f, fill)
            if (crossed) {
                // Slash from top-left to bottom-right, like Android's "off" icons.
                stroke.strokeWidth = 2.2f
                canvas.drawLine(2f, 2f, 22f, 22f, stroke)
            }
            canvas.restore()
        }
    }

    companion object {
        private const val TAG = "WfcIndicator"
        private const val SYSTEMUI = "com.android.systemui"
        private val ANCHOR_IDS = listOf("wifi_combo", "mobile_combo", "battery")
        // Containers that wrap the right-hand icon group (status icons + battery), outermost last.
        private val GROUP_IDS = listOf("system_icons", "status_bar_end_side_content", "statusIcons")
        private val LEFT_SIDE_IDS = listOf("status_bar_start_side_except_heads_up", "notification_icon_area", "clock")
        private const val SETTLE_DELAY_MS = 350L
        private const val MIN_INTERVAL_MS = 250L
        private const val PERIODIC_MS = 60_000L
        private const val PLACEMENT_REFRESH_MS = 5_000L
        // Wi-Fi calling registers within ~5 s of Wi-Fi coming up; longer means it's stuck.
        private const val BROKEN_GRACE_MS = 45_000L

        // Material "call" glyph, 24x24.
        private const val HANDSET_PATH =
            "M20.01,15.38c-1.23,0 -2.42,-0.2 -3.53,-0.56 -0.35,-0.12 -0.74,-0.03 -1.01,0.24" +
                "l-1.57,1.97c-2.83,-1.35 -5.48,-3.9 -6.89,-6.83l1.95,-1.66c0.27,-0.28 0.35,-0.67 0.24,-1.02" +
                " -0.37,-1.11 -0.56,-2.3 -0.56,-3.53 0,-0.54 -0.45,-0.99 -0.99,-0.99H4.19" +
                "C3.65,3 3,3.24 3,3.99 3,13.28 10.73,21 20.01,21c0.71,0 0.99,-0.63 0.99,-1.18" +
                "v-3.45c0,-0.54 -0.45,-0.99 -0.99,-0.99z"
    }
}
