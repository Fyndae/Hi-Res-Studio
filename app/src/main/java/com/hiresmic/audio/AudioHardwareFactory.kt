package com.hiresmic.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import com.hiresmic.core.model.AudioCaptureConfig
import com.hiresmic.core.model.AudioSourcePreset
import com.hiresmic.core.model.BitDepth
import com.hiresmic.core.model.ChannelMode
import com.hiresmic.core.model.SampleRates
import kotlin.math.max

data class OpenedAudioRecord(
    val audioRecord: AudioRecord,
    val actualSource: AudioSourcePreset,
    val actualSampleRate: Int,
    val actualChannelMode: ChannelMode,
    val actualBitDepth: BitDepth,
    val chunkFrames: Int,
    val fallbackNotice: String?
)

data class OpenedMonitorTrack(
    val audioTrack: AudioTrack,
    val actualSampleRate: Int,
    val fallbackNotice: String?
)

object AudioHardwareFactory {

    /**
     * Opens AudioRecord using the user's selected source, sample rate, channel mode, and bit depth,
     * falling back cleanly if the HAL rejects the requested combination (e.g. 192 kHz / 172 kHz /
     * VOICE_CALL / Float PCM on devices that don't expose them).
     */
    @SuppressLint("MissingPermission")
    fun openAudioRecord(config: AudioCaptureConfig): OpenedAudioRecord {
        val ratesToTry = SampleRates.fallbackSequence(config.sampleRate)
        val channelsToTry = if (config.channelMode == ChannelMode.STEREO) {
            listOf(ChannelMode.STEREO, ChannelMode.MONO)
        } else {
            listOf(ChannelMode.MONO)
        }
        val depthsToTry = if (config.bitDepth == BitDepth.PCM_FLOAT) {
            listOf(BitDepth.PCM_FLOAT, BitDepth.PCM_16)
        } else {
            listOf(BitDepth.PCM_16)
        }
        val sourcesToTry = buildList {
            add(config.audioSource)
            if (config.audioSource != AudioSourcePreset.CAMCORDER) add(AudioSourcePreset.CAMCORDER)
            if (config.audioSource != AudioSourcePreset.MIC) add(AudioSourcePreset.MIC)
        }

        for (source in sourcesToTry) {
            for (depth in depthsToTry) {
                for (ch in channelsToTry) {
                    for (rate in ratesToTry) {
                        val attempt = tryBuildAndStartRecord(source, rate, ch, depth)
                        if (attempt != null) {
                            val notes = mutableListOf<String>()
                            if (source != config.audioSource) {
                                notes += "Source ${config.audioSource.displayName} → ${source.displayName}"
                            }
                            if (rate != config.sampleRate) {
                                notes += "Rate ${SampleRates.formatLabel(config.sampleRate)} → ${SampleRates.formatLabel(rate)}"
                            }
                            if (ch != config.channelMode) {
                                notes += "Channels ${config.channelMode.displayName} → ${ch.displayName}"
                            }
                            if (depth != config.bitDepth) {
                                notes += "Depth ${config.bitDepth.shortLabel} → ${depth.shortLabel}"
                            }
                            return OpenedAudioRecord(
                                audioRecord = attempt.first,
                                actualSource = source,
                                actualSampleRate = rate,
                                actualChannelMode = ch,
                                actualBitDepth = depth,
                                chunkFrames = attempt.second,
                                fallbackNotice = notes.takeIf { it.isNotEmpty() }?.joinToString(" • ")
                            )
                        }
                    }
                }
            }
        }

        throw IllegalStateException(
            "Unable to initialize AudioRecord with any supported hardware configuration"
        )
    }

    @SuppressLint("MissingPermission")
    private fun tryBuildAndStartRecord(
        source: AudioSourcePreset,
        sampleRate: Int,
        channelMode: ChannelMode,
        bitDepth: BitDepth
    ): Pair<AudioRecord, Int>? {
        val minBufBytes = AudioRecord.getMinBufferSize(
            sampleRate,
            channelMode.inChannelMask,
            bitDepth.audioFormatEncoding
        )
        if (minBufBytes <= 0) return null

        val bytesPerFrame = channelMode.channelCount * bitDepth.bytesPerSample
        // ~5 ms low-latency chunk rounded up to multiple of 64 frames
        val targetFrames = max(128, ((sampleRate / 200) + 63) and 63.inv())
        val chunkBytes = targetFrames * bytesPerFrame
        val ringBufferBytes = max(minBufBytes, chunkBytes * 4)

        var record: AudioRecord? = null
        return try {
            val format = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setChannelMask(channelMode.inChannelMask)
                .setEncoding(bitDepth.audioFormatEncoding)
                .build()

            record = AudioRecord.Builder()
                .setAudioSource(source.androidSource)
                .setAudioFormat(format)
                .setBufferSizeInBytes(ringBufferBytes)
                .build()

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                return null
            }

            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                record.release()
                return null
            }

            record to targetFrames
        } catch (_: Throwable) {
            runCatching { record?.release() }
            null
        }
    }

    /**
     * Opens a low-latency AudioTrack for real-time headphone / USB-C DAC monitoring.
     * If the playback mixer rejects high capture rates (e.g. 192 kHz / 172 kHz),
     * falls back to 96 kHz -> 48 kHz -> 44.1 kHz for monitoring ONLY while capture
     * and WAV recording remain at full native Hi-Res rate.
     */
    fun openMonitorTrack(
        captureSampleRate: Int,
        channelMode: ChannelMode,
        bitDepth: BitDepth,
        preferredDevice: AudioDeviceInfo?,
        startPlaying: Boolean = true
    ): OpenedMonitorTrack? {
        val ratesToTry = LinkedHashSet<Int>().apply {
            add(captureSampleRate)
            if (captureSampleRate > 96000) add(96000)
            add(48000)
            add(44100)
        }

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        for (rate in ratesToTry) {
            val minBuf = AudioTrack.getMinBufferSize(
                rate,
                channelMode.outChannelMask,
                bitDepth.audioFormatEncoding
            )
            if (minBuf <= 0) continue

            val bytesPerFrame = channelMode.channelCount * bitDepth.bytesPerSample
            val targetChunkBytes = max(128, rate / 100) * bytesPerFrame
            val bufferBytes = max(minBuf, targetChunkBytes * 2)

            var track: AudioTrack? = null
            try {
                val format = AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setChannelMask(channelMode.outChannelMask)
                    .setEncoding(bitDepth.audioFormatEncoding)
                    .build()

                track = AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .setBufferSizeInBytes(bufferBytes)
                    .build()

                if (track.state != AudioTrack.STATE_INITIALIZED) {
                    track.release()
                    continue
                }

                if (preferredDevice != null) {
                    track.preferredDevice = preferredDevice
                }

                if (startPlaying) {
                    track.play()
                }
                val note = if (rate != captureSampleRate) {
                    "Monitor resampled ${SampleRates.formatLabel(captureSampleRate)} → ${SampleRates.formatLabel(rate)}"
                } else {
                    null
                }
                return OpenedMonitorTrack(
                    audioTrack = track,
                    actualSampleRate = rate,
                    fallbackNotice = note
                )
            } catch (_: Throwable) {
                runCatching { track?.release() }
            }
        }
        return null
    }
}
