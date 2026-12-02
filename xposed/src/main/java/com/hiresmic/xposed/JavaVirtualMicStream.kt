package com.hiresmic.xposed

import android.os.SystemClock
import android.util.Log
import com.hiresmic.core.ipc.VirtualMicClient
import com.hiresmic.core.ipc.VirtualMicProtocol
import de.robv.android.xposed.XposedBridge
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Per-process background reader for @hires_mic_pcm powering the Java AudioRecord hooks.
 * Prefers peer-UID-verified abstract UNIX socket (@hires_mic_pcm) with authenticated
 * loopback TCP fallback, sending the per-session 256-bit handshake token on every connect.
 */
object JavaVirtualMicStream {

    private const val TAG = "HiResMic-JavaVmic"
    private const val STALE_TIMEOUT_MS = 1500L

    private val started = AtomicBoolean(false)
    private val connected = AtomicBoolean(false)
    private val passthroughActive = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val lastPacketElapsedMs = AtomicLong(0L)

    private val fifoLock = Any()
    private var fifo = FloatArray(48000) // dynamically resized as needed
    private var fifoReadPos = 0
    private var fifoWritePos = 0
    private var srcSampleRate = 48000
    private var srcChannels = 2

    fun ensureStarted() {
        if (!started.compareAndSet(false, true)) return
        Thread(::readerLoop, "HiResMic-JavaClient").apply {
            isDaemon = true
            start()
        }
    }

    fun isActive(): Boolean {
        if (!passthroughActive.get()) return false
        val age = SystemClock.elapsedRealtime() - lastPacketElapsedMs.get()
        return age in 0..STALE_TIMEOUT_MS
    }

    fun isConnectedAndEnabled(): Boolean {
        return connected.get() && passthroughActive.get()
    }

    fun isVirtualMicReady(): Boolean {
        return isActive() || isConnectedAndEnabled()
    }

    private fun readerLoop() {
        var scratchFloat = FloatArray(16384)
        while (true) {
            try {
                VirtualMicClient(
                    preferLoopbackTcp = false,
                    sessionTokenProvider = { XposedEntry.readSessionToken() }
                ).use { client ->
                    client.connect(timeoutMs = 1500)
                    connected.set(true)
                    Log.i(TAG, "Connected to HiResMic via ${client.connectedTransport}")
                    XposedBridge.log("$TAG: Connected to HiResMic via ${client.connectedTransport}")

                    while (true) {
                        val pkt = client.readNextPacket() ?: break
                        val hdr = pkt.header
                        val active = hdr.isPassthroughActive
                        passthroughActive.set(active)
                        muted.set(hdr.isMuted)
                        lastPacketElapsedMs.set(SystemClock.elapsedRealtime())

                        if (pkt.payloadLength <= 0 || !active) {
                            if (!active) clearFifo()
                            continue
                        }

                        val sampleCount = hdr.frameCount * hdr.channels
                        if (sampleCount <= 0) continue
                        if (scratchFloat.size < sampleCount) {
                            scratchFloat = FloatArray(sampleCount)
                        }

                        val buf = ByteBuffer.wrap(pkt.payload, 0, pkt.payloadLength)
                            .order(ByteOrder.LITTLE_ENDIAN)

                        when (hdr.encoding) {
                            VirtualMicProtocol.ENCODING_PCM_16 -> {
                                if (pkt.payloadLength < sampleCount * 2) continue
                                for (i in 0 until sampleCount) {
                                    scratchFloat[i] = buf.short / 32768.0f
                                }
                            }
                            VirtualMicProtocol.ENCODING_PCM_FLOAT -> {
                                if (pkt.payloadLength < sampleCount * 4) continue
                                for (i in 0 until sampleCount) {
                                    scratchFloat[i] = buf.float
                                }
                            }
                            else -> continue
                        }

                        pushFrames(scratchFloat, hdr.frameCount, hdr.sampleRate, hdr.channels)
                    }
                }
            } catch (_: Throwable) {
                connected.set(false)
                passthroughActive.set(false)
                clearFifo()
                try {
                    Thread.sleep(250L)
                } catch (_: InterruptedException) {
                    return
                }
            } finally {
                connected.set(false)
                passthroughActive.set(false)
                clearFifo()
            }
        }
    }

