package com.hiresmic.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import com.hiresmic.core.model.AudioMeterSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

enum class YouTubeMixMode(val label: String) {
    MIC_AND_YOUTUBE("Mic + Media"),
    YOUTUBE_ONLY("Media Only")
}

data class YouTubeCaptureState(
    val isCapturing: Boolean = false,
    val mixMode: YouTubeMixMode = YouTubeMixMode.MIC_AND_YOUTUBE,
    val youtubeVolume: Float = 0.85f,
    val autoDuckEnabled: Boolean = false,
    val isDuckingNow: Boolean = false,
    val isReceivingAudio: Boolean = false,
    val captureSampleRate: Int = 48000,
    val errorMessage: String? = null
)

/**
 * Live system/YouTube audio capturer using Android AudioPlaybackCapture (MediaProjection).
 * Excludes this app's own UID to prevent headphone monitor feedback loops, and mixes AFTER
 * DspEngine so DeepFilterNet 3 / Gate noise suppression NEVER touches YouTube music/karaoke
 * while keeping noise suppression, EQ, and Reverb active on the microphone path.
 */
class YouTubeAudioCapturer {

    private val _state = MutableStateFlow(YouTubeCaptureState())
    val state: StateFlow<YouTubeCaptureState> = _state.asStateFlow()

    private val sessionLock = Any()
    private val captureRunning = AtomicBoolean(false)
    private val captureGeneration = AtomicLong(0L)

    @Volatile private var mediaProjection: MediaProjection? = null
    @Volatile private var projectionCallback: MediaProjection.Callback? = null
    @Volatile private var playbackRecord: AudioRecord? = null
    private var captureThread: Thread? = null

    @Volatile private var targetSampleRate: Int = 48000
    @Volatile private var targetChannels: Int = 2
    @Volatile private var mixMode: YouTubeMixMode = YouTubeMixMode.MIC_AND_YOUTUBE
    @Volatile private var youtubeVol: Float = 0.85f
    @Volatile private var autoDuckEnabled: Boolean = false

    val isCapturingActive: Boolean
        get() = captureRunning.get()

    val currentMixMode: YouTubeMixMode
        get() = mixMode

    private var duckGain: Float = 1.0f
    private var duckHoldSamples: Int = 0
    private var lastDuckUiUpdateMs: Long = 0L
    private var lastSignalUiUpdateMs: Long = 0L

    // ~250 ms capacity even at 192 kHz stereo (0.25 * 384000 = 96000)
    private val ringCapacity = 131072
    private val ringBuf = FloatArray(ringCapacity)
    @Volatile private var writePos = 0L
    @Volatile private var readPos = 0L

    fun updateEngineFormat(sampleRate: Int, channels: Int) {
        if (sampleRate > 0) targetSampleRate = sampleRate
        if (channels > 0) targetChannels = channels
    }

    fun setMixMode(newMode: YouTubeMixMode) {
        mixMode = newMode
        _state.update { it.copy(mixMode = newMode, isDuckingNow = false) }
    }

