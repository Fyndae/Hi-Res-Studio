package com.hiresmic.core.dsp

import com.hiresmic.core.model.AudioMeterSnapshot
import com.hiresmic.core.model.DelayMode
import com.hiresmic.core.model.NoiseSuppressionMode
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Thread-safe bridge to libhires_dsp.so (ARM64 C++20 NDK BandLab-grade DSP engine).
 * Guards native handle lifecycle with a [ReentrantReadWriteLock] so [close] or [configure]
 * can never race with [processPcm16] / [processPcmFloat] on the real-time audio thread.
 */
class NativeAudioDsp : Closeable {

    private val handleLock = ReentrantReadWriteLock()
    private val closed = AtomicBoolean(false)

    @Volatile
    private var nativeHandle: Long = 0L

    // Fallback state (used only if native lib unavailable)
    @Volatile private var fbChannels: Int = 2
    @Volatile private var fbGainLinear: Float = 1f
    @Volatile private var fbSoftClip: Boolean = true
    @Volatile private var fbMuted: Boolean = false

    val isNativeActive: Boolean
        get() = !closed.get() && nativeHandle != 0L

    val isDeepFilterAvailable: Boolean
        get() = nativeLoaded && runCatching { nativeIsDeepFilterAvailable() }.getOrDefault(false)

    init {
        if (nativeLoaded) {
            nativeHandle = runCatching { nativeCreate() }.getOrDefault(0L)
        }
    }

