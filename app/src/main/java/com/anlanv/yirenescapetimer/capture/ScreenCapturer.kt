package com.anlanv.yirenescapetimer.capture

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hardware-scaled MediaProjection + ImageReader screen capturer (~28 FPS, short side <= 720px).
 *
 * Rotation safety (Android 10-16):
 *   - Calls MediaProjection.createVirtualDisplay() strictly ONCE per projection token.
 *   - On rotation/resize, updates the existing VirtualDisplay via setSurface() + resize()
 *     instead of releasing and recreating it (which throws SecurityException/IllegalStateException on Android 14+).
 */
class ScreenCapturer(
    private val context: Context,
    private val projection: MediaProjection,
    private val targetFps: Int = 28,
    private val onFrame: (buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int, tsMs: Double) -> Unit,
    private val onStopped: () -> Unit,
    private val onError: (String) -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var lastFrameMs = 0.0
    private var callbackRegistered = false
    private var displayListenerRegistered = false
    @Volatile private var stopped = false
    private var pendingResize: Runnable? = null

    @Volatile
    var captureWidth: Int = 0
        private set

    @Volatile
    var captureHeight: Int = 0
        private set

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post { onStopped() }
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            scheduleResize(explicitW = width, explicitH = height, expectedOrientation = null)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                scheduleResize(explicitW = 0, explicitH = 0, expectedOrientation = null)
            }
        }
    }

    fun start() {
        if (thread != null) return
        stopped = false
        thread = HandlerThread("ScreenCapturerThread", Thread.NORM_PRIORITY).also { it.start() }
        handler = Handler(thread!!.looper)

        if (!callbackRegistered) {
            projection.registerCallback(projectionCallback, handler)
            callbackRegistered = true
        }
        createInitialDisplay()

        if (!displayListenerRegistered) {
            displayManager.registerDisplayListener(displayListener, handler)
            displayListenerRegistered = true
        }
    }

    fun onOrientationChanged(newOrientation: Int) {
        scheduleResize(explicitW = 0, explicitH = 0, expectedOrientation = newOrientation)
    }

    private fun scheduleResize(explicitW: Int, explicitH: Int, expectedOrientation: Int?) {
        val h = handler ?: return
        if (stopped) return
        pendingResize?.let { h.removeCallbacks(it) }
        val task = Runnable {
            if (stopped) return@Runnable
            resizeExistingDisplay(explicitW, explicitH, expectedOrientation)
        }
        pendingResize = task
        h.postDelayed(task, 120L)
    }

    private fun queryScreenMetrics(expectedOrientation: Int?): Triple<Int, Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dpi = context.resources.displayMetrics.densityDpi
        var w: Int
        var h: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            w = bounds.width()
            h = bounds.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            w = dm.widthPixels
            h = dm.heightPixels
        }

        // Guard against stale bounds reported mid-rotation on some OEM ROMs
        if (expectedOrientation == Configuration.ORIENTATION_LANDSCAPE && w < h) {
            val tmp = w; w = h; h = tmp
        } else if (expectedOrientation == Configuration.ORIENTATION_PORTRAIT && w > h) {
            val tmp = w; w = h; h = tmp
        }
        return Triple(w, h, dpi)
    }

    private fun computeScaledSize(rawW: Int, rawH: Int): Pair<Int, Int> {
        val shortSide = min(rawW, rawH)
        val scale = if (shortSide > 720) 720f / shortSide.toFloat() else 1f
        val capW = max(160, (rawW * scale).roundToInt() and 0xFFFE)
        val capH = max(160, (rawH * scale).roundToInt() and 0xFFFE)
        return capW to capH
    }

    private fun createImageReader(capW: Int, capH: Int): ImageReader {
        val minIntervalMs = 1000.0 / targetFps.coerceIn(10, 60)
        val reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ ir ->
            if (stopped || ir !== imageReader) return@setOnImageAvailableListener
            val img = try {
                ir.acquireLatestImage()
            } catch (_: Exception) {
                null
            } ?: return@setOnImageAvailableListener

            try {
                val nowMs = SystemClock.elapsedRealtimeNanos() / 1_000_000.0
                if (nowMs - lastFrameMs < minIntervalMs) return@setOnImageAvailableListener
                lastFrameMs = nowMs

                val plane = img.planes.firstOrNull() ?: return@setOnImageAvailableListener
                val w = img.width
                val h = img.height
                if (w <= 0 || h <= 0) return@setOnImageAvailableListener
                val rowStride = plane.rowStride
                val pixelStride = plane.pixelStride
                val buf = plane.buffer
                buf.rewind()

                val minBytes = (h - 1) * rowStride + (w - 1) * pixelStride + 3
                if (buf.remaining() < minBytes) return@setOnImageAvailableListener

                onFrame(buf, w, h, rowStride, pixelStride, nowMs)
            } catch (_: Exception) {
                // Ignore transient buffer errors while display surface is resizing
            } finally {
                try { img.close() } catch (_: Exception) {}
            }
        }, handler)
        return reader
    }

    private fun createInitialDisplay() {
        val (rawW, rawH, dpi) = queryScreenMetrics(context.resources.configuration.orientation)
        val (capW, capH) = computeScaledSize(rawW, rawH)
        captureWidth = capW
        captureHeight = capH

        val reader = createImageReader(capW, capH)
        imageReader = reader
        virtualDisplay = projection.createVirtualDisplay(
            "YirenEscapeTimerCap",
            capW,
            capH,
            dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )
    }

    private fun resizeExistingDisplay(explicitW: Int, explicitH: Int, expectedOrientation: Int?) {
        val vd = virtualDisplay ?: return
        try {
            val (rawW, rawH, dpi) = if (explicitW > 0 && explicitH > 0) {
                Triple(explicitW, explicitH, context.resources.displayMetrics.densityDpi)
            } else {
                queryScreenMetrics(expectedOrientation)
            }
            val (capW, capH) = computeScaledSize(rawW, rawH)
            if (capW == captureWidth && capH == captureHeight) return

            val oldReader = imageReader
            val newReader = createImageReader(capW, capH)
            imageReader = newReader
            captureWidth = capW
            captureHeight = capH

            // Reuse the existing VirtualDisplay safely (never call createVirtualDisplay a second time)
            vd.setSurface(newReader.surface)
            vd.resize(capW, capH, dpi)
            lastFrameMs = 0.0

            try { oldReader?.close() } catch (_: Exception) {}
        } catch (ex: Exception) {
            mainHandler.post { onError("旋转适配失败: ${ex.message ?: ex.javaClass.simpleName}") }
        }
    }

    fun stop() {
        if (stopped) return
        stopped = true
        pendingResize?.let { handler?.removeCallbacks(it) }
        pendingResize = null
        if (displayListenerRegistered) {
            try { displayManager.unregisterDisplayListener(displayListener) } catch (_: Exception) {}
            displayListenerRegistered = false
        }
        try { virtualDisplay?.setSurface(null) } catch (_: Exception) {}
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        if (callbackRegistered) {
            try { projection.unregisterCallback(projectionCallback) } catch (_: Exception) {}
            callbackRegistered = false
        }
        try { thread?.quitSafely() } catch (_: Exception) {}
        thread = null
        handler = null
    }
}
