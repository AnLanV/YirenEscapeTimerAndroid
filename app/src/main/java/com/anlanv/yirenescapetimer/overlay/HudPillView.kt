package com.anlanv.yirenescapetimer.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import com.anlanv.yirenescapetimer.core.EscapeHudSnapshot
import com.anlanv.yirenescapetimer.core.EscapeTimerPhase
import java.util.Locale
import kotlin.math.max

/**
 * Compact dark-glass rounded pill HUD matching the PC Direct2D design:
 *   - READY: glowing emerald dot + green "脱身好了" + full emerald bottom bar
 *   - COOLDOWN: warm red/orange dot + "11.8s" + "脱身 CD" + shrinking progress bar
 *   - Movable mode: subtle cyan "可拖动" hint in top-right corner
 *   - Optional mini signal dots (stamina / color / audio) + vision ms
 */
class HudPillView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(222, 17, 22, 29)
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.2f * density
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(38, 255, 255, 255)
        style = Paint.Style.FILL
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val readyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(74, 222, 128)
        textSize = 19f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val countdownTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(245, 248, 252)
        textSize = 22f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 175, 188, 206)
        textSize = 10.5f * density
        textAlign = Paint.Align.RIGHT
    }
    private val hintTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(240, 56, 189, 248)
        textSize = 8.5f * density
        textAlign = Paint.Align.RIGHT
    }
    private val debugTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 175, 188, 206)
        textSize = 8.5f * density
        typeface = Typeface.MONOSPACE
    }

    private val cardRect = RectF()
    private val glowRect = RectF()
    private val trackRect = RectF()
    private val fillRect = RectF()

    private val greenColor = Color.rgb(74, 222, 128)
    private val redColor = Color.rgb(239, 77, 67)
    private val orangeColor = Color.rgb(250, 146, 61)
    private val pausedColor = Color.rgb(140, 152, 168)
    private val goldColor = Color.rgb(250, 199, 64)
    private val cyanColor = Color.rgb(56, 189, 248)
    private val dotOffColor = Color.argb(115, 115, 128, 143)

    private var snapshot = EscapeHudSnapshot(
        phase = EscapeTimerPhase.READY,
        remainingSeconds = 0.0,
        cooldownTotalSeconds = 12.0,
        readyFlashIntensity = 0.0,
        staminaScore = 0f,
        colorScore = 0f,
        audioScore = 0f,
        audioSim = 0f,
        audioRms = 0f,
        fusionScore = 0f,
        litStaminaCount = 5,
        visionMs = 0.0,
        audioMs = 0.0,
        isMovable = true,
        showDebugDots = false,
        isPaused = false
    )

    fun updateScale(scale: Float) {
        readyTextPaint.textSize = 19f * density * scale
        countdownTextPaint.textSize = 22f * density * scale
        labelTextPaint.textSize = 10.5f * density * scale
        hintTextPaint.textSize = 8.5f * density * scale
        debugTextPaint.textSize = 8.5f * density * scale
        borderPaint.strokeWidth = 1.8f * density * scale
        glowPaint.strokeWidth = 3.2f * density * scale
        invalidate()
    }

    fun updateSnapshot(newSnapshot: EscapeHudSnapshot) {
        snapshot = newSnapshot
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val s = h / (62f * density)
        val pad = 3f * density * s
        val radius = 13f * density * s

        cardRect.set(pad, pad, w - pad, h - pad)

        // Subtle green breathing outer glow right after cooldown ends
        if (!snapshot.isPaused && snapshot.phase == EscapeTimerPhase.READY && snapshot.readyFlashIntensity > 0.01) {
            glowRect.set(1.2f * density * s, 1.2f * density * s, w - 1.2f * density * s, h - 1.2f * density * s)
            val alpha = ((0.22 + 0.35 * snapshot.readyFlashIntensity) * 255).toInt().coerceIn(0, 255)
            glowPaint.color = Color.argb(alpha, 74, 222, 128)
            canvas.drawRoundRect(glowRect, radius + 2f * s, radius + 2f * s, glowPaint)
        }

        // Card fill & border
        canvas.drawRoundRect(cardRect, radius, radius, bgPaint)
        val accent = when {
            snapshot.isPaused -> pausedColor
            snapshot.phase == EscapeTimerPhase.READY -> greenColor
            snapshot.remainingSeconds > 4.0 -> redColor
            else -> orangeColor
        }
        borderPaint.color = accent
        canvas.drawRoundRect(cardRect, radius, radius, borderPaint)

        // Left status dot with soft halo
        val dotCx = 21f * density * s
        val dotCy = h * 0.43f
        val haloAlpha = if (snapshot.phase == EscapeTimerPhase.READY && !snapshot.isPaused) {
            ((0.28 + 0.40 * snapshot.readyFlashIntensity) * 255).toInt().coerceIn(0, 255)
        } else {
            72
        }
        dotPaint.color = Color.argb(haloAlpha, Color.red(accent), Color.green(accent), Color.blue(accent))
        canvas.drawCircle(dotCx, dotCy, 9.5f * density * s, dotPaint)
        dotPaint.color = accent
        canvas.drawCircle(dotCx, dotCy, 5.2f * density * s, dotPaint)

        // Main text
        val textX = 37f * density * s
        val centerY = h * 0.43f
        when {
            snapshot.isPaused -> {
                readyTextPaint.color = pausedColor
                val fm = readyTextPaint.fontMetrics
                canvas.drawText("已暂停", textX, centerY - (fm.ascent + fm.descent) * 0.5f, readyTextPaint)
            }
            snapshot.phase == EscapeTimerPhase.READY -> {
                readyTextPaint.color = greenColor
                val fm = readyTextPaint.fontMetrics
                canvas.drawText("脱身好了", textX, centerY - (fm.ascent + fm.descent) * 0.5f, readyTextPaint)
            }
            else -> {
                countdownTextPaint.color = if (snapshot.remainingSeconds > 4.0) Color.rgb(245, 248, 252) else orangeColor
                val fm = countdownTextPaint.fontMetrics
                val cdText = String.format(Locale.US, "%.1fs", snapshot.remainingSeconds)
                canvas.drawText(cdText, textX, centerY - (fm.ascent + fm.descent) * 0.5f, countdownTextPaint)

                val lfm = labelTextPaint.fontMetrics
                canvas.drawText("脱身 CD", w - 13f * density * s, centerY - (lfm.ascent + lfm.descent) * 0.5f, labelTextPaint)
            }
        }

        // Movable hint
        if (snapshot.isMovable) {
            canvas.drawText("可拖动", w - 11f * density * s, 13.5f * density * s, hintTextPaint)
        }

        // Bottom progress bar
        val barX = 14f * density * s
        val barW = w - 28f * density * s
        val barH = 4.6f * density * s
        val barY = h - 13.5f * density * s
        trackRect.set(barX, barY, barX + barW, barY + barH)
        canvas.drawRoundRect(trackRect, barH * 0.5f, barH * 0.5f, trackPaint)

        val ratio = if (snapshot.phase == EscapeTimerPhase.READY) {
            1f
        } else {
            (snapshot.remainingSeconds / max(0.1, snapshot.cooldownTotalSeconds)).toFloat().coerceIn(0f, 1f)
        }
        if (ratio > 0.01f) {
            barPaint.color = accent
            fillRect.set(barX, barY, barX + barW * ratio, barY + barH)
            canvas.drawRoundRect(fillRect, barH * 0.5f, barH * 0.5f, barPaint)
        }

        // Optional mini signal indicator dots (Stamina / Color / Audio) + latency
        if (snapshot.showDebugDots) {
            val dy = h - 21f * density * s
            val rDot = 2.4f * density * s
            dotPaint.color = if (snapshot.staminaScore > 0.3f) goldColor else dotOffColor
            canvas.drawCircle(w - 38f * density * s, dy, rDot, dotPaint)
            dotPaint.color = if (snapshot.colorScore > 0.3f) orangeColor else dotOffColor
            canvas.drawCircle(w - 29f * density * s, dy, rDot, dotPaint)
            dotPaint.color = if (snapshot.audioScore > 0.3f) cyanColor else dotOffColor
            canvas.drawCircle(w - 20f * density * s, dy, rDot, dotPaint)

            val msText = String.format(Locale.US, "%.1fms", snapshot.visionMs)
            canvas.drawText(msText, textX, dy + 2.8f * density * s, debugTextPaint)
        }
    }
}
