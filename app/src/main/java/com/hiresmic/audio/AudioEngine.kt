package com.hiresmic.audio

import android.content.Context
import android.media.AudioRecord
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import com.hiresmic.core.dsp.NativeAudioDsp
import com.hiresmic.core.model.ActiveAudioFormat
import com.hiresmic.core.model.AudioCaptureConfig
import com.hiresmic.core.model.AudioMeterSnapshot
import com.hiresmic.core.model.BitDepth
import com.hiresmic.core.model.CaptureOperationMode
import com.hiresmic.core.model.DelayMode
import com.hiresmic.core.model.NoiseSuppressionMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Extension hook for the virtual microphone ring-buffer server (@hires_mic_pcm + 127.0.0.1:41920).
 */
interface PcmFrameTap {
    fun onStreamStarted(sampleRate: Int, channels: Int, bitDepth: BitDepth)
    fun onPcm16(samples: ShortArray, sampleCount: Int)
    fun onPcmFloat(samples: FloatArray, sampleCount: Int)
    fun onStreamStopped()
}

data class AudioEngineState(
    val isRunning: Boolean = false,
    val isRecording: Boolean = false,
    val isSilencedBySystem: Boolean = false,
    val activeFormat: ActiveAudioFormat? = null,
    val meters: AudioMeterSnapshot = AudioMeterSnapshot(),
    val connectedOutputLabel: String = "Checking audio output…",
    val hasWiredOrUsbOutput: Boolean = false,
    val recordingDurationMs: Long = 0L,
    val recordedBytes: Long = 0L,
    val currentRecordingName: String? = null,
    val lastCompletedRecordingName: String? = null,
    val monitorUnderruns: Int = 0,
    val writerDroppedChunks: Long = 0L,
    val recoveryCount: Int = 0,
    val nativeDspActive: Boolean = false,
    val deepFilterAvailable: Boolean = false,
    val estimatedPipelineLatencyMs: Int = 0,
    val effectiveMonitorDelayMs: Int = 0,
    val errorMessage: String? = null
)

/**
 * Zero-GC pre-allocated circular delay line for real-time audio thread sync alignment
 * and simulated listener-delay headphone preview.
 */
private class AudioDelayRing(maxDelaySeconds: Float) {
    private val maxSec = maxDelaySeconds
    private var buf = FloatArray(0)
    private var capSamples = 0
    private var writeIdx = 0
    private var lastRate = 0
    private var lastCh = 0

    fun configure(sampleRate: Int, channels: Int) {
        val sr = max(8000, sampleRate)
        val ch = channels.coerceIn(1, 2)
        if (sr == lastRate && ch == lastCh && buf.isNotEmpty()) return
        lastRate = sr
        lastCh = ch
        val neededFrames = max(64, ceil(sr * maxSec).toInt() + 64)
        capSamples = neededFrames * ch
        buf = FloatArray(capSamples)
        writeIdx = 0
    }

    fun reset() {
        if (buf.isNotEmpty()) buf.fill(0f)
        writeIdx = 0
    }

    fun processInPlace(srcDst: FloatArray, sampleCount: Int, delayFrames: Int, channels: Int) {
        val count = min(sampleCount, srcDst.size)
        if (delayFrames <= 0 || capSamples <= channels * 2 || count <= 0) return
        val maxFrames = (capSamples / channels) - 1
        val dSamples = min(delayFrames, maxFrames) * channels
        if (dSamples <= 0) return

        for (i in 0 until count) {
            val inp = srcDst[i]
            var rp = writeIdx - dSamples
            if (rp < 0) rp += capSamples
            srcDst[i] = buf[rp]
            buf[writeIdx] = inp
            if (++writeIdx >= capSamples) writeIdx = 0
        }
    }

    fun copyDelayed(src: FloatArray, dst: FloatArray, sampleCount: Int, delayFrames: Int, channels: Int) {
        val count = min(sampleCount, min(src.size, dst.size))
        if (count <= 0) return
        if (delayFrames <= 0 || capSamples <= channels * 2) {
            System.arraycopy(src, 0, dst, 0, count)
            return
        }
        val maxFrames = (capSamples / channels) - 1
        val dSamples = min(delayFrames, maxFrames) * channels
        if (dSamples <= 0) {
            System.arraycopy(src, 0, dst, 0, count)
            return
        }
        for (i in 0 until count) {
            val inp = src[i]
            var rp = writeIdx - dSamples
            if (rp < 0) rp += capSamples
            dst[i] = buf[rp]
            buf[writeIdx] = inp
            if (++writeIdx >= capSamples) writeIdx = 0
        }
    }
}

/**
 * Real-time audio capture, C++20 NDK BandLab-grade vocal FX rack, separate Voice/Music buses,
 * low-latency YouTube/Music sync alignment, dual-source headphone monitor w/ simulated listener delay,
 * lossless WAV recording, and automatic AudioRecord recovery engine.
 */
class AudioEngine(private val context: Context) {

