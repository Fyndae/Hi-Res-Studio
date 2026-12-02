package com.hiresmic.xposed

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaSyncEvent
import android.util.Log
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.nio.ByteBuffer
import java.util.WeakHashMap
import java.util.concurrent.locks.LockSupport

/**
 * Hooks android.media.AudioRecord in enabled target apps.
 *
 * CRITICAL FOR ANDROID 14/15:
 * When HiResMic virtual mic passthrough is active at startRecording(), we virtualize the
 * AudioRecord instance so the target app NEVER starts the real hardware microphone. This
 * prevents Android's AudioPolicyService from silencing HiResMic's background capture while
 * Discord, Chrome, or a game is in the foreground.
 */
object AudioRecordHook {

    private const val TAG = "HiResMic-AudioRecordHook"

    private class RecordState(
        val phase: DoubleArray = DoubleArray(1) { 0.0 },
        @Volatile var virtualized: Boolean = false,
        var nextDeadlineNs: Long = 0L,
        @Volatile var framesRead: Long = 0L
    )

    private val states = WeakHashMap<AudioRecord, RecordState>()

    private val readDepth = object : ThreadLocal<Int>() {
        override fun initialValue(): Int = 0
    }

    @Volatile
    private var loggedFirstVirtualRead = false

    fun install(classLoader: ClassLoader) {
        JavaVirtualMicStream.ensureStarted()

        val clazz = AudioRecord::class.java

        // Lifecycle hooks for hardware-mic-free virtualization
        hookStartRecording(clazz)
        hookStartRecordingWithSync(clazz)
        hookGetRecordingState(clazz)
        hookGetTimestamp(clazz)
        hookStop(clazz)
        hookRelease(clazz)

        // All 7 public read(...) overloads
        hookRead(clazz, ShortArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) { p, virt ->
            handleShortRead(p, virt)
        }
        hookRead(
            clazz, ShortArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        ) { p, virt ->
            handleShortRead(p, virt)
        }
        hookRead(
            clazz, FloatArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        ) { p, virt ->
            handleFloatRead(p, virt)
        }
        hookRead(clazz, ByteArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) { p, virt ->
            handleByteArrayRead(p, virt)
        }
        hookRead(
            clazz, ByteArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        ) { p, virt ->
            handleByteArrayRead(p, virt)
        }
        hookRead(clazz, ByteBuffer::class.java, Int::class.javaPrimitiveType) { p, virt ->
            handleByteBufferRead(p, virt)
        }
        hookRead(clazz, ByteBuffer::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) { p, virt ->
            handleByteBufferRead(p, virt)
        }

        XposedBridge.log("$TAG: Installed virtualized Java AudioRecord hooks")
    }

    private fun stateFor(record: AudioRecord): RecordState {
        synchronized(states) {
            return states.getOrPut(record) { RecordState() }
        }
    }

    private fun isVirtualized(record: AudioRecord): Boolean {
        synchronized(states) {
            return states[record]?.virtualized == true
        }
    }

