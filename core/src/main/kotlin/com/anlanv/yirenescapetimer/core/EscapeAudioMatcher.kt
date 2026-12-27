package com.anlanv.yirenescapetimer.core

import kotlin.math.max
import kotlin.math.min

data class AudioMatchResult(
    val rawSimilarity: Float,
    val matchScore: Float,
    val rms: Float,
    val inferenceMs: Double
)

/**
 * Two-stage low-power streaming audio template matcher:
 *   Stage 1: RMS energy gate (skips FFT & dot-products during silence/quiet segments)
 *   Stage 2: Normalized Log-Mel sliding window dot product across reference escape slices (< 0.1 ms)
 */
class EscapeAudioMatcher(
    private var config: AudioConfig = AudioConfig(),
    templates: List<FloatArray>
) {
    private val mel = MelSpectrogram(config.sampleRate, config.hopLength)
    private val windowFrames = config.windowFrames
    private val dim = windowFrames * MelSpectrogram.NUM_MELS
    private val templateMatrix: Array<FloatArray> = templates.filter { it.size == dim }.toTypedArray()

    private val sampleRing = FloatArray(MelSpectrogram.WINDOW_LENGTH + config.hopLength * 4)
    private var sampleCount = 0
    private val melRing = ArrayDeque<FloatArray>(windowFrames + 1)
    private val windowFlat = FloatArray(dim)
    private val normBuf = FloatArray(dim)

    val templateCount: Int get() = templateMatrix.size

    fun updateConfig(newConfig: AudioConfig) {
        config = newConfig
    }

    fun reset() {
        sampleCount = 0
        melRing.clear()
    }

    fun processChunk(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset): AudioMatchResult {
        var bestSim = 0f
        var bestScore = 0f
        var maxRms = 0f
        var totalInferNs = 0L

        var pos = offset
        val end = min(samples.size, offset + length)
        while (pos < end) {
            val copy = min(end - pos, sampleRing.size - sampleCount)
            System.arraycopy(samples, pos, sampleRing, sampleCount, copy)
            sampleCount += copy
            pos += copy

            while (sampleCount >= MelSpectrogram.WINDOW_LENGTH) {
                val rms = MelSpectrogram.computeRms(sampleRing, 0, MelSpectrogram.WINDOW_LENGTH)
                if (rms > maxRms) maxRms = rms

                // Stage 1: only compute FFT/Mel when signal has meaningful energy (saves battery in quiet moments)
                if (maxRms >= config.energyGateRms * 0.5f || melRing.size < windowFrames) {
                    val frame = FloatArray(MelSpectrogram.NUM_MELS)
                    mel.computeFrame(sampleRing, 0, frame)
                    melRing.addLast(frame)
                    while (melRing.size > windowFrames) melRing.removeFirst()

                    if (melRing.size == windowFrames && maxRms >= config.energyGateRms && templateMatrix.isNotEmpty()) {
                        var idx = 0
                        for (f in melRing) {
                            System.arraycopy(f, 0, windowFlat, idx, MelSpectrogram.NUM_MELS)
                            idx += MelSpectrogram.NUM_MELS
                        }
                        if (MelSpectrogram.normalizeWindow(windowFlat, normBuf)) {
                            val t0 = System.nanoTime()
                            val sim = maxDotProduct(normBuf)
                            totalInferNs += (System.nanoTime() - t0)
                            if (sim > bestSim) bestSim = sim
                            val mapped = mapSimilarityToScore(sim)
                            if (mapped > bestScore) bestScore = mapped
                        }
                    }
                } else {
                    melRing.clear()
                }

                val remain = sampleCount - config.hopLength
                if (remain > 0) {
                    System.arraycopy(sampleRing, config.hopLength, sampleRing, 0, remain)
                }
                sampleCount = max(0, remain)
            }
        }

        return AudioMatchResult(bestSim, bestScore, maxRms, totalInferNs / 1_000_000.0)
    }

    data class ClipEval(
        val peakSim: Float,
        val peakScore: Float,
        val peakTimeMs: Double,
        val avgInferMs: Double,
        val windowsEvaluated: Int
    )

    fun evaluateClip(samples: FloatArray): ClipEval {
        reset()
        val frames = mel.computeFrames(samples)
        if (frames.size < windowFrames || templateMatrix.isEmpty()) {
            return ClipEval(0f, 0f, 0.0, 0.0, 0)
        }
        var peakSim = 0f
        var peakScore = 0f
        var peakTimeMs = 0.0
        var sumNs = 0L
        var evalCount = 0

        for (start in 0..(frames.size - windowFrames)) {
            val s0 = start * config.hopLength
            val len = min(samples.size - s0, (windowFrames - 1) * config.hopLength + MelSpectrogram.WINDOW_LENGTH)
            if (len <= 0) continue
            val rms = MelSpectrogram.computeRms(samples, s0, len)
            if (rms < config.energyGateRms) continue
            if (!MelSpectrogram.normalizeFrames(frames, start, windowFrames, normBuf)) continue

            val t0 = System.nanoTime()
            val sim = maxDotProduct(normBuf)
            sumNs += (System.nanoTime() - t0)
            evalCount++

            if (sim > peakSim) {
                peakSim = sim
                peakScore = mapSimilarityToScore(sim)
                peakTimeMs = ((start + windowFrames - 1) * config.hopLength + MelSpectrogram.WINDOW_LENGTH * 0.5) *
                    1000.0 / config.sampleRate
            }
        }
        val avgMs = if (evalCount > 0) (sumNs / 1_000_000.0) / evalCount else 0.0
        return ClipEval(peakSim, peakScore, peakTimeMs, avgMs, evalCount)
    }

    private fun maxDotProduct(vec: FloatArray): Float {
        var best = -1f
        for (tpl in templateMatrix) {
            var dot = 0f
            for (i in vec.indices) {
                dot += vec[i] * tpl[i]
            }
            if (dot > best) best = dot
        }
        return best
    }

    fun mapSimilarityToScore(similarity: Float): Float {
        if (similarity < config.matchThreshold) return 0f
        val denom = max(0.01f, config.fullScoreSimilarity - config.matchThreshold)
        return (0.60f + 0.40f * ((similarity - config.matchThreshold) / denom)).coerceIn(0f, 1f)
    }

    companion object {
        fun buildTemplatesFromClips(clips: List<FloatArray>, config: AudioConfig = AudioConfig()): List<FloatArray> {
            val mel = MelSpectrogram(config.sampleRate, config.hopLength)
            val winFrames = config.windowFrames
            val dim = winFrames * MelSpectrogram.NUM_MELS
            val result = ArrayList<FloatArray>()

            for (pcm in clips) {
                val frames = mel.computeFrames(pcm)
                if (frames.size < winFrames) continue

                val energies = ArrayList<Pair<Int, Float>>(frames.size)
                var maxRms = 0f
                var bestStart = 0
                for (start in 0..(frames.size - winFrames)) {
                    val s0 = start * config.hopLength
                    val len = min(pcm.size - s0, (winFrames - 1) * config.hopLength + MelSpectrogram.WINDOW_LENGTH)
                    val rms = MelSpectrogram.computeRms(pcm, s0, len)
                    energies.add(start to rms)
                    if (rms > maxRms) {
                        maxRms = rms
                        bestStart = start
                    }
                }

                val selected = LinkedHashSet<Int>()
                selected.add(bestStart)
                for (offset in -6..12 step 2) {
                    val st = bestStart + offset
                    if (st in 0..(frames.size - winFrames)) {
                        val r = energies[st].second
                        if (r >= maxRms * 0.45f) selected.add(st)
                    }
                }

                for (st in selected) {
                    val vec = FloatArray(dim)
                    if (MelSpectrogram.normalizeFrames(frames, st, winFrames, vec)) {
                        result.add(vec)
                    }
                }
            }
            return result
        }
    }
}
