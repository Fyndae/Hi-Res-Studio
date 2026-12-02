#include "dsp_engine.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace hiresmic {

namespace {
constexpr float kPcm16ToFloat = 1.0f / 32768.0f;
constexpr float kFloatToPcm16 = 32767.0f;
constexpr float kDf3PreKnee = 0.90f;
constexpr float kDf3PreHeadroom = 0.06f; // soft-caps DF3 input cleanly at 0.96f
constexpr float kPi = 3.14159265358979323846f;
constexpr float kTwoPi = 6.28318530717958647692f;
// 4th-order Butterworth stage Q values
constexpr float kBw4Q1 = 0.5411961f;
constexpr float kBw4Q2 = 1.3065630f;
// 7-Band BandLab Studio EQ center frequencies
constexpr float kEqFreqs[DspEngine::kNumEqBands] = {
    60.0f, 160.0f, 400.0f, 1000.0f, 3000.0f, 6000.0f, 12000.0f
};

inline float readChannelFloat(const float* buf, int32_t frame, int32_t inChannels, int32_t targetCh) {
    if (inChannels == 1) return buf[frame];
    if (targetCh < inChannels) return buf[frame * inChannels + targetCh];
    return buf[frame * inChannels];
}

inline float readChannelPcm16(const int16_t* buf, int32_t frame, int32_t inChannels, int32_t targetCh) {
    if (inChannels == 1) return static_cast<float>(buf[frame]) * kPcm16ToFloat;
    if (targetCh < inChannels) return static_cast<float>(buf[frame * inChannels + targetCh]) * kPcm16ToFloat;
    return static_cast<float>(buf[frame * inChannels]) * kPcm16ToFloat;
}
} // namespace

// ---- VocalDeEsser ----

void DspEngine::VocalDeEsser::configure(int32_t sampleRate, float freqHz) {
    const float sr = static_cast<float>(std::clamp(sampleRate, 8000, 384000));
    const float f = std::clamp(freqHz, 3500.0f, std::min(11000.0f, sr * 0.42f));
    designBandPass(scBandpass, sr, f, 2.0f);
    // 1-pole crossover at 0.68 * f so high-band cut isolates sibilance without thinning vocal mids
    const float xoverHz = std::clamp(f * 0.68f, 2200.0f, sr * 0.40f);
    xoverCoeff = 1.0f - std::exp(-kTwoPi * xoverHz / sr);
}

void DspEngine::VocalDeEsser::process(
    float* buf, int32_t frames, int32_t ch, int32_t sampleRate, float thresholdDb, float amount
) {
    if (!buf || frames <= 0 || amount <= 0.005f) return;
    const float sr = static_cast<float>(std::max<int32_t>(8000, sampleRate));
    const float threshLin = dbToLinear(std::clamp(thresholdDb, -45.0f, -5.0f));
    const float atkCoeff = 1.0f - std::exp(-1.0f / (sr * 0.0012f)); // ~1.2 ms
    const float relCoeff = 1.0f - std::exp(-1.0f / (sr * 0.035f));  // ~35 ms
    const float amt = std::clamp(amount, 0.0f, 1.0f);
    const float minHfGain = dbToLinear(-15.0f * amt);
    const float xc = xoverCoeff;

    if (ch == 2) {
        for (int32_t f = 0; f < frames; ++f) {
            const int32_t idx = f * 2;
            const float l = buf[idx];
            const float r = buf[idx + 1];
            const float mono = 0.5f * (l + r);
            const float sc = std::fabs(scBandpass.process(mono, 0));
            const float c = (sc > env) ? atkCoeff : relCoeff;
            env += c * (sc - env);

            float hfGain = 1.0f;
            if (env > threshLin) {
                const float ratioOver = std::clamp((env - threshLin) / (threshLin * 2.5f + 1e-6f), 0.0f, 1.0f);
                hfGain = 1.0f - ratioOver * (1.0f - minHfGain);
            }

            const float lpL = lpState[0] + xc * (l - lpState[0]);
            const float lpR = lpState[1] + xc * (r - lpState[1]);
            lpState[0] = (lpL > -1e-20f && lpL < 1e-20f) ? 0.0f : lpL;
            lpState[1] = (lpR > -1e-20f && lpR < 1e-20f) ? 0.0f : lpR;

            buf[idx] = lpL + (l - lpL) * hfGain;
            buf[idx + 1] = lpR + (r - lpR) * hfGain;
        }
    } else {
        for (int32_t f = 0; f < frames; ++f) {
            const float x = buf[f];
            const float sc = std::fabs(scBandpass.process(x, 0));
            const float c = (sc > env) ? atkCoeff : relCoeff;
            env += c * (sc - env);

            float hfGain = 1.0f;
            if (env > threshLin) {
                const float ratioOver = std::clamp((env - threshLin) / (threshLin * 2.5f + 1e-6f), 0.0f, 1.0f);
                hfGain = 1.0f - ratioOver * (1.0f - minHfGain);
            }

            const float lp = lpState[0] + xc * (x - lpState[0]);
            lpState[0] = (lp > -1e-20f && lp < 1e-20f) ? 0.0f : lp;
            buf[f] = lp + (x - lp) * hfGain;
        }
    }
}

// ---- AnalogWarmth ----

void DspEngine::AnalogWarmth::process(
    float* buf, int32_t frames, int32_t ch, int32_t sampleRate, float drive, float tone, float mix
) {
    if (!buf || frames <= 0 || mix <= 0.002f) return;
    const float drv = std::clamp(drive, 0.0f, 1.0f);
    const float pre = 1.0f + drv * 3.8f;
    const float bias = 0.08f * drv;
    const float biasTanh = std::tanh(bias);
    const float invNorm = 1.0f / std::max(0.5f, std::tanh(pre));
    const float w = std::clamp(mix, 0.0f, 1.0f);
    const float dry = 1.0f - w;

    // Tone tilts between warm 3.5 kHz rolloff (0) and crisp exciter brilliance (1)
    const float sr = static_cast<float>(std::max<int32_t>(8000, sampleRate));
    const float toneHz = 3500.0f + std::clamp(tone, 0.0f, 1.0f) * 10500.0f;
    const float tc = 1.0f - std::exp(-kTwoPi * std::min(toneHz, sr * 0.42f) / sr);
    const float airBoost = std::max(0.0f, tone - 0.5f) * 0.55f;

    if (ch == 2) {
        for (int32_t f = 0; f < frames; ++f) {
            const int32_t idx = f * 2;
            const float xL = buf[idx];
            const float xR = buf[idx + 1];

            float satL = (std::tanh(xL * pre + bias) - biasTanh) * invNorm;
            float satR = (std::tanh(xR * pre + bias) - biasTanh) * invNorm;

            const float lpL = lpState[0] + tc * (satL - lpState[0]);
            const float lpR = lpState[1] + tc * (satR - lpState[1]);
            lpState[0] = (lpL > -1e-20f && lpL < 1e-20f) ? 0.0f : lpL;
            lpState[1] = (lpR > -1e-20f && lpR < 1e-20f) ? 0.0f : lpR;

            satL = lpL + (satL - lpL) * (0.4f + airBoost);
            satR = lpR + (satR - lpR) * (0.4f + airBoost);

            buf[idx] = xL * dry + satL * w;
            buf[idx + 1] = xR * dry + satR * w;
        }
    } else {
        for (int32_t f = 0; f < frames; ++f) {
            const float x = buf[f];
            float sat = (std::tanh(x * pre + bias) - biasTanh) * invNorm;
            const float lp = lpState[0] + tc * (sat - lpState[0]);
            lpState[0] = (lp > -1e-20f && lp < 1e-20f) ? 0.0f : lp;
            sat = lp + (sat - lp) * (0.4f + airBoost);
            buf[f] = x * dry + sat * w;
        }
    }
}

// ---- StereoChorus (Vocal Doubler) ----

void DspEngine::StereoChorus::configure(int32_t sampleRate) {
    const int32_t sr = std::clamp(sampleRate, 8000, 384000);
    len_ = std::max<int32_t>(512, (sr * kMaxDelayMs) / 1000 + 8);
    buffer_.resize(static_cast<size_t>(len_) * 2, 0.0f);
    std::memset(buffer_.data(), 0, static_cast<size_t>(len_) * 2 * sizeof(float));
    writeIdx_ = 0;
    lfoPhase_ = 0.0;
    configured_ = true;
}

void DspEngine::StereoChorus::reset() {
    if (!configured_ || !buffer_.data()) return;
    std::memset(buffer_.data(), 0, buffer_.size() * sizeof(float));
    writeIdx_ = 0;
    lfoPhase_ = 0.0;
}

