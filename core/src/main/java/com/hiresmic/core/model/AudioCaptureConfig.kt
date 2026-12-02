package com.hiresmic.core.model

import android.media.AudioFormat
import android.media.MediaRecorder
import kotlin.math.log10
import kotlin.math.max

enum class AudioSourcePreset(
    val displayName: String,
    val subtitle: String,
    val androidSource: Int
) {
    CAMCORDER(
        displayName = "Camcorder",
        subtitle = "Balanced wide-range studio microphone",
        androidSource = MediaRecorder.AudioSource.CAMCORDER
    ),
    UNPROCESSED(
        displayName = "Unprocessed",
        subtitle = "Raw flat signal · boost input gain",
        androidSource = MediaRecorder.AudioSource.UNPROCESSED
    ),
    VOICE_RECOGNITION(
        displayName = "Clean Voice",
        subtitle = "Direct vocal path without auto-gain",
        androidSource = MediaRecorder.AudioSource.VOICE_RECOGNITION
    ),
    MIC(
        displayName = "Standard Mic",
        subtitle = "Default hardware microphone input",
        androidSource = MediaRecorder.AudioSource.MIC
    ),
    VOICE_COMMUNICATION(
        displayName = "Communication",
        subtitle = "Tuned for voice chat & calls",
        androidSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION
    ),
    VOICE_CALL(
        displayName = "Telephony",
        subtitle = "Direct call uplink audio path",
        androidSource = MediaRecorder.AudioSource.VOICE_CALL
    ),
    DEFAULT(
        displayName = "System Default",
        subtitle = "Automatic system audio routing",
        androidSource = MediaRecorder.AudioSource.DEFAULT
    );

    companion object {
        fun fromNameOrDefault(name: String?): AudioSourcePreset {
            return entries.firstOrNull { it.name == name } ?: CAMCORDER
        }
    }
}

enum class ChannelMode(
    val displayName: String,
    val channelCount: Int,
    val inChannelMask: Int,
    val outChannelMask: Int
) {
    STEREO(
        displayName = "Stereo",
        channelCount = 2,
        inChannelMask = AudioFormat.CHANNEL_IN_STEREO,
        outChannelMask = AudioFormat.CHANNEL_OUT_STEREO
    ),
    MONO(
        displayName = "Mono",
        channelCount = 1,
        inChannelMask = AudioFormat.CHANNEL_IN_MONO,
        outChannelMask = AudioFormat.CHANNEL_OUT_MONO
    );

    companion object {
        fun fromNameOrDefault(name: String?): ChannelMode {
            return entries.firstOrNull { it.name == name } ?: STEREO
        }
    }
}

enum class BitDepth(
    val displayName: String,
    val shortLabel: String,
    val bitsPerSample: Int,
    val bytesPerSample: Int,
    val audioFormatEncoding: Int
) {
    PCM_16(
        displayName = "16-bit PCM",
        shortLabel = "16-bit",
        bitsPerSample = 16,
        bytesPerSample = 2,
        audioFormatEncoding = AudioFormat.ENCODING_PCM_16BIT
    ),
    PCM_FLOAT(
        displayName = "Float PCM (32-bit)",
        shortLabel = "32f",
        bitsPerSample = 32,
        bytesPerSample = 4,
        audioFormatEncoding = AudioFormat.ENCODING_PCM_FLOAT
    );

    companion object {
        fun fromNameOrDefault(name: String?): BitDepth {
            return entries.firstOrNull { it.name == name } ?: PCM_16
        }
    }
}

enum class CaptureOperationMode(val displayName: String) {
    RECORD_WAV("Record WAV"),
    PASSTHROUGH_ONLY("Passthrough Only");

    companion object {
        fun fromNameOrDefault(name: String?): CaptureOperationMode {
            return entries.firstOrNull { it.name == name } ?: RECORD_WAV
        }
    }
}

object SampleRates {
    val ALL: List<Int> = listOf(
        8000,
        11025,
        16000,
        22050,
        44100,
        48000,
        88200,
        96000,
        172000,
        192000
    )

    const val DEFAULT: Int = 192000

    fun formatLabel(rateHz: Int): String {
        return if (rateHz % 1000 == 0) {
            "${rateHz / 1000} kHz"
        } else {
            String.format(java.util.Locale.US, "%.3f kHz", rateHz / 1000.0)
                .trimEnd('0')
                .trimEnd('.')
        }
    }

