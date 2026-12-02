package com.hiresmic.audio

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import com.hiresmic.core.model.AudioMeterSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlin.random.Random

enum class StreamSourceMode(val label: String) {
    MIC_ONLY("Mic"),
    MUSIC_ONLY("Music"),
    MIC_AND_MUSIC("Mic + Music")
}

enum class MusicLoopMode(val label: String) {
    ALL("Loop All"),
    ONE("Loop One"),
    OFF("No Loop");

    fun next(): MusicLoopMode = when (this) {
        ALL -> ONE
        ONE -> OFF
        OFF -> ALL
    }
}

data class MusicTrack(
    val uri: Uri,
    val title: String,
    val formatTag: String = "AUDIO",
    val durationMs: Long = 0L,
    val cachedPath: String? = null
)

data class MusicStreamState(
    val mode: StreamSourceMode = StreamSourceMode.MIC_ONLY,
    val tracks: List<MusicTrack> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val loopMode: MusicLoopMode = MusicLoopMode.ALL,
    val shuffle: Boolean = false,
    val autoDuckEnabled: Boolean = false,
    val isDuckingNow: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val micVolume: Float = 1.0f,
    val musicVolume: Float = 0.85f,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val errorMessage: String? = null
) {
    val currentTrack: MusicTrack?
        get() = tracks.getOrNull(currentIndex)
}

/**
 * Real-time GlassMic-grade music decoder & PCM mixer for Hi-Res Audio.
 * Features:
 *  - Decodes MP3, WAV, FLAC, M4A, AAC, OGG, OPUS (16-bit & 32-bit float PCM) via MediaExtractor + MediaCodec
 *  - Low-latency (~350ms max fill) ring buffer with accurate compensated timeline reporting
 *  - Generation-guarded decoder lifecycle (zero race conditions on rapid Play/Pause/Next/Prev/Seek)
 *  - On-the-fly resampling, speed control, voice auto-ducking & live mixed meter telemetry
 */
