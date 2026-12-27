package com.anlanv.yirenescapetimer.core

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class WavData(val sampleRate: Int, val samples: FloatArray)

/**
 * Minimal pure-Kotlin parser for 16-bit PCM WAV files (mono or stereo -> mono float [-1..1]).
 */
object WavReader {
    fun read(stream: InputStream): WavData {
        val bytes = stream.readBytes()
        require(bytes.size >= 44) { "Invalid WAV stream (too short: ${bytes.size} bytes)" }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        val riff = String(bytes, 0, 4, Charsets.US_ASCII)
        val wave = String(bytes, 8, 4, Charsets.US_ASCII)
        require(riff == "RIFF" && wave == "WAVE") { "Not a RIFF/WAVE file" }

        var channels = 1
        var sampleRate = 16000
        var bitsPerSample = 16
        var audioFormat = 1
        var dataOffset = -1
        var dataSize = 0

        var pos = 12
        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = bb.getInt(pos + 4)
            pos += 8
            if (chunkId == "fmt " && chunkSize >= 16 && pos + chunkSize <= bytes.size) {
                audioFormat = bb.getShort(pos).toInt() and 0xFFFF
                channels = bb.getShort(pos + 2).toInt() and 0xFFFF
                sampleRate = bb.getInt(pos + 4)
                bitsPerSample = bb.getShort(pos + 14).toInt() and 0xFFFF
            } else if (chunkId == "data") {
                dataOffset = pos
                dataSize = minOf(chunkSize, bytes.size - pos)
                break
            }
            pos += chunkSize + (chunkSize and 1)
        }

        require(audioFormat == 1 && bitsPerSample == 16 && dataOffset >= 0) {
            "Unsupported WAV format: format=$audioFormat, bits=$bitsPerSample"
        }

        val frameBytes = channels * 2
        val numFrames = dataSize / frameBytes
        val out = FloatArray(numFrames)
        var readPos = dataOffset
        val scale = 1f / 32768f
        for (i in 0 until numFrames) {
            var sum = 0f
            for (c in 0 until channels) {
                sum += bb.getShort(readPos).toFloat() * scale
                readPos += 2
            }
            out[i] = sum / channels
        }
        return WavData(sampleRate, out)
    }
}
