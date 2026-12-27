package com.anlanv.yirenescapetimer.core

import java.nio.ByteBuffer
import kotlin.math.max

data class ColorResult(
    val activeRatio: Float,
    val baselineRatio: Float,
    val deltaRatio: Float,
    val burstScore: Float
)

/**
 * Detects the opponent's golden / white-gold escape burst and afterimage trail via an asymmetric rolling baseline.
 * Reads RGBA_8888 pixel buffers directly without allocating per-frame bitmaps.
 */
class EscapeColorDetector(private var config: ColorConfig = ColorConfig()) {
    private var baseline = 0f
    private var initialized = false
    private val hsv = FloatArray(3)

    fun updateConfig(newConfig: ColorConfig) {
        config = newConfig
        reset()
    }

    fun reset() {
        baseline = 0f
        initialized = false
    }

    fun analyzeRgba(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int
    ): ColorResult {
        val rect = config.battleRect.clamped()
        val x0 = (rect.x * width).toInt().coerceIn(0, width - 1)
        val x1 = ((rect.x + rect.width) * width).toInt().coerceIn(x0, width - 1)
        val y0 = (rect.y * height).toInt().coerceIn(0, height - 1)
        val y1 = ((rect.y + rect.height) * height).toInt().coerceIn(y0, height - 1)
        val stride = max(1, config.sampleStride)

        var total = 0
        var matched = 0

        var y = y0
        while (y <= y1) {
            val rowOff = y * rowStride
            var x = x0
            while (x <= x1) {
                val idx = rowOff + x * pixelStride
                val r = buffer.get(idx).toInt() and 0xFF
                val g = buffer.get(idx + 1).toInt() and 0xFF
                val b = buffer.get(idx + 2).toInt() and 0xFF
                total++

                val maxByte = maxOf(r, g, b)
                if (maxByte >= 170) {
                    ColorUtils.rgbToHsv(r, g, b, hsv)
                    val h = hsv[0]
                    val s = hsv[1]
                    val v = hsv[2]
                    val isGoldGlow = v >= config.goldValMin && s >= config.goldSatMin &&
                        h >= config.hueMin && h <= config.hueMax && r >= g
                    val isWhiteGold = v >= config.whiteGoldValMin && s <= config.whiteGoldSatMax &&
                        r >= 225 && g >= 210 && b >= 140 && (r - b) >= 8
                    if (isGoldGlow || isWhiteGold) matched++
                }
                x += stride
            }
            y += stride
        }

        val ratio = if (total > 0) matched.toFloat() / total.toFloat() else 0f
        if (!initialized) {
            baseline = ratio
            initialized = true
            return ColorResult(ratio, baseline, 0f, 0f)
        }

        val delta = ratio - baseline
        val alpha = when {
            ratio < baseline -> config.baselineDecayAlpha
            delta > config.deltaThreshold -> config.baselineAlpha * 0.15f
            else -> config.baselineAlpha
        }
        baseline += alpha * (ratio - baseline)

        val score = when {
            delta >= config.deltaThreshold -> {
                val denom = max(0.001f, config.deltaFullScore - config.deltaThreshold)
                (0.5f + 0.5f * ((delta - config.deltaThreshold) / denom)).coerceIn(0f, 1f)
            }
            delta > 0f -> (0.5f * (delta / max(0.001f, config.deltaThreshold))).coerceIn(0f, 0.5f)
            else -> 0f
        }

        return ColorResult(ratio, baseline, delta, score)
    }
}
