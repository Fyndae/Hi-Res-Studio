#pragma once

#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <pthread.h>

namespace hiresmic {

struct DF3Handle;

/** Minimal POD float buffer requiring zero libc++ runtime symbols. */
class PodFloatBuf {
public:
    PodFloatBuf() = default;
    ~PodFloatBuf() { std::free(ptr_); }

    PodFloatBuf(const PodFloatBuf&) = delete;
    PodFloatBuf& operator=(const PodFloatBuf&) = delete;

    float* data() { return ptr_; }
    const float* data() const { return ptr_; }
    size_t size() const { return size_; }

    void clear() { size_ = 0; }

    void reserve(size_t needed) {
        if (needed <= cap_) return;
        size_t newCap = cap_ ? cap_ * 2 : 512;
        while (newCap < needed) newCap *= 2;
        void* next = std::realloc(ptr_, newCap * sizeof(float));
        if (next) {
            ptr_ = static_cast<float*>(next);
            cap_ = newCap;
        }
    }

    void resize(size_t n, float val = 0.0f) {
        if (n > cap_) reserve(n);
        if (n > size_ && ptr_) {
            if (val == 0.0f) {
                std::memset(ptr_ + size_, 0, (n - size_) * sizeof(float));
            } else {
                for (size_t i = size_; i < n; ++i) ptr_[i] = val;
            }
        }
        if (n <= cap_) size_ = n;
    }

    void push_back(float v) {
        if (size_ + 1 > cap_) reserve(size_ + 1);
        if (ptr_ && size_ < cap_) {
            ptr_[size_++] = v;
        }
    }

    float& operator[](size_t i) { return ptr_[i]; }
    const float& operator[](size_t i) const { return ptr_[i]; }

private:
    float* ptr_ = nullptr;
    size_t size_ = 0;
    size_t cap_ = 0;
};

/** 2nd-order Direct Form II Transposed low-pass biquad for anti-aliasing. */
struct AaBiquad {
    float b0 = 1.0f, b1 = 0.0f, b2 = 0.0f;
    float a1 = 0.0f, a2 = 0.0f;
    float z1 = 0.0f, z2 = 0.0f;
    bool bypass = true;

    void reset() { z1 = z2 = 0.0f; }

    inline float process(float x) {
        if (bypass) return x;
        const float y = b0 * x + z1;
        z1 = b1 * x - a1 * y + z2;
        z2 = b2 * x - a2 * y;
        return y;
    }
};

/**
 * Optimized DeepFilterNet 3 runtime loader & streaming wrapper (libdf3_android.so).
 *  - Zero-dropout pre-primed output FIFO (constant ~10 ms latency at all rates)
 *  - 4th-order Butterworth anti-aliasing LPF (>48 kHz downsampling & upsampling)
 *  - Boundary-continuous phase interpolation (zero end-of-block clicks)
 *  - Centered vocal DF3 processing (1 neural net instance even in Stereo -> 50% less CPU & zero phase swirl)
 */
class DeepFilter3Processor {
public:
    DeepFilter3Processor();
    ~DeepFilter3Processor();

    static bool isLibraryAvailable();

    void configure(int32_t sampleRate, int32_t channels);
    void setParams(float attenLimDb, float postFilterBeta);
    void requestReset();

    // Processes interleaved float audio in-place. Returns true if DF3 processed the block.
    bool processInPlace(float* interleaved, int32_t frames, int32_t channels, float& outSnrDb);

    int32_t latencyFrames() const;

    void releaseHandles();

private:
    struct StreamState {
        DF3Handle* handle = nullptr;
        PodFloatBuf in48Fifo;
        size_t in48ReadPos = 0;
        PodFloatBuf outRateFifo;
        size_t outRateReadPos = 0;
        double inResamplePhase = 0.0;
        double outResamplePhase = 0.0;
        float prevInSample = 0.0f;
        float prevOutSample = 0.0f;
        bool hasPrevIn = false;
        bool hasPrevOut = false;

        AaBiquad decimateLpf[2];
        AaBiquad interpLpf[2];

        void resetFifosAndFilters() {
            in48Fifo.clear();
            in48ReadPos = 0;
            outRateFifo.clear();
            outRateReadPos = 0;
            inResamplePhase = 0.0;
            outResamplePhase = 0.0;
            prevInSample = 0.0f;
            prevOutSample = 0.0f;
            hasPrevIn = false;
            hasPrevOut = false;
            decimateLpf[0].reset();
            decimateLpf[1].reset();
            interpLpf[0].reset();
            interpLpf[1].reset();
        }
    };

    bool ensureHandleLocked();
    void updateAntiAliasFiltersLocked();
    void resetAndPrimeLocked();
    void pushResampledTo48k(const float* monoIn, int32_t inFrames, int32_t inRate);
    void push48kToOutRate(const float* clean48, int32_t frames48, int32_t outRate);

    pthread_mutex_t mutex_ = PTHREAD_MUTEX_INITIALIZER;
    int32_t sampleRate_ = 48000;
    int32_t channels_ = 1;
    int32_t hopSize_ = 480;
    float attenLimDb_ = 35.0f;
    float postFilterBeta_ = 0.015f;
    float lastSnrDb_ = 0.0f;
    bool paramsDirty_ = false;
    bool resetPending_ = true;
    bool loadFailed_ = false;

    StreamState state_;
    PodFloatBuf scratchMonoIn_;
    PodFloatBuf scratchLpfOut_;
    PodFloatBuf scratchDfOut_;
};

} // namespace hiresmic