    private fun clearFifo() {
        synchronized(fifoLock) {
            fifoReadPos = 0
            fifoWritePos = 0
        }
    }

    private fun pushFrames(samples: FloatArray, frames: Int, sampleRate: Int, channels: Int) {
        if (frames <= 0 || channels !in 1..2) return
        val addFloats = frames * channels

        synchronized(fifoLock) {
            if (srcSampleRate != sampleRate || srcChannels != channels) {
                fifoReadPos = 0
                fifoWritePos = 0
                srcSampleRate = sampleRate
                srcChannels = channels
            }

            if (fifoReadPos > 0 && fifoReadPos >= fifo.size / 2) {
                val rem = fifoWritePos - fifoReadPos
                if (rem > 0) {
                    System.arraycopy(fifo, fifoReadPos, fifo, 0, rem)
                }
                fifoReadPos = 0
                fifoWritePos = rem
            }

            val needed = fifoWritePos + addFloats
            if (needed > fifo.size) {
                val rem = fifoWritePos - fifoReadPos
                val newCap = max(fifo.size * 2, rem + addFloats + 4096)
                val next = FloatArray(newCap)
                if (rem > 0) {
                    System.arraycopy(fifo, fifoReadPos, next, 0, rem)
                }
                fifo = next
                fifoReadPos = 0
                fifoWritePos = rem
            }

            System.arraycopy(samples, 0, fifo, fifoWritePos, addFloats)
            fifoWritePos += addFloats

            val maxFloats = (sampleRate / 25) * channels
            val avail = fifoWritePos - fifoReadPos
            if (avail > maxFloats) {
                val keepFloats = (sampleRate / 65) * channels
                fifoReadPos = fifoWritePos - min(keepFloats, avail)
            }
        }
    }

