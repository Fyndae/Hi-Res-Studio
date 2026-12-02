package com.hiresmic.audio

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.MediaStore
import com.hiresmic.core.model.BitDepth
import com.hiresmic.core.wav.WavHeader
import java.io.Closeable
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Non-blocking, pooled-buffer WAV writer saving uncompressed PCM16 or IEEE Float32 WAV files
 * into /sdcard/Music/HiResMic/ via Android 14/15 MediaStore.
 */
class AsyncWavWriter(
    private val context: Context,
    private val sampleRate: Int,
    private val channels: Int,
    private val bitDepth: BitDepth,
    chunkCapacityBytes: Int
) : Closeable {

    private class ByteChunk(size: Int) {
        var data: ByteArray = ByteArray(size)
        var length: Int = 0
    }

    val displayName: String
    val uri: Uri

    private val pfd: ParcelFileDescriptor
    private val outputStream: FileOutputStream
    private val fileChannel: FileChannel

    private val queueCapacity = 64
    private val writeQueue = ArrayBlockingQueue<ByteChunk>(queueCapacity)
    private val freePool = ArrayBlockingQueue<ByteChunk>(queueCapacity)

    private val running = AtomicBoolean(true)
    private val closed = AtomicBoolean(false)
    private val bytesWrittenAtomic = AtomicLong(0L)
    private val droppedChunksAtomic = AtomicLong(0L)
    private val writerThread: Thread

    @Volatile
    var writeError: String? = null
        private set

    val bytesWritten: Long get() = bytesWrittenAtomic.get()
    val droppedChunks: Long get() = droppedChunksAtomic.get()

    init {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val rateTag = if (sampleRate % 1000 == 0) "${sampleRate / 1000}kHz" else "${sampleRate}Hz"
        val chTag = if (channels == 2) "stereo" else "mono"
        displayName = "HiResMic_${timestamp}_${rateTag}_${bitDepth.shortLabel}_${chTag}.wav"

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/HiResMic")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }

        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        uri = context.contentResolver.insert(collection, values)
            ?: throw IllegalStateException("Failed to create MediaStore entry in Music/HiResMic")

        pfd = context.contentResolver.openFileDescriptor(uri, "rw")
            ?: run {
                runCatching { context.contentResolver.delete(uri, null, null) }
                throw IllegalStateException("Failed to open file descriptor for $displayName")
            }

        outputStream = FileOutputStream(pfd.fileDescriptor)
        fileChannel = outputStream.channel

        // Write placeholder WAV header
        val placeholder = WavHeader.build(sampleRate, channels, bitDepth, 0L)
        writeFully(ByteBuffer.wrap(placeholder))

        // Pre-allocate buffer pool to eliminate GC pressure on the audio thread
        val safeChunkCap = chunkCapacityBytes.coerceAtLeast(4096)
        repeat(16) { freePool.offer(ByteChunk(safeChunkCap)) }

        writerThread = Thread(::writerLoop, "HiResMic-WavWriter").apply {
            isDaemon = true
            start()
        }
    }

    fun enqueuePcm16(samples: ShortArray, sampleCount: Int) {
        if (!running.get() || sampleCount <= 0) return
        val byteCount = sampleCount * 2
        val chunk = acquireChunk(byteCount) ?: run {
            droppedChunksAtomic.incrementAndGet()
            return
        }
        val dst = chunk.data
        var outIdx = 0
        for (i in 0 until sampleCount) {
            val s = samples[i].toInt()
            dst[outIdx++] = (s and 0xFF).toByte()
            dst[outIdx++] = ((s ushr 8) and 0xFF).toByte()
        }
        chunk.length = byteCount
        if (!writeQueue.offer(chunk)) {
            freePool.offer(chunk)
            droppedChunksAtomic.incrementAndGet()
        }
    }

    fun enqueuePcmFloat(samples: FloatArray, sampleCount: Int) {
        if (!running.get() || sampleCount <= 0) return
        val byteCount = sampleCount * 4
        val chunk = acquireChunk(byteCount) ?: run {
            droppedChunksAtomic.incrementAndGet()
            return
        }
        val dst = chunk.data
        var outIdx = 0
        for (i in 0 until sampleCount) {
            val bits = java.lang.Float.floatToRawIntBits(samples[i])
            dst[outIdx++] = (bits and 0xFF).toByte()
            dst[outIdx++] = ((bits ushr 8) and 0xFF).toByte()
            dst[outIdx++] = ((bits ushr 16) and 0xFF).toByte()
            dst[outIdx++] = ((bits ushr 24) and 0xFF).toByte()
        }
        chunk.length = byteCount
        if (!writeQueue.offer(chunk)) {
            freePool.offer(chunk)
            droppedChunksAtomic.incrementAndGet()
        }
    }

    private fun acquireChunk(minBytes: Int): ByteChunk? {
        val pooled = freePool.poll()
        if (pooled != null) {
            if (pooled.data.size < minBytes) {
                pooled.data = ByteArray(minBytes)
            }
            return pooled
        }
        return if (writeQueue.remainingCapacity() > 0) {
            ByteChunk(minBytes)
        } else {
            null
        }
    }

    private fun writerLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        try {
            while (running.get() || writeQueue.isNotEmpty()) {
                val chunk = writeQueue.poll(50, TimeUnit.MILLISECONDS) ?: continue
                val currentTotal = bytesWrittenAtomic.get()
                val remainingAllowed = WavHeader.MAX_DATA_BYTES - currentTotal
                if (remainingAllowed <= 0L) {
                    freePool.offer(chunk)
                    running.set(false)
                    break
                }
                val toWrite = minOf(chunk.length.toLong(), remainingAllowed).toInt()
                if (toWrite > 0) {
                    writeFully(ByteBuffer.wrap(chunk.data, 0, toWrite))
                    bytesWrittenAtomic.addAndGet(toWrite.toLong())
                }
                freePool.offer(chunk)
            }
        } catch (t: Throwable) {
            writeError = t.message ?: "WAV write failure"
            running.set(false)
        }
    }

    private fun writeFully(buffer: ByteBuffer) {
        while (buffer.hasRemaining()) {
            fileChannel.write(buffer)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        running.set(false)
        runCatching { writerThread.join(3000L) }

        val finalBytes = bytesWrittenAtomic.get()
        try {
            val finalHeader = WavHeader.build(sampleRate, channels, bitDepth, finalBytes)
            fileChannel.position(0L)
            writeFully(ByteBuffer.wrap(finalHeader))
            fileChannel.force(true)
        } catch (t: Throwable) {
            writeError = t.message ?: "Failed to finalize WAV header"
        } finally {
            runCatching { fileChannel.close() }
            runCatching { outputStream.close() }
            runCatching { pfd.close() }
        }

        val bytesPerSecond = sampleRate.toLong() * channels * bitDepth.bytesPerSample
        val durationMs = if (bytesPerSecond > 0) (finalBytes * 1000L) / bytesPerSecond else 0L

        if (finalBytes == 0L && writeError != null) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            return
        }

        val publishValues = ContentValues().apply {
            put(MediaStore.Audio.Media.IS_PENDING, 0)
            put(MediaStore.Audio.Media.DURATION, durationMs)
        }
        try {
            val updated = context.contentResolver.update(uri, publishValues, null, null)
            if (updated <= 0 && writeError == null) {
                writeError = "MediaStore failed to publish $displayName"
            }
        } catch (t: Throwable) {
            if (writeError == null) {
                writeError = "Failed to publish WAV to Music/HiResMic: ${t.message}"
            }
        }
    }
}
