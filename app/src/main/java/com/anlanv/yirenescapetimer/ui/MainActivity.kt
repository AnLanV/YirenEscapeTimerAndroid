package com.anlanv.yirenescapetimer.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.anlanv.yirenescapetimer.R
import com.anlanv.yirenescapetimer.config.PrefsStore
import com.anlanv.yirenescapetimer.core.AudioMode
import com.anlanv.yirenescapetimer.core.EscapeTimerPhase
import com.anlanv.yirenescapetimer.overlay.CalibrationOverlay
import com.anlanv.yirenescapetimer.service.MonitorForegroundService
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var prefs: PrefsStore
    private lateinit var txtStatus: TextView
    private lateinit var txtSubStatus: TextView
    private lateinit var txtStamina: TextView
    private lateinit var txtColor: TextView
    private lateinit var txtAudio: TextView
    private lateinit var txtLatency: TextView
    private lateinit var btnToggleRun: Button
    private lateinit var rgAudioMode: RadioGroup
    private lateinit var chkFreeMove: CheckBox
    private lateinit var chkDebugDots: CheckBox
    private lateinit var txtScaleLabel: TextView
    private lateinit var seekScale: SeekBar

    private val uiHandler = Handler(Looper.getMainLooper())
    private var localCalibration: CalibrationOverlay? = null
    private var waitingForOverlayReturn = false
    private var ignoreListeners = false

    private val audioPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        requestScreenCapture()
    }

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            MonitorForegroundService.startService(this, result.resultCode, result.data!!)
            Toast.makeText(this, "已启动监测悬浮窗", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "需要允许录屏授权才能识别屏幕", Toast.LENGTH_SHORT).show()
        }
    }

    private val refreshTask = object : Runnable {
        override fun run() {
            updateUiFromService()
            uiHandler.postDelayed(this, 150L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = PrefsStore(this)

        txtStatus = findViewById(R.id.txtStatus)
        txtSubStatus = findViewById(R.id.txtSubStatus)
        txtStamina = findViewById(R.id.txtStamina)
        txtColor = findViewById(R.id.txtColor)
        txtAudio = findViewById(R.id.txtAudio)
        txtLatency = findViewById(R.id.txtLatency)
        btnToggleRun = findViewById(R.id.btnToggleRun)
        rgAudioMode = findViewById(R.id.rgAudioMode)
        chkFreeMove = findViewById(R.id.chkFreeMove)
        chkDebugDots = findViewById(R.id.chkDebugDots)
        txtScaleLabel = findViewById(R.id.txtScaleLabel)
        seekScale = findViewById(R.id.seekScale)

        syncControlsFromPrefs()
        bindListeners()
    }

    override fun onResume() {
        super.onResume()
        syncControlsFromPrefs()
        uiHandler.post(refreshTask)
        if (waitingForOverlayReturn) {
            waitingForOverlayReturn = false
            if (Settings.canDrawOverlays(this)) {
                requestPermissionsAndCapture()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(refreshTask)
    }

    override fun onDestroy() {
        localCalibration?.dismiss()
        super.onDestroy()
    }

    private fun syncControlsFromPrefs() {
        ignoreListeners = true
        when (prefs.audioMode) {
            AudioMode.PLAYBACK -> rgAudioMode.check(R.id.rbPlayback)
            AudioMode.VISUAL_ONLY -> rgAudioMode.check(R.id.rbVisualOnly)
            AudioMode.MIC -> rgAudioMode.check(R.id.rbMic)
        }
        chkFreeMove.isChecked = prefs.freeMoveEnabled
        chkDebugDots.isChecked = prefs.showDebugDots
        val progress = (((prefs.hudScale - 0.75f) / 0.85f) * 80f).toInt().coerceIn(0, 80)
        seekScale.progress = progress
        txtScaleLabel.text = String.format(Locale.US, "缩放：%.2fx", prefs.hudScale)
        ignoreListeners = false
    }

    private fun bindListeners() {
        btnToggleRun.setOnClickListener {
            if (MonitorForegroundService.isRunning) {
                MonitorForegroundService.stopService(this)
            } else {
                ensureOverlayPermissionAndStart()
            }
        }

        rgAudioMode.setOnCheckedChangeListener { _, checkedId ->
            if (ignoreListeners) return@setOnCheckedChangeListener
            prefs.audioMode = when (checkedId) {
                R.id.rbVisualOnly -> AudioMode.VISUAL_ONLY
                R.id.rbMic -> AudioMode.MIC
                else -> AudioMode.PLAYBACK
            }
            MonitorForegroundService.instance?.applyPrefs(restartAudio = true)
        }

        chkFreeMove.setOnCheckedChangeListener { _, isChecked ->
            if (ignoreListeners) return@setOnCheckedChangeListener
            prefs.freeMoveEnabled = isChecked
            MonitorForegroundService.instance?.applyPrefs(restartAudio = false)
        }

        chkDebugDots.setOnCheckedChangeListener { _, isChecked ->
            if (ignoreListeners) return@setOnCheckedChangeListener
            prefs.showDebugDots = isChecked
            MonitorForegroundService.instance?.applyPrefs(restartAudio = false)
        }

        seekScale.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (ignoreListeners) return
                val scale = 0.75f + (progress / 80f) * 0.85f
                prefs.hudScale = scale
                txtScaleLabel.text = String.format(Locale.US, "缩放：%.2fx", scale)
                MonitorForegroundService.instance?.applyPrefs(restartAudio = false)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        findViewById<Button>(R.id.btnCalibrate).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                openOverlayPermissionSettings()
                return@setOnClickListener
            }
            val svc = MonitorForegroundService.instance
            if (svc != null) {
                svc.openCalibrationOverlay()
            } else {
                localCalibration?.dismiss()
                localCalibration = CalibrationOverlay(this, prefs) {
                    Toast.makeText(this, "已保存 5 格体力校准框", Toast.LENGTH_SHORT).show()
                }.also { it.show() }
            }
        }

        findViewById<Button>(R.id.btnResetPos).setOnClickListener {
            prefs.clearOverlayPos()
            MonitorForegroundService.instance?.resetOverlayPosition()
            Toast.makeText(this, "悬浮窗位置已重置", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnTest).setOnClickListener {
            val svc = MonitorForegroundService.instance
            if (svc != null) {
                svc.triggerOrReset()
            } else {
                Toast.makeText(this, "请先启动监测悬浮窗", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun ensureOverlayPermissionAndStart() {
        if (!Settings.canDrawOverlays(this)) {
            waitingForOverlayReturn = true
            openOverlayPermissionSettings()
            Toast.makeText(this, "请先允许「显示在其他应用上层」", Toast.LENGTH_LONG).show()
            return
        }
        requestPermissionsAndCapture()
    }

    private fun openOverlayPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun requestPermissionsAndCapture() {
        val needed = ArrayList<String>()
        if (prefs.audioMode != AudioMode.VISUAL_ONLY &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isNotEmpty()) {
            audioPermLauncher.launch(needed.toTypedArray())
        } else {
            requestScreenCapture()
        }
    }

    private fun requestScreenCapture() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun updateUiFromService() {
        val t = MonitorForegroundService.latestTelemetry
        if (t.running) {
            btnToggleRun.text = "停止监测悬浮窗"
            btnToggleRun.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(239, 68, 68))
            btnToggleRun.setTextColor(Color.WHITE)

            if (t.phase == EscapeTimerPhase.READY) {
                txtStatus.text = "状态：脱身好了（绿色）"
                txtStatus.setTextColor(Color.rgb(74, 222, 128))
            } else {
                txtStatus.text = String.format(Locale.US, "状态：冷却倒计时 %.1fs", t.remainingSeconds)
                txtStatus.setTextColor(Color.rgb(251, 146, 60))
            }
            if (chkFreeMove.isChecked != t.freeMoveEnabled) {
                ignoreListeners = true
                chkFreeMove.isChecked = t.freeMoveEnabled
                ignoreListeners = false
            }
        } else {
            btnToggleRun.text = "启动监测悬浮窗"
            btnToggleRun.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(34, 197, 94))
            btnToggleRun.setTextColor(Color.rgb(11, 17, 23))
            txtStatus.text = "状态：未启动"
            txtStatus.setTextColor(Color.rgb(148, 163, 184))
        }

        txtSubStatus.text = "画面：${t.captureSize} | 音频：${t.audioStatus}"
        txtStamina.text = String.format(Locale.US, "体：%d格 / %.2f", t.litStaminaCount, t.staminaScore)
        txtColor.text = String.format(Locale.US, "色：%.2f", t.colorScore)
        txtAudio.text = String.format(Locale.US, "音：%.2f (%.2f)", t.audioScore, t.audioSim)
        txtLatency.text = String.format(Locale.US, "视觉：%.2fms | 音频匹配：%.2fms | RMS：%.3f", t.visionMs, t.audioMs, t.audioRms)
    }
}