    /**
     * Ordered fallback list starting with the requested rate, then stepping down through
     * standard hardware-supported rates so AudioRecord always opens cleanly.
     */
    fun fallbackSequence(requestedRate: Int): List<Int> {
        val result = LinkedHashSet<Int>()
        result.add(requestedRate)
        ALL.asReversed().filter { it < requestedRate }.forEach { result.add(it) }
        listOf(96000, 48000, 44100, 16000, 8000).forEach { result.add(it) }
        return result.toList()
    }
}

enum class EqPreset(
    val displayName: String,
    val bandsDb: List<Float>
) {
    FLAT("Flat", listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f)),
    POP_VOCAL("Pop Vocal", listOf(-2.0f, -1.0f, -1.5f, 1.0f, 3.0f, 3.5f, 2.5f)),
    RNB_WARM("R&B Warm", listOf(2.5f, 3.0f, 1.0f, -0.5f, 1.5f, 2.0f, 1.5f)),
    CRISP_STUDIO("Crisp", listOf(-2.5f, -1.5f, 0.0f, 1.5f, 3.5f, 4.5f, 3.5f)),
    BROADCAST("Broadcast", listOf(2.5f, 1.0f, -2.0f, 1.0f, 3.0f, 3.5f, 2.0f)),
    AIR_PRESENCE("Airy", listOf(-1.5f, -1.0f, 0.0f, 1.0f, 2.5f, 4.0f, 5.5f)),
    RADIO_CUT("Radio", listOf(-8.0f, -5.0f, -1.5f, 4.0f, 3.5f, -2.0f, -6.0f));
}

enum class DelayMode(
    val wireValue: Int,
    val displayName: String
) {
    STEREO(0, "Stereo"),
    PING_PONG(1, "Ping-Pong"),
    SLAPBACK(2, "Slapback");

    companion object {
        fun fromNameOrDefault(name: String?): DelayMode {
            return entries.firstOrNull { it.name == name } ?: STEREO
        }
    }
}

enum class DelayPreset(
    val displayName: String,
    val mode: DelayMode,
    val timeMs: Float,
    val feedback: Float,
    val toneHz: Float,
    val mix: Float
) {
    SLAPBACK("Slapback", DelayMode.SLAPBACK, 95f, 0.15f, 5500f, 0.22f),
    POP_EIGHTH("Pop 1/8", DelayMode.STEREO, 240f, 0.30f, 4800f, 0.20f),
    BALLAD_PP("Ping-Pong", DelayMode.PING_PONG, 380f, 0.42f, 3600f, 0.26f),
    DUB_ECHO("Dub Echo", DelayMode.PING_PONG, 520f, 0.58f, 2600f, 0.32f);
}

enum class AppThemeMode(val displayName: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    AMOLED("Dark");

    companion object {
        fun fromNameOrDefault(name: String?): AppThemeMode {
            return entries.firstOrNull { it.name == name } ?: AMOLED
        }
    }
}

enum class FreqRangePreset(
    val displayName: String,
    val filterEnabled: Boolean,
    val lowHz: Int,
    val highHz: Int
) {
    ORIGINAL("Full Range (Off)", false, 20, 20000),
    WIDE_VOICE("Wide Vocal · 100–8000 Hz", true, 100, 8000),
    NARROW_VOICE("Focused Voice · 300–3400 Hz", true, 300, 3400),
    BROADCAST("Broadcast · 80–12000 Hz", true, 80, 12000),
    CUSTOM("Custom Range", true, 100, 8000);

    companion object {
        fun matchingPreset(enabled: Boolean, lowHz: Int, highHz: Int): FreqRangePreset {
            if (!enabled) return ORIGINAL
            return when {
                lowHz == 100 && highHz == 8000 -> WIDE_VOICE
                lowHz == 300 && highHz == 3400 -> NARROW_VOICE
                lowHz == 80 && highHz == 12000 -> BROADCAST
                else -> CUSTOM
            }
        }
    }
}

enum class ReverbPreset(
    val displayName: String,
    val roomSize: Float,
    val wet: Float,
    val damping: Float,
    val preDelayMs: Float
) {
    BOOTH("Booth", 0.22f, 0.12f, 0.65f, 8f),
    ROOM("Room", 0.34f, 0.18f, 0.55f, 15f),
    STUDIO("Studio", 0.48f, 0.24f, 0.45f, 22f),
    VOCAL_PLATE("Plate", 0.65f, 0.30f, 0.32f, 32f),
    HALL("Hall", 0.84f, 0.38f, 0.35f, 48f);
}

