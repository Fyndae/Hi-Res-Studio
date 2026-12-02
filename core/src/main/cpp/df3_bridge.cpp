#include "df3_bridge.h"

#include <android/log.h>
#include <dlfcn.h>

#include <algorithm>
#include <cmath>
#include <cstring>

namespace hiresmic {

namespace {

constexpr const char* kLogTag = "HiResMic-DF3";
constexpr int32_t kDfSampleRate = 48000;
constexpr float kPi = 3.14159265358979323846f;
constexpr float kButterworthQ1 = 0.54119610f;
constexpr float kButterworthQ2 = 1.30656296f;

using FnDf3Create = DF3Handle* (*)(float attenLimDb, float postFilterBeta);
using FnDf3GetFrameLength = int32_t (*)(const DF3Handle* handle);
using FnDf3SetAttenLim = void (*)(DF3Handle* handle, float limDb);
using FnDf3SetPostFilterBeta = void (*)(DF3Handle* handle, float beta);
using FnDf3ProcessFrame = float (*)(DF3Handle* handle, const float* input, float* output);
using FnDf3Free = void (*)(DF3Handle* handle);

struct ScopedMutex {
    pthread_mutex_t& m;
    explicit ScopedMutex(pthread_mutex_t& mtx) : m(mtx) { pthread_mutex_lock(&m); }
    ~ScopedMutex() { pthread_mutex_unlock(&m); }
};

struct Df3Api {
    void* libHandle = nullptr;
    FnDf3Create create = nullptr;
    FnDf3GetFrameLength getFrameLength = nullptr;
    FnDf3SetAttenLim setAttenLim = nullptr;
    FnDf3SetPostFilterBeta setPostFilterBeta = nullptr;
    FnDf3ProcessFrame processFrame = nullptr;
    FnDf3Free free = nullptr;
    bool attempted = false;
};

pthread_mutex_t gApiMutex = PTHREAD_MUTEX_INITIALIZER;
Df3Api gDf3Api;

bool ensureApiLoaded() {
    ScopedMutex lock(gApiMutex);
    if (gDf3Api.attempted) {
        return gDf3Api.create != nullptr;
    }
    gDf3Api.attempted = true;

    dlerror();
    void* h = dlopen("libdf3_android.so", RTLD_NOW | RTLD_LOCAL);
    if (!h) {
        const char* err = dlerror();
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "dlopen(libdf3_android.so) failed: %s", err ? err : "unknown");
        return false;
    }

    auto create = reinterpret_cast<FnDf3Create>(dlsym(h, "df3_create"));
    auto getLen = reinterpret_cast<FnDf3GetFrameLength>(dlsym(h, "df3_get_frame_length"));
    auto setAtten = reinterpret_cast<FnDf3SetAttenLim>(dlsym(h, "df3_set_atten_lim"));
    auto setPf = reinterpret_cast<FnDf3SetPostFilterBeta>(dlsym(h, "df3_set_post_filter_beta"));
    auto proc = reinterpret_cast<FnDf3ProcessFrame>(dlsym(h, "df3_process_frame"));
    auto freeFn = reinterpret_cast<FnDf3Free>(dlsym(h, "df3_free"));

    if (!create || !getLen || !setAtten || !setPf || !proc || !freeFn) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Missing symbols in libdf3_android.so");
        dlclose(h);
        return false;
    }

    gDf3Api.libHandle = h;
    gDf3Api.create = create;
    gDf3Api.getFrameLength = getLen;
    gDf3Api.setAttenLim = setAtten;
    gDf3Api.setPostFilterBeta = setPf;
    gDf3Api.processFrame = proc;
    gDf3Api.free = freeFn;
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Loaded DeepFilterNet 3 native runtime (libdf3_android.so)");
    return true;
}

void designLowPass(AaBiquad& f, float sampleRate, float cutoffHz, float q) {
    if (cutoffHz <= 10.0f || cutoffHz >= sampleRate * 0.45f) {
        f.bypass = true;
        return;
    }
    const float w0 = 2.0f * kPi * cutoffHz / sampleRate;
    const float cosW0 = std::cos(w0);
    const float sinW0 = std::sin(w0);
    const float alpha = sinW0 / (2.0f * q);

    const float b0 = (1.0f - cosW0) * 0.5f;
    const float b1 = 1.0f - cosW0;
    const float b2 = (1.0f - cosW0) * 0.5f;
    const float a0 = 1.0f + alpha;
    const float a1 = -2.0f * cosW0;
    const float a2 = 1.0f - alpha;

    const float invA0 = 1.0f / a0;
    f.b0 = b0 * invA0;
    f.b1 = b1 * invA0;
    f.b2 = b2 * invA0;
    f.a1 = a1 * invA0;
    f.a2 = a2 * invA0;
    f.bypass = false;
}

