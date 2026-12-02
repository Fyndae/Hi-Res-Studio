package com.hiresmic.ui

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hiresmic.HiResMicApp
import com.hiresmic.audio.AudioEngineService
import com.hiresmic.audio.AudioEngineState
import com.hiresmic.audio.MusicStreamState
import com.hiresmic.audio.StreamSourceMode
import com.hiresmic.audio.YouTubeCaptureState
import com.hiresmic.audio.YouTubeMixMode
import com.hiresmic.core.ipc.VirtualMicClient
import com.hiresmic.core.ipc.VirtualMicProtocol
import com.hiresmic.core.model.AppThemeMode
import com.hiresmic.core.model.AudioCaptureConfig
import com.hiresmic.core.model.AudioSourcePreset
import com.hiresmic.core.model.BitDepth
import com.hiresmic.core.model.CaptureOperationMode
import com.hiresmic.core.model.ChannelMode
import com.hiresmic.core.model.DelayMode
import com.hiresmic.core.model.DelayPreset
import com.hiresmic.core.model.EqPreset
import com.hiresmic.core.model.FreqRangePreset
import com.hiresmic.core.model.NoiseSuppressionMode
import com.hiresmic.core.model.ReverbPreset
import com.hiresmic.core.model.VocalChainPreset
import com.hiresmic.data.RecordingItem
import com.hiresmic.data.TargetAppInfo
import com.hiresmic.ipc.VirtualMicServerState
import com.hiresmic.overlay.FloatingOverlayService
import com.hiresmic.xposed.ModuleStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SocketLoopbackState(
    val isRunning: Boolean = false,
    val summary: String? = null,
    val succeeded: Boolean = false
)

