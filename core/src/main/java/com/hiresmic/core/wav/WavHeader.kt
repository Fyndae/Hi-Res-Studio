package com.hiresmic.core.wav

import com.hiresmic.core.model.BitDepth
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Generates standard little-endian RIFF WAVE headers for both:
 * - 16-bit integer PCM (WAVE_FORMAT_PCM = 1, 44-byte header)
 * - 32-bit IEEE Float PCM (WAVE_FORMAT_IEEE_FLOAT = 3, 58-byte header with required `fact` chunk)
 */
object WavHeader {

    private const val FORMAT_PCM: Short = 1
    private const val FORMAT_IEEE_FLOAT: Short = 3

    // Max RIFF data payload before 32-bit unsigned chunk size overflow (~4 GB minus margin)
    const val MAX_DATA_BYTES: Long = 0xFFFF_F000L

    fun headerSizeBytes(bitDepth: BitDepth): Int {
        return when (bitDepth) {
            BitDepth.PCM_16 -> 44
            BitDepth.PCM_FLOAT -> 58
        }
    }

    fun build(
        sampleRate: Int,
        channels: Int,
        bitDepth: BitDepth,
        dataBytes: Long
    ): ByteArray {
        val clampedDataBytes = dataBytes.coerceIn(0L, MAX_DATA_BYTES)
        val blockAlign = (channels * bitDepth.bytesPerSample).toShort()
        val byteRate = sampleRate * blockAlign.toInt()
        val headerSize = headerSizeBytes(bitDepth)
        val riffChunkSize = (headerSize - 8L + clampedDataBytes).toInt()

        val buf = ByteBuffer.allocate(headerSize).order(ByteOrder.LITTLE_ENDIAN)

        // RIFF descriptor
        buf.put('R'.code.toByte())
        buf.put('I'.code.toByte())
        buf.put('F'.code.toByte())
        buf.put('F'.code.toByte())
        buf.putInt(riffChunkSize)
        buf.put('W'.code.toByte())
        buf.put('A'.code.toByte())
        buf.put('V'.code.toByte())
        buf.put('E'.code.toByte())

        // fmt sub-chunk
        buf.put('f'.code.toByte())
        buf.put('m'.code.toByte())
        buf.put('t'.code.toByte())
        buf.put(' '.code.toByte())

        when (bitDepth) {
            BitDepth.PCM_16 -> {
                buf.putInt(16) // fmt chunk size
                buf.putShort(FORMAT_PCM)
                buf.putShort(channels.toShort())
                buf.putInt(sampleRate)
                buf.putInt(byteRate)
                buf.putShort(blockAlign)
                buf.putShort(16)
            }
            BitDepth.PCM_FLOAT -> {
                buf.putInt(18) // fmt chunk size (includes cbSize = 0)
                buf.putShort(FORMAT_IEEE_FLOAT)
                buf.putShort(channels.toShort())
                buf.putInt(sampleRate)
                buf.putInt(byteRate)
                buf.putShort(blockAlign)
                buf.putShort(32)
                buf.putShort(0) // cbSize

                // Required `fact` chunk for non-PCM WAVE formats
                val totalFrames = if (blockAlign > 0) (clampedDataBytes / blockAlign).toInt() else 0
                buf.put('f'.code.toByte())
                buf.put('a'.code.toByte())
                buf.put('c'.code.toByte())
                buf.put('t'.code.toByte())
                buf.putInt(4)
                buf.putInt(totalFrames)
            }
        }

        // data sub-chunk
        buf.put('d'.code.toByte())
        buf.put('a'.code.toByte())
        buf.put('t'.code.toByte())
        buf.put('a'.code.toByte())
        buf.putInt(clampedDataBytes.toInt())

        return buf.array()
    }
}
