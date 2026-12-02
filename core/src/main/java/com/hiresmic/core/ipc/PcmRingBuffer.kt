package com.hiresmic.core.ipc

import java.util.concurrent.atomic.AtomicLong

/**
 * Single-producer, multi-consumer circular packet ring buffer designed for real-time audio.
 *
 * Each slot holds a complete framed packet ([24-byte VirtualMicPacketHeader][PCM payload])
 * so the real-time capture thread writes once without allocating or blocking, and any number
 * of socket client threads can independently read frames at their own pace with automatic
 * overrun skip.
 */
class PcmRingBuffer(
    val slotCount: Int = 64,
    initialSlotCapacityBytes: Int = 32 * 1024
) {
    init {
        require(slotCount >= 8 && (slotCount and (slotCount - 1)) == 0) {
            "slotCount must be a power of 2 >= 8"
        }
    }

    private val mask = slotCount - 1

    private class Slot(capacity: Int) {
        // Guard sequence: odd = write in progress, even = stable sequence * 2
        val version = AtomicLong(0L)
        @Volatile var data: ByteArray = ByteArray(capacity)
        @Volatile var totalLength: Int = 0
    }

    private val slots = Array(slotCount) { Slot(initialSlotCapacityBytes) }
    private val writeSequence = AtomicLong(0L)

    fun latestSequence(): Long = writeSequence.get()

    /**
     * Publishes a 16-bit PCM frame packet into the next ring slot (called on audio thread).
     */
    fun publishPcm16(
        samples: ShortArray,
        sampleCount: Int,
        sampleRate: Int,
        channels: Int,
        flags: Int
    ): Long {
        val payloadBytes = sampleCount * 2
        val totalLen = VirtualMicProtocol.HEADER_SIZE_BYTES + payloadBytes
        val frameCount = if (channels > 0) sampleCount / channels else 0

        val seq = writeSequence.get() + 1L
        val slot = slots[(seq and mask.toLong()).toInt()]

        // Mark slot as being written (odd version)
        slot.version.set(seq * 2L - 1L)

        var buf = slot.data
        if (buf.size < totalLen) {
            buf = ByteArray(totalLen)
            slot.data = buf
        }

        VirtualMicProtocol.writeHeader(
            dst = buf,
            offset = 0,
            flags = flags,
            sampleRate = sampleRate,
            channels = channels,
            encoding = VirtualMicProtocol.ENCODING_PCM_16,
            frameCount = frameCount,
            payloadBytes = payloadBytes
        )

        var outIdx = VirtualMicProtocol.HEADER_SIZE_BYTES
        for (i in 0 until sampleCount) {
            val s = samples[i].toInt()
            buf[outIdx++] = (s and 0xFF).toByte()
            buf[outIdx++] = ((s ushr 8) and 0xFF).toByte()
        }

        slot.totalLength = totalLen
        // Publish slot (even version) then advance global writeSequence
        slot.version.set(seq * 2L)
        writeSequence.set(seq)
        return seq
    }

    /**
     * Publishes a 32-bit float PCM frame packet into the next ring slot (called on audio thread).
     */
    fun publishPcmFloat(
        samples: FloatArray,
        sampleCount: Int,
        sampleRate: Int,
        channels: Int,
        flags: Int
    ): Long {
        val payloadBytes = sampleCount * 4
        val totalLen = VirtualMicProtocol.HEADER_SIZE_BYTES + payloadBytes
        val frameCount = if (channels > 0) sampleCount / channels else 0

        val seq = writeSequence.get() + 1L
        val slot = slots[(seq and mask.toLong()).toInt()]

        slot.version.set(seq * 2L - 1L)

        var buf = slot.data
        if (buf.size < totalLen) {
            buf = ByteArray(totalLen)
            slot.data = buf
        }

        VirtualMicProtocol.writeHeader(
            dst = buf,
            offset = 0,
            flags = flags,
            sampleRate = sampleRate,
            channels = channels,
            encoding = VirtualMicProtocol.ENCODING_PCM_FLOAT,
            frameCount = frameCount,
            payloadBytes = payloadBytes
        )

        var outIdx = VirtualMicProtocol.HEADER_SIZE_BYTES
        for (i in 0 until sampleCount) {
            val bits = java.lang.Float.floatToRawIntBits(samples[i])
            buf[outIdx++] = (bits and 0xFF).toByte()
            buf[outIdx++] = ((bits ushr 8) and 0xFF).toByte()
            buf[outIdx++] = ((bits ushr 16) and 0xFF).toByte()
            buf[outIdx++] = ((bits ushr 24) and 0xFF).toByte()
        }

        slot.totalLength = totalLen
        slot.version.set(seq * 2L)
        writeSequence.set(seq)
        return seq
    }

    /**
     * Publishes a 0-payload metadata/control packet (e.g., passthrough disabled heartbeat).
     */
    fun publishControl(
        sampleRate: Int,
        channels: Int,
        encoding: Int,
        flags: Int
    ): Long {
        val totalLen = VirtualMicProtocol.HEADER_SIZE_BYTES
        val seq = writeSequence.get() + 1L
        val slot = slots[(seq and mask.toLong()).toInt()]

        slot.version.set(seq * 2L - 1L)

        var buf = slot.data
        if (buf.size < totalLen) {
            buf = ByteArray(totalLen)
            slot.data = buf
        }

        VirtualMicProtocol.writeHeader(
            dst = buf,
            offset = 0,
            flags = flags,
            sampleRate = sampleRate,
            channels = channels,
            encoding = encoding,
            frameCount = 0,
            payloadBytes = 0
        )

        slot.totalLength = totalLen
        slot.version.set(seq * 2L)
        writeSequence.set(seq)
        return seq
    }

    /**
     * Copies packet [sequence] into [outBuffer] using seqlock verification.
     * Returns number of bytes copied, or:
     *  - `0` if [sequence] is not yet written
     *  - `-1` if [sequence] was overwritten by the producer (caller should skip ahead)
     */
    fun readPacket(sequence: Long, outBuffer: ByteArray): Int {
        val latest = writeSequence.get()
        if (sequence > latest) return 0
        if (latest - sequence >= slotCount - 1) return -1

        val slot = slots[(sequence and mask.toLong()).toInt()]
        val expectedVer = sequence * 2L

        val v1 = slot.version.get()
        if (v1 != expectedVer) return -1

        val len = slot.totalLength
        if (len <= 0 || len > outBuffer.size) return -1
        val src = slot.data
        if (src.size < len) return -1
        System.arraycopy(src, 0, outBuffer, 0, len)

        val v2 = slot.version.get()
        if (v2 != expectedVer) return -1

        return len
    }
}