enum class VocalChainPreset(val displayName: String) {
    CLEAN_STUDIO("Clean Vocal"),
    POP_LEAD("Pop Lead"),
    RNB_SILK("Velvet R&B"),
    LIVE_KARAOKE("Stage Live"),
    RADIO_PODCAST("Broadcast"),
    BYPASS_ALL("Bypass All");
}

enum class NoiseSuppressionMode(
    val wireValue: Int,
    val displayName: String,
    val shortLabel: String
) {
    OFF(0, "Off", "Off"),
    SINGING_VOCAL(3, "Vocal Safe", "Vocal"),
    DEEPFILTER_AI(2, "Neural Denoise", "Neural"),
    MANUAL_GATE(1, "Noise Gate", "Gate");

    companion object {
        fun fromNameOrDefault(name: String?): NoiseSuppressionMode {
            return entries.firstOrNull { it.name == name } ?: OFF
        }
    }
}

data class AudioCaptureConfig(
    val audioSource: AudioSourcePreset = AudioSourcePreset.CAMCORDER,
    val sampleRate: Int = SampleRates.DEFAULT,
    val channelMode: ChannelMode = ChannelMode.STEREO,
    val bitDepth: BitDepth = BitDepth.PCM_16,
    val operationMode: CaptureOperationMode = CaptureOperationMode.RECORD_WAV,
    val monitorEnabled: Boolean = true,
    val monitorVoiceEnabled: Boolean = true,
    val monitorMusicEnabled: Boolean = false,
    val monitorListenerDelayEnabled: Boolean = false,
    val monitorListenerDelayMs: Int = 80,
    val monitorVolume: Float = 0.85f,
    val micSyncOffsetMs: Int = 0,
    val preGainDb: Float = 0.0f,
    val softLimiterEnabled: Boolean = true,
    val muted: Boolean = false,
    val virtualMicPassthroughEnabled: Boolean = true,
    val floatingPillEnabled: Boolean = false,
    val overlayOpacity: Float = 0.92f,
    val overlayCompactMode: Boolean = false,
    val activeVocalPreset: String? = null,
    // 7-Band BandLab Studio EQ (60, 160, 400, 1k, 3k, 6k, 12k Hz), -12..+12 dB
    val eqEnabled: Boolean = false,
    val eqBand0Db: Float = 0.0f,
    val eqBand1Db: Float = 0.0f,
    val eqBand2Db: Float = 0.0f,
    val eqBand3Db: Float = 0.0f,
    val eqBand4Db: Float = 0.0f,
    val eqBand5Db: Float = 0.0f,
    val eqBand6Db: Float = 0.0f,
    // Noise Suppression (Off / Singing Safe / DeepFilterNet 3 AI / Manual Gate)
    val noiseMode: NoiseSuppressionMode = NoiseSuppressionMode.OFF,
    val aiAttenuationLimitDb: Float = 35.0f,
    val aiPostFilterBeta: Float = 0.015f,
    val aiWetMix: Float = 1.0f,
    val noiseSuppressionEnabled: Boolean = false,
    val noiseSuppressionStrength: Float = 0.65f,
    val noiseGateThresholdDb: Float = -45.0f,
    val highPassFilterEnabled: Boolean = false,
    val noiseSuppressMusic: Boolean = false,
    // Audio frequency range filter (20..20000 Hz)
    val freqFilterEnabled: Boolean = false,
    val freqLowHz: Int = 100,
    val freqHighHz: Int = 8000,
    // BandLab Studio FX Rack Plugins
    val deEsserEnabled: Boolean = false,
    val deEsserFreqHz: Float = 6500.0f,
    val deEsserThresholdDb: Float = -22.0f,
    val deEsserAmount: Float = 0.55f,
    val voiceCompEnabled: Boolean = false,
    val voiceCompAmount: Float = 0.35f,
    val compThresholdDb: Float = -18.0f,
    val compRatio: Float = 4.0f,
    val compAttackMs: Float = 8.0f,
    val compReleaseMs: Float = 120.0f,
    val compMakeupDb: Float = 3.0f,
    val warmthEnabled: Boolean = false,
    val warmthDrive: Float = 0.35f,
    val warmthTone: Float = 0.55f,
    val warmthMix: Float = 0.50f,
    val chorusEnabled: Boolean = false,
    val chorusRateHz: Float = 0.85f,
    val chorusDepth: Float = 0.40f,
    val chorusMix: Float = 0.28f,
    val delayEnabled: Boolean = false,
    val delayMode: DelayMode = DelayMode.STEREO,
    val delayTimeMs: Float = 240.0f,
    val delayFeedback: Float = 0.32f,
    val delayToneHz: Float = 4500.0f,
    val delayMix: Float = 0.22f,
    val reverbEnabled: Boolean = false,
    val reverbRoomSize: Float = 0.45f,
    val reverbWet: Float = 0.24f,
    val reverbDamping: Float = 0.45f,
    val reverbPreDelayMs: Float = 20.0f,
    val stereoWidth: Float = 1.0f,
    val limiterCeilingDb: Float = -1.0f,
    val themeMode: AppThemeMode = AppThemeMode.AMOLED
) {
    val eqBandsDb: FloatArray
        get() = floatArrayOf(eqBand0Db, eqBand1Db, eqBand2Db, eqBand3Db, eqBand4Db, eqBand5Db, eqBand6Db)

    val activeFxCount: Int
        get() = listOf(
            eqEnabled,
            deEsserEnabled,
            voiceCompEnabled,
            warmthEnabled,
            chorusEnabled,
            delayEnabled,
            reverbEnabled,
            softLimiterEnabled
        ).count { it }

    companion object {
        const val MIN_GAIN_DB: Float = -12.0f
        const val MAX_GAIN_DB: Float = 30.0f
        const val MIN_EQ_DB: Float = -12.0f
        const val MAX_EQ_DB: Float = 12.0f
        const val MIN_GATE_DB: Float = -70.0f
        const val MAX_GATE_DB: Float = -15.0f
        const val MIN_AI_ATTEN_DB: Float = 6.0f
        const val MAX_AI_ATTEN_DB: Float = 100.0f
        const val MAX_AI_PF_BETA: Float = 0.05f
        const val MIN_FREQ_LOW_HZ: Int = 20
        const val MAX_FREQ_LOW_HZ: Int = 4000
        const val MIN_FREQ_HIGH_HZ: Int = 500
        const val MAX_FREQ_HIGH_HZ: Int = 20000
        const val MIN_LIMITER_CEILING_DB: Float = -6.0f
        const val MAX_LIMITER_CEILING_DB: Float = -0.5f
        const val MIN_SYNC_OFFSET_MS: Int = -150
        const val MAX_SYNC_OFFSET_MS: Int = 150
        const val MAX_LISTENER_DELAY_MS: Int = 500
        val EQ_LABELS: List<String> = listOf("60 Hz", "160 Hz", "400 Hz", "1 kHz", "3 kHz", "6 kHz", "12 kHz")
        val EQ_ROLES: List<String> = listOf(
            "Sub Bass", "Warmth / Chest", "Boxiness", "Body / Mids", "Presence", "Clarity", "Air / Sparkle"
        )
    }
}

