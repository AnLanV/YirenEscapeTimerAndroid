package com.anlanv.yirenescapetimer.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.anlanv.yirenescapetimer.config.PrefsStore
import com.anlanv.yirenescapetimer.core.NormalizedRect
import com.anlanv.yirenescapetimer.core.StaminaConfig
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Full-screen semi-transparent overlay allowing users to align the cyan ROI box
 * and 5 golden diamond markers over the opponent's stamina diamonds on any phone aspect ratio.
 */
class CalibrationOverlay(
    private val context: Context,
    private val prefs: PrefsStore,
    private val onSaved: (NormalizedRect) -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: FrameLayout? = null

    fun show() {
        if (root != null) return
        val density = context.resources.displayMetrics.density

        val container = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(95, 0, 0, 0))
        }

        val boxView = CalibrationCanvasView(context, prefs.staminaBarRect)
        container.addView(
            boxView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(225, 20, 25, 32))
            val pad = (12f * density).roundToInt()
            setPadding(pad, pad, pad, pad)
        }

        val title = TextView(context).apply {
            text = "拖动青色框对准右上角 5 颗体力菱形，拖动右下角白点缩放"
            setTextColor(Color.rgb(229, 233, 240))
            textSize = 13f
        }
        panel.addView(title)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (8f * density).roundToInt(), 0, 0)
        }

        val btnSave = Button(context).apply {
            text = "保存校准"
            setOnClickListener {
                val rect = boxView.getNormalizedRect()
                prefs.staminaBarRect = rect
                onSaved(rect)
                dismiss()
            }
        }
        val btnReset = Button(context).apply {
            text = "恢复默认"
            setOnClickListener {
                boxView.setNormalizedRect(StaminaConfig().barRect)
            }
        }
        val btnCancel = Button(context).apply {
            text = "取消"
            setOnClickListener { dismiss() }
        }
        btnRow.addView(btnSave)
        btnRow.addView(btnReset)
        btnRow.addView(btnCancel)
        panel.addView(btnRow)

        val panelLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        ).apply {
            topMargin = (20f * density).roundToInt()
            leftMargin = (20f * density).roundToInt()
        }
        container.addView(panel, panelLp)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        try {
            wm.addView(container, lp)
            root = container
        } catch (_: Exception) {
            root = null
        }
    }

    fun dismiss() {
        val v = root ?: return
        try { wm.removeView(v) } catch (_: Exception) {}
        root = null
    }

    private class CalibrationCanvasView(
        context: Context,
        initial: NormalizedRect
    ) : View(context) {
        private val density = context.resources.displayMetrics.density
        private var normRect = initial.clamped()
        private val boxRect = RectF()
        private val diamondPath = Path()

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(40, 56, 189, 248)
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(56, 189, 248)
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
        }
        private val diamondFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(95, 250, 204, 21)
            style = Paint.Style.FILL
        }
        private val diamondStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(250, 204, 21)
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
        }
        private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(2, 132, 199)
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
        }

        private var dragMode = 0 // 0=none, 1=move, 2=resize
        private var downX = 0f
        private var downY = 0f
        private var startBox = RectF()

        fun setNormalizedRect(nr: NormalizedRect) {
            normRect = nr.clamped()
            syncBoxFromNorm()
            invalidate()
        }

        fun getNormalizedRect(): NormalizedRect {
            if (width <= 0 || height <= 0) return normRect
            return NormalizedRect(
                x = boxRect.left / width,
                y = boxRect.top / height,
                width = boxRect.width() / width,
                height = boxRect.height() / height
            ).clamped()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            syncBoxFromNorm()
        }

        private fun syncBoxFromNorm() {
            if (width <= 0 || height <= 0) return
            val left = normRect.x * width
            val top = normRect.y * height
            val bw = (normRect.width * width).coerceAtLeast(50f * density)
            val bh = (normRect.height * height).coerceAtLeast(16f * density)
            boxRect.set(left, top, (left + bw).coerceAtMost(width.toFloat()), (top + bh).coerceAtMost(height.toFloat()))
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(boxRect, fillPaint)
            canvas.drawRect(boxRect, strokePaint)

            // 5 golden diamond guides inside the box
            val r = (boxRect.height() * 0.34f).coerceIn(4f * density, 12f * density)
            val cy = boxRect.centerY()
            for (i in 0 until 5) {
                val cx = boxRect.left + boxRect.width() * (i + 0.5f) / 5f
                diamondPath.reset()
                diamondPath.moveTo(cx, cy - r)
                diamondPath.lineTo(cx + r, cy)
                diamondPath.lineTo(cx, cy + r)
                diamondPath.lineTo(cx - r, cy)
                diamondPath.close()
                canvas.drawPath(diamondPath, diamondFill)
                canvas.drawPath(diamondPath, diamondStroke)
            }

            // Bottom-right resize handle
            val hr = 10f * density
            canvas.drawCircle(boxRect.right, boxRect.bottom, hr, handlePaint)
            canvas.drawCircle(boxRect.right, boxRect.bottom, hr, handleStroke)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    startBox.set(boxRect)
                    val distHandle = hypot(event.x - boxRect.right, event.y - boxRect.bottom)
                    val pad = 18f * density
                    dragMode = when {
                        distHandle <= 26f * density -> 2
                        event.x >= boxRect.left - pad && event.x <= boxRect.right + pad &&
                            event.y >= boxRect.top - pad && event.y <= boxRect.bottom + pad -> 1
                        else -> 0
                    }
                    return dragMode != 0
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (dragMode == 1) {
                        val nw = startBox.width()
                        val nh = startBox.height()
                        val nl = (startBox.left + dx).coerceIn(0f, (width - nw).coerceAtLeast(0f))
                        val nt = (startBox.top + dy).coerceIn(0f, (height - nh).coerceAtLeast(0f))
                        boxRect.set(nl, nt, nl + nw, nt + nh)
                        invalidate()
                        return true
                    } else if (dragMode == 2) {
                        val minW = 50f * density
                        val minH = 16f * density
                        val nr = (startBox.right + dx).coerceIn(startBox.left + minW, width.toFloat())
                        val nb = (startBox.bottom + dy).coerceIn(startBox.top + minH, height.toFloat())
                        boxRect.set(startBox.left, startBox.top, nr, nb)
                        invalidate()
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragMode = 0
                    normRect = getNormalizedRect()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
