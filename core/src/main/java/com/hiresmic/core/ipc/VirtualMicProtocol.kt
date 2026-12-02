package com.hiresmic.core.ipc

import com.hiresmic.core.model.BitDepth
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Shared IPC definitions used across :core, :app, and :xposed
 * for the abstract UNIX domain socket (@hires_mic_pcm) and authenticated loopback fallback.
 *
 * Client -> Server Handshake (40 bytes, little-endian, sent immediately on connect within 1000ms):
 *   offset  0 (4B): magic    = 0x48524D41 ("HRMA")
 *   offset  4 (2B): version  = 1
 *   offset  6 (2B): reserved = 0
 *   offset  8 (32B): per-session random 256-bit auth token (shared via LSPosed XSharedPreferences)
 *
 * Server -> Client PCM Packet (24-byte header followed by payloadBytes of interleaved PCM):
 *   offset  0 (4B): magic        = 0x48524D43 ("HRMC")
 *   offset  4 (2B): version      = 1
 *   offset  6 (2B): flags        = bit 0: PASSTHROUGH_ACTIVE, bit 1: MUTED
 *   offset  8 (4B): sampleRate   = Hz (e.g. 192000, 96000, 48000)
 *   offset 12 (2B): channels     = 1 (Mono) or 2 (Stereo)
 *   offset 14 (2B): encoding     = 1 (PCM_16) or 2 (PCM_FLOAT)
 *   offset 16 (4B): frameCount   = number of audio frames in payload (0 for control heartbeat)
 *   offset 20 (4B): payloadBytes = byte length of PCM payload immediately following header
 */
object VirtualMicProtocol {
    const val ABSTRACT_SOCKET_NAME = "hires_mic_pcm"
    const val LOOPBACK_HOST = "127.0.0.1"
    const val LOOPBACK_PORT = 41920
    const val SCOPE_FILE_PATH = "/data/local/tmp/hires_mic_scope.txt"
    const val SCOPE_PREFS_NAME = "hires_mic_scope"
    const val SCOPE_PREFS_KEY = "enabled_packages"
    const val SESSION_TOKEN_PREF_KEY = "session_token"

    const val HANDSHAKE_MAGIC: Int = 0x48524D41 // "HRMA"
    const val HANDSHAKE_VERSION: Int = 1
    const val SESSION_TOKEN_BYTES: Int = 32
    const val HANDSHAKE_SIZE_BYTES: Int = 8 + SESSION_TOKEN_BYTES // 40 bytes
    const val HANDSHAKE_TIMEOUT_MS: Int = 1000
    const val MAX_CONCURRENT_CLIENTS: Int = 8

    const val STREAM_MAGIC: Int = 0x48524D43 // "HRMC"
    const val STREAM_VERSION: Int = 1

    const val FLAG_PASSTHROUGH_ACTIVE: Int = 1 shl 0
    const val FLAG_MUTED: Int = 1 shl 1

    const val ENCODING_PCM_16: Int = 1
    const val ENCODING_PCM_FLOAT: Int = 2

    const val HEADER_SIZE_BYTES: Int = 24
    const val MAX_PAYLOAD_BYTES: Int = 256 * 1024 // 256 KB safety cap per packet

    fun encodingFromBitDepth(bitDepth: BitDepth): Int {
        return when (bitDepth) {
            BitDepth.PCM_16 -> ENCODING_PCM_16
            BitDepth.PCM_FLOAT -> ENCODING_PCM_FLOAT
        }
    }

    fun bytesPerSampleForEncoding(encoding: Int): Int {
        return when (encoding) {
            ENCODING_PCM_16 -> 2
            ENCODING_PCM_FLOAT -> 4
            else -> 0
        }
    }