class MusicStreamMixer(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_LIBRARY, Context.MODE_PRIVATE)
    private val cacheDir = File(context.filesDir, "music_library").apply { mkdirs() }
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "HiRes-MusicLibraryIO").apply { isDaemon = true }
    }

    private val _state = MutableStateFlow(MusicStreamState())
    val state: StateFlow<MusicStreamState> = _state.asStateFlow()

    private val trackList = CopyOnWriteArrayList<MusicTrack>()
    private val decoderRunning = AtomicBoolean(false)
    private val decodeGeneration = AtomicLong(0L)
    private var decoderThread: Thread? = null

    @Volatile private var targetSampleRate: Int = 48000
    @Volatile private var targetChannels: Int = 2
    @Volatile private var mode: StreamSourceMode = StreamSourceMode.MIC_ONLY
    @Volatile private var micVol: Float = 1.0f
    @Volatile private var musicVol: Float = 0.85f
    @Volatile private var loopMode: MusicLoopMode = MusicLoopMode.ALL
    @Volatile private var shuffleEnabled: Boolean = false
    @Volatile private var autoDuckEnabled: Boolean = false
    @Volatile private var playbackSpeed: Float = 1.0f
    @Volatile private var isPlaying: Boolean = false
    @Volatile private var currentIndex: Int = -1
    @Volatile private var pendingSeekMs: Long = -1L

    init {
        restoreLibrary()
    }

    val currentMode: StreamSourceMode
        get() = mode

    val currentMicVolume: Float
        get() = micVol

    private var duckGain: Float = 1.0f
    private var duckHoldSamples: Int = 0
    private var lastDuckUiUpdateMs: Long = 0L
    private var smoothedMicGain: Float = 1.0f

    // Backing capacity >= 192 kHz stereo * ~0.35s, dynamically throttled to ~350ms fill at current rate
    private val ringCapacity = 131072
    private val ringBuf = FloatArray(ringCapacity)
    @Volatile private var writePos = 0L
    @Volatile private var readPos = 0L

    fun setStreamMode(newMode: StreamSourceMode) {
        mode = newMode
        _state.update { it.copy(mode = newMode, isDuckingNow = false) }
        persistLibraryMeta()
    }

    fun setMicVolume(vol: Float) {
        micVol = vol.coerceIn(0f, 2f)
        _state.update { it.copy(micVolume = micVol) }
        persistLibraryMeta()
    }

    fun setMusicVolume(vol: Float) {
        musicVol = vol.coerceIn(0f, 2f)
        _state.update { it.copy(musicVolume = musicVol) }
        persistLibraryMeta()
    }

    fun cycleLoopMode() {
        val next = loopMode.next()
        loopMode = next
        _state.update { it.copy(loopMode = next) }
        persistLibraryMeta()
    }

    fun setShuffle(enabled: Boolean) {
        shuffleEnabled = enabled
        _state.update { it.copy(shuffle = enabled) }
        persistLibraryMeta()
    }

    fun setAutoDuck(enabled: Boolean) {
        autoDuckEnabled = enabled
        if (!enabled) duckGain = 1.0f
        _state.update { it.copy(autoDuckEnabled = enabled, isDuckingNow = false) }
        persistLibraryMeta()
    }

    fun setPlaybackSpeed(speed: Float) {
        playbackSpeed = speed.coerceIn(0.5f, 2.0f)
        _state.update { it.copy(playbackSpeed = playbackSpeed) }
        persistLibraryMeta()
    }

    fun addTracks(uris: List<Uri>) {
        if (uris.isEmpty()) return
        ioExecutor.execute {
            val persistedUris = runCatching {
                context.contentResolver.persistedUriPermissions.map { it.uri }.toSet()
            }.getOrDefault(emptySet())

            var addedAny = false
            for (uri in uris) {
                var isPersistable = uri in persistedUris
                if (!isPersistable) {
                    val took = runCatching {
                        context.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                        true
                    }.getOrDefault(false)
                    if (took) {
                        isPersistable = runCatching {
                            context.contentResolver.persistedUriPermissions.any { it.uri == uri }
                        }.getOrDefault(false)
                    }
                }

                val rawName = queryDisplayName(uri) ?: uri.lastPathSegment ?: "Audio Track"
                val ext = rawName.substringAfterLast('.', "").uppercase(Locale.US)
                val formatTag = if (ext.length in 2..5) ext else "AUDIO"
                val cleanTitle = rawName.substringBeforeLast('.').ifBlank { rawName }

                // If Android file picker gave a temporary non-persistable URI, cache locally so library never loses it
                var cachedPath: String? = null
                if (!isPersistable) {
                    cachedPath = copyTrackToLocalCache(uri, rawName)
                }

                val dur = if (cachedPath != null) queryDurationMsPath(cachedPath) else queryDurationMs(uri)

                val alreadyExists = trackList.any { existing ->
                    existing.uri == uri || (existing.title == cleanTitle && dur > 0L && existing.durationMs == dur)
                }
                if (!alreadyExists) {
                    trackList.add(
                        MusicTrack(
                            uri = uri,
                            title = cleanTitle,
                            formatTag = formatTag,
                            durationMs = dur,
                            cachedPath = cachedPath
                        )
                    )
                    addedAny = true
                }
            }

            if (addedAny || currentIndex < 0) {
                val firstIdx = if (currentIndex < 0 && trackList.isNotEmpty()) 0 else currentIndex
                currentIndex = firstIdx
                persistLibraryAll()
                _state.update {
                    it.copy(
                        tracks = trackList.toList(),
                        currentIndex = currentIndex,
                        durationMs = trackList.getOrNull(currentIndex)?.durationMs ?: 0L,
                        errorMessage = null
                    )
                }
            }
        }
    }

    fun removeTrack(index: Int) {
        if (index !in trackList.indices) return
        val wasPlayingCurrent = (index == currentIndex && isPlaying)
        val removed = trackList.removeAt(index)
        removed.cachedPath?.let { path ->
            ioExecutor.execute { runCatching { File(path).delete() } }
        }
        if (trackList.isEmpty()) {
            stop()
            currentIndex = -1
        } else if (index < currentIndex) {
            currentIndex -= 1
        } else if (index == currentIndex) {
            currentIndex = min(currentIndex, trackList.size - 1)
            if (wasPlayingCurrent) {
                persistLibraryAll()
                playTrack(currentIndex)
                return
            }
        }
        persistLibraryAll()
        _state.update {
            it.copy(
                tracks = trackList.toList(),
                currentIndex = currentIndex,
                durationMs = trackList.getOrNull(currentIndex)?.durationMs ?: 0L
            )
        }
    }

    fun clearTracks() {
        stop()
        val oldPaths = trackList.mapNotNull { it.cachedPath }
        trackList.clear()
        currentIndex = -1
        persistLibraryAll()
        if (oldPaths.isNotEmpty()) {
            ioExecutor.execute {
                oldPaths.forEach { p -> runCatching { File(p).delete() } }
            }
        }
        _state.update {
            it.copy(
                tracks = emptyList(),
                currentIndex = -1,
                positionMs = 0L,
                durationMs = 0L,
                isDuckingNow = false
            )
        }
    }

    fun playTrack(index: Int) {
        if (index !in trackList.indices) return
        stopDecoder()
        currentIndex = index
        isPlaying = true
        if (mode == StreamSourceMode.MIC_ONLY) {
            mode = StreamSourceMode.MIC_AND_MUSIC
        }
        persistLibraryMeta()
        val track = trackList[index]
        _state.update {
            it.copy(
                mode = mode,
                currentIndex = index,
                isPlaying = true,
                positionMs = 0L,
                durationMs = track.durationMs,
                errorMessage = null
            )
        }
        startDecoder(track)
    }

    fun togglePlayPause() {
        if (trackList.isEmpty()) return
        if (currentIndex !in trackList.indices) {
            playTrack(0)
            return
        }
        if (isPlaying) {
            isPlaying = false
            _state.update { it.copy(isPlaying = false, isDuckingNow = false) }
        } else {
            isPlaying = true
            if (mode == StreamSourceMode.MIC_ONLY) {
                mode = StreamSourceMode.MIC_AND_MUSIC
            }
            _state.update { it.copy(isPlaying = true, mode = mode) }
            if (!decoderRunning.get()) {
                startDecoder(trackList[currentIndex])
            }
        }
    }

    fun nextTrack() {
        if (trackList.isEmpty()) return
        val next = pickNextIndex(forceAdvance = true)
        if (next >= 0) playTrack(next)
    }

    fun prevTrack() {
        if (trackList.isEmpty()) return
        val prev = if (currentIndex <= 0) trackList.size - 1 else currentIndex - 1
        playTrack(prev)
    }

    fun seekToMs(ms: Long) {
        pendingSeekMs = ms.coerceAtLeast(0L)
        readPos = writePos
        _state.update { it.copy(positionMs = pendingSeekMs) }
    }

    fun stop() {
        decodeGeneration.incrementAndGet()
        isPlaying = false
        stopDecoder()
        readPos = 0L
        writePos = 0L
        duckGain = 1.0f
        _state.update { it.copy(isPlaying = false, positionMs = 0L, isDuckingNow = false) }
    }

    fun updateEngineFormat(sampleRate: Int, channels: Int) {
        if (sampleRate > 0) targetSampleRate = sampleRate
        if (channels > 0) targetChannels = channels
    }

    /**
     * Mixes Mic + Music BEFORE DspEngine runs so Noise Suppression (DF3 / Gate), Freq Range, EQ,
     * Reverb, Compressor, Limiter, and Metering process everything uniformly (Mic Only, Music Only,
     * and Mic + Music), while keeping mic mute isolated from music playback.
     *
     * @return true if this method handled mic pre-gain/mute + music mix (caller passes applyPreGain = false to DSP),
     *         or false if in MIC_ONLY at unity volume (caller passes applyPreGain = true to DSP).
     */
    fun preparePreDspPcm16(
        samples: ShortArray,
        sampleCount: Int,
        sampleRate: Int,
        channels: Int,
        micPreGainDb: Float,
        micMuted: Boolean
    ): Boolean {
        updateEngineFormat(sampleRate, channels)
        val curMode = mode
        val targetMicGain = if (curMode == StreamSourceMode.MUSIC_ONLY || micMuted) {
            0f
        } else {
            10.0.pow(micPreGainDb.coerceIn(-24.0f, 36.0f) / 20.0).toFloat() * micVol
        }

        if (curMode == StreamSourceMode.MIC_ONLY && micVol == 1.0f) {
            smoothedMicGain = targetMicGain
            return false
        }

        val ch = max(1, channels)
        val frames = sampleCount / ch
        if (frames <= 0) return true

        val playMusic = isPlaying && (curMode == StreamSourceMode.MUSIC_ONLY || curMode == StreamSourceMode.MIC_AND_MUSIC)
        val baseMusGain = if (playMusic) musicVol else 0f

        if (curMode == StreamSourceMode.MUSIC_ONLY) {
            smoothedMicGain = 0f
            duckGain = 1.0f
            for (i in 0 until sampleCount) {
                val musSample = if (playMusic) readNextMusicSample() * baseMusGain else 0f
                val shaped = softClampPreDsp(musSample)
                samples[i] = (shaped.coerceIn(-1.0f, 1.0f) * 32767.0f).roundToInt().coerceIn(-32768, 32767).toShort()
            }
            return true
        }

        val alpha = 1.0f - exp(-1.0f / max(1.0f, sampleRate * 0.005f))
        var g = smoothedMicGain
        var duckSumSq = 0.0
        for (f in 0 until frames) {
            g += alpha * (targetMicGain - g)
            for (c in 0 until ch) {
                val idx = f * ch + c
                val micVal = (samples[idx] / 32768.0f) * g
                duckSumSq += (micVal * micVal).toDouble()
                samples[idx] = (softClampPreDsp(micVal).coerceIn(-1.0f, 1.0f) * 32767.0f)
                    .roundToInt().coerceIn(-32768, 32767).toShort()
            }
        }
        smoothedMicGain = g

        if (!playMusic) {
            duckGain = 1.0f
            return true
        }

        val effMusGain = if (autoDuckEnabled) {
            val rms = sqrt(duckSumSq / max(1, sampleCount)).toFloat()
            stepDuckEnvelope(rms, sampleCount, sampleRate, ch) * baseMusGain
        } else {
            duckGain = 1.0f
            baseMusGain
        }

        for (i in 0 until sampleCount) {
            val micSample = samples[i] / 32768.0f
            val musSample = readNextMusicSample() * effMusGain
            val mixed = softClampPreDsp(micSample + musSample)
            samples[i] = (mixed.coerceIn(-1.0f, 1.0f) * 32767.0f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        return true
    }

    fun preparePreDspPcmFloat(
        samples: FloatArray,
        sampleCount: Int,
        sampleRate: Int,
        channels: Int,
        micPreGainDb: Float,
        micMuted: Boolean
    ): Boolean {
        updateEngineFormat(sampleRate, channels)
        val curMode = mode
        val targetMicGain = if (curMode == StreamSourceMode.MUSIC_ONLY || micMuted) {
            0f
        } else {
            10.0.pow(micPreGainDb.coerceIn(-24.0f, 36.0f) / 20.0).toFloat() * micVol
        }

        if (curMode == StreamSourceMode.MIC_ONLY && micVol == 1.0f) {
            smoothedMicGain = targetMicGain
            return false
        }

        val ch = max(1, channels)
        val frames = sampleCount / ch
        if (frames <= 0) return true

        val playMusic = isPlaying && (curMode == StreamSourceMode.MUSIC_ONLY || curMode == StreamSourceMode.MIC_AND_MUSIC)
        val baseMusGain = if (playMusic) musicVol else 0f

        if (curMode == StreamSourceMode.MUSIC_ONLY) {
            smoothedMicGain = 0f
            duckGain = 1.0f
            for (i in 0 until sampleCount) {
                samples[i] = if (playMusic) readNextMusicSample() * baseMusGain else 0f
            }
            return true
        }

        val alpha = 1.0f - exp(-1.0f / max(1.0f, sampleRate * 0.005f))
        var g = smoothedMicGain
        var duckSumSq = 0.0
        for (f in 0 until frames) {
            g += alpha * (targetMicGain - g)
            for (c in 0 until ch) {
                val idx = f * ch + c
                val micVal = samples[idx] * g
                duckSumSq += (micVal * micVal).toDouble()
                samples[idx] = micVal
            }
        }
        smoothedMicGain = g

        if (!playMusic) {
            duckGain = 1.0f
            return true
        }

        val effMusGain = if (autoDuckEnabled) {
            val rms = sqrt(duckSumSq / max(1, sampleCount)).toFloat()
            stepDuckEnvelope(rms, sampleCount, sampleRate, ch) * baseMusGain
        } else {
            duckGain = 1.0f
            baseMusGain
        }

        for (i in 0 until sampleCount) {
            samples[i] = samples[i] + readNextMusicSample() * effMusGain
        }
        return true
    }

    private fun softClampPreDsp(x: Float): Float {
        val ax = abs(x)
        if (ax <= 0.92f) return x
        val shaped = 0.92f + 0.075f * tanh(((ax - 0.92f) / 0.075f).toDouble()).toFloat()
        return if (x >= 0f) shaped else -shaped
    }

    /**
     * Reads & auto-ducks scaled local music samples into [outBuf] without mutating voice samples.
     */
    fun fillMusicBufferFloat(
        outBuf: FloatArray,
        sampleCount: Int,
        sampleRate: Int,
        channels: Int,
        micRms: Float
    ): Boolean {
        updateEngineFormat(sampleRate, channels)
        val curMode = mode
        val playMusic = isPlaying && (curMode == StreamSourceMode.MUSIC_ONLY || curMode == StreamSourceMode.MIC_AND_MUSIC)
        val count = min(sampleCount, outBuf.size)
        if (!playMusic || count <= 0) {
            if (count > 0) outBuf.fill(0f, 0, count)
            duckGain = 1.0f
            return false
        }
        val ch = max(1, channels)
        val baseMusGain = musicVol.coerceIn(0f, 2f)
        val effMusGain = if (curMode == StreamSourceMode.MIC_AND_MUSIC && autoDuckEnabled) {
            stepDuckEnvelope(micRms, count, sampleRate, ch) * baseMusGain
        } else {
            duckGain = 1.0f
            baseMusGain
        }
        for (i in 0 until count) {
            outBuf[i] = readNextMusicSample() * effMusGain
        }
        return true
    }

    fun mixIntoPcm16(
        samples: ShortArray,
        sampleCount: Int,
        sampleRate: Int,
        channels: Int,
        baseMeter: AudioMeterSnapshot
    ): AudioMeterSnapshot {
        updateEngineFormat(sampleRate, channels)
        val curMode = mode
        if (curMode == StreamSourceMode.MIC_ONLY && micVol == 1.0f) return baseMeter

        val playMusic = isPlaying && (curMode == StreamSourceMode.MUSIC_ONLY || curMode == StreamSourceMode.MIC_AND_MUSIC)
        val mGain = if (curMode == StreamSourceMode.MUSIC_ONLY) 0f else micVol
        val baseMusGain = if (playMusic) musicVol else 0f

        val effMusGain = if (playMusic && curMode == StreamSourceMode.MIC_AND_MUSIC && autoDuckEnabled) {
            computeDuckGainPcm16(samples, sampleCount, mGain, sampleRate, channels) * baseMusGain
        } else {
            duckGain = 1.0f
            baseMusGain
        }

        val ch = max(1, channels)
        val frames = sampleCount / ch
        var peakL = 0f
        var peakR = 0f
        var sumSqL = 0.0
        var sumSqR = 0.0
        var clipped = baseMeter.clipped

        for (i in 0 until sampleCount) {
            val micSample = (samples[i] / 32768.0f) * mGain
            val musSample = if (playMusic) readNextMusicSample() * effMusGain else 0f
            val raw = if (curMode == StreamSourceMode.MIC_AND_MUSIC && playMusic) {
                tanh((micSample + musSample).toDouble()).toFloat()
            } else {
                micSample + musSample
            }
            if (abs(raw) >= 0.999f) clipped = true
            val out = raw.coerceIn(-1.0f, 1.0f)
            samples[i] = (out * 32767.0f).roundToInt().coerceIn(-32768, 32767).toShort()

            val a = abs(out)
            if (ch == 1 || (i and 1) == 0) {
                if (a > peakL) peakL = a
                sumSqL += out * out
            } else {
                if (a > peakR) peakR = a
                sumSqR += out * out
            }
        }
        if (frames <= 0) return baseMeter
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

    fun mixIntoPcmFloat(
        samples: FloatArray,
        sampleCount: Int,
        sampleRate: Int,
        channels: Int,
        baseMeter: AudioMeterSnapshot
    ): AudioMeterSnapshot {
        updateEngineFormat(sampleRate, channels)
        val curMode = mode
        if (curMode == StreamSourceMode.MIC_ONLY && micVol == 1.0f) return baseMeter

        val playMusic = isPlaying && (curMode == StreamSourceMode.MUSIC_ONLY || curMode == StreamSourceMode.MIC_AND_MUSIC)
        val mGain = if (curMode == StreamSourceMode.MUSIC_ONLY) 0f else micVol
        val baseMusGain = if (playMusic) musicVol else 0f

        val effMusGain = if (playMusic && curMode == StreamSourceMode.MIC_AND_MUSIC && autoDuckEnabled) {
            computeDuckGainFloat(samples, sampleCount, mGain, sampleRate, channels) * baseMusGain
        } else {
            duckGain = 1.0f
            baseMusGain
        }

        val ch = max(1, channels)
        val frames = sampleCount / ch
        var peakL = 0f
        var peakR = 0f
        var sumSqL = 0.0
        var sumSqR = 0.0
        var clipped = baseMeter.clipped

        for (i in 0 until sampleCount) {
            val micSample = samples[i] * mGain
            val musSample = if (playMusic) readNextMusicSample() * effMusGain else 0f
            val raw = if (curMode == StreamSourceMode.MIC_AND_MUSIC && playMusic) {
                tanh((micSample + musSample).toDouble()).toFloat()
            } else {
                micSample + musSample
            }
            if (abs(raw) >= 0.999f) clipped = true
            val out = raw.coerceIn(-1.0f, 1.0f)
            samples[i] = out

            val a = abs(out)
            if (ch == 1 || (i and 1) == 0) {
                if (a > peakL) peakL = a
                sumSqL += out * out
            } else {
                if (a > peakR) peakR = a
                sumSqR += out * out
            }
        }
        if (frames <= 0) return baseMeter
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

    private fun computeDuckGainPcm16(
        samples: ShortArray,
        sampleCount: Int,
        mGain: Float,
        sampleRate: Int,
        channels: Int
    ): Float {
        var sumSq = 0.0
        for (i in 0 until sampleCount) {
            val v = (samples[i] / 32768.0) * mGain
            sumSq += v * v
        }
        val rms = sqrt(sumSq / max(1, sampleCount)).toFloat()
        return stepDuckEnvelope(rms, sampleCount, sampleRate, channels)
    }

    private fun computeDuckGainFloat(
        samples: FloatArray,
        sampleCount: Int,
        mGain: Float,
        sampleRate: Int,
        channels: Int
    ): Float {
        var sumSq = 0.0
        for (i in 0 until sampleCount) {
            val v = samples[i].toDouble() * mGain
            sumSq += v * v
        }
        val rms = sqrt(sumSq / max(1, sampleCount)).toFloat()
        return stepDuckEnvelope(rms, sampleCount, sampleRate, channels)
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
            val active = duckGain < 0.85f
            if (_state.value.isDuckingNow != active) {
                _state.update { it.copy(isDuckingNow = active) }
            }
        }
        return duckGain
    }

    private fun pickNextIndex(forceAdvance: Boolean): Int {
        val count = trackList.size
        if (count == 0) return -1
        if (!forceAdvance && loopMode == MusicLoopMode.ONE) {
            return currentIndex.coerceIn(0, count - 1)
        }
        if (shuffleEnabled && count > 1) {
            var r = Random.nextInt(count)
            if (r == currentIndex) r = (r + 1) % count
            return r
        }
        val next = currentIndex + 1
        if (next < count) return next
        return if (forceAdvance || loopMode == MusicLoopMode.ALL) 0 else -1
    }

    private fun readNextMusicSample(): Float {
        val r = readPos
        val w = writePos
        if (r >= w) return 0f
        val idx = (r % ringCapacity).toInt()
        readPos = r + 1
        return ringBuf[idx]
    }

    private fun pushResampledToRing(src: FloatArray, srcFrames: Int, srcRate: Int, srcCh: Int, gen: Long) {
        val dstRate = targetSampleRate
        val dstCh = targetChannels
        if (srcFrames <= 0 || srcRate <= 0 || dstRate <= 0) return

        // Cap ring buffer fill to ~350 ms at active output rate for snappy pause/seek response
        val maxFillSamples = min(ringCapacity - dstCh * 8, max(dstRate * dstCh * 35 / 100, dstCh * 512))
        val spd = playbackSpeed.toDouble().coerceIn(0.5, 2.0)
        val ratio = (srcRate.toDouble() * spd) / dstRate.toDouble()
        val outFrames = max(1, (srcFrames / ratio).toInt())

        for (of in 0 until outFrames) {
            if (!decoderRunning.get() || decodeGeneration.get() != gen) return
            while (decoderRunning.get() && decodeGeneration.get() == gen && (writePos - readPos) >= maxFillSamples) {
                Thread.sleep(4L)
            }
            if (!decoderRunning.get() || decodeGeneration.get() != gen) return

            val srcPos = of * ratio
            val i0 = srcPos.toInt().coerceIn(0, srcFrames - 1)
            val i1 = min(i0 + 1, srcFrames - 1)
            val frac = (srcPos - i0).toFloat()

            for (ch in 0 until dstCh) {
                val sCh = if (srcCh == 1) 0 else min(ch, srcCh - 1)
                val v0 = src[i0 * srcCh + sCh]
                val v1 = src[i1 * srcCh + sCh]
                val sample = v0 + (v1 - v0) * frac
                val w = writePos
                ringBuf[(w % ringCapacity).toInt()] = sample
                writePos = w + 1
            }
        }
    }

    private fun startDecoder(track: MusicTrack) {
        stopDecoder()
        val gen = decodeGeneration.incrementAndGet()
        readPos = 0L
        writePos = 0L
        decoderRunning.set(true)
        decoderThread = Thread({
            decodeLoop(track, gen)
        }, "HiResMic-MusicDecoder").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopDecoder() {
        decoderRunning.set(false)
        decoderThread?.let { t ->
            if (Thread.currentThread() !== t) {
                runCatching { t.join(500L) }
            }
        }
        decoderThread = null
    }

    private fun decodeLoop(track: MusicTrack, gen: Long) {
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        try {
            extractor = MediaExtractor()
            val localFile = track.cachedPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
            if (localFile != null) {
                extractor.setDataSource(localFile.absolutePath)
            } else {
                extractor.setDataSource(context, track.uri, null)
            }
            var audioTrackIdx = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    format = f
                    break
                }
            }
            if (audioTrackIdx < 0 || format == null) {
                if (decodeGeneration.get() == gen) {
                    _state.update { it.copy(isPlaying = false, errorMessage = "No audio track found in file") }
                    isPlaying = false
                }
                return
            }

            extractor.selectTrack(audioTrackIdx)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            var srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcCh = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                AudioFormat.ENCODING_PCM_16BIT
            }
            val durUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            if (durUs > 0L && decodeGeneration.get() == gen) {
                _state.update { it.copy(durationMs = durUs / 1000L) }
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var lastPosUpdateMs = -1000L

            while (decoderRunning.get() && decodeGeneration.get() == gen && !outputDone) {
                val seekReq = pendingSeekMs
                if (seekReq >= 0L) {
                    pendingSeekMs = -1L
                    extractor.seekTo(seekReq * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    codec.flush()
                    readPos = 0L
                    writePos = 0L
                    inputDone = false
                    lastPosUpdateMs = seekReq
                }

                if (!isPlaying) {
                    Thread.sleep(25L)
                    continue
                }

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 5000L)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFmt = codec.outputFormat
                    if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        srcRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        srcCh = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                } else if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        outBuf.order(ByteOrder.LITTLE_ENDIAN)

                        val floats: FloatArray
                        val frames: Int
                        if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                            val count = info.size / 4
                            floats = FloatArray(count)
                            val fb = outBuf.asFloatBuffer()
                            for (i in 0 until count) floats[i] = fb.get(i).coerceIn(-1.0f, 1.0f)
                            frames = count / max(1, srcCh)
                        } else {
                            val count = info.size / 2
                            floats = FloatArray(count)
                            val sb = outBuf.asShortBuffer()
                            for (i in 0 until count) floats[i] = sb.get(i) / 32768.0f
                            frames = count / max(1, srcCh)
                        }

                        pushResampledToRing(floats, frames, srcRate, srcCh, gen)

                        val bufferedSamples = max(0L, writePos - readPos)
                        val denom = max(1, targetSampleRate * targetChannels).toLong()
                        val bufferedMs = (bufferedSamples * 1000L) / denom
                        val posMs = ((info.presentationTimeUs / 1000L) - bufferedMs).coerceAtLeast(0L)
                        if (abs(posMs - lastPosUpdateMs) >= 200L && decodeGeneration.get() == gen && pendingSeekMs < 0L) {
                            lastPosUpdateMs = posMs
                            _state.update { it.copy(positionMs = posMs) }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        if (loopMode == MusicLoopMode.ONE || (loopMode == MusicLoopMode.ALL && trackList.size == 1)) {
                            extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                            codec.flush()
                            inputDone = false
                        } else {
                            outputDone = true
                        }
                    }
                }
            }

            if (outputDone && decoderRunning.get() && decodeGeneration.get() == gen && isPlaying) {
                val next = pickNextIndex(forceAdvance = false)
                if (next >= 0 && next < trackList.size) {
                    currentIndex = next
                    val nextTrack = trackList[next]
                    _state.update {
                        it.copy(
                            currentIndex = next,
                            positionMs = 0L,
                            durationMs = nextTrack.durationMs
                        )
                    }
                    startDecoder(nextTrack)
                    return
                }
                isPlaying = false
                _state.update { it.copy(isPlaying = false, positionMs = 0L, isDuckingNow = false) }
            }
        } catch (t: Throwable) {
            if (decodeGeneration.get() == gen) {
                _state.update { it.copy(isPlaying = false, errorMessage = t.message ?: "Decode error") }
                isPlaying = false
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun queryDurationMs(uri: Uri): Long {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(context, uri)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun queryDurationMsPath(path: String): Long {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(path)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun copyTrackToLocalCache(uri: Uri, displayName: String): String? {
        return runCatching {
            val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(64)
            val hash = uri.toString().hashCode().toUInt().toString(16)
            val dst = File(cacheDir, "${hash}_${safeName}")
            if (!dst.exists() || dst.length() == 0L) {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dst.outputStream().use { output -> input.copyTo(output, 16384) }
                } ?: return null
            }
            if (dst.exists() && dst.length() > 0L) dst.absolutePath else null
        }.getOrNull()
    }

    private fun isTrackReadable(track: MusicTrack): Boolean {
        val cached = track.cachedPath?.let { File(it) }
        if (cached != null && cached.exists() && cached.length() > 0L) return true
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(track.uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
    }

    private fun restoreLibrary() {
        runCatching {
            mode = StreamSourceMode.entries.firstOrNull { it.name == prefs.getString(KEY_MODE, null) }
                ?: StreamSourceMode.MIC_ONLY
            micVol = prefs.getFloat(KEY_MIC_VOL, 1.0f).coerceIn(0f, 2f)
            musicVol = prefs.getFloat(KEY_MUSIC_VOL, 0.85f).coerceIn(0f, 2f)
            loopMode = MusicLoopMode.entries.firstOrNull { it.name == prefs.getString(KEY_LOOP_MODE, null) }
                ?: MusicLoopMode.ALL
            shuffleEnabled = prefs.getBoolean(KEY_SHUFFLE, false)
            autoDuckEnabled = prefs.getBoolean(KEY_AUTO_DUCK, false)
            playbackSpeed = prefs.getFloat(KEY_SPEED, 1.0f).coerceIn(0.5f, 2.0f)

            val json = prefs.getString(KEY_TRACKS_JSON, null)
            val restored = mutableListOf<MusicTrack>()
            if (!json.isNullOrBlank()) {
                val arr = JSONArray(json)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val uriStr = obj.optString("uri", "")
                    if (uriStr.isBlank()) continue
                    restored.add(
                        MusicTrack(
                            uri = Uri.parse(uriStr),
                            title = obj.optString("title", "Audio Track"),
                            formatTag = obj.optString("format", "AUDIO"),
                            durationMs = obj.optLong("durationMs", 0L),
                            cachedPath = obj.optString("cachedPath", "").takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
            trackList.clear()
            trackList.addAll(restored)
            val savedIdx = prefs.getInt(KEY_CURRENT_INDEX, 0)
            currentIndex = if (trackList.isEmpty()) -1 else savedIdx.coerceIn(0, trackList.size - 1)
            _state.value = MusicStreamState(
                mode = mode,
                tracks = trackList.toList(),
                currentIndex = currentIndex,
                isPlaying = false,
                loopMode = loopMode,
                shuffle = shuffleEnabled,
                autoDuckEnabled = autoDuckEnabled,
                playbackSpeed = playbackSpeed,
                micVolume = micVol,
                musicVolume = musicVol,
                durationMs = trackList.getOrNull(currentIndex)?.durationMs ?: 0L
            )
            // Validate URI / cache readability asynchronously off the UI thread
            if (restored.isNotEmpty()) {
                ioExecutor.execute {
                    val valid = trackList.filter { isTrackReadable(it) }
                    if (valid.size != trackList.size) {
                        trackList.clear()
                        trackList.addAll(valid)
                        currentIndex = if (trackList.isEmpty()) -1 else currentIndex.coerceIn(0, trackList.size - 1)
                        persistLibraryAll()
                        _state.update {
                            it.copy(
                                tracks = trackList.toList(),
                                currentIndex = currentIndex,
                                durationMs = trackList.getOrNull(currentIndex)?.durationMs ?: 0L
                            )
                        }
                    }
                }
            }
        }
    }

    private fun persistLibraryMeta() {
        prefs.edit()
            .putString(KEY_MODE, mode.name)
            .putInt(KEY_CURRENT_INDEX, currentIndex)
            .putFloat(KEY_MIC_VOL, micVol)
            .putFloat(KEY_MUSIC_VOL, musicVol)
            .putString(KEY_LOOP_MODE, loopMode.name)
            .putBoolean(KEY_SHUFFLE, shuffleEnabled)
            .putBoolean(KEY_AUTO_DUCK, autoDuckEnabled)
            .putFloat(KEY_SPEED, playbackSpeed)
            .apply()
    }

    private fun persistLibraryAll() {
        val arr = JSONArray()
        for (t in trackList) {
            val obj = JSONObject()
            obj.put("uri", t.uri.toString())
            obj.put("title", t.title)
            obj.put("format", t.formatTag)
            obj.put("durationMs", t.durationMs)
            if (!t.cachedPath.isNullOrBlank()) {
                obj.put("cachedPath", t.cachedPath)
            }
            arr.put(obj)
        }
        prefs.edit()
            .putString(KEY_TRACKS_JSON, arr.toString())
            .putString(KEY_MODE, mode.name)
            .putInt(KEY_CURRENT_INDEX, currentIndex)
            .putFloat(KEY_MIC_VOL, micVol)
            .putFloat(KEY_MUSIC_VOL, musicVol)
            .putString(KEY_LOOP_MODE, loopMode.name)
            .putBoolean(KEY_SHUFFLE, shuffleEnabled)
            .putBoolean(KEY_AUTO_DUCK, autoDuckEnabled)
            .putFloat(KEY_SPEED, playbackSpeed)
            .apply()
    }

    companion object {
        private const val PREFS_LIBRARY = "hires_music_library_v1"
        private const val KEY_TRACKS_JSON = "tracks_json"
        private const val KEY_CURRENT_INDEX = "current_index"
        private const val KEY_MODE = "stream_mode"
        private const val KEY_MIC_VOL = "mic_vol"
        private const val KEY_MUSIC_VOL = "music_vol"
        private const val KEY_LOOP_MODE = "loop_mode"
        private const val KEY_SHUFFLE = "shuffle"
        private const val KEY_AUTO_DUCK = "auto_duck"
        private const val KEY_SPEED = "playback_speed"
    }
}