    fun pullShorts(
        dst: ShortArray,
        offset: Int,
        sampleCount: Int,
        targetRate: Int,
        targetChannels: Int,
        phaseState: DoubleArray
    ): Boolean {
        if (!isActive() || sampleCount <= 0 || targetChannels !in 1..2) return false
        val targetFrames = sampleCount / targetChannels
        if (targetFrames <= 0) return false

        if (muted.get()) {
            dst.fill(0, offset, offset + sampleCount)
            return true
        }

        return pullInternal(targetFrames, targetRate, targetChannels, phaseState) { outIdx, value ->
            dst[offset + outIdx] = (value.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        }
    }

    fun pullFloats(
        dst: FloatArray,
        offset: Int,
        sampleCount: Int,
        targetRate: Int,
        targetChannels: Int,
        phaseState: DoubleArray
    ): Boolean {
        if (!isActive() || sampleCount <= 0 || targetChannels !in 1..2) return false
        val targetFrames = sampleCount / targetChannels
        if (targetFrames <= 0) return false

        if (muted.get()) {
            dst.fill(0f, offset, offset + sampleCount)
            return true
        }

        return pullInternal(targetFrames, targetRate, targetChannels, phaseState) { outIdx, value ->
            dst[offset + outIdx] = value.coerceIn(-1f, 1f)
        }
    }

    fun pullBytes(
        dst: ByteArray,
        offset: Int,
        byteCount: Int,
        targetRate: Int,
        targetChannels: Int,
        isFloat: Boolean,
        phaseState: DoubleArray
    ): Boolean {
        if (!isActive() || byteCount <= 0 || targetChannels !in 1..2) return false
        val bytesPerSample = if (isFloat) 4 else 2
        val targetFrames = byteCount / (targetChannels * bytesPerSample)
        if (targetFrames <= 0) return false

        if (muted.get()) {
            dst.fill(0, offset, offset + byteCount)
            return true
        }

        return pullInternal(targetFrames, targetRate, targetChannels, phaseState) { outIdx, value ->
            val clamped = value.coerceIn(-1f, 1f)
            if (isFloat) {
                val bits = java.lang.Float.floatToRawIntBits(clamped)
                val p = offset + outIdx * 4
                dst[p] = (bits and 0xFF).toByte()
                dst[p + 1] = ((bits ushr 8) and 0xFF).toByte()
                dst[p + 2] = ((bits ushr 16) and 0xFF).toByte()
                dst[p + 3] = ((bits ushr 24) and 0xFF).toByte()
            } else {
                val s = (clamped * 32767f).roundToInt()
                val p = offset + outIdx * 2
                dst[p] = (s and 0xFF).toByte()
                dst[p + 1] = ((s ushr 8) and 0xFF).toByte()
            }
        }
    }

    fun pullByteBuffer(
        dst: ByteBuffer,
        startPosition: Int,
        byteCount: Int,
        targetRate: Int,
        targetChannels: Int,
        isFloat: Boolean,
        phaseState: DoubleArray
    ): Boolean {
        if (!isActive() || byteCount <= 0 || targetChannels !in 1..2 || dst.isReadOnly) return false
        val capacity = dst.capacity()
        if (startPosition < 0 || startPosition >= capacity) return false
        val safeBytes = min(byteCount, capacity - startPosition)
        val bytesPerSample = if (isFloat) 4 else 2
        val targetFrames = safeBytes / (targetChannels * bytesPerSample)
        if (targetFrames <= 0) return false

        val dup = dst.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        dup.clear()
        dup.position(startPosition)
        dup.limit(startPosition + safeBytes)

        if (muted.get()) {
            for (i in 0 until safeBytes) dup.put(0)
            return true
        }

        return pullInternal(targetFrames, targetRate, targetChannels, phaseState) { _, value ->
            val clamped = value.coerceIn(-1f, 1f)
            if (isFloat) {
                dup.putFloat(clamped)
            } else {
                dup.putShort((clamped * 32767f).roundToInt().toShort())
            }
        }
    }

    private inline fun pullInternal(
        targetFrames: Int,
        targetRate: Int,
        targetChannels: Int,
        phaseState: DoubleArray,
        emitSample: (outIndex: Int, sample: Float) -> Unit
    ): Boolean {
        if (targetRate <= 0 || targetFrames <= 0 || targetChannels !in 1..2) return false
        synchronized(fifoLock) {
            val inCh = srcChannels
            val inRate = srcSampleRate
            val availFloats = fifoWritePos - fifoReadPos
            val availFrames = availFloats / inCh

            if (availFrames <= 0) {
                val totalSamples = targetFrames * targetChannels
                for (i in 0 until totalSamples) emitSample(i, 0f)
                return true
            }

            val step = inRate.toDouble() / targetRate.toDouble()
            var pos = phaseState[0]
            var consumedFrames = 0
            var outIdx = 0

            for (f in 0 until targetFrames) {
                val idx0 = pos.toInt()
                if (idx0 >= availFrames) {
                    for (c in 0 until targetChannels) emitSample(outIdx++, 0f)
                    consumedFrames = availFrames
                    pos = availFrames.toDouble()
                    continue
                }
                val idx1 = min(idx0 + 1, availFrames - 1)
                val frac = (pos - idx0).toFloat()

                if (targetChannels == 1) {
                    val v0: Float
                    val v1: Float
                    if (inCh == 2) {
                        val b0 = fifoReadPos + idx0 * 2
                        val b1 = fifoReadPos + idx1 * 2
                        v0 = 0.5f * (fifo[b0] + fifo[b0 + 1])
                        v1 = 0.5f * (fifo[b1] + fifo[b1 + 1])
                    } else {
                        v0 = fifo[fifoReadPos + idx0]
                        v1 = fifo[fifoReadPos + idx1]
                    }
                    emitSample(outIdx++, v0 + frac * (v1 - v0))
                } else {
                    for (c in 0 until 2) {
                        val srcC = if (inCh == 2) c else 0
                        val v0 = fifo[fifoReadPos + idx0 * inCh + srcC]
                        val v1 = fifo[fifoReadPos + idx1 * inCh + srcC]
                        emitSample(outIdx++, v0 + frac * (v1 - v0))
                    }
                }

                pos += step
                consumedFrames = min(availFrames, pos.toInt())
            }

            fifoReadPos += consumedFrames * inCh
            if (fifoReadPos >= fifoWritePos) {
                fifoReadPos = 0
                fifoWritePos = 0
            }
            phaseState[0] = max(0.0, pos - consumedFrames)
            return true
        }
    }
}
