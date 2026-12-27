package com.anlanv.yirenescapetimer.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.anlanv.yirenescapetimer.R
import com.anlanv.yirenescapetimer.capture.AudioCapturer
import com.anlanv.yirenescapetimer.capture.ScreenCapturer
import com.anlanv.yirenescapetimer.config.PrefsStore
import com.anlanv.yirenescapetimer.core.ColorConfig
import com.anlanv.yirenescapetimer.core.EscapeAudioMatcher
import com.anlanv.yirenescapetimer.core.EscapeColorDetector
import com.anlanv.yirenescapetimer.core.EscapeFusionEngine
import com.anlanv.yirenescapetimer.core.EscapeHudSnapshot
import com.anlanv.yirenescapetimer.core.EscapeTimerPhase
import com.anlanv.yirenescapetimer.core.StaminaColumnCounter
import com.anlanv.yirenescapetimer.core.WavReader
import com.anlanv.yirenescapetimer.overlay.CalibrationOverlay
import com.anlanv.yirenescapetimer.overlay.OverlayController
import com.anlanv.yirenescapetimer.ui.MainActivity

data class LiveTelemetry(
    val running: Boolean = false,
    val audioStatus: String = "未启动",
    val captureSize: String = "-",
    val phase: EscapeTimerPhase = EscapeTimerPhase.READY,
    val remainingSeconds: Double = 0.0,
    val litStaminaCount: Int = 5,
    val staminaScore: Float = 0f,
    val colorScore: Float = 0f,
    val audioScore: Float = 0f,
    val audioSim: Float = 0f,
    val audioRms: Float = 0f,
    val visionMs: Double = 0.0,
    val audioMs: Double = 0.0,
    val freeMoveEnabled: Boolean = true
)

class MonitorForegroundService : Service() {

    private lateinit var prefs: PrefsStore
    private lateinit var fusionEngine: EscapeFusionEngine
    private lateinit var staminaCounter: StaminaColumnCounter
    private lateinit var colorDetector: EscapeColorDetector
    private var audioMatcher: EscapeAudioMatcher? = null
    private var audioTemplates: List<FloatArray> = emptyList()

    private var mediaProjection: MediaProjection? = null
    private var screenCapturer: ScreenCapturer? = null
    private var audioCapturer: AudioCapturer? = null
    private var overlayController: OverlayController? = null
    private var calibrationOverlay: CalibrationOverlay? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioLock = Any()
    private val visionLock = Any()
    @Volatile private var audioStatusText = "未启动"
    @Volatile private var isPaused = false