void DspEngine::StereoChorus::process(
    float* buf, int32_t frames, int32_t ch, int32_t sampleRate, float rateHz, float depth, float mix
) {
    if (!configured_ || !buffer_.data() || len_ <= 16 || frames <= 0 || mix <= 0.002f) return;

    const float sr = static_cast<float>(std::max<int32_t>(8000, sampleRate));
    const double phaseInc = static_cast<double>(std::clamp(rateHz, 0.1f, 5.0f)) * kTwoPi / static_cast<double>(sr);
    const float dep = std::clamp(depth, 0.0f, 1.0f);
    const float baseSamples = sr * 0.009f; // 9 ms center delay for rich vocal double
    const float modSamples = sr * (0.007f * dep);
    const float w = std::clamp(mix, 0.0f, 0.85f);
    const float dry = 1.0f - 0.35f * w;
    float* data = buffer_.data();
    const int32_t len = len_;

    for (int32_t f = 0; f < frames; ++f) {
        const float xL = (ch == 1) ? buf[f] : buf[f * 2];
        const float xR = (ch == 1) ? xL : buf[f * 2 + 1];

        data[writeIdx_ * 2] = xL;
        data[writeIdx_ * 2 + 1] = xR;

        const float lfoL = static_cast<float>(std::sin(lfoPhase_));
        const float lfoR = static_cast<float>(std::cos(lfoPhase_)); // 90 deg stereo spread

        auto readTap = [&](int channelIdx, float delaySmp) -> float {
            const float d = std::clamp(delaySmp, 1.0f, static_cast<float>(len - 2));
            float pos = static_cast<float>(writeIdx_) - d;
            while (pos < 0.0f) pos += static_cast<float>(len);
            const int32_t i0 = static_cast<int32_t>(pos) % len;
            const int32_t i1 = (i0 + 1) % len;
            const float frac = pos - std::floor(pos);
            const float v0 = data[i0 * 2 + channelIdx];
            const float v1 = data[i1 * 2 + channelIdx];
            return v0 + frac * (v1 - v0);
        };

        const float tapL = readTap(0, baseSamples + modSamples * lfoL);
        if (ch == 2) {
            const float tapR = readTap(1, baseSamples + modSamples * lfoR);
            buf[f * 2] = xL * dry + tapL * w;
            buf[f * 2 + 1] = xR * dry + tapR * w;
        } else {
            const float tapR = readTap(1, baseSamples + modSamples * lfoR);
            buf[f] = xL * dry + 0.5f * (tapL + tapR) * w;
        }

        if (++writeIdx_ >= len) writeIdx_ = 0;
        lfoPhase_ += phaseInc;
        if (lfoPhase_ >= kTwoPi) lfoPhase_ -= kTwoPi;
    }
}

// ---- StudioDelay (Stereo / Ping-Pong / Slapback) ----

void DspEngine::StudioDelay::configure(int32_t sampleRate) {
    const int32_t sr = std::clamp(sampleRate, 8000, 384000);
    len_ = std::max<int32_t>(1024, (sr * kMaxDelayMs) / 1000 + 8);
    buffer_.resize(static_cast<size_t>(len_) * 2, 0.0f);
    std::memset(buffer_.data(), 0, static_cast<size_t>(len_) * 2 * sizeof(float));
    writeIdx_ = 0;
    currentDelaySamples_ = static_cast<float>(sr) * 0.240f;
    lpState_[0] = lpState_[1] = 0.0f;
    configured_ = true;
}

void DspEngine::StudioDelay::reset() {
    if (!configured_ || !buffer_.data()) return;
    std::memset(buffer_.data(), 0, buffer_.size() * sizeof(float));
    writeIdx_ = 0;
    lpState_[0] = lpState_[1] = 0.0f;
}

void DspEngine::StudioDelay::process(
    float* buf, int32_t frames, int32_t ch, int32_t sampleRate,
    int32_t mode, float timeMs, float feedback, float toneHz, float mix
) {
    if (!configured_ || !buffer_.data() || len_ <= 16 || frames <= 0 || mix <= 0.002f) return;

    const float sr = static_cast<float>(std::max<int32_t>(8000, sampleRate));
    const float clampedMs = std::clamp(timeMs, 15.0f, 1000.0f);
    const float targetDelay = std::clamp(clampedMs * 0.001f * sr, 4.0f, static_cast<float>(len_ - 4));
    const float delaySmooth = 1.0f - std::exp(-1.0f / (sr * 0.025f));
    const float fbMax = (mode == 2) ? 0.25f : 0.82f;
    const float fb = std::clamp(feedback, 0.0f, fbMax);
    const float lpAlpha = 1.0f - std::exp(-kTwoPi * std::clamp(toneHz, 800.0f, std::min(16000.0f, sr * 0.42f)) / sr);
    const float w = std::clamp(mix, 0.0f, 0.85f);
    float* data = buffer_.data();
    const int32_t len = len_;

    for (int32_t f = 0; f < frames; ++f) {
        currentDelaySamples_ += delaySmooth * (targetDelay - currentDelaySamples_);
        const float d = currentDelaySamples_;

        float readPos = static_cast<float>(writeIdx_) - d;
        while (readPos < 0.0f) readPos += static_cast<float>(len);
        const int32_t i0 = static_cast<int32_t>(readPos) % len;
        const int32_t i1 = (i0 + 1) % len;
        const float frac = readPos - std::floor(readPos);

        const float dL = data[i0 * 2] + frac * (data[i1 * 2] - data[i0 * 2]);
        const float dR = data[i0 * 2 + 1] + frac * (data[i1 * 2 + 1] - data[i0 * 2 + 1]);

        lpState_[0] += lpAlpha * (dL - lpState_[0]);
        lpState_[1] += lpAlpha * (dR - lpState_[1]);
        if (lpState_[0] > -1e-20f && lpState_[0] < 1e-20f) lpState_[0] = 0.0f;
        if (lpState_[1] > -1e-20f && lpState_[1] < 1e-20f) lpState_[1] = 0.0f;

        const float filtL = lpState_[0];
        const float filtR = lpState_[1];

        const float inL = (ch == 1) ? buf[f] : buf[f * 2];
        const float inR = (ch == 1) ? inL : buf[f * 2 + 1];

        if (mode == 1) { // Ping-Pong
            const float monoIn = 0.5f * (inL + inR);
            data[writeIdx_ * 2] = std::clamp(monoIn + filtR * fb, -3.5f, 3.5f);
            data[writeIdx_ * 2 + 1] = std::clamp(filtL * fb, -3.5f, 3.5f);
        } else { // Stereo or Slapback
            data[writeIdx_ * 2] = std::clamp(inL + filtL * fb, -3.5f, 3.5f);
            data[writeIdx_ * 2 + 1] = std::clamp(inR + filtR * fb, -3.5f, 3.5f);
        }

        if (ch == 2) {
            buf[f * 2] = inL + filtL * w;
            buf[f * 2 + 1] = inR + filtR * w;
        } else {
            buf[f] = inL + 0.5f * (filtL + filtR) * w;
        }

        if (++writeIdx_ >= len) writeIdx_ = 0;
    }
}

// ---- StudioReverb (with Pre-Delay) ----

void DspEngine::StudioReverb::configure(int32_t sampleRate) {
    static constexpr int32_t kCombBase[kNumCombs] = { 1116, 1188, 1277, 1356 };
    static constexpr int32_t kApBase[kNumAllpass] = { 556, 441 };
    const int32_t sr = std::clamp(sampleRate, 8000, 384000);
    lastSampleRate_ = sr;
    const float scale = static_cast<float>(sr) / 44100.0f;

    preDelayLen_ = std::max<int32_t>(128, (sr * kMaxPreDelayMs) / 1000 + 8);
    preDelayBuf_.resize(static_cast<size_t>(preDelayLen_) * 2, 0.0f);
    std::memset(preDelayBuf_.data(), 0, static_cast<size_t>(preDelayLen_) * 2 * sizeof(float));
    preDelayWriteIdx_ = 0;
    smoothedPreDelaySamples_ = 0.0f;

    int32_t total = 0;
    for (int c = 0; c < kMaxCh; ++c) {
        const int32_t stereoSpread = (c == 0) ? 0 : 23;
        for (int i = 0; i < kNumCombs; ++i) {
            const int32_t len = std::max<int32_t>(16, static_cast<int32_t>(std::lrintf((kCombBase[i] + stereoSpread) * scale)));
            combOffset_[c][i] = total;
            combLen_[c][i] = len;
            combIdx_[c][i] = 0;
            combLp_[c][i] = 0.0f;
            total += len;
        }
        for (int i = 0; i < kNumAllpass; ++i) {
            const int32_t len = std::max<int32_t>(16, static_cast<int32_t>(std::lrintf((kApBase[i] + stereoSpread) * scale)));
            apOffset_[c][i] = total;
            apLen_[c][i] = len;
            apIdx_[c][i] = 0;
            total += len;
        }
    }

    buffer_.resize(static_cast<size_t>(total));
    if (buffer_.data() && total > 0) {
        std::memset(buffer_.data(), 0, static_cast<size_t>(total) * sizeof(float));
    }
    configured_ = true;
}

void DspEngine::StudioReverb::reset() {
    if (!configured_ || !buffer_.data()) return;
    if (buffer_.size() > 0) {
        std::memset(buffer_.data(), 0, buffer_.size() * sizeof(float));
    }
    if (preDelayBuf_.data() && preDelayBuf_.size() > 0) {
        std::memset(preDelayBuf_.data(), 0, preDelayBuf_.size() * sizeof(float));
    }
    preDelayWriteIdx_ = 0;
    for (int c = 0; c < kMaxCh; ++c) {
        for (int i = 0; i < kNumCombs; ++i) {
            combIdx_[c][i] = 0;
            combLp_[c][i] = 0.0f;
        }
        for (int i = 0; i < kNumAllpass; ++i) {
            apIdx_[c][i] = 0;
        }
    }
}

