package com.anlanv.yirenescapetimer.config

import android.content.Context
import android.content.SharedPreferences
import com.anlanv.yirenescapetimer.core.AudioConfig
import com.anlanv.yirenescapetimer.core.AudioMode
import com.anlanv.yirenescapetimer.core.FusionConfig
import com.anlanv.yirenescapetimer.core.NormalizedRect
import com.anlanv.yirenescapetimer.core.StaminaConfig

class PrefsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("yiren_escape_prefs", Context.MODE_PRIVATE)

    var audioMode: AudioMode
        get() = runCatching {
            AudioMode.valueOf(prefs.getString(KEY_AUDIO_MODE, AudioMode.PLAYBACK.name) ?: AudioMode.PLAYBACK.name)
        }.getOrDefault(AudioMode.PLAYBACK)
        set(value) = prefs.edit().putString(KEY_AUDIO_MODE, value.name).apply()

    var freeMoveEnabled: Boolean
        get() = prefs.getBoolean(KEY_FREE_MOVE, true)
        set(value) = prefs.edit().putBoolean(KEY_FREE_MOVE, value).apply()

    var showDebugDots: Boolean
        get() = prefs.getBoolean(KEY_DEBUG_DOTS, false)
        set(value) = prefs.edit().putBoolean(KEY_DEBUG_DOTS, value).apply()

    var hudScale: Float
        get() = prefs.getFloat(KEY_HUD_SCALE, 1.0f).coerceIn(0.75f, 1.6f)
        set(value) = prefs.edit().putFloat(KEY_HUD_SCALE, value.coerceIn(0.75f, 1.6f)).apply()

    var audioMatchThreshold: Float
        get() = prefs.getFloat(KEY_AUDIO_THRESH, 0.68f).coerceIn(0.45f, 0.92f)
        set(value) = prefs.edit().putFloat(KEY_AUDIO_THRESH, value.coerceIn(0.45f, 0.92f)).apply()

    var fusionTriggerThreshold: Float
        get() = prefs.getFloat(KEY_FUSION_THRESH, 0.70f).coerceIn(0.50f, 1.00f)
        set(value) = prefs.edit().putFloat(KEY_FUSION_THRESH, value.coerceIn(0.50f, 1.00f)).apply()

    var staminaBarRect: NormalizedRect
        get() {
            val def = StaminaConfig().barRect
            return NormalizedRect(
                x = prefs.getFloat(KEY_BAR_X, def.x),
                y = prefs.getFloat(KEY_BAR_Y, def.y),
                width = prefs.getFloat(KEY_BAR_W, def.width),
                height = prefs.getFloat(KEY_BAR_H, def.height)
            ).clamped()
        }
        set(value) {
            val r = value.clamped()
            prefs.edit()
                .putFloat(KEY_BAR_X, r.x)
                .putFloat(KEY_BAR_Y, r.y)
                .putFloat(KEY_BAR_W, r.width)
                .putFloat(KEY_BAR_H, r.height)
                .apply()
        }

    fun resetStaminaBarRect() {
        staminaBarRect = StaminaConfig().barRect
    }

    fun getOverlayPos(isLandscape: Boolean): Pair<Int, Int>? {
        val suffix = if (isLandscape) "land" else "port"
        if (!prefs.contains("hud_x_$suffix") || !prefs.contains("hud_y_$suffix")) return null
        return prefs.getInt("hud_x_$suffix", 0) to prefs.getInt("hud_y_$suffix", 0)
    }

    fun saveOverlayPos(isLandscape: Boolean, x: Int, y: Int) {
        val suffix = if (isLandscape) "land" else "port"
        prefs.edit()
            .putInt("hud_x_$suffix", x)
            .putInt("hud_y_$suffix", y)
            .apply()
    }

    fun clearOverlayPos() {
        prefs.edit()
            .remove("hud_x_land").remove("hud_y_land")
            .remove("hud_x_port").remove("hud_y_port")
            .apply()
    }

    fun buildStaminaConfig(): StaminaConfig = StaminaConfig(barRect = staminaBarRect)
    fun buildAudioConfig(): AudioConfig = AudioConfig(matchThreshold = audioMatchThreshold)
    fun buildFusionConfig(): FusionConfig = FusionConfig(triggerThreshold = fusionTriggerThreshold)

    companion object {
        private const val KEY_AUDIO_MODE = "audio_mode"
        private const val KEY_FREE_MOVE = "free_move"
        private const val KEY_DEBUG_DOTS = "debug_dots"
        private const val KEY_HUD_SCALE = "hud_scale"
        private const val KEY_AUDIO_THRESH = "audio_thresh"
        private const val KEY_FUSION_THRESH = "fusion_thresh"
        private const val KEY_BAR_X = "bar_x"
        private const val KEY_BAR_Y = "bar_y"
        private const val KEY_BAR_W = "bar_w"
        private const val KEY_BAR_H = "bar_h"
    }
}