void compactBuf(PodFloatBuf& buf, size_t& readPos) {
    if (readPos > 0 && readPos >= buf.size() / 2) {
        const size_t rem = buf.size() - readPos;
        if (rem > 0) {
            std::memmove(buf.data(), buf.data() + readPos, rem * sizeof(float));
        }
        buf.resize(rem);
        readPos = 0;
    }
}

} // namespace

DeepFilter3Processor::DeepFilter3Processor() {
    scratchDfOut_.resize(480, 0.0f);
}

DeepFilter3Processor::~DeepFilter3Processor() {
    releaseHandles();
    pthread_mutex_destroy(&mutex_);
}

bool DeepFilter3Processor::isLibraryAvailable() {
    return ensureApiLoaded();
}

void DeepFilter3Processor::configure(int32_t sampleRate, int32_t channels) {
    ScopedMutex lock(mutex_);
    sampleRate_ = std::clamp(sampleRate, 8000, 384000);
    channels_ = std::clamp(channels, 1, 2);
    updateAntiAliasFiltersLocked();
    resetAndPrimeLocked();
}

void DeepFilter3Processor::setParams(float attenLimDb, float postFilterBeta) {
    ScopedMutex lock(mutex_);
    attenLimDb_ = std::clamp(attenLimDb, 0.0f, 100.0f);
    postFilterBeta_ = std::clamp(postFilterBeta, 0.0f, 0.05f);
    paramsDirty_ = true;
}

void DeepFilter3Processor::requestReset() {
    ScopedMutex lock(mutex_);
    resetPending_ = true;
}

void DeepFilter3Processor::releaseHandles() {
    ScopedMutex lock(mutex_);
    if (state_.handle && gDf3Api.free) {
        gDf3Api.free(state_.handle);
        state_.handle = nullptr;
    }
    state_.resetFifosAndFilters();
}

void DeepFilter3Processor::updateAntiAliasFiltersLocked() {
    if (sampleRate_ > kDfSampleRate) {
        // 4th-order Butterworth anti-aliasing low-pass at 20.5 kHz for high-rate (88.2/96/172/192 kHz) capture
        const float sr = static_cast<float>(sampleRate_);
        designLowPass(state_.decimateLpf[0], sr, 20500.0f, kButterworthQ1);
        designLowPass(state_.decimateLpf[1], sr, 20500.0f, kButterworthQ2);
        designLowPass(state_.interpLpf[0], sr, 20500.0f, kButterworthQ1);
        designLowPass(state_.interpLpf[1], sr, 20500.0f, kButterworthQ2);
    } else if (sampleRate_ < kDfSampleRate) {
        // Gentle anti-imaging low-pass when running below 48 kHz (e.g. 16 kHz / 44.1 kHz)
        const float cutoff = std::min(20500.0f, static_cast<float>(sampleRate_) * 0.44f);
        const float dfSr = static_cast<float>(kDfSampleRate);
        designLowPass(state_.decimateLpf[0], dfSr, cutoff, kButterworthQ1);
        designLowPass(state_.decimateLpf[1], dfSr, cutoff, kButterworthQ2);
        designLowPass(state_.interpLpf[0], dfSr, cutoff, kButterworthQ1);
        designLowPass(state_.interpLpf[1], dfSr, cutoff, kButterworthQ2);
    } else {
        state_.decimateLpf[0].bypass = true;
        state_.decimateLpf[1].bypass = true;
        state_.interpLpf[0].bypass = true;
        state_.interpLpf[1].bypass = true;
    }
}

void DeepFilter3Processor::resetAndPrimeLocked() {
    state_.resetFifosAndFilters();
    resetPending_ = false;
    // Pre-prime output FIFO with exactly 1 DF3 hop (at sampleRate_) so avail >= frames holds on EVERY block!
    const size_t primeFrames = static_cast<size_t>(
        std::ceil(static_cast<double>(hopSize_) * static_cast<double>(sampleRate_) / static_cast<double>(kDfSampleRate))
    );
    state_.outRateFifo.resize(primeFrames, 0.0f);
}

