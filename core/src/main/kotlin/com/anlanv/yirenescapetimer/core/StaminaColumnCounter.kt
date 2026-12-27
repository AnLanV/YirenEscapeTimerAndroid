package com.anlanv.yirenescapetimer.core

import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class StaminaResult(
    val litCount: Int,
    val recentMaxLitCount: Int,
    val dropAmount: Int,
    val dropScore: Float,
    val peakColumnCount: Float,
    val flashRatio: Float
)

/**
 * Counts active golden stamina diamonds via column projection + smoothing + relative peak binarization.
 * Adapts cleanly across arbitrary Android screen aspect ratios and diamond spacing.
 */
class StaminaColumnCounter(private var config: StaminaConfig = StaminaConfig()) {
    private val history = ArrayDeque<Pair<Double, Int>>()
    private val hsv = FloatArray(3)
    private var colCounts = FloatArray(0)
    private var smooth = FloatArray(0)
    private var active = BooleanArray(0)

    fun updateConfig(newConfig: StaminaConfig) {
        config = newConfig
        reset()
    }

    fun reset() {
        history.clear()
    }

    fun analyzeRgba(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        timestampMs: Double
    ): StaminaResult {
        val rect = config.barRect.clamped()
        val x0 = (rect.x * width).toInt().coerceIn(0, width - 1)
        val x1 = ((rect.x + rect.width) * width).toInt().coerceIn(x0, width - 1)
        val y0 = (rect.y * height).toInt().coerceIn(0, height - 1)
        val y1 = ((rect.y + rect.height) * height).toInt().coerceIn(y0, height - 1)

        val roiW = x1 - x0 + 1
        val roiH = y1 - y0 + 1
        if (colCounts.size < roiW) {
            colCounts = FloatArray(roiW)
            smooth = FloatArray(roiW)
            active = BooleanArray(roiW)
        } else {
            colCounts.fill(0f, 0, roiW)
        }

        var flashPixels = 0
        val totalPixels = max(1, roiW * roiH)

        for (y in y0..y1) {
            val rowOff = y * rowStride
            for (x in 0 until roiW) {
                val idx = rowOff + (x0 + x) * pixelStride
                val r = buffer.get(idx).toInt() and 0xFF
                val g = buffer.get(idx + 1).toInt() and 0xFF
                val b = buffer.get(idx + 2).toInt() and 0xFF

                ColorUtils.rgbToHsv(r, g, b, hsv)
                val h = hsv[0]
                val s = hsv[1]
                val v = hsv[2]

                if (v >= config.goldValMin && s >= config.goldSatMin && h >= config.goldHueMin && h <= config.goldHueMax) {
                    colCounts[x] += 1f
                } else if (v >= 0.90f && s <= 0.38f && r >= 220 && g >= 210) {
                    flashPixels++
                }
            }
        }

        // 3-tap smoothing [1, 2, 1] / 4
        var peak = 0f
        for (x in 0 until roiW) {
            val left = if (x > 0) colCounts[x - 1] else colCounts[x]
            val right = if (x + 1 < roiW) colCounts[x + 1] else colCounts[x]
            val sVal = (left + 2f * colCounts[x] + right) * 0.25f
            smooth[x] = sVal
            if (sVal > peak) peak = sVal
        }

        val threshold = max(roiH * config.minAbsoluteColumnRatio, peak * config.peakBinaryRatio)
        for (x in 0 until roiW) {
            active[x] = smooth[x] >= threshold
        }

        // Count contiguous active column segments (split merged wide segments if needed)
        val minSegW = max(1, (roiW * 0.035f).toInt())
        val expectedSlotW = max(3f, roiW / config.maxSlots.toFloat())
        var count = 0
        var i = 0
        while (i < roiW) {
            if (!active[i]) {
                i++
                continue
            }
            val start = i
            while (i < roiW && active[i]) i++
            val segW = i - start
            if (segW >= minSegW) {
                if (segW > expectedSlotW * 1.45f) {
                    count += max(1, (segW / expectedSlotW).roundToInt())
                } else {
                    count++
                }
            }
        }
        val litCount = min(config.maxSlots, count)

        val minTs = timestampMs - config.dropHistoryWindowMs
        while (history.isNotEmpty() && history.first().first < minTs) {
            history.removeFirst()
        }

        var recentMax = litCount
        for (entry in history) {
            if (entry.second > recentMax) recentMax = entry.second
        }
        history.addLast(timestampMs to litCount)

        val dropAmount = recentMax - litCount
        val dropScore = if (dropAmount == config.requiredDropCount) 1.0f else 0.0f
        val flashRatio = flashPixels.toFloat() / totalPixels.toFloat()

        return StaminaResult(
            litCount = litCount,
            recentMaxLitCount = recentMax,
            dropAmount = dropAmount,
            dropScore = dropScore,
            peakColumnCount = peak,
            flashRatio = flashRatio
        )
    }
}