data class ActiveAudioFormat(
    val source: AudioSourcePreset,
    val captureSampleRate: Int,
    val monitorSampleRate: Int,
    val channelMode: ChannelMode,
    val bitDepth: BitDepth,
    val chunkFrames: Int = 256,
    val fallbackNotice: String? = null
) {
    val bytesPerFrame: Int get() = channelMode.channelCount * bitDepth.bytesPerSample
    val bytesPerSecond: Long get() = captureSampleRate.toLong() * bytesPerFrame.toLong()
}

data class AudioMeterSnapshot(
    val peakLeft: Float = 0f,
    val peakRight: Float = 0f,
    val rmsLeft: Float = 0f,
    val rmsRight: Float = 0f,
    val clipped: Boolean = false,
    val gateReductionDb: Float = 0f,
    val aiSnrDb: Float = 0f,
    val compGrDb: Float = 0f
) {
    val peakLeftDb: Float get() = linearToDb(peakLeft)
    val peakRightDb: Float get() = linearToDb(peakRight)
    val rmsLeftDb: Float get() = linearToDb(rmsLeft)
    val rmsRightDb: Float get() = linearToDb(rmsRight)

    companion object {
        const val FLOOR_DB: Float = -60f

        fun linearToDb(linear: Float): Float {
            if (linear <= 1e-6f) return FLOOR_DB
            return max(FLOOR_DB, 20f * log10(linear))
        }
    }
}
