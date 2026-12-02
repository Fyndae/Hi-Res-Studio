package com.hiresmic.data

import android.content.Context
import com.hiresmic.core.model.AppThemeMode
import com.hiresmic.core.model.AudioCaptureConfig
import com.hiresmic.core.model.AudioSourcePreset
import com.hiresmic.core.model.BitDepth
import com.hiresmic.core.model.CaptureOperationMode
import com.hiresmic.core.model.ChannelMode
import com.hiresmic.core.model.DelayMode
import com.hiresmic.core.model.NoiseSuppressionMode
import com.hiresmic.core.model.SampleRates
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<AudioCaptureConfig> = _config.asStateFlow()

    private fun loadConfig(): AudioCaptureConfig {
        val legacyNsEnabled = prefs.getBoolean(KEY_NS_ENABLED, false)
        val noiseMode = if (prefs.contains(KEY_NOISE_MODE)) {
            NoiseSuppressionMode.fromNameOrDefault(prefs.getString(KEY_NOISE_MODE, null))
        } else if (legacyNsEnabled) {
            NoiseSuppressionMode.MANUAL_GATE
        } else {
            NoiseSuppressionMode.OFF
        }
        val freqLow = prefs.getInt(KEY_FREQ_LOW_HZ, 100)
            .coerceIn(AudioCaptureConfig.MIN_FREQ_LOW_HZ, AudioCaptureConfig.MAX_FREQ_LOW_HZ)
        val freqHigh = prefs.getInt(KEY_FREQ_HIGH_HZ, 8000)
            .coerceIn((freqLow + 100).coerceAtLeast(AudioCaptureConfig.MIN_FREQ_HIGH_HZ), AudioCaptureConfig.MAX_FREQ_HIGH_HZ)
        return AudioCaptureConfig(
            audioSource = AudioSourcePreset.fromNameOrDefault(prefs.getString(KEY_SOURCE, null)),
            sampleRate = prefs.getInt(KEY_SAMPLE_RATE, SampleRates.DEFAULT)
                .takeIf { it in SampleRates.ALL } ?: SampleRates.DEFAULT,
            channelMode = ChannelMode.fromNameOrDefault(prefs.getString(KEY_CHANNEL_MODE, null)),
            bitDepth = BitDepth.fromNameOrDefault(prefs.getString(KEY_BIT_DEPTH, null)),
            operationMode = CaptureOperationMode.fromNameOrDefault(prefs.getString(KEY_OP_MODE, null)),
            monitorEnabled = prefs.getBoolean(KEY_MONITOR_ENABLED, true),
            monitorVoiceEnabled = prefs.getBoolean(KEY_MONITOR_VOICE, true),
            monitorMusicEnabled = prefs.getBoolean(KEY_MONITOR_MUSIC, false),
            monitorListenerDelayEnabled = prefs.getBoolean(KEY_MONITOR_DELAY_EN, false),
            monitorListenerDelayMs = prefs.getInt(KEY_MONITOR_DELAY_MS, 80)
                .coerceIn(0, AudioCaptureConfig.MAX_LISTENER_DELAY_MS),
            monitorVolume = prefs.getFloat(KEY_MONITOR_VOLUME, 0.85f).coerceIn(0f, 1f),
            micSyncOffsetMs = prefs.getInt(KEY_MIC_SYNC_MS, 0)
                .coerceIn(AudioCaptureConfig.MIN_SYNC_OFFSET_MS, AudioCaptureConfig.MAX_SYNC_OFFSET_MS),
            preGainDb = prefs.getFloat(KEY_PRE_GAIN_DB, 0f)
                .coerceIn(AudioCaptureConfig.MIN_GAIN_DB, AudioCaptureConfig.MAX_GAIN_DB),
            softLimiterEnabled = prefs.getBoolean(KEY_SOFT_LIMITER, true),
            muted = prefs.getBoolean(KEY_MUTED, false),
            virtualMicPassthroughEnabled = prefs.getBoolean(KEY_VMIC_PASSTHROUGH, true),
            floatingPillEnabled = prefs.getBoolean(KEY_FLOATING_PILL, false),
            overlayOpacity = prefs.getFloat(KEY_OVERLAY_OPACITY, 0.92f).coerceIn(0.45f, 1.0f),
            overlayCompactMode = prefs.getBoolean(KEY_OVERLAY_COMPACT, false),
            activeVocalPreset = prefs.getString(KEY_ACTIVE_VOCAL_PRESET, null),
            eqEnabled = prefs.getBoolean(KEY_EQ_ENABLED, false),
            eqBand0Db = prefs.getFloat(KEY_EQ_B0, 0f).coerceIn(AudioCaptureConfig.MIN_EQ_DB, AudioCaptureConfig.MAX_EQ_DB),
            eqBand1Db = prefs.getFloat(KEY_EQ_B1, 0f).coerceIn(AudioCaptureConfig.MIN_EQ_DB, AudioCaptureConfig.MAX_EQ_DB),
            eqBand2Db = prefs.getFloat(KEY_EQ_B2, 0f).coerceIn(AudioCaptureConfig.MIN_EQ_DB, AudioCaptureConfig.MAX_EQ_DB),
            eqBand3Db = prefs.getFloat(KEY_EQ_B3, 0f).coerceIn(AudioCaptureConfig.MIN_EQ_DB, AudioCaptureConfig.MAX_EQ_DB),
            eqBand4Db = prefs.getFloat(KEY_EQ_B4, 0f).coerceIn(AudioCaptureConfig.MIN_EQ_DB, AudioCaptureConfig.MAX_EQ_DB),
            eqBand5Db = prefs.getFloat(KEY_EQ_B5, 0f).coerceIn(AudioCaptureConfig.MIN_EQ_DB, AudioCaptureConfig.MAX_EQ_DB),
            eqBand6Db = prefs.getFloat(KEY_EQ_B6, 0f).coerceIn(AudioCaptureConfig.MIN_EQ_DB, AudioCaptureConfig.MAX_EQ_DB),
            noiseMode = noiseMode,
            aiAttenuationLimitDb = prefs.getFloat(KEY_AI_ATTEN_DB, 35.0f)
                .coerceIn(AudioCaptureConfig.MIN_AI_ATTEN_DB, AudioCaptureConfig.MAX_AI_ATTEN_DB),
            aiPostFilterBeta = prefs.getFloat(KEY_AI_PF_BETA, 0.015f)
                .coerceIn(0f, AudioCaptureConfig.MAX_AI_PF_BETA),
            aiWetMix = prefs.getFloat(KEY_AI_WET_MIX, 1.0f).coerceIn(0f, 1f),
            noiseSuppressionEnabled = noiseMode == NoiseSuppressionMode.MANUAL_GATE,
            noiseSuppressionStrength = prefs.getFloat(KEY_NS_STRENGTH, 0.65f).coerceIn(0f, 1f),
            noiseGateThresholdDb = prefs.getFloat(KEY_NS_THRESH_DB, -45f)
                .coerceIn(AudioCaptureConfig.MIN_GATE_DB, AudioCaptureConfig.MAX_GATE_DB),
            highPassFilterEnabled = prefs.getBoolean(KEY_HPF_ENABLED, false),
            noiseSuppressMusic = prefs.getBoolean(KEY_NOISE_SUPPRESS_MUSIC, false),
            freqFilterEnabled = prefs.getBoolean(KEY_FREQ_ENABLED, false),
            freqLowHz = freqLow,
            freqHighHz = freqHigh,
            deEsserEnabled = prefs.getBoolean(KEY_DEESS_ENABLED, false),
            deEsserFreqHz = prefs.getFloat(KEY_DEESS_FREQ, 6500f).coerceIn(3500f, 11000f),
            deEsserThresholdDb = prefs.getFloat(KEY_DEESS_THRESH, -22f).coerceIn(-45f, -5f),
            deEsserAmount = prefs.getFloat(KEY_DEESS_AMT, 0.55f).coerceIn(0f, 1f),
            voiceCompEnabled = prefs.getBoolean(KEY_COMP_ENABLED, false),
            voiceCompAmount = prefs.getFloat(KEY_COMP_AMOUNT, 0.35f).coerceIn(0f, 1f),
            compThresholdDb = prefs.getFloat(KEY_COMP_THRESH, -18f).coerceIn(-42f, 0f),
            compRatio = prefs.getFloat(KEY_COMP_RATIO, 4.0f).coerceIn(1.2f, 12f),
            compAttackMs = prefs.getFloat(KEY_COMP_ATTACK, 8.0f).coerceIn(0.5f, 60f),
            compReleaseMs = prefs.getFloat(KEY_COMP_RELEASE, 120f).coerceIn(20f, 500f),
            compMakeupDb = prefs.getFloat(KEY_COMP_MAKEUP, 3.0f).coerceIn(0f, 18f),
            warmthEnabled = prefs.getBoolean(KEY_WARMTH_ENABLED, false),
            warmthDrive = prefs.getFloat(KEY_WARMTH_DRIVE, 0.35f).coerceIn(0f, 1f),
            warmthTone = prefs.getFloat(KEY_WARMTH_TONE, 0.55f).coerceIn(0f, 1f),
            warmthMix = prefs.getFloat(KEY_WARMTH_MIX, 0.50f).coerceIn(0f, 1f),
            chorusEnabled = prefs.getBoolean(KEY_CHORUS_ENABLED, false),
            chorusRateHz = prefs.getFloat(KEY_CHORUS_RATE, 0.85f).coerceIn(0.1f, 5f),
            chorusDepth = prefs.getFloat(KEY_CHORUS_DEPTH, 0.40f).coerceIn(0f, 1f),
            chorusMix = prefs.getFloat(KEY_CHORUS_MIX, 0.28f).coerceIn(0f, 0.85f),
            delayEnabled = prefs.getBoolean(KEY_DELAY_ENABLED, false),
            delayMode = DelayMode.fromNameOrDefault(prefs.getString(KEY_DELAY_MODE, null)),
            delayTimeMs = prefs.getFloat(KEY_DELAY_TIME, 240f).coerceIn(15f, 1000f),
            delayFeedback = prefs.getFloat(KEY_DELAY_FB, 0.32f).coerceIn(0f, 0.85f),
            delayToneHz = prefs.getFloat(KEY_DELAY_TONE, 4500f).coerceIn(800f, 16000f),
            delayMix = prefs.getFloat(KEY_DELAY_MIX, 0.22f).coerceIn(0f, 0.85f),
            reverbEnabled = prefs.getBoolean(KEY_REVERB_ENABLED, false),
            reverbRoomSize = prefs.getFloat(KEY_REVERB_ROOM, 0.45f).coerceIn(0f, 1f),
            reverbWet = prefs.getFloat(KEY_REVERB_WET, 0.24f).coerceIn(0f, 1f),
            reverbDamping = prefs.getFloat(KEY_REVERB_DAMP, 0.45f).coerceIn(0f, 1f),
            reverbPreDelayMs = prefs.getFloat(KEY_REVERB_PREDELAY, 20f).coerceIn(0f, 120f),
            stereoWidth = prefs.getFloat(KEY_STEREO_WIDTH, 1.0f).coerceIn(0f, 2f),
            limiterCeilingDb = prefs.getFloat(KEY_LIMITER_CEIL_DB, -1.0f)
                .coerceIn(AudioCaptureConfig.MIN_LIMITER_CEILING_DB, AudioCaptureConfig.MAX_LIMITER_CEILING_DB),
            themeMode = AppThemeMode.fromNameOrDefault(prefs.getString(KEY_THEME_MODE, null))
        )
    }

    fun update(transform: (AudioCaptureConfig) -> AudioCaptureConfig): AudioCaptureConfig {
        val next = transform(_config.value)
        _config.value = next
        saveConfig(next)
        return next
    }

    private fun saveConfig(c: AudioCaptureConfig) {
        prefs.edit()
            .putString(KEY_SOURCE, c.audioSource.name)
            .putInt(KEY_SAMPLE_RATE, c.sampleRate)
            .putString(KEY_CHANNEL_MODE, c.channelMode.name)
            .putString(KEY_BIT_DEPTH, c.bitDepth.name)
            .putString(KEY_OP_MODE, c.operationMode.name)
            .putBoolean(KEY_MONITOR_ENABLED, c.monitorEnabled)
            .putBoolean(KEY_MONITOR_VOICE, c.monitorVoiceEnabled)
            .putBoolean(KEY_MONITOR_MUSIC, c.monitorMusicEnabled)
            .putBoolean(KEY_MONITOR_DELAY_EN, c.monitorListenerDelayEnabled)
            .putInt(KEY_MONITOR_DELAY_MS, c.monitorListenerDelayMs)
            .putFloat(KEY_MONITOR_VOLUME, c.monitorVolume)
            .putInt(KEY_MIC_SYNC_MS, c.micSyncOffsetMs)
            .putFloat(KEY_PRE_GAIN_DB, c.preGainDb)
            .putBoolean(KEY_SOFT_LIMITER, c.softLimiterEnabled)
            .putBoolean(KEY_MUTED, c.muted)
            .putBoolean(KEY_VMIC_PASSTHROUGH, c.virtualMicPassthroughEnabled)
            .putBoolean(KEY_FLOATING_PILL, c.floatingPillEnabled)
            .putFloat(KEY_OVERLAY_OPACITY, c.overlayOpacity)
            .putBoolean(KEY_OVERLAY_COMPACT, c.overlayCompactMode)
            .putString(KEY_ACTIVE_VOCAL_PRESET, c.activeVocalPreset)
            .putBoolean(KEY_EQ_ENABLED, c.eqEnabled)
            .putFloat(KEY_EQ_B0, c.eqBand0Db)
            .putFloat(KEY_EQ_B1, c.eqBand1Db)
            .putFloat(KEY_EQ_B2, c.eqBand2Db)
            .putFloat(KEY_EQ_B3, c.eqBand3Db)
            .putFloat(KEY_EQ_B4, c.eqBand4Db)
            .putFloat(KEY_EQ_B5, c.eqBand5Db)
            .putFloat(KEY_EQ_B6, c.eqBand6Db)
            .putString(KEY_NOISE_MODE, c.noiseMode.name)
            .putFloat(KEY_AI_ATTEN_DB, c.aiAttenuationLimitDb)
            .putFloat(KEY_AI_PF_BETA, c.aiPostFilterBeta)
            .putFloat(KEY_AI_WET_MIX, c.aiWetMix)
            .putBoolean(KEY_NS_ENABLED, c.noiseMode == NoiseSuppressionMode.MANUAL_GATE)
            .putFloat(KEY_NS_STRENGTH, c.noiseSuppressionStrength)
            .putFloat(KEY_NS_THRESH_DB, c.noiseGateThresholdDb)
            .putBoolean(KEY_HPF_ENABLED, c.highPassFilterEnabled)
            .putBoolean(KEY_NOISE_SUPPRESS_MUSIC, c.noiseSuppressMusic)
            .putBoolean(KEY_FREQ_ENABLED, c.freqFilterEnabled)
            .putInt(KEY_FREQ_LOW_HZ, c.freqLowHz)
            .putInt(KEY_FREQ_HIGH_HZ, c.freqHighHz)
            .putBoolean(KEY_DEESS_ENABLED, c.deEsserEnabled)
            .putFloat(KEY_DEESS_FREQ, c.deEsserFreqHz)
            .putFloat(KEY_DEESS_THRESH, c.deEsserThresholdDb)
            .putFloat(KEY_DEESS_AMT, c.deEsserAmount)
            .putBoolean(KEY_COMP_ENABLED, c.voiceCompEnabled)
            .putFloat(KEY_COMP_AMOUNT, c.voiceCompAmount)
            .putFloat(KEY_COMP_THRESH, c.compThresholdDb)
            .putFloat(KEY_COMP_RATIO, c.compRatio)
            .putFloat(KEY_COMP_ATTACK, c.compAttackMs)
            .putFloat(KEY_COMP_RELEASE, c.compReleaseMs)
            .putFloat(KEY_COMP_MAKEUP, c.compMakeupDb)
            .putBoolean(KEY_WARMTH_ENABLED, c.warmthEnabled)
            .putFloat(KEY_WARMTH_DRIVE, c.warmthDrive)
            .putFloat(KEY_WARMTH_TONE, c.warmthTone)
            .putFloat(KEY_WARMTH_MIX, c.warmthMix)
            .putBoolean(KEY_CHORUS_ENABLED, c.chorusEnabled)
            .putFloat(KEY_CHORUS_RATE, c.chorusRateHz)
            .putFloat(KEY_CHORUS_DEPTH, c.chorusDepth)
            .putFloat(KEY_CHORUS_MIX, c.chorusMix)
            .putBoolean(KEY_DELAY_ENABLED, c.delayEnabled)
            .putString(KEY_DELAY_MODE, c.delayMode.name)
            .putFloat(KEY_DELAY_TIME, c.delayTimeMs)
            .putFloat(KEY_DELAY_FB, c.delayFeedback)
            .putFloat(KEY_DELAY_TONE, c.delayToneHz)
            .putFloat(KEY_DELAY_MIX, c.delayMix)
            .putBoolean(KEY_REVERB_ENABLED, c.reverbEnabled)
            .putFloat(KEY_REVERB_ROOM, c.reverbRoomSize)
            .putFloat(KEY_REVERB_WET, c.reverbWet)
            .putFloat(KEY_REVERB_DAMP, c.reverbDamping)
            .putFloat(KEY_REVERB_PREDELAY, c.reverbPreDelayMs)
            .putFloat(KEY_STEREO_WIDTH, c.stereoWidth)
            .putFloat(KEY_LIMITER_CEIL_DB, c.limiterCeilingDb)
            .putString(KEY_THEME_MODE, c.themeMode.name)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "hires_mic_settings"
        private const val KEY_SOURCE = "audio_source"
        private const val KEY_SAMPLE_RATE = "sample_rate"
        private const val KEY_CHANNEL_MODE = "channel_mode"
        private const val KEY_BIT_DEPTH = "bit_depth"
        private const val KEY_OP_MODE = "operation_mode"
        private const val KEY_MONITOR_ENABLED = "monitor_enabled"
        private const val KEY_MONITOR_VOICE = "monitor_voice_enabled"
        private const val KEY_MONITOR_MUSIC = "monitor_music_enabled"
        private const val KEY_MONITOR_DELAY_EN = "monitor_listener_delay_enabled"
        private const val KEY_MONITOR_DELAY_MS = "monitor_listener_delay_ms"
        private const val KEY_MONITOR_VOLUME = "monitor_volume"
        private const val KEY_MIC_SYNC_MS = "mic_sync_offset_ms"
        private const val KEY_PRE_GAIN_DB = "pre_gain_db"
        private const val KEY_SOFT_LIMITER = "soft_limiter"
        private const val KEY_MUTED = "muted"
        private const val KEY_VMIC_PASSTHROUGH = "vmic_passthrough"
        private const val KEY_FLOATING_PILL = "floating_pill"
        private const val KEY_OVERLAY_OPACITY = "overlay_opacity"
        private const val KEY_OVERLAY_COMPACT = "overlay_compact"
        private const val KEY_ACTIVE_VOCAL_PRESET = "active_vocal_preset"
        private const val KEY_EQ_ENABLED = "eq_enabled"
        private const val KEY_EQ_B0 = "eq_b0"
        private const val KEY_EQ_B1 = "eq_b1"
        private const val KEY_EQ_B2 = "eq_b2"
        private const val KEY_EQ_B3 = "eq_b3"
        private const val KEY_EQ_B4 = "eq_b4"
        private const val KEY_EQ_B5 = "eq_b5"
        private const val KEY_EQ_B6 = "eq_b6"
        private const val KEY_NOISE_MODE = "noise_mode"
        private const val KEY_AI_ATTEN_DB = "ai_atten_db"
        private const val KEY_AI_PF_BETA = "ai_pf_beta"
        private const val KEY_AI_WET_MIX = "ai_wet_mix"
        private const val KEY_NS_ENABLED = "ns_enabled"
        private const val KEY_NS_STRENGTH = "ns_strength"
        private const val KEY_NS_THRESH_DB = "ns_thresh_db"
        private const val KEY_HPF_ENABLED = "hpf_enabled"
        private const val KEY_NOISE_SUPPRESS_MUSIC = "noise_suppress_music"
        private const val KEY_FREQ_ENABLED = "freq_filter_enabled"
        private const val KEY_FREQ_LOW_HZ = "freq_low_hz"
        private const val KEY_FREQ_HIGH_HZ = "freq_high_hz"
        private const val KEY_DEESS_ENABLED = "deesser_enabled"
        private const val KEY_DEESS_FREQ = "deesser_freq_hz"
        private const val KEY_DEESS_THRESH = "deesser_thresh_db"
        private const val KEY_DEESS_AMT = "deesser_amount"
        private const val KEY_COMP_ENABLED = "voice_comp_enabled"
        private const val KEY_COMP_AMOUNT = "voice_comp_amount"
        private const val KEY_COMP_THRESH = "comp_thresh_db"
        private const val KEY_COMP_RATIO = "comp_ratio"
        private const val KEY_COMP_ATTACK = "comp_attack_ms"
        private const val KEY_COMP_RELEASE = "comp_release_ms"
        private const val KEY_COMP_MAKEUP = "comp_makeup_db"
        private const val KEY_WARMTH_ENABLED = "warmth_enabled"
        private const val KEY_WARMTH_DRIVE = "warmth_drive"
        private const val KEY_WARMTH_TONE = "warmth_tone"
        private const val KEY_WARMTH_MIX = "warmth_mix"
        private const val KEY_CHORUS_ENABLED = "chorus_enabled"
        private const val KEY_CHORUS_RATE = "chorus_rate_hz"
        private const val KEY_CHORUS_DEPTH = "chorus_depth"
        private const val KEY_CHORUS_MIX = "chorus_mix"
        private const val KEY_DELAY_ENABLED = "delay_enabled"
        private const val KEY_DELAY_MODE = "delay_mode"
        private const val KEY_DELAY_TIME = "delay_time_ms"
        private const val KEY_DELAY_FB = "delay_feedback"
        private const val KEY_DELAY_TONE = "delay_tone_hz"
        private const val KEY_DELAY_MIX = "delay_mix"
        private const val KEY_REVERB_ENABLED = "reverb_enabled"
        private const val KEY_REVERB_ROOM = "reverb_room_size"
        private const val KEY_REVERB_WET = "reverb_wet"
        private const val KEY_REVERB_DAMP = "reverb_damping"
        private const val KEY_REVERB_PREDELAY = "reverb_pre_delay_ms"
        private const val KEY_STEREO_WIDTH = "stereo_width"
        private const val KEY_LIMITER_CEIL_DB = "limiter_ceiling_db"
        private const val KEY_THEME_MODE = "app_theme_mode"
    }
}