    fun setYouTubeVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 2f)
        youtubeVol = clamped
        _state.update { it.copy(youtubeVolume = clamped) }
    }

    fun setAutoDuck(enabled: Boolean) {
        autoDuckEnabled = enabled
        if (!enabled) duckGain = 1.0f
        _state.update { it.copy(autoDuckEnabled = enabled, isDuckingNow = false) }
    }

    fun reportError(message: String?) {
        _state.update { it.copy(errorMessage = message) }
    }

    @SuppressLint("MissingPermission")
    fun start(projection: MediaProjection): Boolean {
        synchronized(sessionLock) {
            stopInternal()

            val config = try {
                AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .excludeUid(Process.myUid())
                    .build()
            } catch (t: Throwable) {
                runCatching { projection.stop() }
                _state.update {
                    it.copy(
                        isCapturing = false,
                        isReceivingAudio = false,
                        errorMessage = "Playback capture unavailable: ${t.message}"
                    )
                }
                return false
            }

            val opened = openPlaybackAudioRecord(config)
            if (opened == null) {
                runCatching { projection.stop() }
                _state.update {
                    it.copy(
                        isCapturing = false,
                        isReceivingAudio = false,
                        errorMessage = "Could not open internal playback capture stream."
                    )
                }
                return false
            }

            val (record, capRate, capChannels, chunkSamples) = opened
            val gen = captureGeneration.incrementAndGet()

            val cb = object : MediaProjection.Callback() {
                override fun onStop() {
                    if (captureGeneration.get() == gen) {
                        stop()
                    }
                }
            }
            projection.registerCallback(cb, Handler(Looper.getMainLooper()))

            mediaProjection = projection
            projectionCallback = cb
            playbackRecord = record
            writePos = 0L
            readPos = 0L
            duckGain = 1.0f
            duckHoldSamples = 0
            captureRunning.set(true)

            _state.update {
                it.copy(
                    isCapturing = true,
                    isReceivingAudio = false,
                    captureSampleRate = capRate,
                    errorMessage = null
                )
            }

            captureThread = Thread(
                { runCaptureLoop(gen, record, capRate, capChannels, chunkSamples) },
                "HiResMic-YouTubeCap"
            ).apply {
                isDaemon = true
                start()
            }
            return true
        }
    }

    fun stop() {
        synchronized(sessionLock) {
            stopInternal()
        }
    }

    private fun stopInternal() {
        captureGeneration.incrementAndGet()
        captureRunning.set(false)

        val record = playbackRecord
        playbackRecord = null
        runCatching { record?.stop() }

        val thread = captureThread
        captureThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(1500L) }
        }
        runCatching { record?.release() }

        val proj = mediaProjection
        val cb = projectionCallback
        mediaProjection = null
        projectionCallback = null
        if (proj != null && cb != null) {
            runCatching { proj.unregisterCallback(cb) }
        }
        runCatching { proj?.stop() }

        readPos = 0L
        writePos = 0L
        duckGain = 1.0f
        duckHoldSamples = 0

        _state.update {
            it.copy(
                isCapturing = false,
                isReceivingAudio = false,
                isDuckingNow = false
            )
        }
    }

    /**
     * Reads & auto-ducks scaled YouTube capture samples into [outBuf] without mutating voice samples.
     * Keeps low ~12-35ms buffering for responsive karaoke singing without drift or lag.
     */
    fun fillYouTubeBufferFloat(
        outBuf: FloatArray,
        sampleCount: Int,
        sampleRate: Int,
        channels: Int,
        micRms: Float
    ): Boolean {
        updateEngineFormat(sampleRate, channels)
        if (!captureRunning.get() || sampleCount <= 0) {
            outBuf.fill(0f, 0, min(sampleCount, outBuf.size))
            return false
        }
        val ch = max(1, channels)
        val baseYtGain = youtubeVol.coerceIn(0f, 2f)
        val effYtGain = if (mixMode == YouTubeMixMode.MIC_AND_YOUTUBE && autoDuckEnabled) {
            stepDuckEnvelope(micRms, sampleCount, sampleRate, ch) * baseYtGain
        } else {
            duckGain = 1.0f
            baseYtGain
        }
        val count = min(sampleCount, outBuf.size)
        for (i in 0 until count) {
            outBuf[i] = readNextRingSample() * effYtGain
        }
        return true
    }

    fun mixPostDspPcm16(
        samples: ShortArray,
        sampleCount: Int,
        sampleRate: Int,
        channels: Int,
        micVol: Float,
        softLimiterEnabled: Boolean,
        limiterCeilingDb: Float,
        baseMeter: AudioMeterSnapshot
    ): AudioMeterSnapshot {
        updateEngineFormat(sampleRate, channels)
        if (!captureRunning.get() || sampleCount <= 0) return baseMeter

        val ch = max(1, channels)
        val frames = sampleCount / ch
        if (frames <= 0) return baseMeter

        val curMode = mixMode
        val mGain = if (curMode == YouTubeMixMode.YOUTUBE_ONLY) 0f else micVol.coerceIn(0f, 2f)
        val baseYtGain = youtubeVol.coerceIn(0f, 2f)

        val effYtGain = if (curMode == YouTubeMixMode.MIC_AND_YOUTUBE && autoDuckEnabled) {
            var sumSq = 0.0
            for (i in 0 until sampleCount) {
                val v = (samples[i] / 32768.0) * mGain
                sumSq += v * v
            }
            val rms = sqrt(sumSq / max(1, sampleCount)).toFloat()
            stepDuckEnvelope(rms, sampleCount, sampleRate, ch) * baseYtGain
        } else {
            duckGain = 1.0f
            baseYtGain
        }

        val ceilingLin = dbToLinear(limiterCeilingDb).coerceIn(0.25f, 0.995f)
        var peakL = 0f
        var peakR = 0f
        var sumSqL = 0.0
        var sumSqR = 0.0
        var clipped = baseMeter.clipped

        for (i in 0 until sampleCount) {
            val micSample = (samples[i] / 32768.0f) * mGain
            val ytSample = readNextRingSample() * effYtGain
            var mixed = micSample + ytSample
            if (softLimiterEnabled) {
                val shaped = applySoftLimiter(mixed, ceilingLin)
                if (abs(mixed) >= ceilingLin * 0.995f) clipped = true
                mixed = shaped
            } else {
                if (!mixed.isFinite()) {
                    mixed = 0f
                    clipped = true
                }
                if (abs(mixed) >= 0.999f) clipped = true
                mixed = mixed.coerceIn(-1.0f, 1.0f)
            }

            samples[i] = (mixed.coerceIn(-1.0f, 1.0f) * 32767.0f).roundToInt().coerceIn(-32768, 32767).toShort()
            val a = abs(mixed)
            if (ch == 1 || (i and 1) == 0) {
                if (a > peakL) peakL = a
                sumSqL += (mixed * mixed).toDouble()
            } else {
                if (a > peakR) peakR = a
                sumSqR += (mixed * mixed).toDouble()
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

    fun mixPostDspPcmFloat(
        samples: FloatArray,
        sampleCount: Int,
        sampleRate: Int,
        channels: Int,
        micVol: Float,
        softLimiterEnabled: Boolean,
        limiterCeilingDb: Float,
        baseMeter: AudioMeterSnapshot
    ): AudioMeterSnapshot {
        updateEngineFormat(sampleRate, channels)
        if (!captureRunning.get() || sampleCount <= 0) return baseMeter

        val ch = max(1, channels)
        val frames = sampleCount / ch
        if (frames <= 0) return baseMeter

        val curMode = mixMode
        val mGain = if (curMode == YouTubeMixMode.YOUTUBE_ONLY) 0f else micVol.coerceIn(0f, 2f)
        val baseYtGain = youtubeVol.coerceIn(0f, 2f)

        val effYtGain = if (curMode == YouTubeMixMode.MIC_AND_YOUTUBE && autoDuckEnabled) {
            var sumSq = 0.0
            for (i in 0 until sampleCount) {
                val v = samples[i].toDouble() * mGain
                sumSq += v * v
            }
            val rms = sqrt(sumSq / max(1, sampleCount)).toFloat()
            stepDuckEnvelope(rms, sampleCount, sampleRate, ch) * baseYtGain
        } else {
            duckGain = 1.0f
            baseYtGain
        }

        val ceilingLin = dbToLinear(limiterCeilingDb).coerceIn(0.25f, 0.995f)
        var peakL = 0f
        var peakR = 0f
        var sumSqL = 0.0
        var sumSqR = 0.0
        var clipped = baseMeter.clipped

        for (i in 0 until sampleCount) {
            val micSample = samples[i] * mGain
            val ytSample = readNextRingSample() * effYtGain
            var mixed = micSample + ytSample
            if (softLimiterEnabled) {
                val shaped = applySoftLimiter(mixed, ceilingLin)
                if (abs(mixed) >= ceilingLin * 0.995f) clipped = true
                mixed = shaped
            } else {
                if (!mixed.isFinite()) {
                    mixed = 0f
                    clipped = true
                }
                if (abs(mixed) >= 0.999f) clipped = true
                mixed = mixed.coerceIn(-1.0f, 1.0f)
            }

            samples[i] = mixed
            val a = abs(mixed)
            if (ch == 1 || (i and 1) == 0) {
                if (a > peakL) peakL = a
                sumSqL += (mixed * mixed).toDouble()
            } else {
                if (a > peakR) peakR = a
                sumSqR += (mixed * mixed).toDouble()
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

    private fun runCaptureLoop(
        gen: Long,
        record: AudioRecord,
        capRate: Int,
        capChannels: Int,
        chunkSamples: Int
    ) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buf = ShortArray(chunkSamples)
        var srcPhase = 0.0
        var receiving = false

        try {
            record.startRecording()
            while (captureRunning.get() && captureGeneration.get() == gen) {
                val read = record.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                if (read <= 0) {
                    if (read < 0) break
                    continue
                }

                var sumSq = 0.0
                for (i in 0 until read) {
                    val v = buf[i] / 32768.0
                    sumSq += v * v
                }
                val rms = sqrt(sumSq / max(1, read)).toFloat()
                val nowActive = rms > 0.001f
                val now = SystemClock.elapsedRealtime()
                if (nowActive != receiving || now - lastSignalUiUpdateMs >= 450L) {
                    receiving = nowActive
                    lastSignalUiUpdateMs = now
                    _state.update { it.copy(isReceivingAudio = nowActive) }
                }

                srcPhase = resampleAndEnqueue(buf, read, capRate, capChannels, srcPhase)
            }
        } catch (t: Throwable) {
            if (captureGeneration.get() == gen && captureRunning.get()) {
                _state.update { it.copy(errorMessage = "YouTube capture error: ${t.message}") }
            }
        } finally {
            if (captureGeneration.get() == gen) {
                captureRunning.set(false)
                _state.update { it.copy(isCapturing = false, isReceivingAudio = false, isDuckingNow = false) }
            }
        }
    }

    private fun resampleAndEnqueue(
        pcm: ShortArray,
        sampleCount: Int,
        srcRate: Int,
        srcChannels: Int,
        startPhase: Double
    ): Double {
        val dstRate = max(8000, targetSampleRate)
        val dstCh = targetChannels.coerceIn(1, 2)
        val srcFrames = sampleCount / max(1, srcChannels)
        if (srcFrames <= 0) return startPhase

        val maxFillSamples = ((dstRate * dstCh) * 0.035f).toInt().coerceIn(2048, ringCapacity - 4096)
        val keepSamples = ((dstRate * dstCh) * 0.012f).toInt().coerceIn(1024, maxFillSamples)
        val filled = writePos - readPos
        if (filled > maxFillSamples) {
            readPos = writePos - keepSamples
        }

        val step = srcRate.toDouble() / dstRate.toDouble()
        var pos = startPhase
        val capMask = ringCapacity - 1
        var wp = writePos

        while (pos < srcFrames.toDouble()) {
            val f0 = pos.toInt().coerceIn(0, srcFrames - 1)
            val f1 = min(f0 + 1, srcFrames - 1)
            val frac = (pos - f0).toFloat()

            for (c in 0 until dstCh) {
                val s0 = if (dstCh == 1 && srcChannels >= 2) {
                    (pcm[f0 * srcChannels] + pcm[f0 * srcChannels + 1]) * 0.5f / 32768.0f
                } else {
                    pcm[f0 * srcChannels + min(c, srcChannels - 1)] / 32768.0f
                }
                val s1 = if (dstCh == 1 && srcChannels >= 2) {
                    (pcm[f1 * srcChannels] + pcm[f1 * srcChannels + 1]) * 0.5f / 32768.0f
                } else {
                    pcm[f1 * srcChannels + min(c, srcChannels - 1)] / 32768.0f
                }
                ringBuf[(wp and capMask.toLong()).toInt()] = s0 + (s1 - s0) * frac
                wp++
            }
            pos += step
        }
        writePos = wp
        return max(0.0, pos - srcFrames.toDouble())
    }

    private fun readNextRingSample(): Float {
        val r = readPos
        if (r >= writePos) return 0f
        val s = ringBuf[(r and (ringCapacity - 1).toLong()).toInt()]
        readPos = r + 1L
        return s
    }

    private fun stepDuckEnvelope(rms: Float, sampleCount: Int, sampleRate: Int, channels: Int): Float {
        val voiceThreshold = 0.025f
        val frames = max(1, sampleCount / max(1, channels))
        val holdLimit = (sampleRate * 0.35f).toInt()

        if (rms >= voiceThreshold) {
            duckHoldSamples = holdLimit
        } else if (duckHoldSamples > 0) {
            duckHoldSamples = max(0, duckHoldSamples - frames)
        }

        val targetDuck = if (duckHoldSamples > 0) 0.26f else 1.0f
        val coeff = if (targetDuck < duckGain) 0.35f else 0.08f
        duckGain += (targetDuck - duckGain) * coeff

        val now = SystemClock.elapsedRealtime()
        if (now - lastDuckUiUpdateMs >= 160L) {
            lastDuckUiUpdateMs = now
            val active = duckHoldSamples > 0
            if (_state.value.isDuckingNow != active) {
                _state.update { it.copy(isDuckingNow = active) }
            }
        }
        return duckGain
    }

    @SuppressLint("MissingPermission")
    private fun openPlaybackAudioRecord(config: AudioPlaybackCaptureConfiguration): OpenedPlaybackRecord? {
        val candidates = listOf(
            48000 to AudioFormat.CHANNEL_IN_STEREO,
            44100 to AudioFormat.CHANNEL_IN_STEREO,
            48000 to AudioFormat.CHANNEL_IN_MONO,
            44100 to AudioFormat.CHANNEL_IN_MONO
        )
        for ((rate, chMask) in candidates) {
            val channels = if (chMask == AudioFormat.CHANNEL_IN_STEREO) 2 else 1
            val minBuf = AudioRecord.getMinBufferSize(rate, chMask, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) continue
            val chunkFrames = max(128, rate / 200) // ~5ms low-latency karaoke chunks
            val chunkSamples = chunkFrames * channels
            val bufBytes = max(minBuf, chunkSamples * 2 * 3)
            val record = runCatching {
                AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(config)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(chMask)
                            .build()
                    )
                    .setBufferSizeInBytes(bufBytes)
                    .build()
            }.getOrNull()
            if (record != null && record.state == AudioRecord.STATE_INITIALIZED) {
                return OpenedPlaybackRecord(record, rate, channels, chunkSamples)
            }
            runCatching { record?.release() }
        }
        return null
    }

    private data class OpenedPlaybackRecord(
        val record: AudioRecord,
        val sampleRate: Int,
        val channels: Int,
        val chunkSamples: Int
    )

    companion object {
        private fun dbToLinear(db: Float): Float = 10.0.pow(db.coerceIn(-24f, 6f) / 20.0).toFloat()

        private fun applySoftLimiter(x: Float, ceiling: Float): Float {
            if (!x.isFinite()) return 0f
            val knee = ceiling * 0.88f
            val headroom = max(0.01f, ceiling - knee)
            val ax = abs(x)
            if (ax <= knee) return x
            val shaped = knee + headroom * tanh(((ax - knee) / headroom).toDouble()).toFloat()
            return if (x >= 0f) shaped else -shaped
        }
    }
}
