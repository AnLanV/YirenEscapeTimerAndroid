package com.anlanv.yirenescapetimer.core

object ColorUtils {
    /**
     * Converts RGB [0..255] to HSV with H in [0..360), S in [0..1], V in [0..1].
     * Writes results into the provided FloatArray[3] to avoid per-pixel allocations.
     */
    fun rgbToHsv(r: Int, g: Int, b: Int, out: FloatArray) {
        val rf = r * (1f / 255f)
        val gf = g * (1f / 255f)
        val bf = b * (1f / 255f)

        val max = maxOf(rf, gf, bf)
        val min = minOf(rf, gf, bf)
        val delta = max - min

        out[2] = max
        out[1] = if (max <= 1e-5f) 0f else delta / max

        if (delta <= 1e-5f) {
            out[0] = 0f
            return
        }

        var h = when (max) {
            rf -> 60f * (((gf - bf) / delta) % 6f)
            gf -> 60f * (((bf - rf) / delta) + 2f)
            else -> 60f * (((rf - gf) / delta) + 4f)
        }
        if (h < 0f) h += 360f
        out[0] = h
    }
}