bool DeepFilter3Processor::ensureHandleLocked() {
    if (loadFailed_) return false;
    if (!ensureApiLoaded()) {
        loadFailed_ = true;
        return false;
    }

    if (!state_.handle) {
        DF3Handle* h = gDf3Api.create(attenLimDb_, postFilterBeta_);
        if (!h) {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag, "df3_create failed");
            loadFailed_ = true;
            return false;
        }
        state_.handle = h;
        const int32_t hop = gDf3Api.getFrameLength(h);
        hopSize_ = (hop > 0 && hop <= 2048) ? hop : 480;
        scratchDfOut_.resize(static_cast<size_t>(hopSize_), 0.0f);
        __android_log_print(
            ANDROID_LOG_INFO,
            kLogTag,
            "Initialized DeepFilterNet 3 (hop=%d, sr=%d, atten=%.1f dB, pf=%.3f)",
            hopSize_, sampleRate_, attenLimDb_, postFilterBeta_
        );
        resetAndPrimeLocked();
    } else if (resetPending_) {
        resetAndPrimeLocked();
    }

    if (paramsDirty_) {
        paramsDirty_ = false;
        gDf3Api.setAttenLim(state_.handle, attenLimDb_);
        gDf3Api.setPostFilterBeta(state_.handle, postFilterBeta_);
    }
    return true;
}

void DeepFilter3Processor::pushResampledTo48k(const float* monoIn, int32_t inFrames, int32_t inRate) {
    compactBuf(state_.in48Fifo, state_.in48ReadPos);

    if (inRate == kDfSampleRate) {
        const size_t oldSz = state_.in48Fifo.size();
        state_.in48Fifo.resize(oldSz + static_cast<size_t>(inFrames));
        std::memcpy(state_.in48Fifo.data() + oldSz, monoIn, static_cast<size_t>(inFrames) * sizeof(float));
        return;
    }

    const float* src = monoIn;
    if (inRate > kDfSampleRate) {
        scratchLpfOut_.resize(static_cast<size_t>(inFrames));
        for (int32_t i = 0; i < inFrames; ++i) {
            float s = state_.decimateLpf[0].process(monoIn[i]);
            s = state_.decimateLpf[1].process(s);
            scratchLpfOut_[static_cast<size_t>(i)] = s;
        }
        src = scratchLpfOut_.data();
    }

    const double step = static_cast<double>(inRate) / static_cast<double>(kDfSampleRate);
    double pos = state_.inResamplePhase;
    const double lastIdx = static_cast<double>(inFrames - 1);

    // Handle cross-block interval [-1.0, 0.0) cleanly using prevInSample -> src[0]
    while (pos < 0.0) {
        const float frac = static_cast<float>(pos + 1.0);
        const float v0 = state_.hasPrevIn ? state_.prevInSample : src[0];
        const float v1 = src[0];
        state_.in48Fifo.push_back(v0 + frac * (v1 - v0));
        pos += step;
    }

    while (pos <= lastIdx) {
        const int32_t idx0 = static_cast<int32_t>(pos);
        if (idx0 >= inFrames - 1) {
            state_.in48Fifo.push_back(src[inFrames - 1]);
            pos += step;
            break;
        }
        const float frac = static_cast<float>(pos - static_cast<double>(idx0));
        const float v0 = src[idx0];
        const float v1 = src[idx0 + 1];
        state_.in48Fifo.push_back(v0 + frac * (v1 - v0));
        pos += step;
    }

    state_.prevInSample = src[inFrames - 1];
    state_.hasPrevIn = true;
    state_.inResamplePhase = pos - static_cast<double>(inFrames);
}