    private val outputRouter = AudioOutputRouter(context)
    private val dsp = NativeAudioDsp()
    val musicMixer = MusicStreamMixer(context)
    val youtubeCapturer = YouTubeAudioCapturer()
    private val controlExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "HiResMic-Control").apply { isDaemon = true }
    }

    private val _state = MutableStateFlow(
        AudioEngineState(
            nativeDspActive = dsp.isNativeActive,
            deepFilterAvailable = dsp.isDeepFilterAvailable
        )
    )
    val state: StateFlow<AudioEngineState> = _state.asStateFlow()

    private val running = AtomicBoolean(false)
    private val writerLock = Any()

    @Volatile private var activeConfig: AudioCaptureConfig = AudioCaptureConfig()
    @Volatile private var currentPreGainDb: Float = 0f
    @Volatile private var currentMuted: Boolean = false
    @Volatile private var currentNoiseMode: NoiseSuppressionMode = NoiseSuppressionMode.OFF
    @Volatile private var noiseSuppressMusic: Boolean = false
    @Volatile private var currentSoftLimiterEnabled: Boolean = true
    @Volatile private var currentLimiterCeilingDb: Float = -1.0f
    @Volatile private var monitorEnabled: Boolean = true
    @Volatile private var monitorVoiceEnabled: Boolean = true
    @Volatile private var monitorMusicEnabled: Boolean = false
    @Volatile private var monitorListenerDelayEnabled: Boolean = false
    @Volatile private var monitorListenerDelayMs: Int = 80
    @Volatile private var monitorVolume: Float = 0.85f
    @Volatile private var micSyncOffsetMs: Int = 0
    @Volatile private var currentOutput: MonitorOutputInfo = outputRouter.resolveBestOutput()
    @Volatile private var activeAudioRecord: AudioRecord? = null
    @Volatile private var activeMonitorTrack: AudioTrack? = null
    @Volatile private var wavWriter: AsyncWavWriter? = null
    @Volatile private var activeFormat: ActiveAudioFormat? = null
    @Volatile private var chunkCapacityBytes: Int = 16384
    @Volatile private var pcmFrameTap: PcmFrameTap? = null

    private var audioThread: Thread? = null
    private var recordingStartUptimeMs: Long = 0L

    private val syncDelayRing = AudioDelayRing(0.20f)
    private val monitorDelayRing = AudioDelayRing(0.55f)

    init {
        outputRouter.registerListener { info ->
            currentOutput = info
            activeMonitorTrack?.let { track ->
                runCatching { track.preferredDevice = info.device }
            }
            _state.update {
                it.copy(
                    connectedOutputLabel = info.label,
                    hasWiredOrUsbOutput = info.isWiredOrUsb
                )
            }
        }
    }

    fun setPcmFrameTap(tap: PcmFrameTap?) {
        pcmFrameTap = tap
    }

    fun start(config: AudioCaptureConfig) {
        controlExecutor.execute { startInternal(config) }
    }

    fun stop() {
        controlExecutor.execute { stopInternal() }
    }

    fun stopBlocking() {
        runCatching {
            controlExecutor.submit { stopInternal() }.get(2500L, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
    }

    private fun pushFullDspConfig(config: AudioCaptureConfig, sampleRate: Int, channels: Int) {
        dsp.configure(
            sampleRate = sampleRate,
            channels = channels,
            gainDb = config.preGainDb,
            softClipEnabled = config.softLimiterEnabled
        )
        dsp.setMuted(config.muted)
        dsp.setEqEnabled(config.eqEnabled)
        dsp.setEqBands7(
            config.eqBand0Db,
            config.eqBand1Db,
            config.eqBand2Db,
            config.eqBand3Db,
            config.eqBand4Db,
            config.eqBand5Db,
            config.eqBand6Db
        )
        dsp.setNoiseConfig(
            mode = config.noiseMode,
            manualStrength = config.noiseSuppressionStrength,
            manualThresholdDb = config.noiseGateThresholdDb,
            aiAttenLimDb = config.aiAttenuationLimitDb,
            aiPostFilterBeta = config.aiPostFilterBeta,
            highPassEnabled = config.highPassFilterEnabled,
            aiWetMix = config.aiWetMix
        )
        dsp.setFreqRange(
            enabled = config.freqFilterEnabled,
            lowHz = config.freqLowHz.toFloat(),
            highHz = config.freqHighHz.toFloat()
        )
        dsp.setDeEsser(
            enabled = config.deEsserEnabled,
            freqHz = config.deEsserFreqHz,
            thresholdDb = config.deEsserThresholdDb,
            amount = config.deEsserAmount
        )
        dsp.setCompressorPro(
            enabled = config.voiceCompEnabled,
            thresholdDb = config.compThresholdDb,
            ratio = config.compRatio,
            attackMs = config.compAttackMs,
            releaseMs = config.compReleaseMs,
            makeupDb = config.compMakeupDb
        )
        dsp.setSoftClip(config.softLimiterEnabled)
        dsp.setDynamics(
            softClipEnabled = config.softLimiterEnabled,
            limiterCeilingDb = config.limiterCeilingDb,
            compEnabled = config.voiceCompEnabled,
            compAmount = config.voiceCompAmount
        )
        dsp.setWarmth(
            enabled = config.warmthEnabled,
            drive = config.warmthDrive,
            tone = config.warmthTone,
            mix = config.warmthMix
        )
        dsp.setChorus(
            enabled = config.chorusEnabled,
            rateHz = config.chorusRateHz,
            depth = config.chorusDepth,
            mix = config.chorusMix
        )
        dsp.setDelay(
            enabled = config.delayEnabled,
            mode = config.delayMode,
            timeMs = config.delayTimeMs,
            feedback = config.delayFeedback,
            toneHz = config.delayToneHz,
            mix = config.delayMix
        )
        dsp.setReverbEx(
            enabled = config.reverbEnabled,
            roomSize = config.reverbRoomSize,
            wet = config.reverbWet,
            damping = config.reverbDamping,
            preDelayMs = config.reverbPreDelayMs
        )
        dsp.setStereoWidth(config.stereoWidth)
    }

    private fun startInternal(config: AudioCaptureConfig) {
        if (running.get()) {
            stopInternal()
        }

        activeConfig = config
        currentPreGainDb = config.preGainDb
        currentMuted = config.muted
        currentNoiseMode = config.noiseMode
        noiseSuppressMusic = config.noiseSuppressMusic
        currentSoftLimiterEnabled = config.softLimiterEnabled
        currentLimiterCeilingDb = config.limiterCeilingDb
        monitorEnabled = config.monitorEnabled
        monitorVoiceEnabled = config.monitorVoiceEnabled
        monitorMusicEnabled = config.monitorMusicEnabled
        monitorListenerDelayEnabled = config.monitorListenerDelayEnabled
        monitorListenerDelayMs = config.monitorListenerDelayMs.coerceIn(0, AudioCaptureConfig.MAX_LISTENER_DELAY_MS)
        monitorVolume = config.monitorVolume.coerceIn(0f, 1f)
        micSyncOffsetMs = config.micSyncOffsetMs.coerceIn(
            AudioCaptureConfig.MIN_SYNC_OFFSET_MS,
            AudioCaptureConfig.MAX_SYNC_OFFSET_MS
        )

        val outputInfo = outputRouter.resolveBestOutput()
        currentOutput = outputInfo

        val openedCapture: OpenedAudioRecord = try {
            AudioHardwareFactory.openAudioRecord(config)
        } catch (t: Throwable) {
            _state.update {
                it.copy(
                    isRunning = false,
                    isRecording = false,
                    errorMessage = t.message ?: "Failed to start audio capture"
                )
            }
            return
        }

        val openedMonitor = AudioHardwareFactory.openMonitorTrack(
            captureSampleRate = openedCapture.actualSampleRate,
            channelMode = openedCapture.actualChannelMode,
            bitDepth = openedCapture.actualBitDepth,
            preferredDevice = outputInfo.device,
            startPlaying = config.monitorEnabled
        )

        val combinedFallback = listOfNotNull(
            openedCapture.fallbackNotice,
            openedMonitor?.fallbackNotice
        ).joinToString(" • ").takeIf { it.isNotEmpty() }

        val format = ActiveAudioFormat(
            source = openedCapture.actualSource,
            captureSampleRate = openedCapture.actualSampleRate,
            monitorSampleRate = openedMonitor?.actualSampleRate ?: openedCapture.actualSampleRate,
            channelMode = openedCapture.actualChannelMode,
            bitDepth = openedCapture.actualBitDepth,
            chunkFrames = openedCapture.chunkFrames,
            fallbackNotice = combinedFallback
        )
        activeFormat = format
        activeAudioRecord = openedCapture.audioRecord
        chunkCapacityBytes = openedCapture.chunkFrames * format.bytesPerFrame

        pushFullDspConfig(config, format.captureSampleRate, format.channelMode.channelCount)
        syncDelayRing.configure(format.captureSampleRate, format.channelMode.channelCount)
        monitorDelayRing.configure(format.captureSampleRate, format.channelMode.channelCount)

        openedMonitor?.audioTrack?.let { track ->
            activeMonitorTrack = track
            track.setVolume(if (monitorEnabled) monitorVolume else 0f)
        }

        var initialRecordingName: String? = null
        var writerInitError: String? = null
        if (config.operationMode == CaptureOperationMode.RECORD_WAV) {
            try {
                val writer = AsyncWavWriter(
                    context = context,
                    sampleRate = format.captureSampleRate,
                    channels = format.channelMode.channelCount,
                    bitDepth = format.bitDepth,
                    chunkCapacityBytes = chunkCapacityBytes
                )
                synchronized(writerLock) {
                    wavWriter = writer
                    recordingStartUptimeMs = SystemClock.elapsedRealtime()
                }
                initialRecordingName = writer.displayName
            } catch (t: Throwable) {
                writerInitError = "Recording unavailable: ${t.message}"
            }
        }

        val estLatMs = computeEstimatedLatencyMs(format, config.noiseMode)
        val effMonDelay = if (monitorEnabled && monitorListenerDelayEnabled) monitorListenerDelayMs else 0

        running.set(true)
        _state.value = AudioEngineState(
            isRunning = true,
            isRecording = initialRecordingName != null,
            isSilencedBySystem = false,
            activeFormat = format,
            connectedOutputLabel = outputInfo.label,
            hasWiredOrUsbOutput = outputInfo.isWiredOrUsb,
            currentRecordingName = initialRecordingName,
            nativeDspActive = dsp.isNativeActive,
            deepFilterAvailable = dsp.isDeepFilterAvailable,
            estimatedPipelineLatencyMs = estLatMs,
            effectiveMonitorDelayMs = effMonDelay,
            errorMessage = writerInitError
        )

        pcmFrameTap?.onStreamStarted(
            sampleRate = format.captureSampleRate,
            channels = format.channelMode.channelCount,
            bitDepth = format.bitDepth
        )

        audioThread = Thread(
            {
                runAudioLoop(
                    initialCapture = openedCapture,
                    monitor = openedMonitor,
                    initialFormat = format
                )
            },
            "HiResMic-AudioRT"
        ).apply {
            start()
        }
    }

    private fun stopInternal() {
        if (!running.compareAndSet(true, false)) {
            runCatching { activeAudioRecord?.stop() }
            runCatching { activeAudioRecord?.release() }
            activeAudioRecord = null
            closeActiveWriter()
            return
        }
        runCatching { activeAudioRecord?.stop() }

        val thread = audioThread
        audioThread = null
        runCatching { thread?.join(2000L) }

        runCatching { activeAudioRecord?.release() }
        activeAudioRecord = null
        runCatching {
            activeMonitorTrack?.pause()
            activeMonitorTrack?.flush()
            activeMonitorTrack?.release()
        }
        activeMonitorTrack = null

        val completedName = closeActiveWriter()
        pcmFrameTap?.onStreamStopped()
        activeFormat = null

        _state.update {
            it.copy(
                isRunning = false,
                isRecording = false,
                isSilencedBySystem = false,
                activeFormat = null,
                meters = AudioMeterSnapshot(),
                recordingDurationMs = 0L,
                recordedBytes = 0L,
                currentRecordingName = null,
                lastCompletedRecordingName = completedName ?: it.lastCompletedRecordingName,
                estimatedPipelineLatencyMs = 0,
                effectiveMonitorDelayMs = 0
            )
        }
    }

    fun startRecordingWhileRunning() {
        if (!running.get()) return
        val format = activeFormat ?: return
        synchronized(writerLock) {
            if (wavWriter != null) return
            try {
                val writer = AsyncWavWriter(
                    context = context,
                    sampleRate = format.captureSampleRate,
                    channels = format.channelMode.channelCount,
                    bitDepth = format.bitDepth,
                    chunkCapacityBytes = chunkCapacityBytes
                )
                wavWriter = writer
                recordingStartUptimeMs = SystemClock.elapsedRealtime()
                _state.update {
                    it.copy(
                        isRecording = true,
                        currentRecordingName = writer.displayName,
                        recordingDurationMs = 0L,
                        recordedBytes = 0L,
                        writerDroppedChunks = 0L,
                        errorMessage = null
                    )
                }
            } catch (t: Throwable) {
                _state.update {
                    it.copy(errorMessage = "Failed to start WAV recording: ${t.message}")
                }
            }
        }
    }

    fun stopRecordingWhileRunning() {
        val completed = closeActiveWriter()
        _state.update {
            it.copy(
                isRecording = false,
                currentRecordingName = null,
                recordingDurationMs = 0L,
                recordedBytes = 0L,
                lastCompletedRecordingName = completed ?: it.lastCompletedRecordingName
            )
        }
    }

    fun setPreGainDb(gainDb: Float) {
        currentPreGainDb = gainDb
        dsp.setGainDb(gainDb)
    }

    fun setSoftLimiterEnabled(enabled: Boolean) {
        currentSoftLimiterEnabled = enabled
        dsp.setSoftClip(enabled)
    }

    fun setNoiseSuppressMusic(enabled: Boolean) {
        noiseSuppressMusic = enabled
    }

    fun setMuted(muted: Boolean) {
        currentMuted = muted
        dsp.setMuted(muted)
    }

    fun setEqEnabled(enabled: Boolean) {
        dsp.setEqEnabled(enabled)
    }

    fun setEqBands(b0: Float, b1: Float, b2: Float, b3: Float, b4: Float) {
        dsp.setEqBands(b0, b1, b2, b3, b4)
    }

    fun setEqBands7(b0: Float, b1: Float, b2: Float, b3: Float, b4: Float, b5: Float, b6: Float) {
        dsp.setEqBands7(b0, b1, b2, b3, b4, b5, b6)
    }

    fun setFreqRange(enabled: Boolean, lowHz: Int, highHz: Int) {
        dsp.setFreqRange(enabled, lowHz.toFloat(), highHz.toFloat())
    }

    fun setDeEsser(enabled: Boolean, freqHz: Float, thresholdDb: Float, amount: Float) {
        dsp.setDeEsser(enabled, freqHz, thresholdDb, amount)
    }

    fun setCompressorPro(
        enabled: Boolean,
        thresholdDb: Float,
        ratio: Float,
        attackMs: Float,
        releaseMs: Float,
        makeupDb: Float
    ) {
        dsp.setCompressorPro(enabled, thresholdDb, ratio, attackMs, releaseMs, makeupDb)
    }

    fun setWarmth(enabled: Boolean, drive: Float, tone: Float, mix: Float) {
        dsp.setWarmth(enabled, drive, tone, mix)
    }

    fun setChorus(enabled: Boolean, rateHz: Float, depth: Float, mix: Float) {
        dsp.setChorus(enabled, rateHz, depth, mix)
    }

    fun setDelay(enabled: Boolean, mode: DelayMode, timeMs: Float, feedback: Float, toneHz: Float, mix: Float) {
        dsp.setDelay(enabled, mode, timeMs, feedback, toneHz, mix)
    }

    fun setReverb(enabled: Boolean, roomSize: Float, wet: Float, damping: Float) {
        dsp.setReverb(enabled, roomSize, wet, damping)
    }

    fun setReverbEx(enabled: Boolean, roomSize: Float, wet: Float, damping: Float, preDelayMs: Float) {
        dsp.setReverbEx(enabled, roomSize, wet, damping, preDelayMs)
    }

    fun setStereoWidth(width: Float) {
        dsp.setStereoWidth(width)
    }

    fun setDynamics(softClipEnabled: Boolean, limiterCeilingDb: Float, compEnabled: Boolean, compAmount: Float) {
        currentSoftLimiterEnabled = softClipEnabled
        currentLimiterCeilingDb = limiterCeilingDb
        dsp.setDynamics(softClipEnabled, limiterCeilingDb, compEnabled, compAmount)
    }

    fun setNoiseSuppression(enabled: Boolean, strength: Float, thresholdDb: Float, highPassEnabled: Boolean) {
        currentNoiseMode = if (enabled) NoiseSuppressionMode.MANUAL_GATE else NoiseSuppressionMode.OFF
        dsp.setNoiseSuppression(enabled, strength, thresholdDb, highPassEnabled)
    }

    fun setNoiseConfig(
        mode: NoiseSuppressionMode,
        manualStrength: Float,
        manualThresholdDb: Float,
        aiAttenLimDb: Float,
        aiPostFilterBeta: Float,
        highPassEnabled: Boolean,
        aiWetMix: Float = 1.0f
    ) {
        currentNoiseMode = mode
        dsp.setNoiseConfig(
            mode = mode,
            manualStrength = manualStrength,
            manualThresholdDb = manualThresholdDb,
            aiAttenLimDb = aiAttenLimDb,
            aiPostFilterBeta = aiPostFilterBeta,
            highPassEnabled = highPassEnabled,
            aiWetMix = aiWetMix
        )
    }

    fun setMonitorEnabled(enabled: Boolean) {
        monitorEnabled = enabled
        if (enabled) monitorDelayRing.reset()
        val track = activeMonitorTrack ?: return
        runCatching {
            if (enabled) {
                track.setVolume(monitorVolume)
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    track.flush()
                    track.play()
                }
            } else {
                track.setVolume(0f)
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                }
            }
        }
    }

    fun setMonitorVoiceEnabled(enabled: Boolean) {
        monitorVoiceEnabled = enabled
    }

    fun setMonitorMusicEnabled(enabled: Boolean) {
        monitorMusicEnabled = enabled
    }

    fun setMonitorListenerDelay(enabled: Boolean, delayMs: Int) {
        val clamped = delayMs.coerceIn(0, AudioCaptureConfig.MAX_LISTENER_DELAY_MS)
        if (enabled && !monitorListenerDelayEnabled) {
            monitorDelayRing.reset()
        }
        monitorListenerDelayEnabled = enabled
        monitorListenerDelayMs = clamped
    }

    fun setMonitorVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        monitorVolume = clamped
        val track = activeMonitorTrack ?: return
        if (monitorEnabled) {
            runCatching { track.setVolume(clamped) }
        }
    }

    fun setMicSyncOffsetMs(offsetMs: Int) {
        val clamped = offsetMs.coerceIn(
            AudioCaptureConfig.MIN_SYNC_OFFSET_MS,
            AudioCaptureConfig.MAX_SYNC_OFFSET_MS
        )
        if ((clamped > 0 && micSyncOffsetMs <= 0) || (clamped < 0 && micSyncOffsetMs >= 0)) {
            syncDelayRing.reset()
        }
        micSyncOffsetMs = clamped
    }

    fun reportExternalError(message: String) {
        _state.update { it.copy(errorMessage = message) }
    }

    fun release() {
        youtubeCapturer.stop()
        stopInternal()
        outputRouter.unregisterListener()
        dsp.close()
        controlExecutor.shutdownNow()
    }

    private fun closeActiveWriter(): String? {
        val writerToClose: AsyncWavWriter?
        synchronized(writerLock) {
            writerToClose = wavWriter
            wavWriter = null
        }
        return writerToClose?.let { w ->
            runCatching { w.close() }.onFailure { t ->
                _state.update { it.copy(errorMessage = "WAV finalize error: ${t.message}") }
            }
            w.writeError?.let { err ->
                _state.update { it.copy(errorMessage = err) }
            }
            w.displayName
        }
    }

    private fun computeEstimatedLatencyMs(format: ActiveAudioFormat, noiseMode: NoiseSuppressionMode): Int {
        val chunkMs = (format.chunkFrames * 1000f) / max(8000, format.captureSampleRate)
        val df3Ms = if (noiseMode == NoiseSuppressionMode.DEEPFILTER_AI) 10f else 0f
        return (chunkMs + df3Ms + 12f).roundToInt().coerceAtLeast(8)
    }

    private fun runAudioLoop(
        initialCapture: OpenedAudioRecord,
        monitor: OpenedMonitorTrack?,
        initialFormat: ActiveAudioFormat
    ) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)

        var record = initialCapture.audioRecord
        var format = initialFormat
        var chunkFrames = initialCapture.chunkFrames
        val track = monitor?.audioTrack

        var channels = format.channelMode.channelCount
        var chunkSamples = chunkFrames * channels
        val meterScratch = FloatArray(8)

        var needsMonitorResample = track != null && format.monitorSampleRate != format.captureSampleRate
        val resamplePhase = DoubleArray(1) { 0.0 }
        var maxMonitorFrames = if (needsMonitorResample) {
            ceil(chunkFrames.toDouble() * format.monitorSampleRate / format.captureSampleRate).toInt() + 16
        } else {
            chunkFrames
        }

        var pcm16ReadBuf = if (format.bitDepth == BitDepth.PCM_16) ShortArray(chunkSamples) else null
        var pcm16OutBuf = if (format.bitDepth == BitDepth.PCM_16) ShortArray(chunkSamples) else null
        var pcmFloatReadBuf = if (format.bitDepth == BitDepth.PCM_FLOAT) FloatArray(chunkSamples) else null

        // Separate high-precision float buses so Voice, Music, Final Mix & Headphone Monitor are completely independent!
        var voiceFloatBuf = FloatArray(chunkSamples)
        var musicFloatBuf = FloatArray(chunkSamples)
        var syncScratchBuf = FloatArray(chunkSamples)
        var mixFloatBuf = FloatArray(chunkSamples)
        var monitorFloatBuf = FloatArray(chunkSamples)
        var monitorResampledBuf = FloatArray(maxMonitorFrames * channels)
        var monitorPcm16Buf = if (format.bitDepth == BitDepth.PCM_16) ShortArray(maxMonitorFrames * channels) else null

        var lastUiPublishMs = 0L
        var lastSilenceCheckMs = 0L
        var silencedBySystem = false
        var consecutiveReadErrors = 0
        var recoveries = 0
        var peakHoldL = 0f
        var peakHoldR = 0f
        var rmsAccumL = 0f
        var rmsAccumR = 0f
        var clipLatch = false
        var lastGateRedDb = 0f
        var lastAiSnrDb = 0f
        var lastCompGrDb = 0f

        fun reallocateBuffersForFormat() {
            channels = format.channelMode.channelCount
            chunkSamples = chunkFrames * channels
            needsMonitorResample = track != null && format.monitorSampleRate != format.captureSampleRate
            maxMonitorFrames = if (needsMonitorResample) {
                ceil(chunkFrames.toDouble() * format.monitorSampleRate / format.captureSampleRate).toInt() + 16
            } else {
                chunkFrames
            }
            pcm16ReadBuf = if (format.bitDepth == BitDepth.PCM_16) ShortArray(chunkSamples) else null
            pcm16OutBuf = if (format.bitDepth == BitDepth.PCM_16) ShortArray(chunkSamples) else null
            pcmFloatReadBuf = if (format.bitDepth == BitDepth.PCM_FLOAT) FloatArray(chunkSamples) else null

            voiceFloatBuf = FloatArray(chunkSamples)
            musicFloatBuf = FloatArray(chunkSamples)
            syncScratchBuf = FloatArray(chunkSamples)
            mixFloatBuf = FloatArray(chunkSamples)
            monitorFloatBuf = FloatArray(chunkSamples)
            monitorResampledBuf = FloatArray(maxMonitorFrames * channels)
            monitorPcm16Buf = if (format.bitDepth == BitDepth.PCM_16) ShortArray(maxMonitorFrames * channels) else null

            syncDelayRing.configure(format.captureSampleRate, channels)
            monitorDelayRing.configure(format.captureSampleRate, channels)
        }

        fun attemptAudioRecordRecovery(): Boolean {
            runCatching { record.stop() }
            runCatching { record.release() }
            try {
                Thread.sleep(180L)
            } catch (_: InterruptedException) {
                return false
            }
            if (!running.get()) return false

            val reopened = runCatching { AudioHardwareFactory.openAudioRecord(activeConfig) }.getOrNull()
                ?: return false

            record = reopened.audioRecord
            activeAudioRecord = record
            chunkFrames = reopened.chunkFrames
            format = format.copy(
                source = reopened.actualSource,
                captureSampleRate = reopened.actualSampleRate,
                channelMode = reopened.actualChannelMode,
                bitDepth = reopened.actualBitDepth,
                chunkFrames = reopened.chunkFrames,
                fallbackNotice = reopened.fallbackNotice ?: format.fallbackNotice
            )
            activeFormat = format
            reallocateBuffersForFormat()
            pushFullDspConfig(activeConfig, format.captureSampleRate, channels)
            pcmFrameTap?.onStreamStarted(
                sampleRate = format.captureSampleRate,
                channels = channels,
                bitDepth = format.bitDepth
            )
            recoveries++
            consecutiveReadErrors = 0
            _state.update {
                it.copy(
                    activeFormat = format,
                    recoveryCount = recoveries,
                    errorMessage = null
                )
            }
            return true
        }

        fun processSeparateBuses(readSamples: Int): AudioMeterSnapshot {
            val sr = format.captureSampleRate
            val ch = max(1, channels)
            val frames = readSamples / ch
            if (frames <= 0) return AudioMeterSnapshot()

            val ytActive = youtubeCapturer.isCapturingActive
            val ytOnly = ytActive && youtubeCapturer.currentMixMode == YouTubeMixMode.YOUTUBE_ONLY
            val musicMode = musicMixer.currentMode
            val musicPlaying = !ytActive && musicMode != StreamSourceMode.MIC_ONLY && musicMixer.state.value.isPlaying
            val musicOnly = !ytActive && musicMode == StreamSourceMode.MUSIC_ONLY

            // Legacy opt-in path: user explicitly wants Noise Suppression applied onto local music queue too
            if (!ytActive && musicMode != StreamSourceMode.MIC_ONLY && noiseSuppressMusic) {
                musicMixer.preparePreDspPcmFloat(
                    voiceFloatBuf, readSamples, sr, ch, currentPreGainDb, currentMuted
                )
                val meter = dsp.processPcmFloat(voiceFloatBuf, readSamples, meterScratch, applyPreGain = false)
                System.arraycopy(voiceFloatBuf, 0, mixFloatBuf, 0, readSamples)
                if (track != null && monitorEnabled) {
                    if (monitorVoiceEnabled || monitorMusicEnabled) {
                        System.arraycopy(mixFloatBuf, 0, monitorFloatBuf, 0, readSamples)
                    } else {
                        monitorFloatBuf.fill(0f, 0, readSamples)
                    }
                    if (monitorListenerDelayEnabled && monitorListenerDelayMs > 0) {
                        val dFrames = (monitorListenerDelayMs * sr) / 1000
                        monitorDelayRing.processInPlace(monitorFloatBuf, readSamples, dFrames, ch)
                    }
                }
                return meter
            }

            // 1. Voice DSP path (skip only when pure Music/YouTube Only AND voice monitor is off)
            val needVoiceDsp = !(ytOnly || musicOnly) || (monitorEnabled && monitorVoiceEnabled)
            val voiceMeter = if (needVoiceDsp) {
                dsp.processPcmFloat(voiceFloatBuf, readSamples, meterScratch, applyPreGain = true)
            } else {
                voiceFloatBuf.fill(0f, 0, readSamples)
                AudioMeterSnapshot()
            }

            // Apply stream mixer mic gain onto mix voice without double-boosting
            val micMixVol = if (ytActive || musicMode != StreamSourceMode.MIC_ONLY) {
                musicMixer.currentMicVolume.coerceIn(0f, 2f)
            } else {
                1.0f
            }

            // Compute mic RMS for YouTube/Music auto-ducking
            val micRms = if (ytActive || musicPlaying) {
                0.5f * (voiceMeter.rmsLeft + voiceMeter.rmsRight) * micMixVol
            } else 0f

            // 2. Backing Music / YouTube bus (kept 100% clean, never degraded by vocal noise suppression)
            val hasBacking = when {
                ytActive -> youtubeCapturer.fillYouTubeBufferFloat(musicFloatBuf, readSamples, sr, ch, micRms)
                musicPlaying -> musicMixer.fillMusicBufferFloat(musicFloatBuf, readSamples, sr, ch, micRms)
                else -> {
                    musicFloatBuf.fill(0f, 0, readSamples)
                    false
                }
            }

            val muteMicInMix = ytOnly || musicOnly

            // 3. Build sync-aligned Final Mix (mixFloatBuf -> WAV + Virtual Mic)
            val finalMeter: AudioMeterSnapshot
            if (muteMicInMix) {
                if (hasBacking) {
                    System.arraycopy(musicFloatBuf, 0, mixFloatBuf, 0, readSamples)
                } else {
                    mixFloatBuf.fill(0f, 0, readSamples)
                }
                finalMeter = limitAndMeterFloat(mixFloatBuf, readSamples, ch, voiceMeter)
            } else if (hasBacking) {
                val offsetMs = micSyncOffsetMs
                val vSrc: FloatArray
                val mSrc: FloatArray
                if (offsetMs > 0) {
                    // Positive offset: delay Music slightly so Voice + Beat hit listener/WAV on the exact beat
                    val delayFrames = (offsetMs * sr) / 1000
                    syncDelayRing.copyDelayed(musicFloatBuf, syncScratchBuf, readSamples, delayFrames, ch)
                    vSrc = voiceFloatBuf
                    mSrc = syncScratchBuf
                } else if (offsetMs < 0) {
                    // Negative offset: delay Voice slightly
                    val delayFrames = ((-offsetMs) * sr) / 1000
                    syncDelayRing.copyDelayed(voiceFloatBuf, syncScratchBuf, readSamples, delayFrames, ch)
                    vSrc = syncScratchBuf
                    mSrc = musicFloatBuf
                } else {
                    vSrc = voiceFloatBuf
                    mSrc = musicFloatBuf
                }

                for (i in 0 until readSamples) {
                    mixFloatBuf[i] = vSrc[i] * micMixVol + mSrc[i]
                }
                finalMeter = limitAndMeterFloat(mixFloatBuf, readSamples, ch, voiceMeter)
            } else {
                if (abs(micMixVol - 1.0f) > 0.002f) {
                    for (i in 0 until readSamples) {
                        mixFloatBuf[i] = voiceFloatBuf[i] * micMixVol
                    }
                    finalMeter = limitAndMeterFloat(mixFloatBuf, readSamples, ch, voiceMeter)
                } else {
                    System.arraycopy(voiceFloatBuf, 0, mixFloatBuf, 0, readSamples)
                    finalMeter = voiceMeter
                }
            }

            // 4. Independent Dual-Source Headphone Monitor + Audience Listener-Delay Simulation
            if (track != null && monitorEnabled) {
                val monVoice = monitorVoiceEnabled
                val monMusic = monitorMusicEnabled && hasBacking
                val listenerDelayOn = monitorListenerDelayEnabled && monitorListenerDelayMs > 0

                when {
                    !monVoice && !monMusic -> {
                        monitorFloatBuf.fill(0f, 0, readSamples)
                    }
                    monVoice && monMusic && !muteMicInMix -> {
                        // Exact sync-aligned mix so listener-delay preview matches what everyone hears
                        System.arraycopy(mixFloatBuf, 0, monitorFloatBuf, 0, readSamples)
                    }
                    monVoice && monMusic -> {
                        // In Music-Only / YouTube-Only, user still asked to monitor voice + music locally
                        for (i in 0 until readSamples) {
                            monitorFloatBuf[i] = (voiceFloatBuf[i] + musicFloatBuf[i]).coerceIn(-1f, 1f)
                        }
                    }
                    monVoice -> {
                        for (i in 0 until readSamples) {
                            monitorFloatBuf[i] = (voiceFloatBuf[i] * micMixVol).coerceIn(-1f, 1f)
                        }
                    }
                    else -> { // monMusic only
                        System.arraycopy(musicFloatBuf, 0, monitorFloatBuf, 0, readSamples)
                    }
                }

                if (listenerDelayOn && (monVoice || monMusic)) {
                    val delayFrames = (monitorListenerDelayMs * sr) / 1000
                    monitorDelayRing.processInPlace(monitorFloatBuf, readSamples, delayFrames, ch)
                }
            }

            return finalMeter
        }

        try {
            while (running.get()) {
                val meter: AudioMeterSnapshot
                if (pcm16ReadBuf != null && pcm16OutBuf != null) {
                    val read = record.read(pcm16ReadBuf!!, 0, pcm16ReadBuf!!.size, AudioRecord.READ_BLOCKING)
                    if (read <= 0) {
                        if (read < 0 && ++consecutiveReadErrors >= 3) {
                            if (!attemptAudioRecordRecovery()) {
                                Thread.sleep(250L)
                            }
                        }
                        continue
                    }
                    consecutiveReadErrors = 0

                    val inBuf = pcm16ReadBuf!!
                    for (i in 0 until read) {
                        voiceFloatBuf[i] = inBuf[i] * (1.0f / 32768.0f)
                    }

                    meter = processSeparateBuses(read)

                    val outPcm = pcm16OutBuf!!
                    for (i in 0 until read) {
                        outPcm[i] = (mixFloatBuf[i].coerceIn(-1f, 1f) * 32767.0f).roundToInt()
                            .coerceIn(-32768, 32767).toShort()
                    }

                    if (track != null && monitorEnabled) {
                        val monFrames = if (needsMonitorResample) {
                            val inFrames = read / channels
                            dsp.resampleFloat(
                                inSamples = monitorFloatBuf,
                                inFrames = inFrames,
                                inChannels = channels,
                                inRate = format.captureSampleRate,
                                outSamples = monitorResampledBuf,
                                maxOutFrames = maxMonitorFrames,
                                outChannels = channels,
                                outRate = format.monitorSampleRate,
                                phaseState = resamplePhase
                            )
                        } else {
                            read / channels
                        }
                        val monSamples = monFrames * channels
                        if (monSamples > 0 && monitorPcm16Buf != null) {
                            val srcMon = if (needsMonitorResample) monitorResampledBuf else monitorFloatBuf
                            val monShorts = monitorPcm16Buf!!
                            for (i in 0 until monSamples) {
                                monShorts[i] = (srcMon[i].coerceIn(-1f, 1f) * 32767.0f).roundToInt()
                                    .coerceIn(-32768, 32767).toShort()
                            }
                            track.write(monShorts, 0, monSamples, AudioTrack.WRITE_NON_BLOCKING)
                        }
                    }

                    wavWriter?.enqueuePcm16(outPcm, read)
                    pcmFrameTap?.onPcm16(outPcm, read)
                } else if (pcmFloatReadBuf != null) {
                    val read = record.read(pcmFloatReadBuf!!, 0, pcmFloatReadBuf!!.size, AudioRecord.READ_BLOCKING)
                    if (read <= 0) {
                        if (read < 0 && ++consecutiveReadErrors >= 3) {
                            if (!attemptAudioRecordRecovery()) {
                                Thread.sleep(250L)
                            }
                        }
                        continue
                    }
                    consecutiveReadErrors = 0

                    System.arraycopy(pcmFloatReadBuf!!, 0, voiceFloatBuf, 0, read)
                    meter = processSeparateBuses(read)

                    if (track != null && monitorEnabled) {
                        if (needsMonitorResample) {
                            val inFrames = read / channels
                            val outFrames = dsp.resampleFloat(
                                inSamples = monitorFloatBuf,
                                inFrames = inFrames,
                                inChannels = channels,
                                inRate = format.captureSampleRate,
                                outSamples = monitorResampledBuf,
                                maxOutFrames = maxMonitorFrames,
                                outChannels = channels,
                                outRate = format.monitorSampleRate,
                                phaseState = resamplePhase
                            )
                            if (outFrames > 0) {
                                track.write(monitorResampledBuf, 0, outFrames * channels, AudioTrack.WRITE_NON_BLOCKING)
                            }
                        } else {
                            track.write(monitorFloatBuf, 0, read, AudioTrack.WRITE_NON_BLOCKING)
                        }
                    }

                    wavWriter?.enqueuePcmFloat(mixFloatBuf, read)
                    pcmFrameTap?.onPcmFloat(mixFloatBuf, read)
                } else {
                    break
                }

                if (meter.peakLeft > peakHoldL) peakHoldL = meter.peakLeft
                if (meter.peakRight > peakHoldR) peakHoldR = meter.peakRight
                rmsAccumL = meter.rmsLeft
                rmsAccumR = meter.rmsRight
                if (meter.clipped) clipLatch = true
                lastGateRedDb = meter.gateReductionDb
                lastAiSnrDb = meter.aiSnrDb
                lastCompGrDb = meter.compGrDb

                val now = SystemClock.elapsedRealtime()
                if (now - lastSilenceCheckMs >= 500L) {
                    lastSilenceCheckMs = now
                    silencedBySystem = runCatching {
                        record.activeRecordingConfiguration?.isClientSilenced == true
                    }.getOrDefault(false)
                }

                if (now - lastUiPublishMs >= 33L) {
                    lastUiPublishMs = now
                    val writer = wavWriter
                    val recBytes = writer?.bytesWritten ?: 0L
                    val recDurationMs = if (writer != null) {
                        if (format.bytesPerSecond > 0) (recBytes * 1000L) / format.bytesPerSecond
                        else now - recordingStartUptimeMs
                    } else 0L
                    val underruns = track?.underrunCount ?: 0

                    val snapshot = AudioMeterSnapshot(
                        peakLeft = peakHoldL,
                        peakRight = peakHoldR,
                        rmsLeft = rmsAccumL,
                        rmsRight = rmsAccumR,
                        clipped = clipLatch,
                        gateReductionDb = lastGateRedDb,
                        aiSnrDb = lastAiSnrDb,
                        compGrDb = lastCompGrDb
                    )
                    peakHoldL = 0f
                    peakHoldR = 0f
                    clipLatch = false

                    val estLatMs = computeEstimatedLatencyMs(format, currentNoiseMode)
                    val effMonDelay = if (monitorEnabled && monitorListenerDelayEnabled) monitorListenerDelayMs else 0

                    _state.update {
                        it.copy(
                            meters = snapshot,
                            isRecording = writer != null,
                            isSilencedBySystem = silencedBySystem,
                            recordingDurationMs = recDurationMs,
                            recordedBytes = recBytes,
                            currentRecordingName = writer?.displayName,
                            monitorUnderruns = underruns,
                            writerDroppedChunks = writer?.droppedChunks ?: 0L,
                            estimatedPipelineLatencyMs = estLatMs,
                            effectiveMonitorDelayMs = effMonDelay,
                            errorMessage = writer?.writeError ?: it.errorMessage
                        )
                    }
                }
            }
        } catch (t: Throwable) {
            _state.update {
                it.copy(errorMessage = "Audio loop stopped: ${t.message}")
            }
        } finally {
            runCatching { record.stop() }
            runCatching { record.release() }
            if (track != null) {
                runCatching { track.pause() }
                runCatching { track.flush() }
                runCatching { track.release() }
            }
        }
    }

    private fun limitAndMeterFloat(
        buf: FloatArray,
        sampleCount: Int,
        ch: Int,
        baseMeter: AudioMeterSnapshot
    ): AudioMeterSnapshot {
        val frames = sampleCount / max(1, ch)
        if (frames <= 0) return baseMeter

        val softClip = currentSoftLimiterEnabled
        val ceilingLin = 10.0.pow(currentLimiterCeilingDb.coerceIn(-6f, -0.5f) / 20.0).toFloat()
        val knee = ceilingLin * 0.88f
        val headroom = max(0.01f, ceilingLin - knee)

        var peakL = 0f
        var peakR = 0f
        var sumSqL = 0.0
        var sumSqR = 0.0
        var clipped = baseMeter.clipped

        for (i in 0 until sampleCount) {
            var v = buf[i]
            if (!v.isFinite()) {
                v = 0f
                clipped = true
            } else if (softClip) {
                val av = abs(v)
                if (av >= ceilingLin * 0.995f) clipped = true
                if (av > knee) {
                    val shaped = knee + headroom * tanh(((av - knee) / headroom).toDouble()).toFloat()
                    v = if (v >= 0f) shaped else -shaped
                }
            } else {
                if (abs(v) >= 0.999f) clipped = true
                v = v.coerceIn(-1f, 1f)
            }
            buf[i] = v

            val a = abs(v)
            if (ch == 1 || (i and 1) == 0) {
                if (a > peakL) peakL = a
                sumSqL += (v * v).toDouble()
            } else {
                if (a > peakR) peakR = a
                sumSqR += (v * v).toDouble()
            }
        }

        val invF = 1.0 / frames.toDouble()
        val rmsL = sqrt(sumSqL * invF).toFloat()
        val rmsR = if (ch == 1) rmsL else sqrt(sumSqR * invF).toFloat()
        return baseMeter.copy(
            peakLeft = peakL,
            peakRight = if (ch == 1) peakL else peakR,
            rmsLeft = rmsL,
            rmsRight = rmsR,
            clipped = clipped
        )
    }
}
