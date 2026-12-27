package com.anlanv.yirenescapetimer.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin Log-Mel spectrogram extractor (16kHz, 25ms Hann window, 10ms hop, 512 FFT, 32 Mel bins).
 */
class MelSpectrogram(
    val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    val hopLength: Int = DEFAULT_HOP_LENGTH,
    fMin: Float = 80f,
    fMax: Float = 7600f
) {
    companion object {
        const val DEFAULT_SAMPLE_RATE = 16000
        const val FFT_SIZE = 512
        const val WINDOW_LENGTH = 400
        const val DEFAULT_HOP_LENGTH = 160
        const val NUM_MELS = 32
        const val NUM_BINS = FFT_SIZE / 2 + 1

        fun computeRms(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset): Float {
            if (length <= 0) return 0f
            var sum = 0.0
            val end = minOf(samples.size, offset + length)
            for (i in offset until end) {
                val s = samples[i].toDouble()
                sum += s * s
            }
            return sqrt(sum / maxOf(1, end - offset)).toFloat()
        }

        fun normalizeWindow(flatWindow: FloatArray, out: FloatArray): Boolean {
            val dim = flatWindow.size
            if (dim == 0 || out.size < dim) return false
            var sum = 0.0
            for (i in 0 until dim) sum += flatWindow[i]
            val mean = (sum / dim).toFloat()

            var normSq = 0.0
            for (i in 0 until dim) {
                val c = flatWindow[i] - mean
                out[i] = c
                normSq += c * c
            }
            if (normSq < 1e-6) {
                out.fill(0f, 0, dim)
                return false
            }
            val invNorm = (1.0 / sqrt(normSq)).toFloat()
            for (i in 0 until dim) out[i] *= invNorm
            return true
        }

        fun normalizeFrames(frames: List<FloatArray>, startFrame: Int, windowFrames: Int, out: FloatArray): Boolean {
            val dim = windowFrames * NUM_MELS
            if (out.size < dim || startFrame < 0 || startFrame + windowFrames > frames.size) return false
            var idx = 0
            var sum = 0.0
            for (t in 0 until windowFrames) {
                val f = frames[startFrame + t]
                for (m in 0 until NUM_MELS) {
                    val v = f[m]
                    out[idx++] = v
                    sum += v
                }
            }
            val mean = (sum / dim).toFloat()
            var normSq = 0.0
            for (i in 0 until dim) {
                val c = out[i] - mean
                out[i] = c
                normSq += c * c
            }
            if (normSq < 1e-6) {
                out.fill(0f, 0, dim)
                return false
            }
            val invNorm = (1.0 / sqrt(normSq)).toFloat()
            for (i in 0 until dim) out[i] *= invNorm
            return true
        }
    }

    private val hann = FloatArray(WINDOW_LENGTH) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (WINDOW_LENGTH - 1)))).toFloat()
    }
    private val bitRev = IntArray(FFT_SIZE) { i ->
        var x = i
        var r = 0
        repeat(9) {
            r = (r shl 1) or (x and 1)
            x = x shr 1
        }
        r
    }
    private val cosTable = FloatArray(FFT_SIZE / 2) { i -> cos(-2.0 * PI * i / FFT_SIZE).toFloat() }
    private val sinTable = FloatArray(FFT_SIZE / 2) { i -> sin(-2.0 * PI * i / FFT_SIZE).toFloat() }
    private val melFilters = buildMelFilterbank(sampleRate, FFT_SIZE, NUM_MELS, fMin, minOf(fMax, sampleRate * 0.49f))

    private val re = FloatArray(FFT_SIZE)
    private val im = FloatArray(FFT_SIZE)
    private val power = FloatArray(NUM_BINS)

    fun computeFrame(samples: FloatArray, offset: Int, melOut: FloatArray) {
        re.fill(0f)
        im.fill(0f)
        val count = minOf(WINDOW_LENGTH, samples.size - offset)
        for (i in 0 until count) {
            re[i] = samples[offset + i] * hann[i]
        }
        fftInPlace(re, im)
        for (k in 0 until NUM_BINS) {
            val rv = re[k]
            val iv = im[k]
            power[k] = rv * rv + iv * iv
        }
        for (m in 0 until NUM_MELS) {
            val filter = melFilters[m]
            var energy = 0f
            for (k in 0 until NUM_BINS) {
                val w = filter[k]
                if (w != 0f) energy += power[k] * w
            }
            melOut[m] = ln((energy + 1e-5f).toDouble()).toFloat()
        }
    }

    fun computeFrames(samples: FloatArray): List<FloatArray> {
        val list = ArrayList<FloatArray>()
        var pos = 0
        while (pos + WINDOW_LENGTH <= samples.size) {
            val frame = FloatArray(NUM_MELS)
            computeFrame(samples, pos, frame)
            list.add(frame)
            pos += hopLength
        }
        return list
    }

    private fun fftInPlace(re: FloatArray, im: FloatArray) {
        for (i in 0 until FFT_SIZE) {
            val j = bitRev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var size = 2
        while (size <= FFT_SIZE) {
            val half = size shr 1
            val step = FFT_SIZE / size
            var start = 0
            while (start < FFT_SIZE) {
                for (k in 0 until half) {
                    val tw = k * step
                    val wr = cosTable[tw]
                    val wi = sinTable[tw]
                    val i1 = start + k
                    val i2 = i1 + half
                    val tr = wr * re[i2] - wi * im[i2]
                    val ti = wr * im[i2] + wi * re[i2]
                    re[i2] = re[i1] - tr
                    im[i2] = im[i1] - ti
                    re[i1] += tr
                    im[i1] += ti
                }
                start += size
            }
            size = size shl 1
        }
    }

    private fun hzToMel(hz: Float): Float = (2595.0 * log10(1.0 + hz / 700.0)).toFloat()
    private fun melToHz(mel: Float): Float = (700.0 * (10.0.pow(mel / 2595.0) - 1.0)).toFloat()

    private fun buildMelFilterbank(sampleRate: Int, fftSize: Int, numMels: Int, fMin: Float, fMax: Float): Array<FloatArray> {
        val numBins = fftSize / 2 + 1
        val melMin = hzToMel(fMin)
        val melMax = hzToMel(fMax)
        val bins = IntArray(numMels + 2) { i ->
            val mel = melMin + (melMax - melMin) * i / (numMels + 1)
            val hz = melToHz(mel)
            floor((fftSize + 1) * hz / sampleRate).toInt().coerceIn(0, numBins - 1)
        }
        return Array(numMels) { m ->
            val f = FloatArray(numBins)
            val left = bins[m]
            var center = bins[m + 1]
            var right = bins[m + 2]
            if (center == left) center = minOf(numBins - 1, left + 1)
            if (right == center) right = minOf(numBins - 1, center + 1)
            for (k in left until center) {
                f[k] = (k - left).toFloat() / maxOf(1, center - left)
            }
            for (k in center..right) {
                f[k] = (right - k).toFloat() / maxOf(1, right - center)
            }
            f
        }
    }
}