void DspEngine::StudioReverb::process(
    float* buf, int32_t frames, int32_t ch, float roomSize, float wet, float damping, float preDelayMs
) {
    if (!configured_ || !buffer_.data() || frames <= 0) return;

    const float rs = std::clamp(roomSize, 0.0f, 1.0f);
    const float w = std::clamp(wet, 0.0f, 1.0f);
    const float damp1 = std::clamp(damping, 0.0f, 1.0f) * 0.65f;
    const float damp2 = 1.0f - damp1;
    const float feedback = 0.70f + 0.24f * rs; // strictly < 0.95f
    const float dryGain = 1.0f - 0.35f * w;
    const float wetGain = 0.55f * w;
    constexpr float kApGain = 0.5f;

    const float sr = static_cast<float>(std::max<int32_t>(8000, lastSampleRate_));
    const float targetPd = std::clamp(preDelayMs, 0.0f, 120.0f) * 0.001f * sr;
    const float pdMax = static_cast<float>(std::max<int32_t>(2, preDelayLen_ - 2));
    const float pdSmooth = 1.0f - std::exp(-1.0f / (sr * 0.020f));
    float* pdData = preDelayBuf_.data();
    const int32_t pdLen = preDelayLen_;

    float* data = buffer_.data();
    const int activeCh = std::clamp(ch, 1, kMaxCh);

    for (int32_t f = 0; f < frames; ++f) {
        smoothedPreDelaySamples_ += pdSmooth * (std::min(targetPd, pdMax) - smoothedPreDelaySamples_);
        const int32_t pdInt = static_cast<int32_t>(std::lrintf(smoothedPreDelaySamples_));

        for (int c = 0; c < activeCh; ++c) {
            const int32_t idx = (activeCh == 1) ? f : (f * 2 + c);
            float dryX = buf[idx];
            if (!std::isfinite(dryX)) dryX = 0.0f;

            float revIn = dryX;
            if (pdData && pdLen > 4) {
                pdData[preDelayWriteIdx_ * 2 + c] = dryX;
                if (pdInt >= 1) {
                    int32_t rIdx = preDelayWriteIdx_ - pdInt;
                    if (rIdx < 0) rIdx += pdLen;
                    revIn = pdData[rIdx * 2 + c];
                }
            }

            // Parallel low-pass damped comb filters
            float combSum = 0.0f;
            const float inputScaled = revIn * 0.25f;
            for (int i = 0; i < kNumCombs; ++i) {
                const int32_t off = combOffset_[c][i];
                const int32_t len = combLen_[c][i];
                int32_t ci = combIdx_[c][i];

                float out = data[off + ci];
                if (out > -1e-18f && out < 1e-18f) out = 0.0f;

                float lp = out * damp2 + combLp_[c][i] * damp1;
                if (lp > -1e-18f && lp < 1e-18f) lp = 0.0f;
                combLp_[c][i] = lp;

                data[off + ci] = std::clamp(inputScaled + lp * feedback, -4.0f, 4.0f);
                if (++ci >= len) ci = 0;
                combIdx_[c][i] = ci;
                combSum += out;
            }

            // Series unity-gain Schroeder all-pass diffusers
            float diffuse = combSum;
            for (int i = 0; i < kNumAllpass; ++i) {
                const int32_t off = apOffset_[c][i];
                const int32_t len = apLen_[c][i];
                int32_t ai = apIdx_[c][i];

                float delayed = data[off + ai];
                if (delayed > -1e-18f && delayed < 1e-18f) delayed = 0.0f;

                const float y = -kApGain * diffuse + delayed;
                data[off + ai] = std::clamp(diffuse + kApGain * delayed, -4.0f, 4.0f);
                if (++ai >= len) ai = 0;
                apIdx_[c][i] = ai;
                diffuse = y;
            }

            buf[idx] = dryX * dryGain + diffuse * wetGain;
        }
        if (pdLen > 0 && ++preDelayWriteIdx_ >= pdLen) preDelayWriteIdx_ = 0;
    }
}

// ---- DspEngine ----

DspEngine::DspEngine() {
    for (int i = 0; i < kNumEqBands; ++i) {
        eqBandsDb_[i].store(0.0f, std::memory_order_relaxed);
    }
    chorus_.configure(48000);
    delay_.configure(48000);
    reverb_.configure(48000);
}

bool DspEngine::isDeepFilterAvailable() {
    return DeepFilter3Processor::isLibraryAvailable();
}

float DspEngine::dbToLinear(float db) {
    const float clamped = std::clamp(db, -60.0f, 36.0f);
    return std::pow(10.0f, clamped * 0.05f);
}

float DspEngine::linearToDb(float lin) {
    if (lin <= 1e-6f) return -120.0f;
    return 20.0f * std::log10(lin);
}

float DspEngine::softPreClampDf3(float x) {
    if (!std::isfinite(x)) return 0.0f;
    const float ax = std::fabs(x);
    if (ax <= kDf3PreKnee) return x;
    const float excess = (ax - kDf3PreKnee) / kDf3PreHeadroom;
    const float shaped = kDf3PreKnee + kDf3PreHeadroom * std::tanh(excess);
    return (x >= 0.0f) ? shaped : -shaped;
}

void DspEngine::configure(int32_t sampleRate, int32_t channels, float gainDb, bool softClipEnabled) {
    const int32_t sr = std::clamp(sampleRate, 8000, 384000);
    const int32_t ch = std::clamp(channels, 1, 2);
    sampleRate_.store(sr, std::memory_order_relaxed);
    channels_.store(ch, std::memory_order_relaxed);
    targetGainLinear_.store(dbToLinear(gainDb), std::memory_order_relaxed);
    softClipEnabled_.store(softClipEnabled, std::memory_order_relaxed);

    const float tauSamples = static_cast<float>(sr) * 0.005f;
    smoothingCoeff_ = 1.0f - std::exp(-1.0f / std::max(1.0f, tauSamples));
    currentGainLinear_ = muted_.load(std::memory_order_relaxed) ? 0.0f : dbToLinear(gainDb);
    currentGateGain_ = 1.0f;
    gateHoldRemainingSec_ = 0.0f;
    currentSingGain_ = 1.0f;
    singHoldRemainingSec_ = 0.0f;
    singDeHissLp_[0] = singDeHissLp_[1] = 0.0f;
    currentExpGain_ = 1.0f;
    expHoldRemainingSec_ = 0.0f;
    compEnv_ = 0.0f;
    currentCompGrDb_ = 0.0f;

    dcBlockFilter_.resetState();
    hpfFilter_.resetState();
    freqHpf1_.resetState();
    freqHpf2_.resetState();
    freqLpf1_.resetState();
    freqLpf2_.resetState();
    for (int i = 0; i < kNumEqBands; ++i) {
        eqFilters_[i].resetState();
    }
    deEsser_.reset();
    warmth_.reset();
    chorus_.configure(sr);
    delay_.configure(sr);
    reverb_.configure(sr);
    df3_.configure(sr, ch);
    df3_.setParams(
        aiAttenLimDb_.load(std::memory_order_relaxed),
        aiPostFilterBeta_.load(std::memory_order_relaxed)
    );

    df3DryDelayCapFrames_ = std::max<int32_t>(2048, sr / 10);
    df3DryDelay_.resize(static_cast<size_t>(df3DryDelayCapFrames_) * static_cast<size_t>(ch), 0.0f);
    if (df3DryDelay_.data()) {
        std::memset(df3DryDelay_.data(), 0, df3DryDelay_.size() * sizeof(float));
    }
    df3DryWritePos_ = 0;

    deEsserDirty_.store(true, std::memory_order_release);
    filtersDirty_.store(true, std::memory_order_release);
}

void DspEngine::setGainDb(float gainDb) {
    targetGainLinear_.store(dbToLinear(gainDb), std::memory_order_relaxed);
}

void DspEngine::setSoftClip(bool enabled) {
    softClipEnabled_.store(enabled, std::memory_order_relaxed);
}

void DspEngine::setMuted(bool muted) {
    muted_.store(muted, std::memory_order_relaxed);
}

void DspEngine::setEqEnabled(bool enabled) {
    eqEnabled_.store(enabled, std::memory_order_relaxed);
}

void DspEngine::setEqBands(float b0, float b1, float b2, float b3, float b4) {
    // Map legacy 5 bands -> 7 bands smoothly
    setEqBands7(b0, b1, (b1 + b2) * 0.5f, b2, (b2 + b3) * 0.5f, b3, b4);
}

void DspEngine::setEqBands7(float b0, float b1, float b2, float b3, float b4, float b5, float b6) {
    const float vals[kNumEqBands] = { b0, b1, b2, b3, b4, b5, b6 };
    for (int i = 0; i < kNumEqBands; ++i) {
        eqBandsDb_[i].store(std::clamp(vals[i], -12.0f, 12.0f), std::memory_order_relaxed);
    }
    filtersDirty_.store(true, std::memory_order_release);
}

void DspEngine::setFreqRange(bool enabled, float lowHz, float highHz) {
    const float clampedLow = std::clamp(lowHz, 20.0f, 8000.0f);
    const float clampedHigh = std::clamp(highHz, std::max(300.0f, clampedLow + 100.0f), 22000.0f);
    const bool prevEnabled = freqFilterEnabled_.exchange(enabled, std::memory_order_relaxed);
    freqLowHz_.store(clampedLow, std::memory_order_relaxed);
    freqHighHz_.store(clampedHigh, std::memory_order_relaxed);
    if (enabled && !prevEnabled) {
        freqResetRequested_.store(true, std::memory_order_relaxed);
    }
    filtersDirty_.store(true, std::memory_order_release);
}

void DspEngine::setReverb(bool enabled, float roomSize, float wet, float damping) {
    setReverbEx(enabled, roomSize, wet, damping, reverbPreDelayMs_.load(std::memory_order_relaxed));
}