    private fun hookStartRecording(clazz: Class<*>) {
        runCatching {
            XposedHelpers.findAndHookMethod(clazz, "startRecording", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val record = param.thisObject as? AudioRecord ?: return
                    if (JavaVirtualMicStream.isVirtualMicReady()) {
                        val st = stateFor(record)
                        st.virtualized = true
                        st.nextDeadlineNs = System.nanoTime()
                        st.framesRead = 0L
                        param.result = null // Skip real hardware mic start!
                        XposedBridge.log("$TAG: Virtualized AudioRecord.startRecording() (${record.sampleRate} Hz, ${record.channelCount} ch)")
                    } else {
                        stateFor(record).virtualized = false
                    }
                }
            })
        }
    }

    private fun hookStartRecordingWithSync(clazz: Class<*>) {
        runCatching {
            XposedHelpers.findAndHookMethod(clazz, "startRecording", MediaSyncEvent::class.java, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val record = param.thisObject as? AudioRecord ?: return
                    if (JavaVirtualMicStream.isVirtualMicReady()) {
                        val st = stateFor(record)
                        st.virtualized = true
                        st.nextDeadlineNs = System.nanoTime()
                        st.framesRead = 0L
                        param.result = null
                    } else {
                        stateFor(record).virtualized = false
                    }
                }
            })
        }
    }

    private fun hookGetRecordingState(clazz: Class<*>) {
        runCatching {
            XposedHelpers.findAndHookMethod(clazz, "getRecordingState", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val record = param.thisObject as? AudioRecord ?: return
                    if (isVirtualized(record)) {
                        param.result = AudioRecord.RECORDSTATE_RECORDING
                    }
                }
            })
        }
    }

    private fun hookGetTimestamp(clazz: Class<*>) {
        runCatching {
            XposedHelpers.findAndHookMethod(
                clazz,
                "getTimestamp",
                AudioTimestamp::class.java,
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val record = param.thisObject as? AudioRecord ?: return
                        if (isVirtualized(record)) {
                            val ts = param.args[0] as? AudioTimestamp
                            if (ts != null) {
                                ts.framePosition = stateFor(record).framesRead
                                ts.nanoTime = System.nanoTime()
                            }
                            param.result = AudioRecord.SUCCESS
                        }
                    }
                }
            )
        }
    }

    private fun hookStop(clazz: Class<*>) {
        runCatching {
            XposedHelpers.findAndHookMethod(clazz, "stop", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val record = param.thisObject as? AudioRecord ?: return
                    val st = synchronized(states) { states[record] } ?: return
                    st.nextDeadlineNs = 0L
                    st.framesRead = 0L
                    st.phase[0] = 0.0
                    if (st.virtualized) {
                        st.virtualized = false
                        param.result = null // Never started real hardware mic, so skip real stop()
                    }
                }
            })
        }
    }

    private fun hookRelease(clazz: Class<*>) {
        runCatching {
            XposedHelpers.findAndHookMethod(clazz, "release", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val record = param.thisObject as? AudioRecord ?: return
                    synchronized(states) {
                        states.remove(record)?.let { st ->
                            st.virtualized = false
                            st.nextDeadlineNs = 0L
                            st.framesRead = 0L
                            st.phase[0] = 0.0
                        }
                    }
                }
            })
        }
    }

    private fun paceVirtualRead(st: RecordState, frames: Int, sampleRate: Int) {
        if (frames <= 0 || sampleRate <= 0) return
        val durationNs = (frames.toLong() * 1_000_000_000L) / sampleRate.toLong()
        val now = System.nanoTime()
        if (st.nextDeadlineNs == 0L || now - st.nextDeadlineNs > 100_000_000L) {
            st.nextDeadlineNs = now + durationNs
        } else {
            st.nextDeadlineNs += durationNs
        }
        val waitNs = st.nextDeadlineNs - now
        if (waitNs > 500_000L) {
            LockSupport.parkNanos(waitNs.coerceAtMost(50_000_000L))
        }
    }

    private fun handleShortRead(param: XC_MethodHook.MethodHookParam, virtualized: Boolean) {
        val record = param.thisObject as? AudioRecord ?: return
        if (record.state != AudioRecord.STATE_INITIALIZED) return
        val dst = param.args[0] as? ShortArray ?: return
        val offset = param.args[1] as? Int ?: 0
        val count = if (virtualized) {
            (param.args[2] as? Int ?: 0).coerceAtMost(dst.size - offset)
        } else {
            (param.result as? Int) ?: return
        }
        if (count <= 0 || offset < 0 || offset + count > dst.size) {
            if (virtualized) param.result = 0
            return
        }

        val st = stateFor(record)
        val rate = record.sampleRate
        val ch = record.channelCount.coerceIn(1, 2)

        if (virtualized) {
            val frames = count / ch
            paceVirtualRead(st, frames, rate)
            val ok = JavaVirtualMicStream.pullShorts(dst, offset, count, rate, ch, st.phase)
            if (!ok) {
                dst.fill(0, offset, offset + count)
            }
            st.framesRead += frames.toLong()
            param.result = count
            logFirstVirtual(rate, ch, "short[]")
        } else {
            JavaVirtualMicStream.pullShorts(dst, offset, count, rate, ch, st.phase)
        }
    }

    private fun handleFloatRead(param: XC_MethodHook.MethodHookParam, virtualized: Boolean) {
        val record = param.thisObject as? AudioRecord ?: return
        if (record.state != AudioRecord.STATE_INITIALIZED) return
        val dst = param.args[0] as? FloatArray ?: return
        val offset = param.args[1] as? Int ?: 0
        val count = if (virtualized) {
            (param.args[2] as? Int ?: 0).coerceAtMost(dst.size - offset)
        } else {
            (param.result as? Int) ?: return
        }
        if (count <= 0 || offset < 0 || offset + count > dst.size) {
            if (virtualized) param.result = 0
            return
        }

        val st = stateFor(record)
        val rate = record.sampleRate
        val ch = record.channelCount.coerceIn(1, 2)

        if (virtualized) {
            val frames = count / ch
            paceVirtualRead(st, frames, rate)
            val ok = JavaVirtualMicStream.pullFloats(dst, offset, count, rate, ch, st.phase)
            if (!ok) {
                dst.fill(0f, offset, offset + count)
            }
            st.framesRead += frames.toLong()
            param.result = count
            logFirstVirtual(rate, ch, "float[]")
        } else {
            JavaVirtualMicStream.pullFloats(dst, offset, count, rate, ch, st.phase)
        }
    }

    private fun handleByteArrayRead(param: XC_MethodHook.MethodHookParam, virtualized: Boolean) {
        val record = param.thisObject as? AudioRecord ?: return
        if (record.state != AudioRecord.STATE_INITIALIZED) return
        val dst = param.args[0] as? ByteArray ?: return
        val offset = param.args[1] as? Int ?: 0
        val byteCount = if (virtualized) {
            (param.args[2] as? Int ?: 0).coerceAtMost(dst.size - offset)
        } else {
            (param.result as? Int) ?: return
        }
        if (byteCount <= 0 || offset < 0 || offset + byteCount > dst.size) {
            if (virtualized) param.result = 0
            return
        }

        val isFloat = when (record.audioFormat) {
            AudioFormat.ENCODING_PCM_FLOAT -> true
            AudioFormat.ENCODING_PCM_16BIT -> false
            else -> {
                if (virtualized) {
                    dst.fill(0, offset, offset + byteCount)
                    param.result = byteCount
                }
                return
            }
        }

        val st = stateFor(record)
        val rate = record.sampleRate
        val ch = record.channelCount.coerceIn(1, 2)
        val bpf = ch * (if (isFloat) 4 else 2)

        if (virtualized) {
            val frames = byteCount / bpf
            paceVirtualRead(st, frames, rate)
            val ok = JavaVirtualMicStream.pullBytes(dst, offset, byteCount, rate, ch, isFloat, st.phase)
            if (!ok) {
                dst.fill(0, offset, offset + byteCount)
            }
            st.framesRead += frames.toLong()
            param.result = byteCount
            logFirstVirtual(rate, ch, "byte[]")
        } else {
            JavaVirtualMicStream.pullBytes(dst, offset, byteCount, rate, ch, isFloat, st.phase)
        }
    }

    private fun handleByteBufferRead(param: XC_MethodHook.MethodHookParam, virtualized: Boolean) {
        val record = param.thisObject as? AudioRecord ?: return
        if (record.state != AudioRecord.STATE_INITIALIZED) return
        val bb = param.args[0] as? ByteBuffer ?: return
        if (bb.isReadOnly) return

        val byteCount = if (virtualized) {
            (param.args[1] as? Int ?: 0).coerceAtMost(bb.capacity())
        } else {
            (param.result as? Int) ?: return
        }
        if (byteCount <= 0) {
            if (virtualized) param.result = 0
            return
        }

        val isFloat = when (record.audioFormat) {
            AudioFormat.ENCODING_PCM_FLOAT -> true
            AudioFormat.ENCODING_PCM_16BIT -> false
            else -> {
                if (virtualized) param.result = byteCount
                return
            }
        }

        val st = stateFor(record)
        val rate = record.sampleRate
        val ch = record.channelCount.coerceIn(1, 2)
        val bpf = ch * (if (isFloat) 4 else 2)

        if (virtualized) {
            val frames = byteCount / bpf
            paceVirtualRead(st, frames, rate)
            val ok = JavaVirtualMicStream.pullByteBuffer(bb, 0, byteCount, rate, ch, isFloat, st.phase)
            if (!ok) {
                val dup = bb.duplicate()
                dup.clear()
                for (i in 0 until byteCount) dup.put(0)
            }
            st.framesRead += frames.toLong()
            param.result = byteCount
            logFirstVirtual(rate, ch, "ByteBuffer")
        } else {
            JavaVirtualMicStream.pullByteBuffer(bb, 0, byteCount, rate, ch, isFloat, st.phase)
        }
    }

    private fun logFirstVirtual(rate: Int, ch: Int, kind: String) {
        if (!loggedFirstVirtualRead) {
            loggedFirstVirtualRead = true
            Log.i(TAG, "First virtualized AudioRecord.read($kind) delivered ($rate Hz, $ch ch)")
            XposedBridge.log("$TAG: First virtualized AudioRecord.read($kind) delivered ($rate Hz, $ch ch)")
        }
    }

    private fun hookRead(
        clazz: Class<*>,
        vararg paramTypes: Any?,
        handler: (XC_MethodHook.MethodHookParam, Boolean) -> Unit
    ) {
        runCatching {
            val callback = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val d = readDepth.get() ?: 0
                    readDepth.set(d + 1)
                    if (d == 0) {
                        val record = param.thisObject as? AudioRecord
                        if (record != null && isVirtualized(record)) {
                            try {
                                handler(param, true)
                            } catch (t: Throwable) {
                                XposedBridge.log("$TAG: Virtual read error: ${t.message}")
                            }
                        }
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val d = (readDepth.get() ?: 1) - 1
                    readDepth.set(if (d < 0) 0 else d)
                    if (d == 0) {
                        val record = param.thisObject as? AudioRecord
                        if (record != null && !isVirtualized(record)) {
                            try {
                                handler(param, false)
                            } catch (t: Throwable) {
                                XposedBridge.log("$TAG: Passthrough read error: ${t.message}")
                            }
                        }
                    }
                }
            }
            val args = arrayOf(*paramTypes, callback)
            XposedHelpers.findAndHookMethod(clazz, "read", *args)
        }.onFailure { err ->
            XposedBridge.log("$TAG: Skipping read overload: ${err.message}")
        }
    }
}
