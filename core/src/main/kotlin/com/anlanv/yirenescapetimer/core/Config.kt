package com.anlanv.yirenescapetimer.core

data class NormalizedRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float
) {
    fun clamped(): NormalizedRect {
        val cx = x.coerceIn(0f, 0.99f)
        val cy = y.coerceIn(0f, 0.99f)
        val cw = width.coerceIn(0.01f, 1f - cx)
        val ch = height.coerceIn(0.01f, 1f - cy)
        return NormalizedRect(cx, cy, cw, ch)
    }
}

data class StaminaConfig(
    /**
     * Bounding box covering all 5 opponent stamina diamonds in the top-right corner.
     * Calibrated from recorded 16:10 samples (diamonds span x=0.577..0.647, y=0.115..0.134).
     */
    val barRect: NormalizedRect = NormalizedRect(0.575f, 0.113f, 0.075f, 0.022f),
    val goldHueMin: Float = 28f,
    val goldHueMax: Float = 60f,
    val goldSatMin: Float = 0.30f,
    val goldValMin: Float = 0.62f,
    val peakBinaryRatio: Float = 0.35f,
    val minAbsoluteColumnRatio: Float = 0.18f,
    val requiredDropCount: Int = 3,
    val dropHistoryWindowMs: Double = 420.0,
    val maxSlots: Int = 5
)

data class ColorConfig(
    val battleRect: NormalizedRect = NormalizedRect(0.12f, 0.18f, 0.76f, 0.60f),
    val sampleStride: Int = 3,
    val hueMin: Float = 22f,
    val hueMax: Float = 64f,
    val goldSatMin: Float = 0.28f,
    val goldValMin: Float = 0.68f,
    val whiteGoldSatMax: Float = 0.32f,
    val whiteGoldValMin: Float = 0.92f,
    val baselineAlpha: Float = 0.05f,
    val baselineDecayAlpha: Float = 0.25f,
    val deltaThreshold: Float = 0.008f,
    val deltaFullScore: Float = 0.026f
)

data class AudioConfig(
    val sampleRate: Int = 16000,
    val windowFrames: Int = 26,
    val hopLength: Int = 160,
    val energyGateRms: Float = 0.012f,
    val matchThreshold: Float = 0.68f,
    val fullScoreSimilarity: Float = 0.85f
)

data class FusionConfig(
    val cooldownSeconds: Double = 12.0,
    val readyFlashSeconds: Double = 1.6,
    val fusionWindowMs: Double = 380.0,
    val staminaWeight: Float = 0.55f,
    val colorWeight: Float = 0.25f,
    val audioWeight: Float = 0.30f,
    val triggerThreshold: Float = 0.70f
)

enum class AudioMode {
    PLAYBACK,
    VISUAL_ONLY,
    MIC
}
