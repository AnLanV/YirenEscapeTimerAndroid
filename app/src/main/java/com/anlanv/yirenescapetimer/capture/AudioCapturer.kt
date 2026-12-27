package com.anlanv.yirenescapetimer.capture

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.anlanv.yirenescapetimer.core.AudioMode
import kotlin.math.max

/**
 * Captures 16kHz mono float PCM from:
 *   - PLAYBACK: Android 10+ AudioPlaybackCapture (default, game audio)
 *   - MIC: device microphone fallback
 *   - VISUAL_ONLY: disabled (vision-only dual-modality mode)
 *
 * Gracefully degrades to visual-only if RECORD_AUDIO is missing or playback capture is blocked.
 */
class AudioCapturer(
    private val context: Context,
    private val projection: MediaProjection,
    private val mode: AudioMode,
    private val sampleRate: Int = 16000,
    private val onSamples: (samples: FloatArray, count: Int, tsMs: Double) -> Unit,
    private val onStatus: (String) -> Unit
) {
    @Volatile
    private var running = false
    private var worker: Thread? = null
    private var audioRecord: AudioRecord? = null

    fun start() {
        if (running) return

        if (mode == AudioMode.VISUAL_ONLY) {
            onStatus("仅视觉双模态模式（体力 -3 + 光效）")
            return
        }

        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasPerm) {
            onStatus("未授予录音权限，已自动降级为仅视觉双模态")
            return
        }

        running = true
        worker = Thread({ captureLoop() }, "YirenAudioCapture").also {
            it.priority = Thread.NORM_PRIORITY + 1
            it.start()
        }
    }

    @SuppressLint("MissingPermission")
    private fun captureLoop() {
        try {
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufferBytes = max(minBuf, sampleRate / 10 * 2)

            val record = if (mode == AudioMode.PLAYBACK) {
                val captureCfg = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                val fmt = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build()
                AudioRecord.Builder()
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(bufferBytes)
                    .setAudioPlaybackCaptureConfig(captureCfg)
                    .build()
            } else {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes
                )
            }

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                onStatus("内录初始化失败，已降级为仅视觉双模态")
                running = false
                return
            }

            audioRecord = record
            record.startRecording()
            onStatus(if (mode == AudioMode.PLAYBACK) "游戏内录运行中（AudioPlaybackCapture）" else "麦克风采集运行中")

            val shortBuf = ShortArray(320) // 20ms @ 16kHz
            val floatBuf = FloatArray(320)
            val scale = 1f / 32768f

            while (running) {
                val read = record.read(shortBuf, 0, shortBuf.size)
                if (read > 0) {
                    val tsMs = SystemClock.elapsedRealtimeNanos() / 1_000_000.0
                    for (i in 0 until read) {
                        floatBuf[i] = shortBuf[i].toFloat() * scale
                    }
                    onSamples(floatBuf, read, tsMs)
                } else if (read < 0) {
                    onStatus("音频读取异常($read)，仅视觉继续运行")
                    break
                }
            }
        } catch (ex: Exception) {
            if (running) {
                onStatus("音频采集异常(${ex.message})，仅视觉继续运行")
            }
        } finally {
            releaseRecord()
            running = false
        }
    }

    private fun releaseRecord() {
        val r = audioRecord ?: return
        audioRecord = null
        try {
            if (r.recordingState == AudioRecord.RECORDSTATE_RECORDING) r.stop()
        } catch (_: Exception) {}
        try { r.release() } catch (_: Exception) {}
    }

    fun stop() {
        running = false
        releaseRecord()
        try { worker?.join(400) } catch (_: Exception) {}
        worker = null
    }
}
