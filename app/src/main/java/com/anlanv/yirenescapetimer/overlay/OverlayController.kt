package com.anlanv.yirenescapetimer.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import com.anlanv.yirenescapetimer.config.PrefsStore
import com.anlanv.yirenescapetimer.core.EscapeHudSnapshot
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Manages the TYPE_APPLICATION_OVERLAY floating HUD pill with smooth drag,
 * persistent landscape/portrait positions, double-tap lock, and click-through flags.
 */
class OverlayController(
    private val context: Context,
    private val prefs: PrefsStore,
    private val snapshotProvider: () -> EscapeHudSnapshot,
    private val onLockToggled: (Boolean) -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density

    private var pillView: HudPillView? = null
    private var params: WindowManager.LayoutParams? = null
    private var isShowing = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!isShowing) return
            pillView?.updateSnapshot(snapshotProvider())
            mainHandler.postDelayed(this, 33L) // ~30 FPS smooth countdown bar
        }
    }

    private fun isLandscape(): Boolean =
        context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun screenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun buildLayoutFlags(freeMove: Boolean): Int {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (!freeMove) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return flags
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (isShowing) return

        val scale = prefs.hudScale
        val wPx = (172f * density * scale).roundToInt()
        val hPx = (62f * density * scale).roundToInt()
        val (sw, sh) = screenSize()
        val saved = prefs.getOverlayPos(isLandscape())
        val startX = (saved?.first ?: ((sw - wPx) / 2)).coerceIn(0, (sw - wPx).coerceAtLeast(0))
        val startY = (saved?.second ?: (42f * density).roundToInt()).coerceIn(0, (sh - hPx).coerceAtLeast(0))

        val view = HudPillView(context).apply {
            updateScale(scale)
            updateSnapshot(snapshotProvider())
        }

        val lp = WindowManager.LayoutParams(
            wPx,
            hPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            buildLayoutFlags(prefs.freeMoveEnabled),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        var downRawX = 0f
        var downRawY = 0f
        var startLpX = 0
        var startLpY = 0
        var lastTapTime = 0L
        var moved = false

        view.setOnTouchListener { _, event ->
            if (!prefs.freeMoveEnabled) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startLpX = lp.x
                    startLpY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (abs(dx) > 4f || abs(dy) > 4f) moved = true
                    val (curW, curH) = screenSize()
                    lp.x = (startLpX + dx.roundToInt()).coerceIn(0, (curW - lp.width).coerceAtLeast(0))
                    lp.y = (startLpY + dy.roundToInt()).coerceIn(0, (curH - lp.height).coerceAtLeast(0))
                    try { wm.updateViewLayout(view, lp) } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        prefs.saveOverlayPos(isLandscape(), lp.x, lp.y)
                    } else {
                        val now = System.currentTimeMillis()
                        if (now - lastTapTime < 320L) {
                            // Double-tap locks overlay into touch-through mode
                            prefs.freeMoveEnabled = false
                            applyPrefs()
                            onLockToggled(false)
                            lastTapTime = 0L
                        } else {
                            lastTapTime = now
                        }
                    }
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(view, lp)
            pillView = view
            params = lp
            isShowing = true
            mainHandler.post(tickRunnable)
        } catch (_: Exception) {
            pillView = null
            params = null
            isShowing = false
        }
    }

    fun applyPrefs() {
        val view = pillView ?: return
        val lp = params ?: return
        val scale = prefs.hudScale
        val (sw, sh) = screenSize()
        lp.width = (172f * density * scale).roundToInt()
        lp.height = (62f * density * scale).roundToInt()
        lp.flags = buildLayoutFlags(prefs.freeMoveEnabled)
        lp.x = lp.x.coerceIn(0, (sw - lp.width).coerceAtLeast(0))
        lp.y = lp.y.coerceIn(0, (sh - lp.height).coerceAtLeast(0))
        view.updateScale(scale)
        view.updateSnapshot(snapshotProvider())
        try { wm.updateViewLayout(view, lp) } catch (_: Exception) {}
    }

    fun resetPosition() {
        prefs.clearOverlayPos()
        val view = pillView ?: return
        val lp = params ?: return
        val (sw, sh) = screenSize()
        lp.x = ((sw - lp.width) / 2).coerceAtLeast(0)
        lp.y = (42f * density).roundToInt().coerceIn(0, (sh - lp.height).coerceAtLeast(0))
        try { wm.updateViewLayout(view, lp) } catch (_: Exception) {}
    }

    fun onConfigurationChanged(newConfig: Configuration? = null) {
        val land = newConfig?.let { it.orientation == Configuration.ORIENTATION_LANDSCAPE } ?: isLandscape()
        repositionForOrientation(land)
        // Re-clamp once more after the rotation animation settles on OEM ROMs
        mainHandler.postDelayed({
            if (isShowing) repositionForOrientation(land)
        }, 120L)
    }

    private fun repositionForOrientation(land: Boolean) {
        val view = pillView ?: return
        val lp = params ?: return
        val (sw, sh) = screenSize()
        val saved = prefs.getOverlayPos(land)
        lp.x = (saved?.first ?: ((sw - lp.width) / 2)).coerceIn(0, (sw - lp.width).coerceAtLeast(0))
        lp.y = (saved?.second ?: (42f * density).roundToInt()).coerceIn(0, (sh - lp.height).coerceAtLeast(0))
        try { wm.updateViewLayout(view, lp) } catch (_: Exception) {}
    }

    fun hide() {
        mainHandler.removeCallbacks(tickRunnable)
        val view = pillView
        if (view != null) {
            try { wm.removeView(view) } catch (_: Exception) {}
        }
        pillView = null
        params = null
        isShowing = false
    }
}