    fun encodeHexToken(token: ByteArray): String {
        val hexChars = "0123456789abcdef"
        val out = CharArray(token.size * 2)
        for (i in token.indices) {
            val v = token[i].toInt() and 0xFF
            out[i * 2] = hexChars[v ushr 4]
            out[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(out)
    }

    fun decodeHexToken(hex: String?): ByteArray? {
        if (hex == null || hex.length != SESSION_TOKEN_BYTES * 2) return null
        val out = ByteArray(SESSION_TOKEN_BYTES)
        for (i in 0 until SESSION_TOKEN_BYTES) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun buildHandshake(token: ByteArray): ByteArray {
        require(token.size == SESSION_TOKEN_BYTES) { "Session token must be $SESSION_TOKEN_BYTES bytes" }
        val out = ByteArray(HANDSHAKE_SIZE_BYTES)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(HANDSHAKE_MAGIC)
        buf.putShort(HANDSHAKE_VERSION.toShort())
        buf.putShort(0)
        buf.put(token)
        return out
    }

    fun parseHandshakeToken(src: ByteArray, offset: Int = 0): ByteArray? {
        if (src.size - offset < HANDSHAKE_SIZE_BYTES) return null
        val buf = ByteBuffer.wrap(src, offset, HANDSHAKE_SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.int
        if (magic != HANDSHAKE_MAGIC) return null
        val version = buf.short.toInt() and 0xFFFF
        if (version != HANDSHAKE_VERSION) return null
        buf.short // reserved
        val token = ByteArray(SESSION_TOKEN_BYTES)
        buf.get(token)
        return token
    }

    fun writeHeader(
        dst: ByteArray,
        offset: Int = 0,
        flags: Int,
        sampleRate: Int,
        channels: Int,
        encoding: Int,
        frameCount: Int,
        payloadBytes: Int
    ) {
        val buf = ByteBuffer.wrap(dst, offset, HEADER_SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(STREAM_MAGIC)
        buf.putShort(STREAM_VERSION.toShort())
        buf.putShort(flags.toShort())
        buf.putInt(sampleRate)
        buf.putShort(channels.toShort())
        buf.putShort(encoding.toShort())
        buf.putInt(frameCount)
        buf.putInt(payloadBytes)
    }

    fun parseHeader(src: ByteArray, offset: Int = 0): VirtualMicPacketHeader? {
        if (src.size - offset < HEADER_SIZE_BYTES) return null
        val buf = ByteBuffer.wrap(src, offset, HEADER_SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.int
        if (magic != STREAM_MAGIC) return null
        val version = buf.short.toInt() and 0xFFFF
        if (version != STREAM_VERSION) return null
        val flags = buf.short.toInt() and 0xFFFF
        val sampleRate = buf.int
        val channels = buf.short.toInt() and 0xFFFF
        val encoding = buf.short.toInt() and 0xFFFF
        val frameCount = buf.int
        val payloadBytes = buf.int

        if (sampleRate !in 4000..384000) return null
        if (channels !in 1..2) return null
        val bps = bytesPerSampleForEncoding(encoding)
        if (bps == 0) return null
        if (frameCount < 0) return null
        if (payloadBytes < 0 || payloadBytes > MAX_PAYLOAD_BYTES) return null
        val expectedBytes = frameCount.toLong() * channels.toLong() * bps.toLong()
        if (payloadBytes.toLong() != expectedBytes) return null

        return VirtualMicPacketHeader(
            flags = flags,
            sampleRate = sampleRate,
            channels = channels,
            encoding = encoding,
            frameCount = frameCount,
            payloadBytes = payloadBytes
        )
    }
}

data class VirtualMicPacketHeader(
    val flags: Int,
    val sampleRate: Int,
    val channels: Int,
    val encoding: Int,
    val frameCount: Int,
    val payloadBytes: Int
) {
    val isPassthroughActive: Boolean get() = (flags and VirtualMicProtocol.FLAG_PASSTHROUGH_ACTIVE) != 0
    val isMuted: Boolean get() = (flags and VirtualMicProtocol.FLAG_MUTED) != 0
}