void DspEngine::setReverbEx(bool enabled, float roomSize, float wet, float damping, float preDelayMs) {
    const bool prevEnabled = reverbEnabled_.exchange(enabled, std::memory_order_relaxed);
    reverbRoomSize_.store(std::clamp(roomSize, 0.0f, 1.0f), std::memory_order_relaxed);
    reverbWet_.store(std::clamp(wet, 0.0f, 1.0f), std::memory_order_relaxed);
    reverbDamping_.store(std::clamp(damping, 0.0f, 1.0f), std::memory_order_relaxed);
    reverbPreDelayMs_.store(std::clamp(preDelayMs, 0.0f, 120.0f), std::memory_order_relaxed);
    if (enabled != prevEnabled) {
        reverbResetRequested_.store(true, std::memory_order_relaxed);
    }
}

void DspEngine::setDynamics(bool softClipEnabled, float limiterCeilingDb, bool compEnabled, float compAmount) {
    softClipEnabled_.store(softClipEnabled, std::memory_order_relaxed);
    limiterCeilingDb_.store(std::clamp(limiterCeilingDb, -6.0f, -0.5f), std::memory_order_relaxed);
    voiceCompEnabled_.store(compEnabled, std::memory_order_relaxed);
    const float amt = std::clamp(compAmount, 0.0f, 1.0f);
    compThresholdDb_.store(-14.0f - 12.0f * amt, std::memory_order_relaxed);
    compRatio_.store(1.5f + 3.0f * amt, std::memory_order_relaxed);
    compMakeupDb_.store(std::min(6.0f, amt * 4.5f), std::memory_order_relaxed);
}

void DspEngine::setCompressorPro(
    bool enabled, float thresholdDb, float ratio, float attackMs, float releaseMs, float makeupDb
) {
    voiceCompEnabled_.store(enabled, std::memory_order_relaxed);
    compThresholdDb_.store(std::clamp(thresholdDb, -42.0f, 0.0f), std::memory_order_relaxed);
    compRatio_.store(std::clamp(ratio, 1.2f, 12.0f), std::memory_order_relaxed);
    compAttackMs_.store(std::clamp(attackMs, 0.5f, 60.0f), std::memory_order_relaxed);
    compReleaseMs_.store(std::clamp(releaseMs, 20.0f, 500.0f), std::memory_order_relaxed);
    compMakeupDb_.store(std::clamp(makeupDb, 0.0f, 18.0f), std::memory_order_relaxed);
}

void DspEngine::setDeEsser(bool enabled, float freqHz, float thresholdDb, float amount) {
    const float prevFreq = deEsserFreqHz_.exchange(std::clamp(freqHz, 3500.0f, 11000.0f), std::memory_order_relaxed);
    deEsserEnabled_.store(enabled, std::memory_order_relaxed);
    deEsserThresholdDb_.store(std::clamp(thresholdDb, -45.0f, -5.0f), std::memory_order_relaxed);
    deEsserAmount_.store(std::clamp(amount, 0.0f, 1.0f), std::memory_order_relaxed);
    if (std::fabs(prevFreq - freqHz) > 10.0f) {
        deEsserDirty_.store(true, std::memory_order_release);
    }
}

void DspEngine::setWarmth(bool enabled, float drive, float tone, float mix) {
    warmthEnabled_.store(enabled, std::memory_order_relaxed);
    warmthDrive_.store(std::clamp(drive, 0.0f, 1.0f), std::memory_order_relaxed);
    warmthTone_.store(std::clamp(tone, 0.0f, 1.0f), std::memory_order_relaxed);
    warmthMix_.store(std::clamp(mix, 0.0f, 1.0f), std::memory_order_relaxed);
}

void DspEngine::setChorus(bool enabled, float rateHz, float depth, float mix) {
    const bool prev = chorusEnabled_.exchange(enabled, std::memory_order_relaxed);
    chorusRateHz_.store(std::clamp(rateHz, 0.1f, 5.0f), std::memory_order_relaxed);
    chorusDepth_.store(std::clamp(depth, 0.0f, 1.0f), std::memory_order_relaxed);
    chorusMix_.store(std::clamp(mix, 0.0f, 0.85f), std::memory_order_relaxed);
    if (enabled != prev) {
        chorusResetRequested_.store(true, std::memory_order_relaxed);
    }
}

void DspEngine::setDelay(bool enabled, int32_t mode, float timeMs, float feedback, float toneHz, float mix) {
    const bool prev = delayEnabled_.exchange(enabled, std::memory_order_relaxed);
    delayMode_.store(std::clamp(mode, 0, 2), std::memory_order_relaxed);
    delayTimeMs_.store(std::clamp(timeMs, 15.0f, 1000.0f), std::memory_order_relaxed);
    delayFeedback_.store(std::clamp(feedback, 0.0f, 0.85f), std::memory_order_relaxed);
    delayToneHz_.store(std::clamp(toneHz, 800.0f, 16000.0f), std::memory_order_relaxed);
    delayMix_.store(std::clamp(mix, 0.0f, 0.85f), std::memory_order_relaxed);
    if (enabled != prev) {
        delayResetRequested_.store(true, std::memory_order_relaxed);
    }
}

void DspEngine::setStereoWidth(float width) {
    stereoWidth_.store(std::clamp(width, 0.0f, 2.0f), std::memory_order_relaxed);
}

void DspEngine::setNoiseSuppression(bool enabled, float strength, float thresholdDb, bool highPassEnabled) {
    setNoiseConfig(
        enabled ? static_cast<int32_t>(NoiseMode::MANUAL_GATE) : static_cast<int32_t>(NoiseMode::OFF),
        strength,
        thresholdDb,
        aiAttenLimDb_.load(std::memory_order_relaxed),
        aiPostFilterBeta_.load(std::memory_order_relaxed),
        highPassEnabled,
        aiWetMix_.load(std::memory_order_relaxed)
    );
}

void DspEngine::setNoiseConfig(
    int32_t mode,
    float manualStrength,
    float manualThresholdDb,
    float aiAttenLimDb,
    float aiPostFilterBeta,
    bool highPassEnabled,
    float aiWetMix
) {
    const int32_t clampedMode = std::clamp(mode, 0, 3);
    const float clampedAtten = std::clamp(aiAttenLimDb, 6.0f, 100.0f);
    const float clampedBeta = std::clamp(aiPostFilterBeta, 0.0f, 0.05f);

    const int32_t prevMode = noiseMode_.exchange(clampedMode, std::memory_order_relaxed);
    if (clampedMode == static_cast<int32_t>(NoiseMode::DEEPFILTER3_AI) && prevMode != clampedMode) {
        df3_.requestReset();
        currentExpGain_ = 1.0f;
        expHoldRemainingSec_ = 0.0f;
        if (df3DryDelay_.data() && df3DryDelay_.size() > 0) {
            std::memset(df3DryDelay_.data(), 0, df3DryDelay_.size() * sizeof(float));
        }
        df3DryWritePos_ = 0;
    }
    nsEnabled_.store(clampedMode == static_cast<int32_t>(NoiseMode::MANUAL_GATE), std::memory_order_relaxed);
    nsStrength_.store(std::clamp(manualStrength, 0.0f, 1.0f), std::memory_order_relaxed);
    nsThresholdDb_.store(std::clamp(manualThresholdDb, -70.0f, -15.0f), std::memory_order_relaxed);
    aiAttenLimDb_.store(clampedAtten, std::memory_order_relaxed);
    aiPostFilterBeta_.store(clampedBeta, std::memory_order_relaxed);
    aiWetMix_.store(std::clamp(aiWetMix, 0.0f, 1.0f), std::memory_order_relaxed);
    hpfEnabled_.store(highPassEnabled, std::memory_order_relaxed);
    df3_.setParams(clampedAtten, clampedBeta);
    filtersDirty_.store(true, std::memory_order_release);
}

