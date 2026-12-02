#include "dsp_engine.h"

#include <algorithm>
#include <cstdlib>
#include <jni.h>
#include <cstdint>
#include <new>

namespace {

inline hiresmic::DspEngine* toEngine(jlong handle) {
    return reinterpret_cast<hiresmic::DspEngine*>(handle);
}

inline void writeMeter(JNIEnv* env, jfloatArray meterOut, const hiresmic::MeterResult& m) {
    if (!meterOut) return;
    const jsize len = env->GetArrayLength(meterOut);
    if (len < 5) return;
    float tmp[8] = {
        m.peakLeft, m.peakRight, m.rmsLeft, m.rmsRight,
        m.clipped, m.gateReductionDb, m.aiSnrDb, m.compGrDb
    };
    env->SetFloatArrayRegion(meterOut, 0, std::min<jsize>(len, 8), tmp);
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeIsDeepFilterAvailable(JNIEnv*, jobject) {
    return hiresmic::DspEngine::isDeepFilterAvailable() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeCreate(JNIEnv*, jobject) {
    void* mem = std::malloc(sizeof(hiresmic::DspEngine));
    if (!mem) return 0;
    auto* engine = new (mem) hiresmic::DspEngine();
    return reinterpret_cast<jlong>(engine);
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeDestroy(JNIEnv*, jobject, jlong handle) {
    if (auto* engine = toEngine(handle)) {
        engine->~DspEngine();
        std::free(engine);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeConfigure(
    JNIEnv*, jobject, jlong handle, jint sampleRate, jint channels, jfloat gainDb, jboolean softClipEnabled
) {
    if (auto* engine = toEngine(handle)) {
        engine->configure(sampleRate, channels, gainDb, softClipEnabled == JNI_TRUE);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetGainDb(JNIEnv*, jobject, jlong handle, jfloat gainDb) {
    if (auto* engine = toEngine(handle)) {
        engine->setGainDb(gainDb);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetSoftClip(JNIEnv*, jobject, jlong handle, jboolean enabled) {
    if (auto* engine = toEngine(handle)) {
        engine->setSoftClip(enabled == JNI_TRUE);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetMuted(JNIEnv*, jobject, jlong handle, jboolean muted) {
    if (auto* engine = toEngine(handle)) {
        engine->setMuted(muted == JNI_TRUE);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetEqEnabled(JNIEnv*, jobject, jlong handle, jboolean enabled) {
    if (auto* engine = toEngine(handle)) {
        engine->setEqEnabled(enabled == JNI_TRUE);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetEqBands(
    JNIEnv*, jobject, jlong handle, jfloat b0, jfloat b1, jfloat b2, jfloat b3, jfloat b4
) {
    if (auto* engine = toEngine(handle)) {
        engine->setEqBands(b0, b1, b2, b3, b4);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetEqBands7(
    JNIEnv*, jobject, jlong handle,
    jfloat b0, jfloat b1, jfloat b2, jfloat b3, jfloat b4, jfloat b5, jfloat b6
) {
    if (auto* engine = toEngine(handle)) {
        engine->setEqBands7(b0, b1, b2, b3, b4, b5, b6);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetFreqRange(
    JNIEnv*, jobject, jlong handle, jboolean enabled, jfloat lowHz, jfloat highHz
) {
    if (auto* engine = toEngine(handle)) {
        engine->setFreqRange(enabled == JNI_TRUE, lowHz, highHz);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetReverb(
    JNIEnv*, jobject, jlong handle, jboolean enabled, jfloat roomSize, jfloat wet, jfloat damping
) {
    if (auto* engine = toEngine(handle)) {
        engine->setReverb(enabled == JNI_TRUE, roomSize, wet, damping);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetReverbEx(
    JNIEnv*, jobject, jlong handle, jboolean enabled, jfloat roomSize, jfloat wet, jfloat damping, jfloat preDelayMs
) {
    if (auto* engine = toEngine(handle)) {
        engine->setReverbEx(enabled == JNI_TRUE, roomSize, wet, damping, preDelayMs);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetDynamics(
    JNIEnv*, jobject, jlong handle, jboolean softClipEnabled, jfloat limiterCeilingDb, jboolean compEnabled, jfloat compAmount
) {
    if (auto* engine = toEngine(handle)) {
        engine->setDynamics(softClipEnabled == JNI_TRUE, limiterCeilingDb, compEnabled == JNI_TRUE, compAmount);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetCompressorPro(
    JNIEnv*, jobject, jlong handle,
    jboolean enabled, jfloat thresholdDb, jfloat ratio, jfloat attackMs, jfloat releaseMs, jfloat makeupDb
) {
    if (auto* engine = toEngine(handle)) {
        engine->setCompressorPro(enabled == JNI_TRUE, thresholdDb, ratio, attackMs, releaseMs, makeupDb);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetDeEsser(
    JNIEnv*, jobject, jlong handle, jboolean enabled, jfloat freqHz, jfloat thresholdDb, jfloat amount
) {
    if (auto* engine = toEngine(handle)) {
        engine->setDeEsser(enabled == JNI_TRUE, freqHz, thresholdDb, amount);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetWarmth(
    JNIEnv*, jobject, jlong handle, jboolean enabled, jfloat drive, jfloat tone, jfloat mix
) {
    if (auto* engine = toEngine(handle)) {
        engine->setWarmth(enabled == JNI_TRUE, drive, tone, mix);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetChorus(
    JNIEnv*, jobject, jlong handle, jboolean enabled, jfloat rateHz, jfloat depth, jfloat mix
) {
    if (auto* engine = toEngine(handle)) {
        engine->setChorus(enabled == JNI_TRUE, rateHz, depth, mix);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetDelay(
    JNIEnv*, jobject, jlong handle, jboolean enabled, jint mode, jfloat timeMs, jfloat feedback, jfloat toneHz, jfloat mix
) {
    if (auto* engine = toEngine(handle)) {
        engine->setDelay(enabled == JNI_TRUE, mode, timeMs, feedback, toneHz, mix);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetStereoWidth(JNIEnv*, jobject, jlong handle, jfloat width) {
    if (auto* engine = toEngine(handle)) {
        engine->setStereoWidth(width);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetNoiseSuppression(
    JNIEnv*, jobject, jlong handle, jboolean enabled, jfloat strength, jfloat thresholdDb, jboolean highPassEnabled
) {
    if (auto* engine = toEngine(handle)) {
        engine->setNoiseSuppression(enabled == JNI_TRUE, strength, thresholdDb, highPassEnabled == JNI_TRUE);
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetNoiseConfig(
    JNIEnv*,
    jobject,
    jlong handle,
    jint mode,
    jfloat manualStrength,
    jfloat manualThresholdDb,
    jfloat aiAttenLimDb,
    jfloat aiPostFilterBeta,
    jboolean highPassEnabled
) {
    if (auto* engine = toEngine(handle)) {
        engine->setNoiseConfig(
            mode,
            manualStrength,
            manualThresholdDb,
            aiAttenLimDb,
            aiPostFilterBeta,
            highPassEnabled == JNI_TRUE
        );
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeSetNoiseConfigEx(
    JNIEnv*,
    jobject,
    jlong handle,
    jint mode,
    jfloat manualStrength,
    jfloat manualThresholdDb,
    jfloat aiAttenLimDb,
    jfloat aiPostFilterBeta,
    jboolean highPassEnabled,
    jfloat aiWetMix
) {
    if (auto* engine = toEngine(handle)) {
        engine->setNoiseConfig(
            mode,
            manualStrength,
            manualThresholdDb,
            aiAttenLimDb,
            aiPostFilterBeta,
            highPassEnabled == JNI_TRUE,
            aiWetMix
        );
    }
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeProcessPcm16Ex(
    JNIEnv* env, jobject, jlong handle, jshortArray samples, jint sampleCount, jboolean applyPreGain, jfloatArray meterOut
) {
    auto* engine = toEngine(handle);
    if (!engine || !samples || sampleCount <= 0) return;

    jshort* ptr = env->GetShortArrayElements(samples, nullptr);
    if (!ptr) return;

    const auto meter = engine->processPcm16(reinterpret_cast<int16_t*>(ptr), sampleCount, applyPreGain == JNI_TRUE);
    env->ReleaseShortArrayElements(samples, ptr, 0);
    writeMeter(env, meterOut, meter);
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeProcessPcm16(
    JNIEnv* env, jobject obj, jlong handle, jshortArray samples, jint sampleCount, jfloatArray meterOut
) {
    Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeProcessPcm16Ex(env, obj, handle, samples, sampleCount, JNI_TRUE, meterOut);
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeProcessPcmFloatEx(
    JNIEnv* env, jobject, jlong handle, jfloatArray samples, jint sampleCount, jboolean applyPreGain, jfloatArray meterOut
) {
    auto* engine = toEngine(handle);
    if (!engine || !samples || sampleCount <= 0) return;

    jfloat* ptr = env->GetFloatArrayElements(samples, nullptr);
    if (!ptr) return;

    const auto meter = engine->processPcmFloat(ptr, sampleCount, applyPreGain == JNI_TRUE);
    env->ReleaseFloatArrayElements(samples, ptr, 0);
    writeMeter(env, meterOut, meter);
}

JNIEXPORT void JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeProcessPcmFloat(
    JNIEnv* env, jobject obj, jlong handle, jfloatArray samples, jint sampleCount, jfloatArray meterOut
) {
    Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeProcessPcmFloatEx(env, obj, handle, samples, sampleCount, JNI_TRUE, meterOut);
}

JNIEXPORT jint JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeResamplePcm16(
    JNIEnv* env,
    jobject,
    jshortArray inSamples,
    jint inFrames,
    jint inChannels,
    jint inRate,
    jshortArray outSamples,
    jint maxOutFrames,
    jint outChannels,
    jint outRate,
    jdoubleArray phaseState
) {
    if (!inSamples || !outSamples || inFrames <= 0 || maxOutFrames <= 0) return 0;

    jshort* inPtr = env->GetShortArrayElements(inSamples, nullptr);
    jshort* outPtr = env->GetShortArrayElements(outSamples, nullptr);
    if (!inPtr || !outPtr) {
        if (inPtr) env->ReleaseShortArrayElements(inSamples, inPtr, JNI_ABORT);
        if (outPtr) env->ReleaseShortArrayElements(outSamples, outPtr, JNI_ABORT);
        return 0;
    }

    double phase = 0.0;
    if (phaseState && env->GetArrayLength(phaseState) >= 1) {
        env->GetDoubleArrayRegion(phaseState, 0, 1, &phase);
    }

    const int32_t written = hiresmic::DspEngine::resamplePcm16(
        reinterpret_cast<const int16_t*>(inPtr),
        inFrames,
        inChannels,
        inRate,
        reinterpret_cast<int16_t*>(outPtr),
        maxOutFrames,
        outChannels,
        outRate,
        &phase
    );

    if (phaseState && env->GetArrayLength(phaseState) >= 1) {
        env->SetDoubleArrayRegion(phaseState, 0, 1, &phase);
    }
    env->ReleaseShortArrayElements(inSamples, inPtr, JNI_ABORT);
    env->ReleaseShortArrayElements(outSamples, outPtr, 0);
    return written;
}

JNIEXPORT jint JNICALL
Java_com_hiresmic_core_dsp_NativeAudioDsp_nativeResampleFloat(
    JNIEnv* env,
    jobject,
    jfloatArray inSamples,
    jint inFrames,
    jint inChannels,
    jint inRate,
    jfloatArray outSamples,
    jint maxOutFrames,
    jint outChannels,
    jint outRate,
    jdoubleArray phaseState
) {
    if (!inSamples || !outSamples || inFrames <= 0 || maxOutFrames <= 0) return 0;

    jfloat* inPtr = env->GetFloatArrayElements(inSamples, nullptr);
    jfloat* outPtr = env->GetFloatArrayElements(outSamples, nullptr);
    if (!inPtr || !outPtr) {
        if (inPtr) env->ReleaseFloatArrayElements(inSamples, inPtr, JNI_ABORT);
        if (outPtr) env->ReleaseFloatArrayElements(outSamples, outPtr, JNI_ABORT);
        return 0;
    }

    double phase = 0.0;
    if (phaseState && env->GetArrayLength(phaseState) >= 1) {
        env->GetDoubleArrayRegion(phaseState, 0, 1, &phase);
    }

    const int32_t written = hiresmic::DspEngine::resampleFloat(
        inPtr,
        inFrames,
        inChannels,
        inRate,
        outPtr,
        maxOutFrames,
        outChannels,
        outRate,
        &phase
    );

    if (phaseState && env->GetArrayLength(phaseState) >= 1) {
        env->SetDoubleArrayRegion(phaseState, 0, 1, &phase);
    }
    env->ReleaseFloatArrayElements(inSamples, inPtr, JNI_ABORT);
    env->ReleaseFloatArrayElements(outSamples, outPtr, 0);
    return written;
}

} // extern "C"