data class ScopeUiState(
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val hasRoot: Boolean? = null,
    val apps: List<TargetAppInfo> = emptyList(),
    val searchQuery: String = "",
    val onlyMicApps: Boolean = true,
    val showSystemApps: Boolean = false,
    val statusMessage: String? = null,
    val statusIsError: Boolean = false
) {
    val enabledCount: Int get() = apps.count { it.enabled }

    val filteredApps: List<TargetAppInfo>
        get() {
            val q = searchQuery.trim().lowercase()
            return apps.filter { app ->
                val matchesSystem = showSystemApps || !app.isSystemApp || app.enabled
                val matchesMic = !onlyMicApps || app.requestsMicPermission || app.enabled
                val matchesQuery = q.isEmpty() ||
                    app.label.lowercase().contains(q) ||
                    app.packageName.lowercase().contains(q)
                matchesSystem && matchesMic && matchesQuery
            }
        }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as HiResMicApp
    private val settingsRepo = app.settingsRepository
    private val recordingsRepo = app.recordingsRepository
    private val scopeRepo = app.scopeRepository
    private val engine = app.audioEngine
    private val vmicServer = app.virtualMicServer

    val config: StateFlow<AudioCaptureConfig> = settingsRepo.config
    val engineState: StateFlow<AudioEngineState> = engine.state
    val virtualMicState: StateFlow<VirtualMicServerState> = vmicServer.state
    val musicState: StateFlow<MusicStreamState> = engine.musicMixer.state
    val youtubeState: StateFlow<YouTubeCaptureState> = engine.youtubeCapturer.state

    private val _recordings = MutableStateFlow<List<RecordingItem>>(emptyList())
    val recordings: StateFlow<List<RecordingItem>> = _recordings.asStateFlow()

    private val _recordingsError = MutableStateFlow<String?>(null)
    val recordingsError: StateFlow<String?> = _recordingsError.asStateFlow()

    private val _loopbackState = MutableStateFlow(SocketLoopbackState())
    val loopbackState: StateFlow<SocketLoopbackState> = _loopbackState.asStateFlow()

    private val _scopeState = MutableStateFlow(ScopeUiState())
    val scopeState: StateFlow<ScopeUiState> = _scopeState.asStateFlow()

    val isXposedModuleActive: Boolean = ModuleStatus.isActive()
    val isUnprocessedSupported: Boolean = runCatching {
        app.getSystemService(AudioManager::class.java)
            ?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
    }.getOrDefault(false)

    private var loopbackJob: Job? = null

    init {
        refreshRecordings()
        loadTargetApps()
        viewModelScope.launch {
            engine.state
                .map { it.lastCompletedRecordingName }
                .distinctUntilChanged()
                .collect { name ->
                    if (name != null) {
                        refreshRecordings()
                    }
                }
        }
    }

    fun startEngine() {
        AudioEngineService.start(app)
    }

    /** Studio 1-tap Voice Recording: starts engine directly in RECORD_WAV mode, or stops & saves WAV cleanly. */
    fun toggleVoiceRecording() {
        if (!engine.state.value.isRunning) {
            setOperationMode(CaptureOperationMode.RECORD_WAV)
            AudioEngineService.start(app)
        } else if (engine.state.value.isRecording) {
            engine.stopRecordingWhileRunning()
            AudioEngineService.stop(app)
        } else {
            engine.startRecordingWhileRunning()
        }
    }

    /** Virtual tab 1-tap Broadcast: starts/stops engine cleanly in PASSTHROUGH_ONLY mode without creating stray WAVs. */
    fun toggleVirtualStream() {
        if (engine.state.value.isRunning) {
            engine.youtubeCapturer.stop()
            engine.musicMixer.stop()
            AudioEngineService.stop(app)
        } else {
            setOperationMode(CaptureOperationMode.PASSTHROUGH_ONLY)
            AudioEngineService.start(app)
        }
    }

    private fun syncVirtualMicMute() {
        val micMuted = config.value.muted &&
            engine.musicMixer.state.value.mode == StreamSourceMode.MIC_ONLY &&
            !engine.youtubeCapturer.isCapturingActive
        vmicServer.setMuted(micMuted)
    }

    fun startYouTubeCapture(resultCode: Int, data: Intent) {
        AudioEngineService.startYouTubeCapture(app, resultCode, data)
    }

    fun stopYouTubeCapture() {
        AudioEngineService.stopYouTubeCapture(app)
        syncVirtualMicMute()
    }

    fun onYouTubeCaptureCancelled() {
        engine.youtubeCapturer.reportError("Screen/audio capture permission was cancelled.")
    }

    fun setYouTubeMixMode(mode: YouTubeMixMode) = engine.youtubeCapturer.setMixMode(mode)
    fun setYouTubeVolume(vol: Float) = engine.youtubeCapturer.setYouTubeVolume(vol)
    fun setYouTubeAutoDuck(enabled: Boolean) = engine.youtubeCapturer.setAutoDuck(enabled)

    fun setStreamSourceMode(mode: StreamSourceMode) {
        engine.musicMixer.setStreamMode(mode)
        syncVirtualMicMute()
    }
    fun addMusicTracks(uris: List<Uri>) = engine.musicMixer.addTracks(uris)
    fun removeMusicTrack(index: Int) = engine.musicMixer.removeTrack(index)
    fun clearMusicTracks() = engine.musicMixer.clearTracks()
    fun playMusicTrack(index: Int) {
        engine.musicMixer.playTrack(index)
        syncVirtualMicMute()
        if (!engine.state.value.isRunning) {
            setOperationMode(CaptureOperationMode.PASSTHROUGH_ONLY)
            AudioEngineService.start(app)
        }
    }
    fun toggleMusicPlayPause() {
        val wasPlaying = engine.musicMixer.state.value.isPlaying
        engine.musicMixer.togglePlayPause()
        syncVirtualMicMute()
        if (!wasPlaying && engine.musicMixer.state.value.isPlaying && !engine.state.value.isRunning) {
            setOperationMode(CaptureOperationMode.PASSTHROUGH_ONLY)
            AudioEngineService.start(app)
        }
    }
    fun nextMusicTrack() = engine.musicMixer.nextTrack()
    fun prevMusicTrack() = engine.musicMixer.prevTrack()
    fun seekMusicTo(ms: Long) = engine.musicMixer.seekToMs(ms)
    fun stopMusic() = engine.musicMixer.stop()
    fun cycleMusicLoopMode() = engine.musicMixer.cycleLoopMode()
    fun setMusicShuffle(enabled: Boolean) = engine.musicMixer.setShuffle(enabled)
    fun setMusicAutoDuck(enabled: Boolean) = engine.musicMixer.setAutoDuck(enabled)
    fun setMusicPlaybackSpeed(speed: Float) = engine.musicMixer.setPlaybackSpeed(speed)
    fun setMicMixVolume(vol: Float) = engine.musicMixer.setMicVolume(vol)
    fun setMusicMixVolume(vol: Float) = engine.musicMixer.setMusicVolume(vol)

    fun stopEngine() {
        AudioEngineService.stop(app)
    }

    fun setOperationMode(mode: CaptureOperationMode) {
        settingsRepo.update { it.copy(operationMode = mode) }
        if (engine.state.value.isRunning) {
            if (mode == CaptureOperationMode.RECORD_WAV && !engine.state.value.isRecording) {
                engine.startRecordingWhileRunning()
            } else if (mode == CaptureOperationMode.PASSTHROUGH_ONLY && engine.state.value.isRecording) {
                engine.stopRecordingWhileRunning()
            }
        }
    }

    fun setAudioSource(source: AudioSourcePreset) {
        settingsRepo.update { it.copy(audioSource = source) }
        restartIfRunning()
    }

    fun setSampleRate(rateHz: Int) {
        settingsRepo.update { it.copy(sampleRate = rateHz) }
        restartIfRunning()
    }

    fun setChannelMode(mode: ChannelMode) {
        settingsRepo.update { it.copy(channelMode = mode) }
        restartIfRunning()
    }

    fun setBitDepth(bitDepth: BitDepth) {
        settingsRepo.update { it.copy(bitDepth = bitDepth) }
        restartIfRunning()
    }

    fun setPreGainDb(gainDb: Float) {
        val clamped = gainDb.coerceIn(AudioCaptureConfig.MIN_GAIN_DB, AudioCaptureConfig.MAX_GAIN_DB)
        settingsRepo.update { it.copy(preGainDb = clamped) }
        engine.setPreGainDb(clamped)
    }

    // ---- Dual-Source Monitor, Listener Delay Preview & Mic-Music Sync ----

    fun setMonitorEnabled(enabled: Boolean) {
        settingsRepo.update { it.copy(monitorEnabled = enabled) }
        engine.setMonitorEnabled(enabled)
    }

    fun setMonitorVoiceEnabled(enabled: Boolean) {
        settingsRepo.update { it.copy(monitorVoiceEnabled = enabled) }
        engine.setMonitorVoiceEnabled(enabled)
    }

    fun setMonitorMusicEnabled(enabled: Boolean) {
        settingsRepo.update { it.copy(monitorMusicEnabled = enabled) }
        engine.setMonitorMusicEnabled(enabled)
    }

    fun setMonitorListenerDelayEnabled(enabled: Boolean) {
        val next = settingsRepo.update { it.copy(monitorListenerDelayEnabled = enabled) }
        engine.setMonitorListenerDelay(next.monitorListenerDelayEnabled, next.monitorListenerDelayMs)
    }

    fun setMonitorListenerDelayMs(delayMs: Int) {
        val clamped = delayMs.coerceIn(0, AudioCaptureConfig.MAX_LISTENER_DELAY_MS)
        val next = settingsRepo.update { it.copy(monitorListenerDelayMs = clamped) }
        engine.setMonitorListenerDelay(next.monitorListenerDelayEnabled, next.monitorListenerDelayMs)
    }

    fun setMonitorVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        settingsRepo.update { it.copy(monitorVolume = clamped) }
        engine.setMonitorVolume(clamped)
    }

    fun setMicSyncOffsetMs(offsetMs: Int) {
        val clamped = offsetMs.coerceIn(
            AudioCaptureConfig.MIN_SYNC_OFFSET_MS,
            AudioCaptureConfig.MAX_SYNC_OFFSET_MS
        )
        settingsRepo.update { it.copy(micSyncOffsetMs = clamped) }
        engine.setMicSyncOffsetMs(clamped)
    }

    // ---- BandLab Studio FX Rack ----

    fun setSoftLimiterEnabled(enabled: Boolean) {
        val next = settingsRepo.update { it.copy(softLimiterEnabled = enabled) }
        engine.setSoftLimiterEnabled(enabled)
        engine.setDynamics(
            softClipEnabled = next.softLimiterEnabled,
            limiterCeilingDb = next.limiterCeilingDb,
            compEnabled = next.voiceCompEnabled,
            compAmount = next.voiceCompAmount
        )
    }

    fun setLimiterCeilingDb(ceilingDb: Float) {
        val clamped = ceilingDb.coerceIn(
            AudioCaptureConfig.MIN_LIMITER_CEILING_DB,
            AudioCaptureConfig.MAX_LIMITER_CEILING_DB
        )
        val next = settingsRepo.update { it.copy(limiterCeilingDb = clamped) }
        engine.setDynamics(next.softLimiterEnabled, next.limiterCeilingDb, next.voiceCompEnabled, next.voiceCompAmount)
    }

    fun setVoiceCompEnabled(enabled: Boolean) {
        val next = settingsRepo.update { it.copy(voiceCompEnabled = enabled) }
        syncProComp(next)
    }

    fun setCompThresholdDb(db: Float) {
        val next = settingsRepo.update { it.copy(compThresholdDb = db.coerceIn(-42f, 0f)) }
        syncProComp(next)
    }

    fun setCompRatio(ratio: Float) {
        val next = settingsRepo.update { it.copy(compRatio = ratio.coerceIn(1.2f, 12f)) }
        syncProComp(next)
    }

    fun setCompAttackMs(ms: Float) {
        val next = settingsRepo.update { it.copy(compAttackMs = ms.coerceIn(0.5f, 60f)) }
        syncProComp(next)
    }

    fun setCompReleaseMs(ms: Float) {
        val next = settingsRepo.update { it.copy(compReleaseMs = ms.coerceIn(20f, 500f)) }
        syncProComp(next)
    }

    fun setCompMakeupDb(db: Float) {
        val next = settingsRepo.update { it.copy(compMakeupDb = db.coerceIn(0f, 18f)) }
        syncProComp(next)
    }

    private fun syncProComp(c: AudioCaptureConfig) {
        engine.setCompressorPro(
            enabled = c.voiceCompEnabled,
            thresholdDb = c.compThresholdDb,
            ratio = c.compRatio,
            attackMs = c.compAttackMs,
            releaseMs = c.compReleaseMs,
            makeupDb = c.compMakeupDb
        )
    }

    fun setDeEsserEnabled(enabled: Boolean) {
        val next = settingsRepo.update { it.copy(deEsserEnabled = enabled) }
        syncDeEsser(next)
    }

    fun setDeEsserFreqHz(hz: Float) {
        val next = settingsRepo.update { it.copy(deEsserFreqHz = hz.coerceIn(3500f, 11000f)) }
        syncDeEsser(next)
    }

    fun setDeEsserThresholdDb(db: Float) {
        val next = settingsRepo.update { it.copy(deEsserThresholdDb = db.coerceIn(-45f, -5f)) }
        syncDeEsser(next)
    }

    fun setDeEsserAmount(amt: Float) {
        val next = settingsRepo.update { it.copy(deEsserAmount = amt.coerceIn(0f, 1f)) }
        syncDeEsser(next)
    }

    private fun syncDeEsser(c: AudioCaptureConfig) {
        engine.setDeEsser(c.deEsserEnabled, c.deEsserFreqHz, c.deEsserThresholdDb, c.deEsserAmount)
    }

    fun setWarmthEnabled(enabled: Boolean) {
        val next = settingsRepo.update { it.copy(warmthEnabled = enabled) }
        syncWarmth(next)
    }

    fun setWarmthDrive(drive: Float) {
        val next = settingsRepo.update { it.copy(warmthDrive = drive.coerceIn(0f, 1f)) }
        syncWarmth(next)
    }

    fun setWarmthTone(tone: Float) {
        val next = settingsRepo.update { it.copy(warmthTone = tone.coerceIn(0f, 1f)) }
        syncWarmth(next)
    }

    fun setWarmthMix(mix: Float) {
        val next = settingsRepo.update { it.copy(warmthMix = mix.coerceIn(0f, 1f)) }
        syncWarmth(next)
    }

    private fun syncWarmth(c: AudioCaptureConfig) {
        engine.setWarmth(c.warmthEnabled, c.warmthDrive, c.warmthTone, c.warmthMix)
    }

    fun setChorusEnabled(enabled: Boolean) {
        val next = settingsRepo.update { it.copy(chorusEnabled = enabled) }
        syncChorus(next)
    }

    fun setChorusRateHz(rateHz: Float) {
        val next = settingsRepo.update { it.copy(chorusRateHz = rateHz.coerceIn(0.1f, 5f)) }
        syncChorus(next)
    }

    fun setChorusDepth(depth: Float) {
        val next = settingsRepo.update { it.copy(chorusDepth = depth.coerceIn(0f, 1f)) }
        syncChorus(next)
    }

    fun setChorusMix(mix: Float) {
        val next = settingsRepo.update { it.copy(chorusMix = mix.coerceIn(0f, 0.85f)) }
        syncChorus(next)
    }

    private fun syncChorus(c: AudioCaptureConfig) {
        engine.setChorus(c.chorusEnabled, c.chorusRateHz, c.chorusDepth, c.chorusMix)
    }

    fun setDelayEnabled(enabled: Boolean) {
        val next = settingsRepo.update { it.copy(delayEnabled = enabled) }
        syncDelay(next)
    }

    fun setDelayMode(mode: DelayMode) {
        val next = settingsRepo.update { it.copy(delayMode = mode, delayEnabled = true) }
        syncDelay(next)
    }

    fun applyDelayPreset(preset: DelayPreset) {
        val next = settingsRepo.update {
            it.copy(
                delayEnabled = true,
                delayMode = preset.mode,
                delayTimeMs = preset.timeMs,
                delayFeedback = preset.feedback,
                delayToneHz = preset.toneHz,
                delayMix = preset.mix
            )
        }
        syncDelay(next)
    }

    fun setDelayTimeMs(ms: Float) {
        val next = settingsRepo.update { it.copy(delayTimeMs = ms.coerceIn(15f, 1000f)) }
        syncDelay(next)
    }

    fun setDelayFeedback(fb: Float) {
        val next = settingsRepo.update { it.copy(delayFeedback = fb.coerceIn(0f, 0.85f)) }
        syncDelay(next)
    }

    fun setDelayToneHz(hz: Float) {
        val next = settingsRepo.update { it.copy(delayToneHz = hz.coerceIn(800f, 16000f)) }
        syncDelay(next)
    }

    fun setDelayMix(mix: Float) {
        val next = settingsRepo.update { it.copy(delayMix = mix.coerceIn(0f, 0.85f)) }
        syncDelay(next)
    }

    private fun syncDelay(c: AudioCaptureConfig) {
        engine.setDelay(c.delayEnabled, c.delayMode, c.delayTimeMs, c.delayFeedback, c.delayToneHz, c.delayMix)
    }

    fun setStereoWidth(width: Float) {
        val w = width.coerceIn(0f, 2f)
        settingsRepo.update { it.copy(stereoWidth = w) }
        engine.setStereoWidth(w)
    }

    fun setFreqFilterEnabled(enabled: Boolean) {
        val next = settingsRepo.update { it.copy(freqFilterEnabled = enabled) }
        engine.setFreqRange(next.freqFilterEnabled, next.freqLowHz, next.freqHighHz)
    }

    fun applyFreqPreset(preset: FreqRangePreset) {
        val next = settingsRepo.update {
            if (preset == FreqRangePreset.CUSTOM) {
                it.copy(freqFilterEnabled = true)
            } else {
                it.copy(
                    freqFilterEnabled = preset.filterEnabled,
                    freqLowHz = preset.lowHz,
                    freqHighHz = preset.highHz
                )
            }
        }
        engine.setFreqRange(next.freqFilterEnabled, next.freqLowHz, next.freqHighHz)
    }

    fun setFreqRange(lowHz: Int, highHz: Int) {
        val safeLow = lowHz.coerceIn(AudioCaptureConfig.MIN_FREQ_LOW_HZ, AudioCaptureConfig.MAX_FREQ_LOW_HZ)
        val safeHigh = highHz.coerceIn(
            (safeLow + 100).coerceAtLeast(AudioCaptureConfig.MIN_FREQ_HIGH_HZ),
            AudioCaptureConfig.MAX_FREQ_HIGH_HZ
        )
        val next = settingsRepo.update {
            it.copy(
                freqFilterEnabled = true,
                freqLowHz = safeLow,
                freqHighHz = safeHigh
            )
        }
        engine.setFreqRange(next.freqFilterEnabled, next.freqLowHz, next.freqHighHz)
    }

    fun setReverbEnabled(enabled: Boolean) {
        val next = settingsRepo.update { it.copy(reverbEnabled = enabled) }
        syncReverb(next)
    }

    fun applyReverbPreset(preset: ReverbPreset) {
        val next = settingsRepo.update {
            it.copy(
                reverbEnabled = true,
                reverbRoomSize = preset.roomSize,
                reverbWet = preset.wet,
                reverbDamping = preset.damping,
                reverbPreDelayMs = preset.preDelayMs
            )
        }
        syncReverb(next)
    }

    fun setReverbRoomSize(roomSize: Float) {
        val next = settingsRepo.update { it.copy(reverbRoomSize = roomSize.coerceIn(0f, 1f)) }
        syncReverb(next)
    }

    fun setReverbWet(wet: Float) {
        val next = settingsRepo.update { it.copy(reverbWet = wet.coerceIn(0f, 1f)) }
        syncReverb(next)
    }

    fun setReverbDamping(damping: Float) {
        val next = settingsRepo.update { it.copy(reverbDamping = damping.coerceIn(0f, 1f)) }
        syncReverb(next)
    }

    fun setReverbPreDelayMs(preDelayMs: Float) {
        val next = settingsRepo.update { it.copy(reverbPreDelayMs = preDelayMs.coerceIn(0f, 120f)) }
        syncReverb(next)
    }

    private fun syncReverb(c: AudioCaptureConfig) {
        engine.setReverbEx(c.reverbEnabled, c.reverbRoomSize, c.reverbWet, c.reverbDamping, c.reverbPreDelayMs)
    }

    fun applyVocalChainPreset(preset: VocalChainPreset) {
        val next = settingsRepo.update { c ->
            when (preset) {
                VocalChainPreset.CLEAN_STUDIO -> c.copy(
                    activeVocalPreset = preset.name,
                    highPassFilterEnabled = true,
                    eqEnabled = true,
                    eqBand0Db = -2f, eqBand1Db = -1f, eqBand2Db = -1.5f, eqBand3Db = 0.5f,
                    eqBand4Db = 2.0f, eqBand5Db = 2.5f, eqBand6Db = 2.0f,
                    deEsserEnabled = true, deEsserFreqHz = 6500f, deEsserThresholdDb = -24f, deEsserAmount = 0.45f,
                    voiceCompEnabled = true, compThresholdDb = -20f, compRatio = 3.2f, compAttackMs = 10f, compReleaseMs = 130f, compMakeupDb = 3.0f,
                    warmthEnabled = false,
                    chorusEnabled = false,
                    delayEnabled = false,
                    reverbEnabled = true, reverbRoomSize = 0.26f, reverbWet = 0.14f, reverbDamping = 0.60f, reverbPreDelayMs = 12f,
                    stereoWidth = 1.0f,
                    softLimiterEnabled = true, limiterCeilingDb = -1.0f
                )
                VocalChainPreset.POP_LEAD -> c.copy(
                    activeVocalPreset = preset.name,
                    highPassFilterEnabled = true,
                    eqEnabled = true,
                    eqBand0Db = -2.5f, eqBand1Db = -1.0f, eqBand2Db = -1.5f, eqBand3Db = 1.0f,
                    eqBand4Db = 3.0f, eqBand5Db = 3.5f, eqBand6Db = 3.0f,
                    deEsserEnabled = true, deEsserFreqHz = 6800f, deEsserThresholdDb = -22f, deEsserAmount = 0.55f,
                    voiceCompEnabled = true, compThresholdDb = -18f, compRatio = 4.2f, compAttackMs = 6f, compReleaseMs = 100f, compMakeupDb = 4.0f,
                    warmthEnabled = true, warmthDrive = 0.25f, warmthTone = 0.65f, warmthMix = 0.35f,
                    chorusEnabled = true, chorusRateHz = 0.75f, chorusDepth = 0.30f, chorusMix = 0.18f,
                    delayEnabled = true, delayMode = DelayMode.STEREO, delayTimeMs = 240f, delayFeedback = 0.28f, delayToneHz = 4800f, delayMix = 0.18f,
                    reverbEnabled = true, reverbRoomSize = 0.52f, reverbWet = 0.22f, reverbDamping = 0.42f, reverbPreDelayMs = 26f,
                    stereoWidth = 1.15f,
                    softLimiterEnabled = true, limiterCeilingDb = -1.0f
                )
                VocalChainPreset.RNB_SILK -> c.copy(
                    activeVocalPreset = preset.name,
                    highPassFilterEnabled = true,
                    eqEnabled = true,
                    eqBand0Db = 2.0f, eqBand1Db = 2.5f, eqBand2Db = 0.5f, eqBand3Db = -0.5f,
                    eqBand4Db = 1.5f, eqBand5Db = 2.0f, eqBand6Db = 2.5f,
                    deEsserEnabled = true, deEsserFreqHz = 6200f, deEsserThresholdDb = -23f, deEsserAmount = 0.50f,
                    voiceCompEnabled = true, compThresholdDb = -19f, compRatio = 3.5f, compAttackMs = 12f, compReleaseMs = 150f, compMakeupDb = 3.5f,
                    warmthEnabled = true, warmthDrive = 0.42f, warmthTone = 0.48f, warmthMix = 0.45f,
                    chorusEnabled = true, chorusRateHz = 0.60f, chorusDepth = 0.42f, chorusMix = 0.24f,
                    delayEnabled = true, delayMode = DelayMode.PING_PONG, delayTimeMs = 360f, delayFeedback = 0.36f, delayToneHz = 3400f, delayMix = 0.22f,
                    reverbEnabled = true, reverbRoomSize = 0.62f, reverbWet = 0.28f, reverbDamping = 0.48f, reverbPreDelayMs = 32f,
                    stereoWidth = 1.25f,
                    softLimiterEnabled = true, limiterCeilingDb = -1.0f
                )
                VocalChainPreset.LIVE_KARAOKE -> c.copy(
                    activeVocalPreset = preset.name,
                    highPassFilterEnabled = true,
                    eqEnabled = true,
                    eqBand0Db = -1.0f, eqBand1Db = 0.5f, eqBand2Db = -1.0f, eqBand3Db = 1.5f,
                    eqBand4Db = 2.5f, eqBand5Db = 3.0f, eqBand6Db = 2.0f,
                    deEsserEnabled = true, deEsserFreqHz = 6500f, deEsserThresholdDb = -20f, deEsserAmount = 0.40f,
                    voiceCompEnabled = true, compThresholdDb = -16f, compRatio = 4.0f, compAttackMs = 5f, compReleaseMs = 95f, compMakeupDb = 4.0f,
                    warmthEnabled = true, warmthDrive = 0.20f, warmthTone = 0.58f, warmthMix = 0.30f,
                    chorusEnabled = false,
                    delayEnabled = true, delayMode = DelayMode.SLAPBACK, delayTimeMs = 105f, delayFeedback = 0.16f, delayToneHz = 5000f, delayMix = 0.20f,
                    reverbEnabled = true, reverbRoomSize = 0.72f, reverbWet = 0.30f, reverbDamping = 0.38f, reverbPreDelayMs = 28f,
                    stereoWidth = 1.10f,
                    softLimiterEnabled = true, limiterCeilingDb = -1.0f
                )
                VocalChainPreset.RADIO_PODCAST -> c.copy(
                    activeVocalPreset = preset.name,
                    highPassFilterEnabled = true,
                    eqEnabled = true,
                    eqBand0Db = 2.5f, eqBand1Db = 1.5f, eqBand2Db = -2.0f, eqBand3Db = 0.5f,
                    eqBand4Db = 2.5f, eqBand5Db = 3.0f, eqBand6Db = 1.5f,
                    deEsserEnabled = true, deEsserFreqHz = 6200f, deEsserThresholdDb = -24f, deEsserAmount = 0.60f,
                    voiceCompEnabled = true, compThresholdDb = -22f, compRatio = 5.0f, compAttackMs = 4f, compReleaseMs = 110f, compMakeupDb = 5.5f,
                    warmthEnabled = true, warmthDrive = 0.30f, warmthTone = 0.50f, warmthMix = 0.40f,
                    chorusEnabled = false,
                    delayEnabled = false,
                    reverbEnabled = false,
                    stereoWidth = 0.90f,
                    softLimiterEnabled = true, limiterCeilingDb = -1.0f
                )
                VocalChainPreset.BYPASS_ALL -> c.copy(
                    activeVocalPreset = preset.name,
                    eqEnabled = false,
                    deEsserEnabled = false,
                    voiceCompEnabled = false,
                    warmthEnabled = false,
                    chorusEnabled = false,
                    delayEnabled = false,
                    reverbEnabled = false,
                    stereoWidth = 1.0f
                )
            }
        }
        syncNoiseConfig(next)
        engine.setEqEnabled(next.eqEnabled)
        engine.setEqBands7(
            next.eqBand0Db, next.eqBand1Db, next.eqBand2Db,
            next.eqBand3Db, next.eqBand4Db, next.eqBand5Db, next.eqBand6Db
        )
        syncDeEsser(next)
        syncProComp(next)
        syncWarmth(next)
        syncChorus(next)
        syncDelay(next)
        syncReverb(next)
        engine.setStereoWidth(next.stereoWidth)
        engine.setDynamics(next.softLimiterEnabled, next.limiterCeilingDb, next.voiceCompEnabled, next.voiceCompAmount)
    }

    fun toggleMute() {
        val updated = settingsRepo.update { it.copy(muted = !it.muted) }
        engine.setMuted(updated.muted)
        syncVirtualMicMute()
    }

    fun setThemeMode(mode: AppThemeMode) {
        settingsRepo.update { it.copy(themeMode = mode) }
    }

    // ---- 7-Band Parametric EQ & Noise Suppression ----

    fun setEqEnabled(enabled: Boolean) {
        settingsRepo.update { it.copy(eqEnabled = enabled) }
        engine.setEqEnabled(enabled)
    }

    fun setEqBand(bandIndex: Int, gainDb: Float) {
        val clamped = gainDb.coerceIn(AudioCaptureConfig.MIN_EQ_DB, AudioCaptureConfig.MAX_EQ_DB)
        val next = settingsRepo.update { c ->
            when (bandIndex) {
                0 -> c.copy(eqBand0Db = clamped)
                1 -> c.copy(eqBand1Db = clamped)
                2 -> c.copy(eqBand2Db = clamped)
                3 -> c.copy(eqBand3Db = clamped)
                4 -> c.copy(eqBand4Db = clamped)
                5 -> c.copy(eqBand5Db = clamped)
                6 -> c.copy(eqBand6Db = clamped)
                else -> c
            }
        }
        engine.setEqBands7(
            next.eqBand0Db, next.eqBand1Db, next.eqBand2Db,
            next.eqBand3Db, next.eqBand4Db, next.eqBand5Db, next.eqBand6Db
        )
    }

    fun applyEqPreset(preset: EqPreset) {
        val b = preset.bandsDb
        val next = settingsRepo.update {
            it.copy(
                eqEnabled = preset != EqPreset.FLAT || it.eqEnabled,
                eqBand0Db = b[0],
                eqBand1Db = b[1],
                eqBand2Db = b[2],
                eqBand3Db = b[3],
                eqBand4Db = b[4],
                eqBand5Db = b[5],
                eqBand6Db = b[6]
            )
        }
        engine.setEqEnabled(next.eqEnabled)
        engine.setEqBands7(
            next.eqBand0Db, next.eqBand1Db, next.eqBand2Db,
            next.eqBand3Db, next.eqBand4Db, next.eqBand5Db, next.eqBand6Db
        )
    }

    private fun syncNoiseConfig(c: AudioCaptureConfig) {
        engine.setNoiseConfig(
            mode = c.noiseMode,
            manualStrength = c.noiseSuppressionStrength,
            manualThresholdDb = c.noiseGateThresholdDb,
            aiAttenLimDb = c.aiAttenuationLimitDb,
            aiPostFilterBeta = c.aiPostFilterBeta,
            highPassEnabled = c.highPassFilterEnabled,
            aiWetMix = c.aiWetMix
        )
    }

    fun setNoiseMode(mode: NoiseSuppressionMode) {
        val next = settingsRepo.update {
            it.copy(
                noiseMode = mode,
                noiseSuppressionEnabled = mode == NoiseSuppressionMode.MANUAL_GATE
            )
        }
        syncNoiseConfig(next)
    }

    fun setAiAttenuationLimitDb(attenLimDb: Float) {
        val clamped = attenLimDb.coerceIn(
            AudioCaptureConfig.MIN_AI_ATTEN_DB,
            AudioCaptureConfig.MAX_AI_ATTEN_DB
        )
        val next = settingsRepo.update { it.copy(aiAttenuationLimitDb = clamped) }
        syncNoiseConfig(next)
    }

    fun setAiPostFilterBeta(beta: Float) {
        val clamped = beta.coerceIn(0f, AudioCaptureConfig.MAX_AI_PF_BETA)
        val next = settingsRepo.update { it.copy(aiPostFilterBeta = clamped) }
        syncNoiseConfig(next)
    }

    fun setAiWetMix(mix: Float) {
        val clamped = mix.coerceIn(0f, 1f)
        val next = settingsRepo.update { it.copy(aiWetMix = clamped) }
        syncNoiseConfig(next)
    }

    fun setNoiseSuppressionStrength(strength: Float) {
        val next = settingsRepo.update { it.copy(noiseSuppressionStrength = strength.coerceIn(0f, 1f)) }
        syncNoiseConfig(next)
    }

    fun setNoiseGateThresholdDb(thresholdDb: Float) {
        val clamped = thresholdDb.coerceIn(AudioCaptureConfig.MIN_GATE_DB, AudioCaptureConfig.MAX_GATE_DB)
        val next = settingsRepo.update { it.copy(noiseGateThresholdDb = clamped) }
        syncNoiseConfig(next)
    }

    fun setHighPassFilterEnabled(enabled: Boolean) {
        val next = settingsRepo.update { it.copy(highPassFilterEnabled = enabled) }
        syncNoiseConfig(next)
    }

    fun setNoiseSuppressMusic(enabled: Boolean) {
        settingsRepo.update { it.copy(noiseSuppressMusic = enabled) }
        engine.setNoiseSuppressMusic(enabled)
    }

    fun setVirtualMicPassthroughEnabled(enabled: Boolean) {
        settingsRepo.update { it.copy(virtualMicPassthroughEnabled = enabled) }
        vmicServer.setPassthroughEnabled(enabled)
    }

    fun setFloatingPillEnabled(enabled: Boolean): Boolean {
        if (enabled && !Settings.canDrawOverlays(app)) {
            return false
        }
        settingsRepo.update { it.copy(floatingPillEnabled = enabled) }
        if (enabled) {
            FloatingOverlayService.show(app)
        } else {
            FloatingOverlayService.hide(app)
        }
        return true
    }

    fun setOverlayOpacity(opacity: Float) {
        settingsRepo.update { it.copy(overlayOpacity = opacity.coerceIn(0.45f, 1.0f)) }
    }

    fun setOverlayCompactMode(compact: Boolean) {
        settingsRepo.update { it.copy(overlayCompactMode = compact) }
    }

    fun resetOverlayPosition() {
        FloatingOverlayService.resetPosition(app)
    }

    fun syncFloatingPillState() {
        val enabled = settingsRepo.config.value.floatingPillEnabled
        if (enabled && Settings.canDrawOverlays(app)) {
            FloatingOverlayService.show(app)
        } else if (enabled && !Settings.canDrawOverlays(app)) {
            settingsRepo.update { it.copy(floatingPillEnabled = false) }
            FloatingOverlayService.hide(app)
        }
    }

    // ---- Milestone 3: Per-App Target Selector & Root Scope Management ----

    fun loadTargetApps() {
        viewModelScope.launch {
            _scopeState.update { it.copy(isLoading = true) }
            val hasRoot = scopeRepo.checkRootAvailable()
            val enabled = scopeRepo.readEnabledPackages()
            val apps = scopeRepo.loadInstalledApps(enabled)
            _scopeState.update {
                it.copy(
                    isLoading = false,
                    hasRoot = hasRoot,
                    apps = apps
                )
            }
        }
    }

    fun setAppSearchQuery(query: String) {
        _scopeState.update { it.copy(searchQuery = query) }
    }

    fun setOnlyMicApps(onlyMic: Boolean) {
        _scopeState.update { it.copy(onlyMicApps = onlyMic) }
    }

    fun setShowSystemApps(showSystem: Boolean) {
        _scopeState.update { it.copy(showSystemApps = showSystem) }
    }

    fun toggleTargetApp(packageName: String, enabled: Boolean) {
        val previousApps = _scopeState.value.apps
        val updatedApps = previousApps.map { appInfo ->
            if (appInfo.packageName == packageName) appInfo.copy(enabled = enabled) else appInfo
        }
        val enabledSet = updatedApps.filter { it.enabled }.map { it.packageName }.toSet()

        _scopeState.update {
            it.copy(
                apps = updatedApps,
                isSaving = true,
                statusMessage = null
            )
        }

        viewModelScope.launch {
            val result = scopeRepo.saveEnabledPackages(enabledSet)
            _scopeState.update { state ->
                state.copy(
                    isSaving = false,
                    apps = if (result.success) updatedApps else previousApps,
                    statusMessage = result.message,
                    statusIsError = !result.success
                )
            }
        }
    }

    fun forceStopTargetApp(packageName: String) {
        viewModelScope.launch {
            val result = scopeRepo.forceStopPackage(packageName)
            _scopeState.update {
                it.copy(
                    statusMessage = result.message,
                    statusIsError = !result.success
                )
            }
        }
    }

    fun runSocketLoopbackTest() {
        if (_loopbackState.value.isRunning) return
        loopbackJob?.cancel()
        loopbackJob = viewModelScope.launch(Dispatchers.IO) {
            _loopbackState.value = SocketLoopbackState(
                isRunning = true,
                summary = "Checking PCM Audio Pipeline…"
            )

            if (!engine.state.value.isRunning) {
                _loopbackState.value = SocketLoopbackState(
                    isRunning = false,
                    succeeded = false,
                    summary = "Start Voice Recorder or Virtual Stream first to verify live PCM audio frames."
                )
                return@launch
            }

            try {
                VirtualMicClient(
                    preferLoopbackTcp = false,
                    sessionTokenProvider = { app.virtualMicServer.currentSessionTokenCopy() }
                ).use { client ->
                    client.connect(timeoutMs = 1500)
                    val transport = client.connectedTransport
                    val deadlineMs = System.currentTimeMillis() + 1500L
                    var packets = 0
                    var bytes = 0L
                    var lastRate = 0
                    var lastCh = 0
                    var lastEnc = 0
                    var passthroughSeen = false

                    while (System.currentTimeMillis() < deadlineMs) {
                        val pkt = client.readNextPacket() ?: break
                        packets++
                        bytes += pkt.payloadLength.toLong()
                        lastRate = pkt.header.sampleRate
                        lastCh = pkt.header.channels
                        lastEnc = pkt.header.encoding
                        if (pkt.header.isPassthroughActive) passthroughSeen = true
                    }

                    val encLabel = if (lastEnc == VirtualMicProtocol.ENCODING_PCM_FLOAT) "Float32" else "PCM16"
                    val chLabel = if (lastCh == 2) "Stereo" else "Mono"
                    val kb = bytes / 1024.0
                    _loopbackState.value = SocketLoopbackState(
                        isRunning = false,
                        succeeded = packets > 0,
                        summary = if (packets > 0) {
                            String.format(
                                java.util.Locale.US,
                                "Pipeline healthy (%s): %d frames (%.1f KB) · %d Hz %s %s · Routing %s",
                                transport,
                                packets,
                                kb,
                                lastRate,
                                chLabel,
                                encLabel,
                                if (passthroughSeen) "Active" else "Paused"
                            )
                        } else {
                            "Connected to PCM pipeline, waiting for audio frames."
                        }
                    )
                }
            } catch (t: Throwable) {
                _loopbackState.value = SocketLoopbackState(
                    isRunning = false,
                    succeeded = false,
                    summary = "Loopback error: ${t.message}"
                )
            }
        }
    }

    fun refreshRecordings() {
        viewModelScope.launch {
            val res = recordingsRepo.listRecordingsWithStatus()
            _recordings.value = res.items
            _recordingsError.value = res.errorMessage
        }
    }

    fun deleteRecording(item: RecordingItem) {
        viewModelScope.launch {
            val res = recordingsRepo.deleteRecording(item.uri)
            if (res.isSuccess) {
                _recordingsError.value = null
                refreshRecordings()
            } else {
                _recordingsError.value = res.exceptionOrNull()?.message ?: "Failed to delete recording."
            }
        }
    }

    private fun restartIfRunning() {
        if (engine.state.value.isRunning) {
            AudioEngineService.restart(app)
        }
    }
}