void DspEngine::designHighPass(Biquad& f, float sampleRate, float freqHz, float q) {
    if (freqHz <= 1.0f || freqHz >= sampleRate * 0.45f) {
        f.bypass = true;
        return;
    }
    const float w0 = kTwoPi * freqHz / sampleRate;
    const float cosW0 = std::cos(w0);
    const float sinW0 = std::sin(w0);
    const float alpha = sinW0 / (2.0f * q);

    const float b0 = (1.0f + cosW0) * 0.5f;
    const float b1 = -(1.0f + cosW0);
    const float b2 = (1.0f + cosW0) * 0.5f;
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

void DspEngine::designLowPass(Biquad& f, float sampleRate, float freqHz, float q) {
    if (freqHz <= 1.0f || freqHz >= sampleRate * 0.45f) {
        f.bypass = true;
        return;
    }
    const float w0 = kTwoPi * freqHz / sampleRate;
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

void DspEngine::designBandPass(Biquad& f, float sampleRate, float freqHz, float q) {
    if (freqHz <= 10.0f || freqHz >= sampleRate * 0.45f) {
        f.bypass = true;
        return;
    }
    const float w0 = kTwoPi * freqHz / sampleRate;
    const float cosW0 = std::cos(w0);
    const float sinW0 = std::sin(w0);
    const float alpha = sinW0 / (2.0f * q);

    const float b0 = alpha;
    const float b1 = 0.0f;
    const float b2 = -alpha;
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

void DspEngine::designLowShelf(Biquad& f, float sampleRate, float freqHz, float gainDb) {
    if (std::fabs(gainDb) < 0.05f || freqHz >= sampleRate * 0.45f) {
        f.bypass = true;
        return;
    }
    const float A = std::pow(10.0f, gainDb / 40.0f);
    const float w0 = kTwoPi * freqHz / sampleRate;
    const float cosW0 = std::cos(w0);
    const float sinW0 = std::sin(w0);
    const float alpha = sinW0 * 0.5f * std::sqrt(2.0f);
    const float twoSqrtAAlpha = 2.0f * std::sqrt(A) * alpha;

    const float b0 = A * ((A + 1.0f) - (A - 1.0f) * cosW0 + twoSqrtAAlpha);
    const float b1 = 2.0f * A * ((A - 1.0f) - (A + 1.0f) * cosW0);
    const float b2 = A * ((A + 1.0f) - (A - 1.0f) * cosW0 - twoSqrtAAlpha);
    const float a0 = (A + 1.0f) + (A - 1.0f) * cosW0 + twoSqrtAAlpha;
    const float a1 = -2.0f * ((A - 1.0f) + (A + 1.0f) * cosW0);
    const float a2 = (A + 1.0f) + (A - 1.0f) * cosW0 - twoSqrtAAlpha;

    const float invA0 = 1.0f / a0;
    f.b0 = b0 * invA0;
    f.b1 = b1 * invA0;
    f.b2 = b2 * invA0;
    f.a1 = a1 * invA0;
    f.a2 = a2 * invA0;
    f.bypass = false;
}

void DspEngine::designHighShelf(Biquad& f, float sampleRate, float freqHz, float gainDb) {
    if (std::fabs(gainDb) < 0.05f || freqHz >= sampleRate * 0.45f) {
        f.bypass = true;
        return;
    }
    const float A = std::pow(10.0f, gainDb / 40.0f);
    const float w0 = kTwoPi * freqHz / sampleRate;
    const float cosW0 = std::cos(w0);
    const float sinW0 = std::sin(w0);
    const float alpha = sinW0 * 0.5f * std::sqrt(2.0f);
    const float twoSqrtAAlpha = 2.0f * std::sqrt(A) * alpha;

    const float b0 = A * ((A + 1.0f) + (A - 1.0f) * cosW0 + twoSqrtAAlpha);
    const float b1 = -2.0f * A * ((A - 1.0f) + (A + 1.0f) * cosW0);
    const float b2 = A * ((A + 1.0f) + (A - 1.0f) * cosW0 - twoSqrtAAlpha);
    const float a0 = (A + 1.0f) - (A - 1.0f) * cosW0 + twoSqrtAAlpha;
    const float a1 = 2.0f * ((A - 1.0f) - (A + 1.0f) * cosW0);
    const float a2 = (A + 1.0f) - (A - 1.0f) * cosW0 - twoSqrtAAlpha;

    const float invA0 = 1.0f / a0;
    f.b0 = b0 * invA0;
    f.b1 = b1 * invA0;
    f.b2 = b2 * invA0;
    f.a1 = a1 * invA0;
    f.a2 = a2 * invA0;
    f.bypass = false;
}

void DspEngine::designPeaking(Biquad& f, float sampleRate, float freqHz, float q, float gainDb) {
    if (std::fabs(gainDb) < 0.05f || freqHz >= sampleRate * 0.45f) {
        f.bypass = true;
        return;
    }
    const float A = std::pow(10.0f, gainDb / 40.0f);
    const float w0 = kTwoPi * freqHz / sampleRate;
    const float cosW0 = std::cos(w0);
    const float sinW0 = std::sin(w0);
    const float alpha = sinW0 / (2.0f * q);

    const float b0 = 1.0f + alpha * A;
    const float b1 = -2.0f * cosW0;
    const float b2 = 1.0f - alpha * A;
    const float a0 = 1.0f + alpha / A;
    const float a1 = -2.0f * cosW0;
    const float a2 = 1.0f - alpha / A;

    const float invA0 = 1.0f / a0;
    f.b0 = b0 * invA0;
    f.b1 = b1 * invA0;
    f.b2 = b2 * invA0;
    f.a1 = a1 * invA0;
    f.a2 = a2 * invA0;
    f.bypass = false;
}

void DspEngine::updateFiltersIfDirty() {
    const int32_t srInt = sampleRate_.load(std::memory_order_relaxed);
    const float sr = static_cast<float>(srInt);

    if (deEsserDirty_.exchange(false, std::memory_order_acquire)) {
        deEsser_.configure(srInt, deEsserFreqHz_.load(std::memory_order_relaxed));
    }

    if (!filtersDirty_.exchange(false, std::memory_order_acquire)) {
        return;
    }

    designHighPass(dcBlockFilter_, sr, 60.0f, 0.70710678f);
    designHighPass(hpfFilter_, sr, 80.0f, 0.70710678f);

    if (freqResetRequested_.exchange(false, std::memory_order_relaxed)) {
        freqHpf1_.resetState();
        freqHpf2_.resetState();
        freqLpf1_.resetState();
        freqLpf2_.resetState();
    }
    const float low = std::clamp(freqLowHz_.load(std::memory_order_relaxed), 20.0f, sr * 0.42f);
    const float high = std::clamp(freqHighHz_.load(std::memory_order_relaxed), low + 50.0f, sr * 0.45f);
    if (low <= 21.0f) {
        freqHpf1_.bypass = true;
        freqHpf2_.bypass = true;
    } else {
        designHighPass(freqHpf1_, sr, low, kBw4Q1);
        designHighPass(freqHpf2_, sr, low, kBw4Q2);
    }
    if (high >= sr * 0.445f || high >= 21900.0f) {
        freqLpf1_.bypass = true;
        freqLpf2_.bypass = true;
    } else {
        designLowPass(freqLpf1_, sr, high, kBw4Q1);
        designLowPass(freqLpf2_, sr, high, kBw4Q2);
    }

    designLowShelf(eqFilters_[0], sr, kEqFreqs[0], eqBandsDb_[0].load(std::memory_order_relaxed));
    for (int i = 1; i < kNumEqBands - 1; ++i) {
        designPeaking(eqFilters_[i], sr, kEqFreqs[i], 1.15f, eqBandsDb_[i].load(std::memory_order_relaxed));
    }
    designHighShelf(eqFilters_[kNumEqBands - 1], sr, kEqFreqs[kNumEqBands - 1],
                    eqBandsDb_[kNumEqBands - 1].load(std::memory_order_relaxed));
}

float DspEngine::computeNoiseGateGain(float blockRmsLinear, int32_t frames, int32_t sampleRate, float& outReductionDb) {
    if (!nsEnabled_.load(std::memory_order_relaxed)) {
        currentGateGain_ = 1.0f;
        outReductionDb = 0.0f;
        return 1.0f;
    }

    const float strength = nsStrength_.load(std::memory_order_relaxed);
    const float threshDb = nsThresholdDb_.load(std::memory_order_relaxed);
    const float maxAttenDb = -36.0f * strength;
    const float blockSec = static_cast<float>(frames) / static_cast<float>(std::max(8000, sampleRate));

    const float levelDb = linearToDb(blockRmsLinear);
    constexpr float kKneeDb = 8.0f;

    float targetDb = 0.0f;
    if (levelDb >= threshDb) {
        gateHoldRemainingSec_ = 0.070f;
        targetDb = 0.0f;
    } else if (gateHoldRemainingSec_ > 0.0f) {
        gateHoldRemainingSec_ = std::max(0.0f, gateHoldRemainingSec_ - blockSec);
        targetDb = 0.0f;
    } else {
        const float below = threshDb - levelDb;
        const float frac = std::clamp(below / kKneeDb, 0.0f, 1.0f);
        const float smoothFrac = frac * frac * (3.0f - 2.0f * frac);
        targetDb = maxAttenDb * smoothFrac;
    }

    const float targetLin = dbToLinear(targetDb);
    const float tauSec = (targetLin > currentGateGain_) ? 0.004f : 0.110f;
    const float coeff = 1.0f - std::exp(-blockSec / tauSec);
    currentGateGain_ += coeff * (targetLin - currentGateGain_);
    currentGateGain_ = std::clamp(currentGateGain_, 0.0f, 1.0f);

    outReductionDb = (currentGateGain_ >= 0.999f) ? 0.0f : linearToDb(currentGateGain_);
    return currentGateGain_;
}

float DspEngine::computeSingingExpanderGain(float blockRmsLinear, int32_t frames, int32_t sampleRate, float& outReductionDb) {
    // Singing-Safe 2.2:1 downward expander: 2 ms fast attack + 220 ms musical hold + 280 ms smooth release
    // Never cuts off held vocal sustain, vibrato, or soft breaths!
    const float strength = nsStrength_.load(std::memory_order_relaxed);
    const float threshDb = nsThresholdDb_.load(std::memory_order_relaxed);
    const float maxAttenDb = -24.0f * strength;
    const float blockSec = static_cast<float>(frames) / static_cast<float>(std::max(8000, sampleRate));

    const float levelDb = linearToDb(blockRmsLinear);
    float targetDb = 0.0f;
    if (levelDb >= threshDb) {
        singHoldRemainingSec_ = 0.220f;
        targetDb = 0.0f;
    } else if (singHoldRemainingSec_ > 0.0f) {
        singHoldRemainingSec_ = std::max(0.0f, singHoldRemainingSec_ - blockSec);
        targetDb = 0.0f;
    } else {
        const float below = threshDb - levelDb;
        // Gentle 2.2:1 downward slope over an 18 dB musical knee
        const float slopeAtten = -below * 1.2f;
        targetDb = std::max(maxAttenDb, slopeAtten);
    }

    const float targetLin = dbToLinear(targetDb);
    const float tauSec = (targetLin > currentSingGain_) ? 0.002f : 0.280f;
    const float coeff = 1.0f - std::exp(-blockSec / tauSec);
    currentSingGain_ += coeff * (targetLin - currentSingGain_);
    currentSingGain_ = std::clamp(currentSingGain_, 0.04f, 1.0f);

    outReductionDb = (currentSingGain_ >= 0.995f) ? 0.0f : linearToDb(currentSingGain_);
    return currentSingGain_;
}

float DspEngine::computeComfortExpanderGain(float blockRmsLinear, int32_t frames, int32_t sampleRate) {
    const float attenLim = aiAttenLimDb_.load(std::memory_order_relaxed);
    const float aiMix = aiWetMix_.load(std::memory_order_relaxed);
    // Disable aggressive comfort gate when user blends dry singing signal (aiWetMix < 90%)
    if (attenLim < 60.0f || aiMix < 0.90f) {
        currentExpGain_ = 1.0f;
        return 1.0f;
    }
    const float blockSec = static_cast<float>(frames) / static_cast<float>(std::max(8000, sampleRate));
    const float levelDb = linearToDb(blockRmsLinear);
    constexpr float kExpThreshDb = -52.0f;
    constexpr float kExpKneeDb = 8.0f;
    constexpr float kExpMaxAttenDb = -18.0f;

    float targetDb = 0.0f;
    if (levelDb >= kExpThreshDb) {
        expHoldRemainingSec_ = 0.060f;
        targetDb = 0.0f;
    } else if (expHoldRemainingSec_ > 0.0f) {
        expHoldRemainingSec_ = std::max(0.0f, expHoldRemainingSec_ - blockSec);
        targetDb = 0.0f;
    } else {
        const float frac = std::clamp((kExpThreshDb - levelDb) / kExpKneeDb, 0.0f, 1.0f);
        const float smoothFrac = frac * frac * (3.0f - 2.0f * frac);
        targetDb = kExpMaxAttenDb * smoothFrac;
    }

    const float targetLin = dbToLinear(targetDb);
    const float tauSec = (targetLin > currentExpGain_) ? 0.003f : 0.090f;
    const float coeff = 1.0f - std::exp(-blockSec / tauSec);
    currentExpGain_ += coeff * (targetLin - currentExpGain_);
    currentExpGain_ = std::clamp(currentExpGain_, 0.05f, 1.0f);
    return currentExpGain_;
}

float DspEngine::computeProCompGain(float* buf, int32_t frames, int32_t ch, int32_t sampleRate, float& outGrDb) {
    if (!voiceCompEnabled_.load(std::memory_order_relaxed)) {
        compEnv_ = 0.0f;
        currentCompGrDb_ = 0.0f;
        outGrDb = 0.0f;
        return 1.0f;
    }

    const float threshDb = compThresholdDb_.load(std::memory_order_relaxed);
    const float ratio = std::max(1.05f, compRatio_.load(std::memory_order_relaxed));
    const float atkMs = compAttackMs_.load(std::memory_order_relaxed);
    const float relMs = compReleaseMs_.load(std::memory_order_relaxed);
    const float makeupDb = compMakeupDb_.load(std::memory_order_relaxed);

    const float sr = static_cast<float>(std::max(8000, sampleRate));
    const float atkCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, sr * atkMs * 0.001f));
    const float relCoeff = 1.0f - std::exp(-1.0f / std::max(1.0f, sr * relMs * 0.001f));
    const float makeupLin = dbToLinear(makeupDb);
    constexpr float kKneeDb = 6.0f;
    const float halfKnee = kKneeDb * 0.5f;

    float grAccum = 0.0f;
    for (int32_t f = 0; f < frames; ++f) {
        const float absSample = (ch == 2)
            ? std::max(std::fabs(buf[f * 2]), std::fabs(buf[f * 2 + 1]))
            : std::fabs(buf[f]);

        const float c = (absSample > compEnv_) ? atkCoeff : relCoeff;
        compEnv_ += c * (absSample - compEnv_);

        const float envDb = linearToDb(compEnv_);
        float grDb = 0.0f;
        const float over = envDb - threshDb;
        if (over > halfKnee) {
            grDb = over * (1.0f / ratio - 1.0f);
        } else if (over > -halfKnee) {
            const float x = over + halfKnee;
            grDb = ((1.0f / ratio - 1.0f) * x * x) / (2.0f * kKneeDb);
        }

        const float gainLin = dbToLinear(grDb) * makeupLin;
        if (ch == 2) {
            buf[f * 2] *= gainLin;
            buf[f * 2 + 1] *= gainLin;
        } else {
            buf[f] *= gainLin;
        }
        if (grDb < grAccum) grAccum = grDb;
    }

    currentCompGrDb_ = grAccum;
    outGrDb = grAccum;
    return 1.0f;
}

float DspEngine::applySoftLimiter(float x, float ceilingLin, bool& didClip) {
    if (!std::isfinite(x)) {
        didClip = true;
        return 0.0f;
    }
    const float ceiling = std::clamp(ceilingLin, 0.25f, 0.995f);
    const float knee = ceiling * 0.88f;
    const float headroom = std::max(0.01f, ceiling - knee);
    const float absX = std::fabs(x);
    if (absX <= knee) {
        return x;
    }
    if (absX >= ceiling * 0.995f) {
        didClip = true;
    }
    const float excess = (absX - knee) / headroom;
    const float shaped = knee + headroom * std::tanh(excess);
    return (x >= 0.0f) ? shaped : -shaped;
}

void DspEngine::processFloatBlockInternal(
    float* buf,
    int32_t frames,
    int32_t ch,
    bool applyPreGain,
    MeterResult& meter
) {
    const int32_t sr = sampleRate_.load(std::memory_order_relaxed);
    const int32_t sampleCount = frames * ch;

    const float targetGain = !applyPreGain
        ? 1.0f
        : (muted_.load(std::memory_order_relaxed) ? 0.0f : targetGainLinear_.load(std::memory_order_relaxed));
    const float alpha = smoothingCoeff_;
    float gain = applyPreGain ? currentGainLinear_ : 1.0f;

    const bool useHpf = hpfEnabled_.load(std::memory_order_relaxed);
    const bool useFreq = freqFilterEnabled_.load(std::memory_order_relaxed);
    const bool useEq = eqEnabled_.load(std::memory_order_relaxed);
    const bool useDeEsser = deEsserEnabled_.load(std::memory_order_relaxed);
    const bool useWarmth = warmthEnabled_.load(std::memory_order_relaxed);
    const bool useChorus = chorusEnabled_.load(std::memory_order_relaxed);
    const bool useDelay = delayEnabled_.load(std::memory_order_relaxed);
    const bool useReverb = reverbEnabled_.load(std::memory_order_relaxed);
    const float stereoW = stereoWidth_.load(std::memory_order_relaxed);
    const bool softClip = softClipEnabled_.load(std::memory_order_relaxed);
    const float ceilingLin = dbToLinear(limiterCeilingDb_.load(std::memory_order_relaxed));

    const int32_t mode = noiseMode_.load(std::memory_order_relaxed);
    const bool useManualGate = (mode == static_cast<int32_t>(NoiseMode::MANUAL_GATE));
    const bool useAi = (mode == static_cast<int32_t>(NoiseMode::DEEPFILTER3_AI));
    const bool useSinging = (mode == static_cast<int32_t>(NoiseMode::SINGING_VOCAL));
    const float aiWet = aiWetMix_.load(std::memory_order_relaxed);

    float gateGain = 1.0f;
    float gateRedDb = 0.0f;
    float aiSnrDb = 0.0f;
    float postExpGain = 1.0f;
    float compGrDb = 0.0f;

    if (useAi) {
        currentGateGain_ = 1.0f;
        currentSingGain_ = 1.0f;
        // Stage 1: Input gain + DC block / 80Hz HPF + soft pre-clamp for DF3
        if (ch == 2) {
            for (int32_t f = 0; f < frames; ++f) {
                if (applyPreGain) gain += alpha * (targetGain - gain);
                const int32_t idx = f * 2;
                float l = buf[idx] * gain;
                float r = buf[idx + 1] * gain;
                l = useHpf ? hpfFilter_.process(l, 0) : dcBlockFilter_.process(l, 0);
                r = useHpf ? hpfFilter_.process(r, 1) : dcBlockFilter_.process(r, 1);
                buf[idx] = softPreClampDf3(l);
                buf[idx + 1] = softPreClampDf3(r);
            }
        } else {
            for (int32_t f = 0; f < frames; ++f) {
                if (applyPreGain) gain += alpha * (targetGain - gain);
                float s = buf[f] * gain;
                s = useHpf ? hpfFilter_.process(s, 0) : dcBlockFilter_.process(s, 0);
                buf[f] = softPreClampDf3(s);
            }
        }

        // Store phase-aligned dry signal before DF3 overwrites buf if aiWetMix < 1.0
        const bool blendDry = (aiWet < 0.995f) && df3DryDelay_.data() && (df3DryDelayCapFrames_ > 0);
        const int32_t writeBase = df3DryWritePos_;
        if (blendDry) {
            float* dBuf = df3DryDelay_.data();
            const int32_t cap = df3DryDelayCapFrames_;
            int32_t wp = writeBase;
            for (int32_t f = 0; f < frames; ++f) {
                if (ch == 2) {
                    dBuf[wp * 2] = buf[f * 2];
                    dBuf[wp * 2 + 1] = buf[f * 2 + 1];
                } else {
                    dBuf[wp] = buf[f];
                }
                if (++wp >= cap) wp = 0;
            }
            df3DryWritePos_ = wp;
        }

        // Stage 2: DeepFilterNet 3 AI
        bool dfRan = false;
        if (!applyPreGain || targetGain > 0.0f || gain > 1e-5f) {
            dfRan = df3_.processInPlace(buf, frames, ch, aiSnrDb);
        }

        if (dfRan && blendDry) {
            const float* dBuf = df3DryDelay_.data();
            const int32_t cap = df3DryDelayCapFrames_;
            const int32_t lat = std::clamp(df3_.latencyFrames(), 0, cap - 1);
            const float dryMix = 1.0f - aiWet;
            for (int32_t f = 0; f < frames; ++f) {
                int32_t rp = writeBase + f - lat;
                while (rp < 0) rp += cap;
                rp %= cap;
                if (ch == 2) {
                    const float dryL = dBuf[rp * 2];
                    const float dryR = dBuf[rp * 2 + 1];
                    buf[f * 2] = dryL * dryMix + buf[f * 2] * aiWet;
                    buf[f * 2 + 1] = dryR * dryMix + buf[f * 2 + 1] * aiWet;
                } else {
                    buf[f] = dBuf[rp] * dryMix + buf[f] * aiWet;
                }
            }
        }

        if (dfRan) {
            double postSq = 0.0;
            for (int32_t i = 0; i < sampleCount; ++i) {
                postSq += static_cast<double>(buf[i]) * static_cast<double>(buf[i]);
            }
            const float postRms = static_cast<float>(std::sqrt(postSq / static_cast<double>(sampleCount)));
            postExpGain = computeComfortExpanderGain(postRms, frames, sr);
        }
    } else if (useSinging) {
        currentGateGain_ = 1.0f;
        double preSumSq = 0.0;
        for (int32_t i = 0; i < sampleCount; ++i) {
            const float s = buf[i] * targetGain;
            preSumSq += static_cast<double>(s) * static_cast<double>(s);
        }
        const float preRms = static_cast<float>(std::sqrt(preSumSq / static_cast<double>(sampleCount)));
        const float singGain = computeSingingExpanderGain(preRms, frames, sr, gateRedDb);

        // Adaptive HF room-hiss smoothing during silent gaps (< 0.85 gain), 100% transparent when singing
        const float hissBlend = std::clamp((1.0f - singGain) * 1.1f, 0.0f, 0.85f);
        const float hissLpCoeff = 1.0f - std::exp(-kTwoPi * std::min(4200.0f, static_cast<float>(sr) * 0.42f) / static_cast<float>(sr));

        if (ch == 2) {
            for (int32_t f = 0; f < frames; ++f) {
                if (applyPreGain) gain += alpha * (targetGain - gain);
                const int32_t idx = f * 2;
                float l = buf[idx] * gain;
                float r = buf[idx + 1] * gain;
                if (useHpf) {
                    l = hpfFilter_.process(l, 0);
                    r = hpfFilter_.process(r, 1);
                }
                const float lpL = singDeHissLp_[0] + hissLpCoeff * (l - singDeHissLp_[0]);
                const float lpR = singDeHissLp_[1] + hissLpCoeff * (r - singDeHissLp_[1]);
                singDeHissLp_[0] = (lpL > -1e-20f && lpL < 1e-20f) ? 0.0f : lpL;
                singDeHissLp_[1] = (lpR > -1e-20f && lpR < 1e-20f) ? 0.0f : lpR;
                buf[idx] = (l + hissBlend * (lpL - l)) * singGain;
                buf[idx + 1] = (r + hissBlend * (lpR - r)) * singGain;
            }
        } else {
            for (int32_t f = 0; f < frames; ++f) {
                if (applyPreGain) gain += alpha * (targetGain - gain);
                float s = buf[f] * gain;
                if (useHpf) s = hpfFilter_.process(s, 0);
                const float lp = singDeHissLp_[0] + hissLpCoeff * (s - singDeHissLp_[0]);
                singDeHissLp_[0] = (lp > -1e-20f && lp < 1e-20f) ? 0.0f : lp;
                buf[f] = (s + hissBlend * (lp - s)) * singGain;
            }
        }
    } else {
        currentSingGain_ = 1.0f;
        // Pre-gain + optional 80 Hz HPF + manual soft-knee noise gate
        if (useManualGate && (!applyPreGain || targetGain > 0.0f)) {
            double preSumSq = 0.0;
            for (int32_t i = 0; i < sampleCount; ++i) {
                const float s = buf[i] * targetGain;
                preSumSq += static_cast<double>(s) * static_cast<double>(s);
            }
            const float preRms = static_cast<float>(std::sqrt(preSumSq / static_cast<double>(sampleCount)));
            gateGain = computeNoiseGateGain(preRms, frames, sr, gateRedDb);
        } else {
            currentGateGain_ = 1.0f;
            gateRedDb = 0.0f;
        }

        if (ch == 2) {
            for (int32_t f = 0; f < frames; ++f) {
                if (applyPreGain) gain += alpha * (targetGain - gain);
                const int32_t idx = f * 2;
                float l = buf[idx] * gain;
                float r = buf[idx + 1] * gain;
                if (useHpf) {
                    l = hpfFilter_.process(l, 0);
                    r = hpfFilter_.process(r, 1);
                }
                if (useManualGate) {
                    l *= gateGain;
                    r *= gateGain;
                }
                buf[idx] = l;
                buf[idx + 1] = r;
            }
        } else {
            for (int32_t f = 0; f < frames; ++f) {
                if (applyPreGain) gain += alpha * (targetGain - gain);
                float s = buf[f] * gain;
                if (useHpf) s = hpfFilter_.process(s, 0);
                if (useManualGate) s *= gateGain;
                buf[f] = s;
            }
        }
    }

    if (applyPreGain) {
        currentGainLinear_ = gain;
    }

    // Stage 3: Comfort expander + Audio Frequency Range + 7-Band Parametric EQ
    if (postExpGain != 1.0f || useFreq || useEq) {
        if (ch == 2) {
            for (int32_t f = 0; f < frames; ++f) {
                const int32_t idx = f * 2;
                float l = buf[idx] * postExpGain;
                float r = buf[idx + 1] * postExpGain;
                if (useFreq) {
                    l = freqHpf1_.process(l, 0);
                    l = freqHpf2_.process(l, 0);
                    l = freqLpf1_.process(l, 0);
                    l = freqLpf2_.process(l, 0);

                    r = freqHpf1_.process(r, 1);
                    r = freqHpf2_.process(r, 1);
                    r = freqLpf1_.process(r, 1);
                    r = freqLpf2_.process(r, 1);
                }
                if (useEq) {
                    for (int b = 0; b < kNumEqBands; ++b) {
                        l = eqFilters_[b].process(l, 0);
                        r = eqFilters_[b].process(r, 1);
                    }
                }
                buf[idx] = l;
                buf[idx + 1] = r;
            }
        } else {
            for (int32_t f = 0; f < frames; ++f) {
                float s = buf[f] * postExpGain;
                if (useFreq) {
                    s = freqHpf1_.process(s, 0);
                    s = freqHpf2_.process(s, 0);
                    s = freqLpf1_.process(s, 0);
                    s = freqLpf2_.process(s, 0);
                }
                if (useEq) {
                    for (int b = 0; b < kNumEqBands; ++b) {
                        s = eqFilters_[b].process(s, 0);
                    }
                }
                buf[f] = s;
            }
        }
    }

    // Stage 4: Vocal De-Esser
    if (useDeEsser) {
        deEsser_.process(
            buf, frames, ch, sr,
            deEsserThresholdDb_.load(std::memory_order_relaxed),
            deEsserAmount_.load(std::memory_order_relaxed)
        );
    }

    // Stage 5: Pro Studio Compressor
    computeProCompGain(buf, frames, ch, sr, compGrDb);

    // Stage 6: Analog Tube Warmth / Exciter
    if (useWarmth) {
        warmth_.process(
            buf, frames, ch, sr,
            warmthDrive_.load(std::memory_order_relaxed),
            warmthTone_.load(std::memory_order_relaxed),
            warmthMix_.load(std::memory_order_relaxed)
        );
    }

    // Stage 7: Vocal Doubler / Stereo Chorus
    if (chorusResetRequested_.exchange(false, std::memory_order_relaxed)) {
        chorus_.reset();
    }
    if (useChorus) {
        chorus_.process(
            buf, frames, ch, sr,
            chorusRateHz_.load(std::memory_order_relaxed),
            chorusDepth_.load(std::memory_order_relaxed),
            chorusMix_.load(std::memory_order_relaxed)
        );
    }

    // Stage 8: Studio Delay / Echo
    if (delayResetRequested_.exchange(false, std::memory_order_relaxed)) {
        delay_.reset();
    }
    if (useDelay) {
        delay_.process(
            buf, frames, ch, sr,
            delayMode_.load(std::memory_order_relaxed),
            delayTimeMs_.load(std::memory_order_relaxed),
            delayFeedback_.load(std::memory_order_relaxed),
            delayToneHz_.load(std::memory_order_relaxed),
            delayMix_.load(std::memory_order_relaxed)
        );
    }

    // Stage 9: Studio Reverb w/ Pre-Delay
    if (reverbResetRequested_.exchange(false, std::memory_order_relaxed)) {
        reverb_.reset();
    }
    if (useReverb) {
        reverb_.process(
            buf,
            frames,
            ch,
            reverbRoomSize_.load(std::memory_order_relaxed),
            reverbWet_.load(std::memory_order_relaxed),
            reverbDamping_.load(std::memory_order_relaxed),
            reverbPreDelayMs_.load(std::memory_order_relaxed)
        );
    }

    // Stage 10: Mid/Side Stereo Width (when ch == 2 and width != 1.0)
    if (ch == 2 && std::fabs(stereoW - 1.0f) > 0.01f) {
        for (int32_t f = 0; f < frames; ++f) {
            const int32_t idx = f * 2;
            const float l = buf[idx];
            const float r = buf[idx + 1];
            const float mid = 0.5f * (l + r);
            const float side = 0.5f * (l - r) * stereoW;
            buf[idx] = mid + side;
            buf[idx + 1] = mid - side;
        }
    }

    // Stage 11: Master Output Soft Limiter + Peak/RMS Metering
    float peakL = 0.0f;
    float peakR = 0.0f;
    double sumSqL = 0.0;
    double sumSqR = 0.0;
    bool clipped = false;

    if (ch == 2) {
        for (int32_t f = 0; f < frames; ++f) {
            const int32_t idx = f * 2;
            float l = buf[idx];
            float r = buf[idx + 1];
            if (softClip) {
                l = applySoftLimiter(l, ceilingLin, clipped);
                r = applySoftLimiter(r, ceilingLin, clipped);
            } else {
                if (!std::isfinite(l)) { l = 0.0f; clipped = true; }
                if (!std::isfinite(r)) { r = 0.0f; clipped = true; }
                if (std::fabs(l) >= 0.999f || std::fabs(r) >= 0.999f) clipped = true;
                l = std::clamp(l, -1.0f, 1.0f);
                r = std::clamp(r, -1.0f, 1.0f);
            }
            const float absL = std::fabs(l);
            const float absR = std::fabs(r);
            if (absL > peakL) peakL = absL;
            if (absR > peakR) peakR = absR;
            sumSqL += static_cast<double>(l) * static_cast<double>(l);
            sumSqR += static_cast<double>(r) * static_cast<double>(r);
            buf[idx] = l;
            buf[idx + 1] = r;
        }
    } else {
        for (int32_t f = 0; f < frames; ++f) {
            float s = buf[f];
            if (softClip) {
                s = applySoftLimiter(s, ceilingLin, clipped);
            } else {
                if (!std::isfinite(s)) { s = 0.0f; clipped = true; }
                if (std::fabs(s) >= 0.999f) clipped = true;
                s = std::clamp(s, -1.0f, 1.0f);
            }
            const float absS = std::fabs(s);
            if (absS > peakL) peakL = absS;
            sumSqL += static_cast<double>(s) * static_cast<double>(s);
            buf[f] = s;
        }
        peakR = peakL;
        sumSqR = sumSqL;
    }

    const double invFrames = 1.0 / static_cast<double>(frames);
    meter.peakLeft = peakL;
    meter.peakRight = peakR;
    meter.rmsLeft = static_cast<float>(std::sqrt(sumSqL * invFrames));
    meter.rmsRight = static_cast<float>(std::sqrt(sumSqR * invFrames));
    meter.clipped = clipped ? 1.0f : 0.0f;
    meter.gateReductionDb = gateRedDb;
    meter.aiSnrDb = aiSnrDb;
    meter.compGrDb = compGrDb;
}

MeterResult DspEngine::processPcm16(int16_t* samples, int32_t sampleCount, bool applyPreGain) {
    MeterResult meter{};
    if (!samples || sampleCount <= 0) return meter;

    updateFiltersIfDirty();

    const int32_t ch = channels_.load(std::memory_order_relaxed);
    const int32_t frames = sampleCount / ch;
    if (frames <= 0) return meter;

    const int32_t activeSamples = frames * ch;
    workFloat_.resize(static_cast<size_t>(activeSamples));
    float* buf = workFloat_.data();
    for (int32_t i = 0; i < activeSamples; ++i) {
        buf[i] = static_cast<float>(samples[i]) * kPcm16ToFloat;
    }

    processFloatBlockInternal(buf, frames, ch, applyPreGain, meter);

    for (int32_t i = 0; i < activeSamples; ++i) {
        samples[i] = static_cast<int16_t>(std::lrintf(std::clamp(buf[i], -1.0f, 1.0f) * kFloatToPcm16));
    }
    return meter;
}

MeterResult DspEngine::processPcmFloat(float* samples, int32_t sampleCount, bool applyPreGain) {
    MeterResult meter{};
    if (!samples || sampleCount <= 0) return meter;

    updateFiltersIfDirty();

    const int32_t ch = channels_.load(std::memory_order_relaxed);
    const int32_t frames = sampleCount / ch;
    if (frames <= 0) return meter;

    processFloatBlockInternal(samples, frames, ch, applyPreGain, meter);
    return meter;
}

int32_t DspEngine::resampleFloat(
    const float* inSamples,
    int32_t inFrames,
    int32_t inChannels,
    int32_t inRate,
    float* outSamples,
    int32_t maxOutFrames,
    int32_t outChannels,
    int32_t outRate,
    double* phaseState
) {
    if (!inSamples || !outSamples || inFrames <= 0 || maxOutFrames <= 0 ||
        inChannels < 1 || outChannels < 1 || inRate <= 0 || outRate <= 0) {
        return 0;
    }

    const double step = static_cast<double>(inRate) / static_cast<double>(outRate);
    double pos = phaseState ? *phaseState : 0.0;
    int32_t outFrame = 0;

    while (outFrame < maxOutFrames) {
        const int32_t idx0 = static_cast<int32_t>(pos);
        if (idx0 >= inFrames) break;
        const int32_t idx1 = std::min(idx0 + 1, inFrames - 1);
        const float frac = static_cast<float>(pos - static_cast<double>(idx0));

        if (outChannels == 1) {
            float v0, v1;
            if (inChannels == 2) {
                v0 = 0.5f * (inSamples[idx0 * 2] + inSamples[idx0 * 2 + 1]);
                v1 = 0.5f * (inSamples[idx1 * 2] + inSamples[idx1 * 2 + 1]);
            } else {
                v0 = inSamples[idx0 * inChannels];
                v1 = inSamples[idx1 * inChannels];
            }
            outSamples[outFrame] = v0 + frac * (v1 - v0);
        } else {
            for (int32_t c = 0; c < outChannels; ++c) {
                const float v0 = readChannelFloat(inSamples, idx0, inChannels, c);
                const float v1 = readChannelFloat(inSamples, idx1, inChannels, c);
                outSamples[outFrame * outChannels + c] = v0 + frac * (v1 - v0);
            }
        }

        pos += step;
        ++outFrame;
    }

    if (phaseState) {
        *phaseState = std::max(0.0, pos - static_cast<double>(inFrames));
    }
    return outFrame;
}

int32_t DspEngine::resamplePcm16(
    const int16_t* inSamples,
    int32_t inFrames,
    int32_t inChannels,
    int32_t inRate,
    int16_t* outSamples,
    int32_t maxOutFrames,
    int32_t outChannels,
    int32_t outRate,
    double* phaseState
) {
    if (!inSamples || !outSamples || inFrames <= 0 || maxOutFrames <= 0 ||
        inChannels < 1 || outChannels < 1 || inRate <= 0 || outRate <= 0) {
        return 0;
    }

    const double step = static_cast<double>(inRate) / static_cast<double>(outRate);
    double pos = phaseState ? *phaseState : 0.0;
    int32_t outFrame = 0;

    while (outFrame < maxOutFrames) {
        const int32_t idx0 = static_cast<int32_t>(pos);
        if (idx0 >= inFrames) break;
        const int32_t idx1 = std::min(idx0 + 1, inFrames - 1);
        const float frac = static_cast<float>(pos - static_cast<double>(idx0));

        if (outChannels == 1) {
            float v0, v1;
            if (inChannels == 2) {
                v0 = 0.5f * (static_cast<float>(inSamples[idx0 * 2]) + static_cast<float>(inSamples[idx0 * 2 + 1])) * kPcm16ToFloat;
                v1 = 0.5f * (static_cast<float>(inSamples[idx1 * 2]) + static_cast<float>(inSamples[idx1 * 2 + 1])) * kPcm16ToFloat;
            } else {
                v0 = static_cast<float>(inSamples[idx0 * inChannels]) * kPcm16ToFloat;
                v1 = static_cast<float>(inSamples[idx1 * inChannels]) * kPcm16ToFloat;
            }
            const float sample = std::clamp(v0 + frac * (v1 - v0), -1.0f, 1.0f);
            outSamples[outFrame] = static_cast<int16_t>(std::lrintf(sample * kFloatToPcm16));
        } else {
            for (int32_t c = 0; c < outChannels; ++c) {
                const float v0 = readChannelPcm16(inSamples, idx0, inChannels, c);
                const float v1 = readChannelPcm16(inSamples, idx1, inChannels, c);
                const float sample = std::clamp(v0 + frac * (v1 - v0), -1.0f, 1.0f);
                outSamples[outFrame * outChannels + c] = static_cast<int16_t>(std::lrintf(sample * kFloatToPcm16));
            }
        }

        pos += step;
        ++outFrame;
    }

    if (phaseState) {
        *phaseState = std::max(0.0, pos - static_cast<double>(inFrames));
    }
    return outFrame;
}

} // namespace hiresmic
