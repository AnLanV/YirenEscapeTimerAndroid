package com.anlanv.yirenescapetimer.core

import kotlin.math.max

enum class EscapeTimerPhase {
    READY,
    COOLDOWN
}

data class EscapeHudSnapshot(
    val phase: EscapeTimerPhase,
    val remainingSeconds: Double,
    val cooldownTotalSeconds: Double,
    val readyFlashIntensity: Double,
    val staminaScore: Float,
    val colorScore: Float,
    val audioScore: Float,
    val audioSim: Float,
    val audioRms: Float,
    val fusionScore: Float,
    val litStaminaCount: Int,
    val visionMs: Double,
    val audioMs: Double,
    val isMovable: Boolean,
    val showDebugDots: Boolean,
    val isPaused: Boolean
)

/**
 * Thread-safe multimodal fusion state machine driving the 12.0s escape cooldown timer
 * and green "脱身好了" ready state.
 */
class EscapeFusionEngine(private var config: FusionConfig = FusionConfig()) {
    private val lock = Any()
    private val staminaEvents = ArrayDeque<Pair<Double, Float>>()
    private val colorEvents = ArrayDeque<Pair<Double, Float>>()
    private val audioEvents = ArrayDeque<Pair<Double, Float>>()

    private var phase = EscapeTimerPhase.READY
    private var cooldownEndMs = 0.0
    private var readyEnteredMs = -10000.0
    private var lastStaminaScore = 0f
    private var lastColorScore = 0f
    private var lastAudioScore = 0f
    private var lastAudioSim = 0f
    private var lastAudioRms = 0f
    private var lastFusionScore = 0f
    private var lastLitCount = 5
    private var lastVisionMs = 0.0
    private var lastAudioMs = 0.0

    var onEscapeTriggered: ((Double, Float) -> Unit)? = null
    var onEscapeReady: ((Double) -> Unit)? = null

    val currentPhase: EscapeTimerPhase
        get() = synchronized(lock) { phase }

    fun updateConfig(newConfig: FusionConfig) {
        synchronized(lock) {
            config = newConfig
        }
    }

    fun resetToReady(nowMs: Double) {
        synchronized(lock) {
            staminaEvents.clear()
            colorEvents.clear()
            audioEvents.clear()
            phase = EscapeTimerPhase.READY
            cooldownEndMs = 0.0
            readyEnteredMs = nowMs
            lastStaminaScore = 0f
            lastColorScore = 0f
            lastAudioScore = 0f
            lastFusionScore = 0f
        }
    }

    fun forceTriggerCooldown(nowMs: Double) {
        synchronized(lock) {
            phase = EscapeTimerPhase.COOLDOWN
            cooldownEndMs = nowMs + config.cooldownSeconds * 1000.0
            staminaEvents.clear()
            colorEvents.clear()
            audioEvents.clear()
            lastFusionScore = 1.0f
        }
        onEscapeTriggered?.invoke(nowMs, 1.0f)
    }

    fun updateVision(
        nowMs: Double,
        staminaDropScore: Float,
        colorBurstScore: Float,
        litCount: Int,
        visionMs: Double
    ): Boolean {
        var triggered = false
        var triggerScore = 0f
        var becameReady = false

        synchronized(lock) {
            becameReady = advanceLocked(nowMs)
            lastStaminaScore = staminaDropScore
            lastColorScore = colorBurstScore
            lastLitCount = litCount
            lastVisionMs = visionMs

            if (staminaDropScore > 0f) staminaEvents.addLast(nowMs to staminaDropScore)
            if (colorBurstScore > 0f) colorEvents.addLast(nowMs to colorBurstScore)

            if (phase == EscapeTimerPhase.READY) {
                val fused = computeFusedLocked(nowMs)
                lastFusionScore = fused
                if (fused >= config.triggerThreshold) {
                    phase = EscapeTimerPhase.COOLDOWN
                    cooldownEndMs = nowMs + config.cooldownSeconds * 1000.0
                    staminaEvents.clear()
                    colorEvents.clear()
                    audioEvents.clear()
                    triggered = true
                    triggerScore = fused
                }
            }
        }

        if (becameReady) onEscapeReady?.invoke(nowMs)
        if (triggered) onEscapeTriggered?.invoke(nowMs, triggerScore)
        return triggered
    }