    companion object {
        private const val CHANNEL_ID = "yiren_escape_monitor"
        private const val NOTIF_ID = 1001

        const val ACTION_START = "com.anlanv.yirenescapetimer.START"
        const val ACTION_STOP = "com.anlanv.yirenescapetimer.STOP"
        const val ACTION_TOGGLE_MOVE = "com.anlanv.yirenescapetimer.TOGGLE_MOVE"
        const val ACTION_TEST_OR_RESET = "com.anlanv.yirenescapetimer.TEST_OR_RESET"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"

        @Volatile
        var instance: MonitorForegroundService? = null
            private set

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var latestTelemetry: LiveTelemetry = LiveTelemetry()
            private set

        fun startService(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, MonitorForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, MonitorForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = PrefsStore(this)
        fusionEngine = EscapeFusionEngine(prefs.buildFusionConfig())
        staminaCounter = StaminaColumnCounter(prefs.buildStaminaConfig())
        colorDetector = EscapeColorDetector(ColorConfig())
        loadAudioTemplates()
        createNotificationChannel()
    }

    private fun loadAudioTemplates() {
        try {
            val clips = listOf("audio/escape_1.wav", "audio/escape_2.wav").mapNotNull { path ->
                runCatching { assets.open(path).use { WavReader.read(it).samples } }.getOrNull()
            }
            val audioCfg = prefs.buildAudioConfig()
            audioTemplates = EscapeAudioMatcher.buildTemplatesFromClips(clips, audioCfg)
            audioMatcher = EscapeAudioMatcher(audioCfg, audioTemplates)
        } catch (_: Exception) {
            audioMatcher = null
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAllAndSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_MOVE -> {
                prefs.freeMoveEnabled = !prefs.freeMoveEnabled
                overlayController?.applyPrefs()
                refreshNotification()
                publishTelemetry()
                return START_STICKY
            }
            ACTION_TEST_OR_RESET -> {
                triggerOrReset()
                return START_STICKY
            }
            ACTION_START -> {
                // CRITICAL (Android 14+): call startForeground with mediaProjection type BEFORE getMediaProjection
                val notif = buildNotification()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                } else {
                    startForeground(NOTIF_ID, notif)
                }

                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_DATA)
                }

                if (resultCode != Activity.RESULT_OK || data == null) {
                    audioStatusText = "录屏授权无效"
                    stopAllAndSelf()
                    return START_NOT_STICKY
                }

                startMonitoring(resultCode, data)
            }
        }
        return START_STICKY
    }

    private fun startMonitoring(resultCode: Int, data: Intent) {
        stopCaptureOnly()

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = try {
            mpm.getMediaProjection(resultCode, data)
        } catch (ex: Exception) {
            audioStatusText = "录屏启动失败: ${ex.message ?: ex.javaClass.simpleName}"
            stopAllAndSelf()
            return
        }
        if (proj == null) {
            audioStatusText = "无法创建 MediaProjection"
            stopAllAndSelf()
            return
        }
        mediaProjection = proj
        isRunning = true

        // Overlay HUD
        if (overlayController == null) {
            overlayController = OverlayController(
                context = this,
                prefs = prefs,
                snapshotProvider = {
                    val snap = currentSnapshot()
                    publishTelemetry(snap)
                    snap
                },
                onLockToggled = {
                    refreshNotification()
                    publishTelemetry()
                }
            )
        }
        overlayController?.show()

        // Screen capturer (~28 FPS hardware-scaled <= 720p)
        try {
            screenCapturer = ScreenCapturer(
                context = this,
                projection = proj,
                targetFps = 28,
                onFrame = { buffer, width, height, rowStride, pixelStride, tsMs ->
                    if (isPaused) return@ScreenCapturer
                    val t0 = System.nanoTime()
                    val (dropScore, burstScore, litCount) = synchronized(visionLock) {
                        val sr = staminaCounter.analyzeRgba(buffer, width, height, rowStride, pixelStride, tsMs)
                        val cr = colorDetector.analyzeRgba(buffer, width, height, rowStride, pixelStride)
                        Triple(sr.dropScore, cr.burstScore, sr.litCount)
                    }
                    val visionMs = (System.nanoTime() - t0) / 1_000_000.0
                    fusionEngine.updateVision(tsMs, dropScore, burstScore, litCount, visionMs)
                },
                onStopped = {
                    stopAllAndSelf()
                },
                onError = { msg ->
                    audioStatusText = msg
                    publishTelemetry()
                }
            ).also { it.start() }
        } catch (ex: Exception) {
            audioStatusText = "屏幕采集初始化失败: ${ex.message ?: ex.javaClass.simpleName}"
            stopAllAndSelf()
            return
        }

        // Audio capturer (default PLAYBACK game audio + visual fusion)
        startAudioCapturer(proj)
        refreshNotification()
        publishTelemetry()
    }

    private fun startAudioCapturer(proj: MediaProjection) {
        audioCapturer?.stop()
        audioCapturer = AudioCapturer(
            context = this,
            projection = proj,
            mode = prefs.audioMode,
            sampleRate = 16000,
            onSamples = { samples, count, tsMs ->
                if (isPaused) return@AudioCapturer
                val res = synchronized(audioLock) {
                    audioMatcher?.processChunk(samples, 0, count)
                } ?: return@AudioCapturer
                fusionEngine.updateAudio(tsMs, res.rawSimilarity, res.matchScore, res.rms, res.inferenceMs)
            },
            onStatus = { status ->
                audioStatusText = status
                publishTelemetry()
            }
        ).also { it.start() }
    }

    fun applyPrefs(restartAudio: Boolean = false) {
        synchronized(visionLock) {
            staminaCounter.updateConfig(prefs.buildStaminaConfig())
            colorDetector.reset()
        }
        fusionEngine.updateConfig(prefs.buildFusionConfig())
        synchronized(audioLock) {
            audioMatcher?.updateConfig(prefs.buildAudioConfig())
        }
        overlayController?.applyPrefs()
        if (restartAudio) {
            mediaProjection?.let { startAudioCapturer(it) }
        }
        refreshNotification()
        publishTelemetry()
    }

    fun resetOverlayPosition() {
        overlayController?.resetPosition()
    }

    fun openCalibrationOverlay() {
        calibrationOverlay?.dismiss()
        calibrationOverlay = CalibrationOverlay(this, prefs) {
            synchronized(visionLock) {
                staminaCounter.updateConfig(prefs.buildStaminaConfig())
            }
        }.also { it.show() }
    }

    fun triggerOrReset() {
        val now = SystemClock.elapsedRealtimeNanos() / 1_000_000.0
        if (fusionEngine.currentPhase == EscapeTimerPhase.COOLDOWN) {
            fusionEngine.resetToReady(now)
        } else {
            fusionEngine.forceTriggerCooldown(now)
        }
        publishTelemetry()
    }

    private fun currentSnapshot(): EscapeHudSnapshot {
        val now = SystemClock.elapsedRealtimeNanos() / 1_000_000.0
        return fusionEngine.getSnapshot(now, prefs.freeMoveEnabled, prefs.showDebugDots, isPaused)
    }

    private fun publishTelemetry(snap: EscapeHudSnapshot = currentSnapshot()) {
        val cap = screenCapturer
        val capSize = if (cap != null && cap.captureWidth > 0) "${cap.captureWidth}x${cap.captureHeight}" else "-"
        latestTelemetry = LiveTelemetry(
            running = isRunning,
            audioStatus = audioStatusText,
            captureSize = capSize,
            phase = snap.phase,
            remainingSeconds = snap.remainingSeconds,
            litStaminaCount = snap.litStaminaCount,
            staminaScore = snap.staminaScore,
            colorScore = snap.colorScore,
            audioScore = snap.audioScore,
            audioSim = snap.audioSim,
            audioRms = snap.audioRms,
            visionMs = snap.visionMs,
            audioMs = snap.audioMs,
            freeMoveEnabled = prefs.freeMoveEnabled
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        synchronized(visionLock) {
            colorDetector.reset()
            staminaCounter.reset()
        }
        screenCapturer?.onOrientationChanged(newConfig.orientation)
        overlayController?.onConfigurationChanged(newConfig)
    }

    private fun stopCaptureOnly() {
        audioCapturer?.stop()
        audioCapturer = null
        screenCapturer?.stop()
        screenCapturer = null
        try { mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null
    }

    private fun stopAllAndSelf() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { stopAllAndSelf() }
            return
        }
        isRunning = false
        stopCaptureOnly()
        calibrationOverlay?.dismiss()
        calibrationOverlay = null
        overlayController?.hide()
        overlayController = null
        audioStatusText = "已停止"
        publishTelemetry()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (isRunning) {
            isRunning = false
            stopCaptureOnly()
            calibrationOverlay?.dismiss()
            overlayController?.hide()
        }
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun refreshNotification() {
        if (!isRunning) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggleMoveIntent = PendingIntent.getService(
            this, 1,
            Intent(this, MonitorForegroundService::class.java).apply { action = ACTION_TOGGLE_MOVE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val testIntent = PendingIntent.getService(
            this, 2,
            Intent(this, MonitorForegroundService::class.java).apply { action = ACTION_TEST_OR_RESET },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 3,
            Intent(this, MonitorForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val moveLabel = if (prefs.freeMoveEnabled) "锁定穿透" else "解锁拖动"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_status_dot)
            .setContentTitle("异人之下计时助手 运行中")
            .setContentText(audioStatusText)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, moveLabel, toggleMoveIntent)
            .addAction(0, "测试/重置12s", testIntent)
            .addAction(0, "停止", stopIntent)
            .build()
    }
}