    fun configure(sampleRate: Int, channels: Int, gainDb: Float, softClipEnabled: Boolean) {
        val safeRate = sampleRate.coerceIn(8000, 384000)
        val safeCh = channels.coerceIn(1, 2)
        fbChannels = safeCh
        fbGainLinear = dbToLinear(gainDb)
        fbSoftClip = softClipEnabled
        handleLock.write {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeConfigure(h, safeRate, safeCh, gainDb, softClipEnabled)
            }
        }
    }

    fun setGainDb(gainDb: Float) {
        fbGainLinear = dbToLinear(gainDb)
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetGainDb(h, gainDb)
            }
        }
    }

    fun setSoftClip(enabled: Boolean) {
        fbSoftClip = enabled
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetSoftClip(h, enabled)
            }
        }
    }

    fun setMuted(muted: Boolean) {
        fbMuted = muted
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetMuted(h, muted)
            }
        }
    }

    fun setEqEnabled(enabled: Boolean) {
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetEqEnabled(h, enabled)
            }
        }
    }

    fun setEqBands(b0: Float, b1: Float, b2: Float, b3: Float, b4: Float) {
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetEqBands(h, b0, b1, b2, b3, b4)
            }
        }
    }

    fun setEqBands7(b0: Float, b1: Float, b2: Float, b3: Float, b4: Float, b5: Float, b6: Float) {
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetEqBands7(h, b0, b1, b2, b3, b4, b5, b6)
            }
        }
    }

    fun setFreqRange(enabled: Boolean, lowHz: Float, highHz: Float) {
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetFreqRange(h, enabled, lowHz, highHz)
            }
        }
    }

    fun setReverb(enabled: Boolean, roomSize: Float, wet: Float, damping: Float) {
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetReverb(h, enabled, roomSize, wet, damping)
            }
        }
    }

    fun setReverbEx(enabled: Boolean, roomSize: Float, wet: Float, damping: Float, preDelayMs: Float) {
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetReverbEx(h, enabled, roomSize, wet, damping, preDelayMs)
            }
        }
    }

    fun setDynamics(softClipEnabled: Boolean, limiterCeilingDb: Float, compEnabled: Boolean, compAmount: Float) {
        fbSoftClip = softClipEnabled
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetDynamics(h, softClipEnabled, limiterCeilingDb, compEnabled, compAmount)
            }
        }
    }

    fun setCompressorPro(
        enabled: Boolean,
        thresholdDb: Float,
        ratio: Float,
        attackMs: Float,
        releaseMs: Float,
        makeupDb: Float
    ) {
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetCompressorPro(h, enabled, thresholdDb, ratio, attackMs, releaseMs, makeupDb)
            }
        }
    }

    fun setDeEsser(enabled: Boolean, freqHz: Float, thresholdDb: Float, amount: Float) {
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetDeEsser(h, enabled, freqHz, thresholdDb, amount)
            }
        }
    }

    fun setWarmth(enabled: Boolean, drive: Float, tone: Float, mix: Float) {
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetWarmth(h, enabled, drive, tone, mix)
            }
        }
    }

    fun setChorus(enabled: Boolean, rateHz: Float, depth: Float, mix: Float) {
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetChorus(h, enabled, rateHz, depth, mix)
            }
        }
    }

    fun setDelay(enabled: Boolean, mode: DelayMode, timeMs: Float, feedback: Float, toneHz: Float, mix: Float) {
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetDelay(h, enabled, mode.wireValue, timeMs, feedback, toneHz, mix)
            }
        }
    }

    fun setStereoWidth(width: Float) {
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetStereoWidth(h, width)
            }
        }
    }

    fun setNoiseSuppression(enabled: Boolean, strength: Float, thresholdDb: Float, highPassEnabled: Boolean) {
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetNoiseSuppression(h, enabled, strength, thresholdDb, highPassEnabled)
            }
        }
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
        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get()) {
                nativeSetNoiseConfigEx(
                    h,
                    mode.wireValue,
                    manualStrength,
                    manualThresholdDb,
                    aiAttenLimDb,
                    aiPostFilterBeta,
                    highPassEnabled,
                    aiWetMix
                )
            }
        }
    }

    fun processPcm16(
        samples: ShortArray,
        sampleCount: Int,
        meterScratch: FloatArray,
        applyPreGain: Boolean = true
    ): AudioMeterSnapshot {
        val safeCount = sampleCount.coerceIn(0, samples.size)
        if (safeCount <= 0) return AudioMeterSnapshot()

        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get() && meterScratch.size >= 5) {
                nativeProcessPcm16Ex(h, samples, safeCount, applyPreGain, meterScratch)
                return AudioMeterSnapshot(
                    peakLeft = meterScratch[0],
                    peakRight = meterScratch[1],
                    rmsLeft = meterScratch[2],
                    rmsRight = meterScratch[3],
                    clipped = meterScratch[4] > 0.5f,
                    gateReductionDb = if (meterScratch.size >= 6) meterScratch[5] else 0f,
                    aiSnrDb = if (meterScratch.size >= 7) meterScratch[6] else 0f,
                    compGrDb = if (meterScratch.size >= 8) meterScratch[7] else 0f
                )
            }
        }
        return processPcm16Fallback(samples, safeCount, applyPreGain)
    }

    fun processPcmFloat(
        samples: FloatArray,
        sampleCount: Int,
        meterScratch: FloatArray,
        applyPreGain: Boolean = true
    ): AudioMeterSnapshot {
        val safeCount = sampleCount.coerceIn(0, samples.size)
        if (safeCount <= 0) return AudioMeterSnapshot()

        handleLock.read {
            val h = nativeHandle
            if (h != 0L && !closed.get() && meterScratch.size >= 5) {
                nativeProcessPcmFloatEx(h, samples, safeCount, applyPreGain, meterScratch)
                return AudioMeterSnapshot(
                    peakLeft = meterScratch[0],
                    peakRight = meterScratch[1],
                    rmsLeft = meterScratch[2],
                    rmsRight = meterScratch[3],
                    clipped = meterScratch[4] > 0.5f,
                    gateReductionDb = if (meterScratch.size >= 6) meterScratch[5] else 0f,
                    aiSnrDb = if (meterScratch.size >= 7) meterScratch[6] else 0f,
                    compGrDb = if (meterScratch.size >= 8) meterScratch[7] else 0f
                )
            }
        }
        return processPcmFloatFallback(samples, safeCount, applyPreGain)
    }

    fun resamplePcm16(
        inSamples: ShortArray,
        inFrames: Int,
        inChannels: Int,
        inRate: Int,
        outSamples: ShortArray,
        maxOutFrames: Int,
        outChannels: Int,
        outRate: Int,
        phaseState: DoubleArray
    ): Int {
        if (inFrames <= 0 || maxOutFrames <= 0 || inChannels !in 1..2 || outChannels !in 1..2 ||
            inRate <= 0 || outRate <= 0 || phaseState.isEmpty()
        ) return 0
        val safeInFrames = min(inFrames, inSamples.size / inChannels)
        val safeMaxOut = min(maxOutFrames, outSamples.size / outChannels)
        if (safeInFrames <= 0 || safeMaxOut <= 0) return 0

        if (nativeLoaded) {
            return nativeResamplePcm16(
                inSamples, safeInFrames, inChannels, inRate,
                outSamples, safeMaxOut, outChannels, outRate,
                phaseState
            )
        }
        return resamplePcm16Fallback(
            inSamples, safeInFrames, inChannels, inRate,
            outSamples, safeMaxOut, outChannels, outRate,
            phaseState
        )
    }

    fun resampleFloat(
        inSamples: FloatArray,
        inFrames: Int,
        inChannels: Int,
        inRate: Int,
        outSamples: FloatArray,
        maxOutFrames: Int,
        outChannels: Int,
        outRate: Int,
        phaseState: DoubleArray
    ): Int {
        if (inFrames <= 0 || maxOutFrames <= 0 || inChannels !in 1..2 || outChannels !in 1..2 ||
            inRate <= 0 || outRate <= 0 || phaseState.isEmpty()
        ) return 0
        val safeInFrames = min(inFrames, inSamples.size / inChannels)
        val safeMaxOut = min(maxOutFrames, outSamples.size / outChannels)
        if (safeInFrames <= 0 || safeMaxOut <= 0) return 0

        if (nativeLoaded) {
            return nativeResampleFloat(
                inSamples, safeInFrames, inChannels, inRate,
                outSamples, safeMaxOut, outChannels, outRate,
                phaseState
            )
        }
        return resampleFloatFallback(
            inSamples, safeInFrames, inChannels, inRate,
            outSamples, safeMaxOut, outChannels, outRate,
            phaseState
        )
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            handleLock.write {
                val h = nativeHandle
                nativeHandle = 0L
                if (h != 0L) {
                    nativeDestroy(h)
                }
            }
        }
    }

    private fun processPcm16Fallback(samples: ShortArray, sampleCount: Int, applyPreGain: Boolean): AudioMeterSnapshot {
        val ch = fbChannels
        val frames = sampleCount / ch
        if (frames <= 0) return AudioMeterSnapshot()
        val gain = if (!applyPreGain) 1f else if (fbMuted) 0f else fbGainLinear
        val softClip = fbSoftClip
        var peakL = 0f
        var peakR = 0f
        var sumSqL = 0.0
        var sumSqR = 0.0
        var clipped = false

        for (f in 0 until frames) {
            if (ch == 2) {
                val i = f * 2
                var l = (samples[i] / 32768f) * gain
                var r = (samples[i + 1] / 32768f) * gain
                if (abs(l) >= 0.999f || abs(r) >= 0.999f) clipped = true
                l = if (softClip) softLimit(l) else l.coerceIn(-1f, 1f)
                r = if (softClip) softLimit(r) else r.coerceIn(-1f, 1f)
                peakL = max(peakL, abs(l))
                peakR = max(peakR, abs(r))
                sumSqL += l * l
                sumSqR += r * r
                samples[i] = (l.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                samples[i + 1] = (r.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
            } else {
                var s = (samples[f] / 32768f) * gain
                if (abs(s) >= 0.999f) clipped = true
                s = if (softClip) softLimit(s) else s.coerceIn(-1f, 1f)
                peakL = max(peakL, abs(s))
                sumSqL += s * s
                samples[f] = (s.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
            }
        }
        if (ch == 1) {
            peakR = peakL
            sumSqR = sumSqL
        }
        return AudioMeterSnapshot(
            peakLeft = peakL,
            peakRight = peakR,
            rmsLeft = sqrt(sumSqL / frames).toFloat(),
            rmsRight = sqrt(sumSqR / frames).toFloat(),
            clipped = clipped
        )
    }

    private fun processPcmFloatFallback(samples: FloatArray, sampleCount: Int, applyPreGain: Boolean): AudioMeterSnapshot {
        val ch = fbChannels
        val frames = sampleCount / ch
        if (frames <= 0) return AudioMeterSnapshot()
        val gain = if (!applyPreGain) 1f else if (fbMuted) 0f else fbGainLinear
        val softClip = fbSoftClip
        var peakL = 0f
        var peakR = 0f
        var sumSqL = 0.0
        var sumSqR = 0.0
        var clipped = false

        for (f in 0 until frames) {
            if (ch == 2) {
                val i = f * 2
                var l = samples[i] * gain
                var r = samples[i + 1] * gain
                if (abs(l) >= 0.999f || abs(r) >= 0.999f) clipped = true
                l = if (softClip) softLimit(l) else l.coerceIn(-1f, 1f)
                r = if (softClip) softLimit(r) else r.coerceIn(-1f, 1f)
                peakL = max(peakL, abs(l))
                peakR = max(peakR, abs(r))
                sumSqL += l * l
                sumSqR += r * r
                samples[i] = l
                samples[i + 1] = r
            } else {
                var s = samples[f] * gain
                if (abs(s) >= 0.999f) clipped = true
                s = if (softClip) softLimit(s) else s.coerceIn(-1f, 1f)
                peakL = max(peakL, abs(s))
                sumSqL += s * s
                samples[f] = s
            }
        }
        if (ch == 1) {
            peakR = peakL
            sumSqR = sumSqL
        }
        return AudioMeterSnapshot(
            peakLeft = peakL,
            peakRight = peakR,
            rmsLeft = sqrt(sumSqL / frames).toFloat(),
            rmsRight = sqrt(sumSqR / frames).toFloat(),
            clipped = clipped
        )
    }

    private fun resamplePcm16Fallback(
        inSamples: ShortArray,
        inFrames: Int,
        inChannels: Int,
        inRate: Int,
        outSamples: ShortArray,
        maxOutFrames: Int,
        outChannels: Int,
        outRate: Int,
        phaseState: DoubleArray
    ): Int {
        val step = inRate.toDouble() / outRate.toDouble()
        var pos = phaseState[0]
        var outFrame = 0
        while (outFrame < maxOutFrames) {
            val idx0 = pos.toInt()
            if (idx0 >= inFrames) break
            val idx1 = min(idx0 + 1, inFrames - 1)
            val frac = (pos - idx0).toFloat()
            for (c in 0 until outChannels) {
                val v0 = if (outChannels == 1 && inChannels == 2) {
                    0.5f * (inSamples[idx0 * 2] + inSamples[idx0 * 2 + 1]) / 32768f
                } else {
                    inSamples[idx0 * inChannels + min(c, inChannels - 1)] / 32768f
                }
                val v1 = if (outChannels == 1 && inChannels == 2) {
                    0.5f * (inSamples[idx1 * 2] + inSamples[idx1 * 2 + 1]) / 32768f
                } else {
                    inSamples[idx1 * inChannels + min(c, inChannels - 1)] / 32768f
                }
                val s = (v0 + frac * (v1 - v0)).coerceIn(-1f, 1f)
                outSamples[outFrame * outChannels + c] = (s * 32767f).roundToInt().toShort()
            }
            pos += step
            outFrame++
        }
        phaseState[0] = max(0.0, pos - inFrames)
        return outFrame
    }

    private fun resampleFloatFallback(
        inSamples: FloatArray,
        inFrames: Int,
        inChannels: Int,
        inRate: Int,
        outSamples: FloatArray,
        maxOutFrames: Int,
        outChannels: Int,
        outRate: Int,
        phaseState: DoubleArray
    ): Int {
        val step = inRate.toDouble() / outRate.toDouble()
        var pos = phaseState[0]
        var outFrame = 0
        while (outFrame < maxOutFrames) {
            val idx0 = pos.toInt()
            if (idx0 >= inFrames) break
            val idx1 = min(idx0 + 1, inFrames - 1)
            val frac = (pos - idx0).toFloat()
            for (c in 0 until outChannels) {
                val v0 = if (outChannels == 1 && inChannels == 2) {
                    0.5f * (inSamples[idx0 * 2] + inSamples[idx0 * 2 + 1])
                } else {
                    inSamples[idx0 * inChannels + min(c, inChannels - 1)]
                }
                val v1 = if (outChannels == 1 && inChannels == 2) {
                    0.5f * (inSamples[idx1 * 2] + inSamples[idx1 * 2 + 1])
                } else {
                    inSamples[idx1 * inChannels + min(c, inChannels - 1)]
                }
                outSamples[outFrame * outChannels + c] = v0 + frac * (v1 - v0)
            }
            pos += step
            outFrame++
        }
        phaseState[0] = max(0.0, pos - inFrames)
        return outFrame
    }

    private external fun nativeIsDeepFilterAvailable(): Boolean
    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeConfigure(handle: Long, sampleRate: Int, channels: Int, gainDb: Float, softClipEnabled: Boolean)
    private external fun nativeSetGainDb(handle: Long, gainDb: Float)
    private external fun nativeSetSoftClip(handle: Long, enabled: Boolean)
    private external fun nativeSetMuted(handle: Long, muted: Boolean)
    private external fun nativeSetEqEnabled(handle: Long, enabled: Boolean)
    private external fun nativeSetEqBands(handle: Long, b0: Float, b1: Float, b2: Float, b3: Float, b4: Float)
    private external fun nativeSetEqBands7(
        handle: Long, b0: Float, b1: Float, b2: Float, b3: Float, b4: Float, b5: Float, b6: Float
    )
    private external fun nativeSetFreqRange(handle: Long, enabled: Boolean, lowHz: Float, highHz: Float)
    private external fun nativeSetReverb(handle: Long, enabled: Boolean, roomSize: Float, wet: Float, damping: Float)
    private external fun nativeSetReverbEx(
        handle: Long, enabled: Boolean, roomSize: Float, wet: Float, damping: Float, preDelayMs: Float
    )
    private external fun nativeSetDynamics(handle: Long, softClipEnabled: Boolean, limiterCeilingDb: Float, compEnabled: Boolean, compAmount: Float)
    private external fun nativeSetCompressorPro(
        handle: Long, enabled: Boolean, thresholdDb: Float, ratio: Float, attackMs: Float, releaseMs: Float, makeupDb: Float
    )
    private external fun nativeSetDeEsser(handle: Long, enabled: Boolean, freqHz: Float, thresholdDb: Float, amount: Float)
    private external fun nativeSetWarmth(handle: Long, enabled: Boolean, drive: Float, tone: Float, mix: Float)
    private external fun nativeSetChorus(handle: Long, enabled: Boolean, rateHz: Float, depth: Float, mix: Float)
    private external fun nativeSetDelay(handle: Long, enabled: Boolean, mode: Int, timeMs: Float, feedback: Float, toneHz: Float, mix: Float)
    private external fun nativeSetStereoWidth(handle: Long, width: Float)
    private external fun nativeSetNoiseSuppression(
        handle: Long,
        enabled: Boolean,
        strength: Float,
        thresholdDb: Float,
        highPassEnabled: Boolean
    )
    private external fun nativeSetNoiseConfig(
        handle: Long,
        mode: Int,
        manualStrength: Float,
        manualThresholdDb: Float,
        aiAttenLimDb: Float,
        aiPostFilterBeta: Float,
        highPassEnabled: Boolean
    )
    private external fun nativeSetNoiseConfigEx(
        handle: Long,
        mode: Int,
        manualStrength: Float,
        manualThresholdDb: Float,
        aiAttenLimDb: Float,
        aiPostFilterBeta: Float,
        highPassEnabled: Boolean,
        aiWetMix: Float
    )
    private external fun nativeProcessPcm16(handle: Long, samples: ShortArray, sampleCount: Int, meterOut: FloatArray)
    private external fun nativeProcessPcm16Ex(handle: Long, samples: ShortArray, sampleCount: Int, applyPreGain: Boolean, meterOut: FloatArray)
    private external fun nativeProcessPcmFloat(handle: Long, samples: FloatArray, sampleCount: Int, meterOut: FloatArray)
    private external fun nativeProcessPcmFloatEx(handle: Long, samples: FloatArray, sampleCount: Int, applyPreGain: Boolean, meterOut: FloatArray)
    private external fun nativeResamplePcm16(
        inSamples: ShortArray, inFrames: Int, inChannels: Int, inRate: Int,
        outSamples: ShortArray, maxOutFrames: Int, outChannels: Int, outRate: Int,
        phaseState: DoubleArray
    ): Int
    private external fun nativeResampleFloat(
        inSamples: FloatArray, inFrames: Int, inChannels: Int, inRate: Int,
        outSamples: FloatArray, maxOutFrames: Int, outChannels: Int, outRate: Int,
        phaseState: DoubleArray
    ): Int

    companion object {
        private const val KNEE = 0.89125094f
        private const val HEADROOM = 1f - KNEE

        private val nativeLoaded: Boolean = try {
            runCatching { System.loadLibrary("df3_android") }
            System.loadLibrary("hires_dsp")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }

        private fun dbToLinear(db: Float): Float = 10.0.pow(db.coerceIn(-24f, 36f) / 20.0).toFloat()

        private fun softLimit(x: Float): Float {
            if (!x.isFinite()) return 0f
            val ax = abs(x)
            if (ax <= KNEE) return x
            val shaped = KNEE + HEADROOM * tanh(((ax - KNEE) / HEADROOM).toDouble()).toFloat()
            return if (x >= 0f) shaped else -shaped
        }
    }
}
