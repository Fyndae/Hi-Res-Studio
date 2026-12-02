#pragma once

#include "df3_bridge.h"

#include <atomic>
#include <cstdint>

namespace hiresmic {

enum class NoiseMode : int32_t {
    OFF = 0,
    MANUAL_GATE = 1,
    DEEPFILTER3_AI = 2,
    SINGING_VOCAL = 3
};

struct MeterResult {
    float peakLeft = 0.0f;
    float peakRight = 0.0f;
    float rmsLeft = 0.0f;
    float rmsRight = 0.0f;
    float clipped = 0.0f;
    float gateReductionDb = 0.0f; // 0 dB = gate open, negative dB = suppressing noise
    float aiSnrDb = 0.0f;         // Estimated local SNR (dB) reported by DeepFilterNet 3
    float compGrDb = 0.0f;        // Compressor gain reduction (0 dB or negative dB)
};

/**
 * BandLab-grade real-time C++20 studio vocal DSP processor:
 *   [Pre-Gain + DC-Block / 80 Hz HPF]
 *   -> [Singing Safe Adaptive Expander OR DeepFilterNet 3 AI (w/ phase-aligned Dry/Wet Mix) OR Gate]
 *   -> Audio Frequency Range (4th-order Butterworth Band-Pass)
 *   -> 7-Band Parametric EQ (60, 160, 400, 1k, 3k, 6k, 12k Hz)
 *   -> Vocal De-Esser (sidechain bandpass detector + dynamic HF cut)
 *   -> Pro Studio Compressor (Threshold, Ratio, Attack, Release, Makeup, GR telemetry)
 *   -> Analog Tube Warmth / Exciter (asymmetric saturation + tone + mix)
 *   -> Vocal Doubler / Stereo Chorus (quadrature LFO pitch/time modulation)
 *   -> Studio Delay / Echo (Stereo / Ping-Pong / Slapback + feedback tone filter)
 *   -> Studio Reverb w/ Pre-Delay (0..120ms + 4 combs + 2 all-pass per channel)
 *   -> Stereo Width (Mid/Side) -> Master Soft Limiter -> Peak/RMS Metering
 */
class DspEngine {
public:
    static constexpr int kNumEqBands = 7;

    DspEngine();

    static bool isDeepFilterAvailable();

    void configure(int32_t sampleRate, int32_t channels, float gainDb, bool softClipEnabled);
    void setGainDb(float gainDb);
    void setSoftClip(bool enabled);
    void setMuted(bool muted);

    void setEqEnabled(bool enabled);
    void setEqBands(float b0, float b1, float b2, float b3, float b4);
    void setEqBands7(float b0, float b1, float b2, float b3, float b4, float b5, float b6);

    void setFreqRange(bool enabled, float lowHz, float highHz);
    void setReverb(bool enabled, float roomSize, float wet, float damping);
    void setReverbEx(bool enabled, float roomSize, float wet, float damping, float preDelayMs);
    void setDynamics(bool softClipEnabled, float limiterCeilingDb, bool compEnabled, float compAmount);
    void setCompressorPro(bool enabled, float thresholdDb, float ratio, float attackMs, float releaseMs, float makeupDb);

    void setDeEsser(bool enabled, float freqHz, float thresholdDb, float amount);
    void setWarmth(bool enabled, float drive, float tone, float mix);
    void setChorus(bool enabled, float rateHz, float depth, float mix);
    void setDelay(bool enabled, int32_t mode, float timeMs, float feedback, float toneHz, float mix);
    void setStereoWidth(float width);

    void setNoiseSuppression(bool enabled, float strength, float thresholdDb, bool highPassEnabled);
    void setNoiseConfig(
        int32_t mode,
        float manualStrength,
        float manualThresholdDb,
        float aiAttenLimDb,
        float aiPostFilterBeta,
        bool highPassEnabled,
        float aiWetMix = 1.0f
    );

    // In-place processing for interleaved PCM16 (samples = frames * channels).
    MeterResult processPcm16(int16_t* samples, int32_t sampleCount, bool applyPreGain = true);

    // In-place processing for interleaved 32-bit float PCM (samples = frames * channels).
    MeterResult processPcmFloat(float* samples, int32_t sampleCount, bool applyPreGain = true);

    static int32_t resampleFloat(
        const float* inSamples,
        int32_t inFrames,
        int32_t inChannels,
        int32_t inRate,
        float* outSamples,
        int32_t maxOutFrames,
        int32_t outChannels,
        int32_t outRate,
        double* phaseState
    );

    static int32_t resamplePcm16(
        const int16_t* inSamples,
        int32_t inFrames,
        int32_t inChannels,
        int32_t inRate,
        int16_t* outSamples,
        int32_t maxOutFrames,
        int32_t outChannels,
        int32_t outRate,
        double* phaseState
    );

private:
    struct Biquad {
        float b0 = 1.0f, b1 = 0.0f, b2 = 0.0f;
        float a1 = 0.0f, a2 = 0.0f;
        float z1[2] = {0.0f, 0.0f};
        float z2[2] = {0.0f, 0.0f};
        bool bypass = true;