void DeepFilter3Processor::push48kToOutRate(const float* clean48, int32_t frames48, int32_t outRate) {
    compactBuf(state_.outRateFifo, state_.outRateReadPos);

    if (outRate == kDfSampleRate) {
        const size_t oldSz = state_.outRateFifo.size();
        state_.outRateFifo.resize(oldSz + static_cast<size_t>(frames48));
        std::memcpy(state_.outRateFifo.data() + oldSz, clean48, static_cast<size_t>(frames48) * sizeof(float));
        return;
    }

    const double step = static_cast<double>(kDfSampleRate) / static_cast<double>(outRate);
    double pos = state_.outResamplePhase;
    const double lastIdx = static_cast<double>(frames48 - 1);

    auto emitOut = [&](float sample) {
        if (outRate > kDfSampleRate) {
            sample = state_.interpLpf[0].process(sample);
            sample = state_.interpLpf[1].process(sample);
        }
        state_.outRateFifo.push_back(sample);
    };

    while (pos < 0.0) {
        const float frac = static_cast<float>(pos + 1.0);
        const float v0 = state_.hasPrevOut ? state_.prevOutSample : clean48[0];
        const float v1 = clean48[0];
        emitOut(v0 + frac * (v1 - v0));
        pos += step;
    }

    while (pos <= lastIdx) {
        const int32_t idx0 = static_cast<int32_t>(pos);
        if (idx0 >= frames48 - 1) {
            emitOut(clean48[frames48 - 1]);
            pos += step;
            break;
        }
        const float frac = static_cast<float>(pos - static_cast<double>(idx0));
        const float v0 = clean48[idx0];
        const float v1 = clean48[idx0 + 1];
        emitOut(v0 + frac * (v1 - v0));
        pos += step;
    }

    state_.prevOutSample = clean48[frames48 - 1];
    state_.hasPrevOut = true;
    state_.outResamplePhase = pos - static_cast<double>(frames48);
}

bool DeepFilter3Processor::processInPlace(
    float* interleaved,
    int32_t frames,
    int32_t channels,
    float& outSnrDb
) {
    if (!interleaved || frames <= 0 || channels < 1 || channels > 2) return false;

    ScopedMutex lock(mutex_);
    if (!ensureHandleLocked()) {
        return false;
    }

    scratchMonoIn_.resize(static_cast<size_t>(frames));

    // Centered single-stream input (50% less CPU + eliminates stereo mask swirl)
    if (channels == 1) {
        std::memcpy(scratchMonoIn_.data(), interleaved, static_cast<size_t>(frames) * sizeof(float));
    } else {
        for (int32_t f = 0; f < frames; ++f) {
            scratchMonoIn_[static_cast<size_t>(f)] = 0.5f * (interleaved[f * 2] + interleaved[f * 2 + 1]);
        }
    }

    const int32_t sr = sampleRate_;
    const size_t hop = static_cast<size_t>(hopSize_);
    float snrAccum = 0.0f;
    int snrCount = 0;

    pushResampledTo48k(scratchMonoIn_.data(), frames, sr);

    while (state_.in48Fifo.size() - state_.in48ReadPos >= hop) {
        const float* inFrame = state_.in48Fifo.data() + state_.in48ReadPos;
        const float snr = gDf3Api.processFrame(state_.handle, inFrame, scratchDfOut_.data());
        if (std::isfinite(snr)) {
            snrAccum += snr;
            snrCount++;
        }
        state_.in48ReadPos += hop;
        push48kToOutRate(scratchDfOut_.data(), hopSize_, sr);
    }

    const size_t avail = state_.outRateFifo.size() - state_.outRateReadPos;
    if (avail >= static_cast<size_t>(frames)) {
        const float* outSrc = state_.outRateFifo.data() + state_.outRateReadPos;
        if (channels == 1) {
            std::memcpy(interleaved, outSrc, static_cast<size_t>(frames) * sizeof(float));
        } else {
            for (int32_t f = 0; f < frames; ++f) {
                const float s = outSrc[f];
                interleaved[f * 2] = s;
                interleaved[f * 2 + 1] = s;
            }
        }
        state_.outRateReadPos += static_cast<size_t>(frames);
    } else {
        std::memset(interleaved, 0, static_cast<size_t>(frames * channels) * sizeof(float));
    }

    // Tight drift guard without ever discarding queued audio prematurely (40ms cap -> trim to 16ms)
    const size_t maxOut = static_cast<size_t>(sr / 25);
    if (state_.outRateFifo.size() - state_.outRateReadPos > maxOut) {
        state_.outRateReadPos = state_.outRateFifo.size() - static_cast<size_t>(sr / 60);
    }

    if (snrCount > 0) {
        lastSnrDb_ = snrAccum / static_cast<float>(snrCount);
    }
    outSnrDb = lastSnrDb_;
    return true;
}

int32_t DeepFilter3Processor::latencyFrames() const {
    return static_cast<int32_t>(
        std::ceil(static_cast<double>(hopSize_) * static_cast<double>(sampleRate_) / static_cast<double>(kDfSampleRate))
    );
}

} // namespace hiresmic