    fun updateAudio(nowMs: Double, rawSim: Float, matchScore: Float, rms: Float, audioMs: Double): Boolean {
        var triggered = false
        var triggerScore = 0f
        var becameReady = false

        synchronized(lock) {
            becameReady = advanceLocked(nowMs)
            if (rawSim > 0f) lastAudioSim = rawSim
            lastAudioRms = rms
            lastAudioScore = matchScore
            if (audioMs > 0.0) lastAudioMs = audioMs

            if (matchScore > 0f) audioEvents.addLast(nowMs to matchScore)

            if (phase == EscapeTimerPhase.READY) {
                val fused = computeFusedLocked(nowMs)
                lastFusionScore = fused
                if (fused >= config.triggerThreshold) {
                    phase = EscapeTimerPhase.COOLDOWN
                    cooldownEndMs = nowMs + config.cooldownSeconds * 1000.0
                    staminaEvents.clear()
                    colorEvents.clear()
                    audioEvents.clear()
                    triggered = true
                    triggerScore = fused
                }
            }
        }

        if (becameReady) onEscapeReady?.invoke(nowMs)
        if (triggered) onEscapeTriggered?.invoke(nowMs, triggerScore)
        return triggered
    }

    fun getSnapshot(nowMs: Double, isMovable: Boolean, showDebugDots: Boolean, isPaused: Boolean): EscapeHudSnapshot {
        var becameReady: Boolean
        val snap: EscapeHudSnapshot
        synchronized(lock) {
            becameReady = advanceLocked(nowMs)
            val remaining = if (phase == EscapeTimerPhase.COOLDOWN) {
                max(0.0, (cooldownEndMs - nowMs) / 1000.0)
            } else {
                0.0
            }
            val readyElapsed = (nowMs - readyEnteredMs) / 1000.0
            val flash = if (phase == EscapeTimerPhase.READY && readyElapsed in 0.0..config.readyFlashSeconds) {
                1.0 - (readyElapsed / config.readyFlashSeconds)
            } else {
                0.0
            }

            val sMax = maxInWindow(staminaEvents, nowMs)
            val cMax = maxInWindow(colorEvents, nowMs)
            val aMax = maxInWindow(audioEvents, nowMs)

            snap = EscapeHudSnapshot(
                phase = phase,
                remainingSeconds = remaining,
                cooldownTotalSeconds = config.cooldownSeconds,
                readyFlashIntensity = flash,
                staminaScore = max(lastStaminaScore, sMax),
                colorScore = max(lastColorScore, cMax),
                audioScore = max(lastAudioScore, aMax),
                audioSim = lastAudioSim,
                audioRms = lastAudioRms,
                fusionScore = lastFusionScore,
                litStaminaCount = lastLitCount,
                visionMs = lastVisionMs,
                audioMs = lastAudioMs,
                isMovable = isMovable,
                showDebugDots = showDebugDots,
                isPaused = isPaused
            )
        }
        if (becameReady) onEscapeReady?.invoke(nowMs)
        return snap
    }

    private fun advanceLocked(nowMs: Double): Boolean {
        if (phase == EscapeTimerPhase.COOLDOWN && nowMs >= cooldownEndMs) {
            phase = EscapeTimerPhase.READY
            readyEnteredMs = nowMs
            lastFusionScore = 0f
            return true
        }
        return false
    }

    private fun computeFusedLocked(nowMs: Double): Float {
        val s = maxInWindow(staminaEvents, nowMs)
        val c = maxInWindow(colorEvents, nowMs)
        val a = maxInWindow(audioEvents, nowMs)
        return config.staminaWeight * s + config.colorWeight * c + config.audioWeight * a
    }

    private fun maxInWindow(queue: ArrayDeque<Pair<Double, Float>>, nowMs: Double): Float {
        val minTs = nowMs - config.fusionWindowMs
        while (queue.isNotEmpty() && queue.first().first < minTs) {
            queue.removeFirst()
        }
        var best = 0f
        for (item in queue) {
            if (item.second > best) best = item.second
        }
        return best
    }
}