        void resetState() {
            z1[0] = z1[1] = 0.0f;
            z2[0] = z2[1] = 0.0f;
        }

        inline float process(float x, int ch) {
            if (bypass) return x;
            const float y = b0 * x + z1[ch];
            float nz1 = b1 * x - a1 * y + z2[ch];
            float nz2 = b2 * x - a2 * y;
            z1[ch] = (nz1 > -1e-20f && nz1 < 1e-20f) ? 0.0f : nz1;
            z2[ch] = (nz2 > -1e-20f && nz2 < 1e-20f) ? 0.0f : nz2;
            return y;
        }
    };

    struct VocalDeEsser {
        Biquad scBandpass;
        float lpState[2] = {0.0f, 0.0f};
        float env = 0.0f;
        float xoverCoeff = 0.5f;

        void reset() {
            scBandpass.resetState();
            lpState[0] = lpState[1] = 0.0f;
            env = 0.0f;
        }

        void configure(int32_t sampleRate, float freqHz);
        void process(float* buf, int32_t frames, int32_t ch, int32_t sampleRate, float thresholdDb, float amount);
    };

    struct AnalogWarmth {
        float lpState[2] = {0.0f, 0.0f};

        void reset() { lpState[0] = lpState[1] = 0.0f; }
        void process(float* buf, int32_t frames, int32_t ch, int32_t sampleRate, float drive, float tone, float mix);
    };

    struct StereoChorus {
        static constexpr int32_t kMaxDelayMs = 45;
        PodFloatBuf buffer_;
        int32_t len_ = 0;
        int32_t writeIdx_ = 0;
        double lfoPhase_ = 0.0;
        bool configured_ = false;

        void configure(int32_t sampleRate);
        void reset();
        void process(float* buf, int32_t frames, int32_t ch, int32_t sampleRate, float rateHz, float depth, float mix);
    };

    struct StudioDelay {
        static constexpr int32_t kMaxDelayMs = 1050;
        PodFloatBuf buffer_;
        int32_t len_ = 0;
        int32_t writeIdx_ = 0;
        float currentDelaySamples_ = 0.0f;
        float lpState_[2] = {0.0f, 0.0f};
        bool configured_ = false;

        void configure(int32_t sampleRate);
        void reset();
        void process(float* buf, int32_t frames, int32_t ch, int32_t sampleRate,
                     int32_t mode, float timeMs, float feedback, float toneHz, float mix);
    };

    struct StudioReverb {
        static constexpr int kNumCombs = 4;
        static constexpr int kNumAllpass = 2;
        static constexpr int kMaxCh = 2;
        static constexpr int32_t kMaxPreDelayMs = 130;

        PodFloatBuf preDelayBuf_;
        int32_t preDelayLen_ = 0;
        int32_t preDelayWriteIdx_ = 0;
        float smoothedPreDelaySamples_ = 0.0f;

        PodFloatBuf buffer_;
        int32_t combOffset_[kMaxCh][kNumCombs]{};
        int32_t combLen_[kMaxCh][kNumCombs]{};
        int32_t combIdx_[kMaxCh][kNumCombs]{};
        float combLp_[kMaxCh][kNumCombs]{};

        int32_t apOffset_[kMaxCh][kNumAllpass]{};
        int32_t apLen_[kMaxCh][kNumAllpass]{};
        int32_t apIdx_[kMaxCh][kNumAllpass]{};
        int32_t lastSampleRate_ = 48000;
        bool configured_ = false;

        void configure(int32_t sampleRate);
        void reset();
        void process(float* buf, int32_t frames, int32_t ch, float roomSize, float wet, float damping, float preDelayMs);
    };

    static float dbToLinear(float db);
    static float linearToDb(float lin);
    static float applySoftLimiter(float x, float ceilingLin, bool& didClip);
    static float softPreClampDf3(float x);
    static void designHighPass(Biquad& f, float sampleRate, float freqHz, float q);
    static void designLowPass(Biquad& f, float sampleRate, float freqHz, float q);
    static void designBandPass(Biquad& f, float sampleRate, float freqHz, float q);
    static void designLowShelf(Biquad& f, float sampleRate, float freqHz, float gainDb);
    static void designHighShelf(Biquad& f, float sampleRate, float freqHz, float gainDb);
    static void designPeaking(Biquad& f, float sampleRate, float freqHz, float q, float gainDb);

    void updateFiltersIfDirty();
    float computeNoiseGateGain(float blockRmsLinear, int32_t frames, int32_t sampleRate, float& outReductionDb);
    float computeSingingExpanderGain(float blockRmsLinear, int32_t frames, int32_t sampleRate, float& outReductionDb);
    float computeComfortExpanderGain(float blockRmsLinear, int32_t frames, int32_t sampleRate);
    float computeProCompGain(float* buf, int32_t frames, int32_t ch, int32_t sampleRate, float& outGrDb);
    void processFloatBlockInternal(float* buf, int32_t frames, int32_t ch, bool applyPreGain, MeterResult& meter);

    std::atomic<int32_t> sampleRate_{48000};
    std::atomic<int32_t> channels_{2};
    std::atomic<float> targetGainLinear_{1.0f};
    std::atomic<bool> softClipEnabled_{true};
    std::atomic<float> limiterCeilingDb_{-1.0f};
    std::atomic<bool> muted_{false};

    // Pro Compressor atomic parameters
    std::atomic<bool> voiceCompEnabled_{false};
    std::atomic<float> compThresholdDb_{-18.0f};
    std::atomic<float> compRatio_{4.0f};
    std::atomic<float> compAttackMs_{8.0f};
    std::atomic<float> compReleaseMs_{120.0f};
    std::atomic<float> compMakeupDb_{3.0f};

    // 7-Band EQ atomic parameters
    std::atomic<bool> eqEnabled_{false};
    std::atomic<float> eqBandsDb_[kNumEqBands];

    // Vocal De-Esser atomic parameters
    std::atomic<bool> deEsserEnabled_{false};
    std::atomic<float> deEsserFreqHz_{6500.0f};
    std::atomic<float> deEsserThresholdDb_{-22.0f};
    std::atomic<float> deEsserAmount_{0.55f};
    std::atomic<bool> deEsserDirty_{true};

    // Analog Warmth / Exciter
    std::atomic<bool> warmthEnabled_{false};
    std::atomic<float> warmthDrive_{0.35f};
    std::atomic<float> warmthTone_{0.55f};
    std::atomic<float> warmthMix_{0.50f};

    // Vocal Doubler / Stereo Chorus
    std::atomic<bool> chorusEnabled_{false};
    std::atomic<float> chorusRateHz_{0.85f};
    std::atomic<float> chorusDepth_{0.40f};
    std::atomic<float> chorusMix_{0.28f};
    std::atomic<bool> chorusResetRequested_{false};

    // Studio Delay / Echo
    std::atomic<bool> delayEnabled_{false};
    std::atomic<int32_t> delayMode_{0};
    std::atomic<float> delayTimeMs_{240.0f};
    std::atomic<float> delayFeedback_{0.32f};
    std::atomic<float> delayToneHz_{4500.0f};
    std::atomic<float> delayMix_{0.22f};
    std::atomic<bool> delayResetRequested_{false};

    // Stereo Width
    std::atomic<float> stereoWidth_{1.0f};

    // Audio frequency range filter (4th-order Butterworth HPF + LPF)
    std::atomic<bool> freqFilterEnabled_{false};
    std::atomic<float> freqLowHz_{100.0f};
    std::atomic<float> freqHighHz_{8000.0f};
    std::atomic<bool> freqResetRequested_{false};

    // Studio reverb atomic parameters
    std::atomic<bool> reverbEnabled_{false};
    std::atomic<float> reverbRoomSize_{0.45f};
    std::atomic<float> reverbWet_{0.24f};
    std::atomic<float> reverbDamping_{0.45f};
    std::atomic<float> reverbPreDelayMs_{20.0f};
    std::atomic<bool> reverbResetRequested_{false};

    std::atomic<bool> filtersDirty_{true};

    // Noise Suppression atomic parameters (Manual Gate / DeepFilterNet 3 AI / Singing Safe Expander)
    std::atomic<int32_t> noiseMode_{static_cast<int32_t>(NoiseMode::OFF)};
    std::atomic<bool> nsEnabled_{false};
    std::atomic<float> nsStrength_{0.65f};
    std::atomic<float> nsThresholdDb_{-45.0f};
    std::atomic<float> aiAttenLimDb_{35.0f};
    std::atomic<float> aiPostFilterBeta_{0.015f};
    std::atomic<float> aiWetMix_{1.0f};
    std::atomic<bool> hpfEnabled_{false};

    // Audio-thread-owned DSP states
    float currentGainLinear_ = 1.0f;
    float smoothingCoeff_ = 0.005f;
    float currentGateGain_ = 1.0f;
    float gateHoldRemainingSec_ = 0.0f;
    float currentSingGain_ = 1.0f;
    float singHoldRemainingSec_ = 0.0f;
    float singDeHissLp_[2] = {0.0f, 0.0f};
    float currentExpGain_ = 1.0f;
    float expHoldRemainingSec_ = 0.0f;
    float compEnv_ = 0.0f;
    float currentCompGrDb_ = 0.0f;

    Biquad dcBlockFilter_;
    Biquad hpfFilter_;
    Biquad freqHpf1_;
    Biquad freqHpf2_;
    Biquad freqLpf1_;
    Biquad freqLpf2_;
    Biquad eqFilters_[kNumEqBands];
    VocalDeEsser deEsser_;
    AnalogWarmth warmth_;
    StereoChorus chorus_;
    StudioDelay delay_;
    StudioReverb reverb_;
    DeepFilter3Processor df3_;
    PodFloatBuf df3DryDelay_;
    int32_t df3DryWritePos_ = 0;
    int32_t df3DryDelayCapFrames_ = 0;
    PodFloatBuf workFloat_;
};

} // namespace hiresmic
