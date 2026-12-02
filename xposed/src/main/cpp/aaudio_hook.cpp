#include "aaudio_hook.h"
#include "native_socket_client.h"
#include "shadowhook_dyn.h"

#include <aaudio/AAudio.h>
#include <android/log.h>
#include <dlfcn.h>
#include <sys/resource.h>
#include <time.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstring>
#include <memory>
#include <mutex>
#include <thread>
#include <unordered_map>
#include <vector>

namespace hiresmic::hook {

namespace {

constexpr const char* kLogTag = "HiResMic-AAudioHook";

int64_t getClockNs(clockid_t clockId) {
    struct timespec ts{};
    if (clock_gettime(clockId, &ts) != 0) {
        clock_gettime(CLOCK_MONOTONIC, &ts);
    }
    return static_cast<int64_t>(ts.tv_sec) * 1000000000LL + static_cast<int64_t>(ts.tv_nsec);
}

struct CallbackProxyContext {
    AAudioStream_dataCallback origCallback = nullptr;
    void* origUserData = nullptr;
    std::mutex phaseMutex;
    double phaseState = 0.0;
};

struct BuilderConfig {
    aaudio_direction_t direction = AAUDIO_DIRECTION_OUTPUT;
    int32_t sampleRate = 0;
    int32_t channelCount = 0;
    aaudio_channel_mask_t channelMask = AAUDIO_UNSPECIFIED;
    aaudio_format_t format = AAUDIO_FORMAT_UNSPECIFIED;
    aaudio_sharing_mode_t sharingMode = AAUDIO_SHARING_MODE_SHARED;
    aaudio_performance_mode_t performanceMode = AAUDIO_PERFORMANCE_MODE_NONE;
    int32_t bufferCapacityFrames = 0;
    int32_t framesPerDataCallback = 0;
    aaudio_input_preset_t inputPreset = AAUDIO_INPUT_PRESET_VOICE_RECOGNITION;
    aaudio_usage_t usage = AAUDIO_USAGE_MEDIA;
    aaudio_content_type_t contentType = AAUDIO_CONTENT_TYPE_SPEECH;
    int32_t deviceId = AAUDIO_UNSPECIFIED;
    aaudio_session_id_t sessionId = AAUDIO_SESSION_ID_NONE;
    std::shared_ptr<CallbackProxyContext> cbCtx;
};

struct VirtualInputStream {
    AAudioStream* stream = nullptr;
    bool isPureVirtual = false; // true = openStream() was completely virtualized (audioserver never touched!)
    std::shared_ptr<CallbackProxyContext> cbCtx;

    int32_t sampleRate = 48000;
    int32_t channels = 1;
    aaudio_channel_mask_t channelMask = AAUDIO_CHANNEL_MONO;
    aaudio_format_t format = AAUDIO_FORMAT_PCM_FLOAT;
    bool isFloat = true;
    int32_t burstFrames = 480;
    int32_t requestedCallbackFrames = 0;
    int32_t bufferCapacityFrames = 1920;
    std::atomic<int32_t> bufferSizeFrames{960};
    aaudio_performance_mode_t performanceMode = AAUDIO_PERFORMANCE_MODE_LOW_LATENCY;
    aaudio_sharing_mode_t sharingMode = AAUDIO_SHARING_MODE_SHARED;
    aaudio_input_preset_t inputPreset = AAUDIO_INPUT_PRESET_VOICE_COMMUNICATION;
    aaudio_usage_t usage = AAUDIO_USAGE_MEDIA;
    aaudio_content_type_t contentType = AAUDIO_CONTENT_TYPE_SPEECH;
    int32_t deviceId = 1;
    aaudio_session_id_t sessionId = 1;

    std::atomic<bool> stopRequested{false};
    std::atomic<aaudio_stream_state_t> state{AAUDIO_STREAM_STATE_OPEN};
    std::atomic<int64_t> framesRead{0};
    std::atomic<int64_t> lastTimestampNs{0};
    std::thread worker;
    double pollPhase = 0.0;
    std::chrono::steady_clock::time_point nextPollDeadline{};

    void stopWorker() {
        stopRequested.store(true, std::memory_order_release);
        if (worker.joinable()) {
            if (worker.get_id() == std::this_thread::get_id()) {
                worker.detach();
            } else {
                worker.join();
            }
        }
    }

    ~VirtualInputStream() {
        stopWorker();
    }
};

struct StreamPhaseState {
    double phaseState = 0.0;
};

std::mutex gStateMutex;
std::unordered_map<AAudioStreamBuilder*, BuilderConfig> gBuilders;
std::unordered_map<AAudioStream*, std::shared_ptr<CallbackProxyContext>> gStreamContexts;
std::unordered_map<AAudioStream*, int32_t> gStreamRequestedFrames;
std::unordered_map<void*, std::weak_ptr<CallbackProxyContext>> gContextLookup;
std::unordered_map<AAudioStream*, std::shared_ptr<VirtualInputStream>> gVirtualStreams;
std::unordered_map<AAudioStream*, StreamPhaseState> gReadPhaseMap;

void pruneExpiredContextsLocked() {
    for (auto it = gContextLookup.begin(); it != gContextLookup.end();) {
        if (it->second.expired()) {
            it = gContextLookup.erase(it);
        } else {
            ++it;
        }
    }
}

std::shared_ptr<VirtualInputStream> findVirtualStream(AAudioStream* stream) {
    if (!stream) return nullptr;
    std::lock_guard<std::mutex> lock(gStateMutex);
    auto it = gVirtualStreams.find(stream);
    return (it != gVirtualStreams.end()) ? it->second : nullptr;
}

bool isVirtualMicReady() {
    auto& client = NativeSocketClient::instance();
    return client.isActive() || client.isConnectedAndEnabled();
}

void replaceAAudioInputBuffer(
    AAudioStream* stream,
    void* buffer,
    int32_t frames,
    double* phaseState
) {
    if (!stream || !buffer || frames <= 0) return;
    if (AAudioStream_getDirection(stream) != AAUDIO_DIRECTION_INPUT) return;

    const aaudio_format_t fmt = AAudioStream_getFormat(stream);
    bool isFloat = false;
    if (fmt == AAUDIO_FORMAT_PCM_FLOAT) {
        isFloat = true;
    } else if (fmt == AAUDIO_FORMAT_PCM_I16) {
        isFloat = false;
    } else {
        return;
    }

    const int32_t rate = AAudioStream_getSampleRate(stream);
    const int32_t channels = AAudioStream_getChannelCount(stream);
    if (rate <= 0 || channels < 1 || channels > 2) return;

    const bool replaced = NativeSocketClient::instance().pullResampled(
        buffer,
        frames,
        rate,
        channels,
        isFloat,
        phaseState
    );
    if (replaced) {
        static std::atomic<bool> loggedOnce{false};
        if (!loggedOnce.exchange(true, std::memory_order_relaxed)) {
            __android_log_print(
                ANDROID_LOG_INFO,
                kLogTag,
                "First AAudio input buffer replaced (%d Hz, %d ch, float=%d, frames=%d)",
                rate, channels, isFloat, frames
            );
        }
    }
}

void virtualCallbackLoop(std::shared_ptr<VirtualInputStream> virt) {
    setpriority(PRIO_PROCESS, 0, -16);

    const int32_t frames = virt->burstFrames;
    const int32_t rate = virt->sampleRate;
    const int32_t ch = virt->channels;
    const bool isFloat = virt->isFloat;
    const size_t bytesPerFrame = static_cast<size_t>(ch) * (isFloat ? sizeof(float) : sizeof(int16_t));
    std::vector<float> alignedBuf((static_cast<size_t>(frames) * bytesPerFrame + 15) / sizeof(float) + 16, 0.0f);
    void* bufPtr = alignedBuf.data();
    const size_t bufBytes = static_cast<size_t>(frames) * bytesPerFrame;

    const auto periodNs = std::chrono::nanoseconds(
        (static_cast<int64_t>(frames) * 1000000000LL) / static_cast<int64_t>(rate)
    );
    auto nextWake = std::chrono::steady_clock::now() + periodNs;

    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "Started virtualized AAudio input callback loop (%d Hz, %d ch, float=%d, frames=%d, pureVirt=%d)",
        rate, ch, isFloat, frames, virt->isPureVirtual
    );

    bool loggedFirst = false;
    while (!virt->stopRequested.load(std::memory_order_acquire)) {
        std::this_thread::sleep_until(nextWake);
        nextWake += periodNs;
        const auto now = std::chrono::steady_clock::now();
        if (now - nextWake > std::chrono::milliseconds(100)) {
            nextWake = now + periodNs;
        }

        if (virt->stopRequested.load(std::memory_order_acquire)) {
            break;
        }

        bool ok = false;
        if (virt->cbCtx) {
            std::lock_guard<std::mutex> pLock(virt->cbCtx->phaseMutex);
            ok = NativeSocketClient::instance().pullResampled(
                bufPtr,
                frames,
                rate,
                ch,
                isFloat,
                &virt->cbCtx->phaseState
            );
        }
        if (!ok) {
            std::memset(bufPtr, 0, bufBytes);
        } else if (!loggedFirst) {
            loggedFirst = true;
            __android_log_print(
                ANDROID_LOG_INFO,
                kLogTag,
                "First virtualized AAudio callback delivered (%d Hz, %d ch, float=%d, frames=%d)",
                rate, ch, isFloat, frames
            );
        }

        virt->framesRead.fetch_add(frames, std::memory_order_relaxed);
        virt->lastTimestampNs.store(getClockNs(CLOCK_MONOTONIC), std::memory_order_relaxed);

        if (virt->cbCtx && virt->cbCtx->origCallback) {
            const aaudio_data_callback_result_t cbRes = virt->cbCtx->origCallback(
                virt->stream,
                virt->cbCtx->origUserData,
                bufPtr,
                frames
            );
            if (cbRes == AAUDIO_CALLBACK_RESULT_STOP) {
                virt->state.store(AAUDIO_STREAM_STATE_STOPPED, std::memory_order_release);
                break;
            }
        }
    }
}

aaudio_data_callback_result_t proxyAAudioDataCallback(
    AAudioStream* stream,
    void* userData,
    void* audioData,
    int32_t numFrames
) {
    std::shared_ptr<CallbackProxyContext> ctx;
    {
        std::lock_guard<std::mutex> lock(gStateMutex);
        auto it = gContextLookup.find(userData);
        if (it != gContextLookup.end()) {
            ctx = it->second.lock();
        }
        if (!ctx && stream) {
            auto sIt = gStreamContexts.find(stream);
            if (sIt != gStreamContexts.end()) {
                ctx = sIt->second;
            }
        }
    }

    if (!ctx || !ctx->origCallback) {
        return AAUDIO_CALLBACK_RESULT_STOP;
    }

    if (stream && audioData && numFrames > 0 &&
        AAudioStream_getDirection(stream) == AAUDIO_DIRECTION_INPUT) {
        std::lock_guard<std::mutex> pLock(ctx->phaseMutex);
        replaceAAudioInputBuffer(stream, audioData, numFrames, &ctx->phaseState);
    }

    return ctx->origCallback(stream, ctx->origUserData, audioData, numFrames);
}

// ---- AAudioStreamBuilder setters (record configuration for pure-virtual openStream) ----

void hookedSetDirection(AAudioStreamBuilder* builder, aaudio_direction_t direction) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].direction = direction;
    }
    DYN_SH_CALL_PREV(hookedSetDirection, builder, direction);
}

void hookedSetSampleRate(AAudioStreamBuilder* builder, int32_t sampleRate) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].sampleRate = sampleRate;
    }
    DYN_SH_CALL_PREV(hookedSetSampleRate, builder, sampleRate);
}

void hookedSetChannelCount(AAudioStreamBuilder* builder, int32_t channelCount) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].channelCount = channelCount;
    }
    DYN_SH_CALL_PREV(hookedSetChannelCount, builder, channelCount);
}

void hookedSetSamplesPerFrame(AAudioStreamBuilder* builder, int32_t samplesPerFrame) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].channelCount = samplesPerFrame;
    }
    DYN_SH_CALL_PREV(hookedSetSamplesPerFrame, builder, samplesPerFrame);
}

void hookedSetChannelMask(AAudioStreamBuilder* builder, aaudio_channel_mask_t channelMask) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].channelMask = channelMask;
        if (channelMask == AAUDIO_CHANNEL_STEREO) {
            gBuilders[builder].channelCount = 2;
        } else if (channelMask == AAUDIO_CHANNEL_MONO) {
            gBuilders[builder].channelCount = 1;
        }
    }
    DYN_SH_CALL_PREV(hookedSetChannelMask, builder, channelMask);
}

void hookedSetFormat(AAudioStreamBuilder* builder, aaudio_format_t format) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].format = format;
    }
    DYN_SH_CALL_PREV(hookedSetFormat, builder, format);
}

void hookedSetSharingMode(AAudioStreamBuilder* builder, aaudio_sharing_mode_t sharingMode) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].sharingMode = sharingMode;
    }
    if (sharingMode == AAUDIO_SHARING_MODE_EXCLUSIVE && isVirtualMicReady()) {
        sharingMode = AAUDIO_SHARING_MODE_SHARED;
    }
    DYN_SH_CALL_PREV(hookedSetSharingMode, builder, sharingMode);
}

void hookedSetPerformanceMode(AAudioStreamBuilder* builder, aaudio_performance_mode_t mode) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].performanceMode = mode;
    }
    DYN_SH_CALL_PREV(hookedSetPerformanceMode, builder, mode);
}

void hookedSetBufferCapacityInFrames(AAudioStreamBuilder* builder, int32_t numFrames) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].bufferCapacityFrames = numFrames;
    }
    DYN_SH_CALL_PREV(hookedSetBufferCapacityInFrames, builder, numFrames);
}

void hookedSetFramesPerDataCallback(AAudioStreamBuilder* builder, int32_t numFrames) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].framesPerDataCallback = numFrames;
    }
    DYN_SH_CALL_PREV(hookedSetFramesPerDataCallback, builder, numFrames);
}

void hookedSetInputPreset(AAudioStreamBuilder* builder, aaudio_input_preset_t inputPreset) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].inputPreset = inputPreset;
    }
    DYN_SH_CALL_PREV(hookedSetInputPreset, builder, inputPreset);
}

void hookedSetUsage(AAudioStreamBuilder* builder, aaudio_usage_t usage) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].usage = usage;
    }
    DYN_SH_CALL_PREV(hookedSetUsage, builder, usage);
}

void hookedSetContentType(AAudioStreamBuilder* builder, aaudio_content_type_t contentType) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].contentType = contentType;
    }
    DYN_SH_CALL_PREV(hookedSetContentType, builder, contentType);
}

void hookedSetDeviceId(AAudioStreamBuilder* builder, int32_t deviceId) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].deviceId = deviceId;
    }
    DYN_SH_CALL_PREV(hookedSetDeviceId, builder, deviceId);
}

void hookedSetSessionId(AAudioStreamBuilder* builder, aaudio_session_id_t sessionId) {
    DYN_SH_STACK_SCOPE();
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].sessionId = sessionId;
    }
    DYN_SH_CALL_PREV(hookedSetSessionId, builder, sessionId);
}

void hookedSetDataCallback(
    AAudioStreamBuilder* builder,
    AAudioStream_dataCallback callback,
    void* userData
) {
    DYN_SH_STACK_SCOPE();

    if (!builder || !callback) {
        if (builder) {
            std::lock_guard<std::mutex> lock(gStateMutex);
            gBuilders[builder].cbCtx.reset();
            pruneExpiredContextsLocked();
        }
        DYN_SH_CALL_PREV(hookedSetDataCallback, builder, callback, userData);
        return;
    }

    auto ctx = std::make_shared<CallbackProxyContext>();
    ctx->origCallback = callback;
    ctx->origUserData = userData;
    void* rawKey = ctx.get();

    {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders[builder].cbCtx = ctx;
        gContextLookup[rawKey] = ctx;
        pruneExpiredContextsLocked();
    }

    DYN_SH_CALL_PREV(hookedSetDataCallback, builder, proxyAAudioDataCallback, rawKey);
}

// ---- Pure-Virtual AAudioStreamBuilder_openStream (NEVER touches hardware mic / MMAP!) ----

aaudio_result_t hookedOpenStream(AAudioStreamBuilder* builder, AAudioStream** stream) {
    DYN_SH_STACK_SCOPE();

    BuilderConfig cfg{};
    bool hasBuilderCfg = false;
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        auto it = gBuilders.find(builder);
        if (it != gBuilders.end()) {
            cfg = it->second;
            hasBuilderCfg = true;
        }
    }

    // CRITICAL FOR ANDROID 14/15 (Brave / Chromium AAudio MMAP):
    // Completely virtualize INPUT stream creation so audioserver / AudioPolicyService NEVER
    // opens an MMAP or hardware AudioRecord client for the target app and NEVER silences HiResMic!
    if (hasBuilderCfg && stream && cfg.direction == AAUDIO_DIRECTION_INPUT && isVirtualMicReady()) {
        auto virt = std::make_shared<VirtualInputStream>();
        virt->isPureVirtual = true;
        virt->cbCtx = cfg.cbCtx;

        const int32_t rate = (cfg.sampleRate >= 8000 && cfg.sampleRate <= 192000) ? cfg.sampleRate : 48000;
        const int32_t ch = (cfg.channelCount == 2) ? 2 : 1;
        const aaudio_format_t fmt = (cfg.format == AAUDIO_FORMAT_PCM_I16)
            ? AAUDIO_FORMAT_PCM_I16
            : AAUDIO_FORMAT_PCM_FLOAT;

        int32_t burst = cfg.framesPerDataCallback;
        if (burst < 64 || burst > 4096) {
            burst = std::max(192, rate / 100); // 10 ms default burst (480 @ 48 kHz)
        }
        const int32_t cap = std::max(cfg.bufferCapacityFrames, burst * 4);
        const int32_t bufSize = std::min(cap, burst * 2);

        virt->sampleRate = rate;
        virt->channels = ch;
        virt->channelMask = (cfg.channelMask != AAUDIO_UNSPECIFIED)
            ? cfg.channelMask
            : ((ch == 2) ? AAUDIO_CHANNEL_STEREO : AAUDIO_CHANNEL_MONO);
        virt->format = fmt;
        virt->isFloat = (fmt == AAUDIO_FORMAT_PCM_FLOAT);
        virt->burstFrames = burst;
        virt->requestedCallbackFrames = cfg.framesPerDataCallback;
        virt->bufferCapacityFrames = cap;
        virt->bufferSizeFrames.store(bufSize, std::memory_order_relaxed);
        virt->performanceMode = (cfg.performanceMode != AAUDIO_PERFORMANCE_MODE_NONE)
            ? cfg.performanceMode
            : AAUDIO_PERFORMANCE_MODE_LOW_LATENCY;
        virt->sharingMode = AAUDIO_SHARING_MODE_SHARED;
        virt->inputPreset = cfg.inputPreset;
        virt->usage = cfg.usage;
        virt->contentType = cfg.contentType;
        virt->deviceId = (cfg.deviceId > 0) ? cfg.deviceId : 1;
        virt->sessionId = (cfg.sessionId > 0) ? cfg.sessionId : 1;
        virt->state.store(AAUDIO_STREAM_STATE_OPEN, std::memory_order_release);
        virt->lastTimestampNs.store(getClockNs(CLOCK_MONOTONIC), std::memory_order_relaxed);

        // Unique synthetic handle backed by shared_ptr in gVirtualStreams (never dereferenced by libaaudio!)
        auto* fakeStream = reinterpret_cast<AAudioStream*>(virt.get());
        virt->stream = fakeStream;

        {
            std::lock_guard<std::mutex> lock(gStateMutex);
            gVirtualStreams[fakeStream] = virt;
        }

        *stream = fakeStream;
        __android_log_print(
            ANDROID_LOG_INFO,
            kLogTag,
            "Pure-virtualized AAudioStreamBuilder_openStream (INPUT %d Hz, %d ch, fmt=%d, burst=%d) — hardware mic untouched",
            rate, ch, static_cast<int>(fmt), burst
        );
        return AAUDIO_OK;
    }

    const aaudio_result_t res = DYN_SH_CALL_PREV(hookedOpenStream, builder, stream);
    if (res == AAUDIO_OK && hasBuilderCfg && stream && *stream) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        if (cfg.cbCtx) {
            gStreamContexts[*stream] = cfg.cbCtx;
        }
        if (cfg.framesPerDataCallback > 0) {
            gStreamRequestedFrames[*stream] = cfg.framesPerDataCallback;
        }
    }
    return res;
}

aaudio_result_t hookedBuilderDelete(AAudioStreamBuilder* builder) {
    DYN_SH_STACK_SCOPE();

    const aaudio_result_t res = DYN_SH_CALL_PREV(hookedBuilderDelete, builder);
    if (builder) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gBuilders.erase(builder);
        pruneExpiredContextsLocked();
    }
    return res;
}

// ---- AAudioStream lifecycle hooks ----

aaudio_result_t hookedRequestStart(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();

    // Case 1: Pure-virtual input stream created in hookedOpenStream()
    if (auto virt = findVirtualStream(stream)) {
        virt->stopWorker();
        virt->stopRequested.store(false, std::memory_order_release);
        virt->lastTimestampNs.store(getClockNs(CLOCK_MONOTONIC), std::memory_order_relaxed);
        virt->state.store(AAUDIO_STREAM_STATE_STARTED, std::memory_order_release);
        if (virt->cbCtx && virt->cbCtx->origCallback) {
            virt->worker = std::thread(virtualCallbackLoop, virt);
        }
        return AAUDIO_OK;
    }

    // Case 2: Stream was opened before HiResMic started, but HiResMic is active now
    if (stream && AAudioStream_getDirection(stream) == AAUDIO_DIRECTION_INPUT && isVirtualMicReady()) {
        const aaudio_format_t fmt = AAudioStream_getFormat(stream);
        if (fmt == AAUDIO_FORMAT_PCM_I16 || fmt == AAUDIO_FORMAT_PCM_FLOAT) {
            int32_t rate = AAudioStream_getSampleRate(stream);
            int32_t ch = AAudioStream_getChannelCount(stream);
            if (rate <= 0) rate = 48000;
            if (ch < 1 || ch > 2) ch = 1;

            int32_t requestedFrames = 0;
            std::shared_ptr<CallbackProxyContext> cbCtx;
            {
                std::lock_guard<std::mutex> lock(gStateMutex);
                auto cIt = gStreamContexts.find(stream);
                if (cIt != gStreamContexts.end()) cbCtx = cIt->second;
                auto fIt = gStreamRequestedFrames.find(stream);
                if (fIt != gStreamRequestedFrames.end()) requestedFrames = fIt->second;
            }

            int32_t burst = requestedFrames;
            if (burst <= 0) burst = AAudioStream_getFramesPerDataCallback(stream);
            if (burst <= 0) burst = AAudioStream_getFramesPerBurst(stream);
            if (burst < 64 || burst > 4096) burst = std::max(128, rate / 100);

            auto virt = std::make_shared<VirtualInputStream>();
            virt->stream = stream;
            virt->isPureVirtual = false;
            virt->sampleRate = rate;
            virt->channels = ch;
            virt->format = fmt;
            virt->isFloat = (fmt == AAUDIO_FORMAT_PCM_FLOAT);
            virt->burstFrames = burst;
            virt->requestedCallbackFrames = requestedFrames;
            virt->bufferCapacityFrames = std::max(burst * 4, AAudioStream_getBufferCapacityInFrames(stream));
            virt->bufferSizeFrames.store(std::max(burst, AAudioStream_getBufferSizeInFrames(stream)), std::memory_order_relaxed);
            virt->cbCtx = cbCtx;
            virt->lastTimestampNs.store(getClockNs(CLOCK_MONOTONIC), std::memory_order_relaxed);
            virt->state.store(AAUDIO_STREAM_STATE_STARTED, std::memory_order_release);

            {
                std::lock_guard<std::mutex> lock(gStateMutex);
                gVirtualStreams[stream] = virt;
            }

            if (cbCtx && cbCtx->origCallback) {
                virt->worker = std::thread(virtualCallbackLoop, virt);
            }
            return AAUDIO_OK;
        }
    }

    return DYN_SH_CALL_PREV(hookedRequestStart, stream);
}

aaudio_result_t hookedRequestStop(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();

    if (auto virt = findVirtualStream(stream)) {
        virt->stopRequested.store(true, std::memory_order_release);
        virt->state.store(AAUDIO_STREAM_STATE_STOPPED, std::memory_order_release);
        return AAUDIO_OK;
    }
    return DYN_SH_CALL_PREV(hookedRequestStop, stream);
}

aaudio_result_t hookedRequestPause(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();

    if (auto virt = findVirtualStream(stream)) {
        virt->stopRequested.store(true, std::memory_order_release);
        virt->state.store(AAUDIO_STREAM_STATE_PAUSED, std::memory_order_release);
        return AAUDIO_OK;
    }
    return DYN_SH_CALL_PREV(hookedRequestPause, stream);
}

aaudio_result_t hookedRequestFlush(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();

    if (auto virt = findVirtualStream(stream)) {
        if (virt->isPureVirtual) return AAUDIO_OK;
    }
    return DYN_SH_CALL_PREV(hookedRequestFlush, stream);
}

aaudio_result_t hookedStreamRelease(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();

    if (auto virt = findVirtualStream(stream)) {
        virt->stopWorker();
        virt->state.store(AAUDIO_STREAM_STATE_CLOSED, std::memory_order_release);
        if (virt->isPureVirtual) {
            return AAUDIO_OK;
        }
    }
    return DYN_SH_CALL_PREV(hookedStreamRelease, stream);
}

aaudio_result_t hookedStreamClose(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();

    std::shared_ptr<VirtualInputStream> virt;
    if (stream) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        auto vIt = gVirtualStreams.find(stream);
        if (vIt != gVirtualStreams.end()) {
            virt = vIt->second;
            gVirtualStreams.erase(vIt);
        }
    }
    if (virt) {
        virt->stopWorker();
        virt->state.store(AAUDIO_STREAM_STATE_CLOSED, std::memory_order_release);
        if (virt->isPureVirtual) {
            std::lock_guard<std::mutex> lock(gStateMutex);
            pruneExpiredContextsLocked();
            return AAUDIO_OK;
        }
    }

    const aaudio_result_t res = DYN_SH_CALL_PREV(hookedStreamClose, stream);
    if (stream) {
        std::lock_guard<std::mutex> lock(gStateMutex);
        gStreamContexts.erase(stream);
        gStreamRequestedFrames.erase(stream);
        gReadPhaseMap.erase(stream);
        pruneExpiredContextsLocked();
    }
    return res;
}

// ---- AAudioStream state, timing & getter hooks ----

aaudio_stream_state_t hookedGetState(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) {
        return virt->state.load(std::memory_order_acquire);
    }
    return DYN_SH_CALL_PREV(hookedGetState, stream);
}

aaudio_result_t hookedWaitForStateChange(
    AAudioStream* stream,
    aaudio_stream_state_t inputState,
    aaudio_stream_state_t* nextState,
    int64_t timeoutNanoseconds
) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) {
        if (nextState) {
            *nextState = virt->state.load(std::memory_order_acquire);
        }
        return AAUDIO_OK;
    }
    return DYN_SH_CALL_PREV(hookedWaitForStateChange, stream, inputState, nextState, timeoutNanoseconds);
}

aaudio_direction_t hookedGetDirection(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (findVirtualStream(stream)) return AAUDIO_DIRECTION_INPUT;
    return DYN_SH_CALL_PREV(hookedGetDirection, stream);
}

int32_t hookedGetSampleRate(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->sampleRate;
    return DYN_SH_CALL_PREV(hookedGetSampleRate, stream);
}

int32_t hookedGetHardwareSampleRate(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->sampleRate;
    return DYN_SH_CALL_PREV(hookedGetHardwareSampleRate, stream);
}

int32_t hookedGetChannelCount(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->channels;
    return DYN_SH_CALL_PREV(hookedGetChannelCount, stream);
}

int32_t hookedGetHardwareChannelCount(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->channels;
    return DYN_SH_CALL_PREV(hookedGetHardwareChannelCount, stream);
}

int32_t hookedGetSamplesPerFrame(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->channels;
    return DYN_SH_CALL_PREV(hookedGetSamplesPerFrame, stream);
}

aaudio_channel_mask_t hookedGetChannelMask(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->channelMask;
    return DYN_SH_CALL_PREV(hookedGetChannelMask, stream);
}

aaudio_format_t hookedGetFormat(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->format;
    return DYN_SH_CALL_PREV(hookedGetFormat, stream);
}

aaudio_format_t hookedGetHardwareFormat(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->format;
    return DYN_SH_CALL_PREV(hookedGetHardwareFormat, stream);
}

int32_t hookedGetFramesPerBurst(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->burstFrames;
    return DYN_SH_CALL_PREV(hookedGetFramesPerBurst, stream);
}

int32_t hookedGetFramesPerDataCallback(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) {
        return virt->requestedCallbackFrames > 0 ? virt->requestedCallbackFrames : virt->burstFrames;
    }
    return DYN_SH_CALL_PREV(hookedGetFramesPerDataCallback, stream);
}

int32_t hookedGetBufferCapacityInFrames(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->bufferCapacityFrames;
    return DYN_SH_CALL_PREV(hookedGetBufferCapacityInFrames, stream);
}

int32_t hookedGetBufferSizeInFrames(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->bufferSizeFrames.load(std::memory_order_relaxed);
    return DYN_SH_CALL_PREV(hookedGetBufferSizeInFrames, stream);
}

aaudio_result_t hookedSetBufferSizeInFrames(AAudioStream* stream, int32_t numFrames) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) {
        const int32_t clamped = std::clamp(numFrames, virt->burstFrames, virt->bufferCapacityFrames);
        virt->bufferSizeFrames.store(clamped, std::memory_order_relaxed);
        return clamped;
    }
    return DYN_SH_CALL_PREV(hookedSetBufferSizeInFrames, stream, numFrames);
}

aaudio_performance_mode_t hookedGetPerformanceMode(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->performanceMode;
    return DYN_SH_CALL_PREV(hookedGetPerformanceMode, stream);
}

aaudio_sharing_mode_t hookedGetSharingMode(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->sharingMode;
    return DYN_SH_CALL_PREV(hookedGetSharingMode, stream);
}

int32_t hookedGetDeviceId(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->deviceId;
    return DYN_SH_CALL_PREV(hookedGetDeviceId, stream);
}

aaudio_session_id_t hookedGetSessionId(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->sessionId;
    return DYN_SH_CALL_PREV(hookedGetSessionId, stream);
}

aaudio_input_preset_t hookedGetInputPreset(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->inputPreset;
    return DYN_SH_CALL_PREV(hookedGetInputPreset, stream);
}

aaudio_usage_t hookedGetUsage(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->usage;
    return DYN_SH_CALL_PREV(hookedGetUsage, stream);
}

aaudio_content_type_t hookedGetContentType(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) return virt->contentType;
    return DYN_SH_CALL_PREV(hookedGetContentType, stream);
}

int64_t hookedGetFramesRead(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) {
        return virt->framesRead.load(std::memory_order_relaxed);
    }
    return DYN_SH_CALL_PREV(hookedGetFramesRead, stream);
}

int64_t hookedGetFramesWritten(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) {
        return virt->framesRead.load(std::memory_order_relaxed);
    }
    return DYN_SH_CALL_PREV(hookedGetFramesWritten, stream);
}

int32_t hookedGetXRunCount(AAudioStream* stream) {
    DYN_SH_STACK_SCOPE();
    if (findVirtualStream(stream)) return 0;
    return DYN_SH_CALL_PREV(hookedGetXRunCount, stream);
}

aaudio_result_t hookedGetTimestamp(
    AAudioStream* stream,
    clockid_t clockid,
    int64_t* framePosition,
    int64_t* timeNanoseconds
) {
    DYN_SH_STACK_SCOPE();
    if (auto virt = findVirtualStream(stream)) {
        if (framePosition) {
            *framePosition = virt->framesRead.load(std::memory_order_relaxed);
        }
        if (timeNanoseconds) {
            *timeNanoseconds = getClockNs(clockid);
        }
        return AAUDIO_OK;
    }
    return DYN_SH_CALL_PREV(hookedGetTimestamp, stream, clockid, framePosition, timeNanoseconds);
}

aaudio_result_t hookedAAudioStreamRead(
    AAudioStream* stream,
    void* buffer,
    int32_t numFrames,
    int64_t timeoutNanoseconds
) {
    DYN_SH_STACK_SCOPE();

    if (auto virt = findVirtualStream(stream)) {
        if (!buffer || numFrames <= 0) return 0;
        const auto periodNs = std::chrono::nanoseconds(
            (static_cast<int64_t>(numFrames) * 1000000000LL) / static_cast<int64_t>(virt->sampleRate)
        );
        const auto now = std::chrono::steady_clock::now();
        if (virt->nextPollDeadline.time_since_epoch().count() == 0 ||
            now - virt->nextPollDeadline > std::chrono::milliseconds(100)) {
            virt->nextPollDeadline = now + periodNs;
        } else {
            virt->nextPollDeadline += periodNs;
        }
        if (virt->nextPollDeadline > now) {
            std::this_thread::sleep_until(virt->nextPollDeadline);
        }

        const bool ok = NativeSocketClient::instance().pullResampled(
            buffer,
            numFrames,
            virt->sampleRate,
            virt->channels,
            virt->isFloat,
            &virt->pollPhase
        );
        if (!ok) {
            const size_t totalBytes = static_cast<size_t>(numFrames) *
                static_cast<size_t>(virt->channels) *
                (virt->isFloat ? sizeof(float) : sizeof(int16_t));
            std::memset(buffer, 0, totalBytes);
        }
        virt->framesRead.fetch_add(numFrames, std::memory_order_relaxed);
        virt->lastTimestampNs.store(getClockNs(CLOCK_MONOTONIC), std::memory_order_relaxed);
        return numFrames;
    }

    const aaudio_result_t framesRead = DYN_SH_CALL_PREV(
        hookedAAudioStreamRead, stream, buffer, numFrames, timeoutNanoseconds
    );

    if (framesRead > 0 && stream && buffer &&
        AAudioStream_getDirection(stream) == AAUDIO_DIRECTION_INPUT) {
        double phase = 0.0;
        {
            std::lock_guard<std::mutex> lock(gStateMutex);
            phase = gReadPhaseMap[stream].phaseState;
        }
        replaceAAudioInputBuffer(stream, buffer, framesRead, &phase);
        {
            std::lock_guard<std::mutex> lock(gStateMutex);
            gReadPhaseMap[stream].phaseState = phase;
        }
    }
    return framesRead;
}

} // namespace

bool installAAudioHooks() {
    const auto& sh = shadowHookApi();
    if (!sh.hookSymName) return false;

    // Pre-load libaaudio.so so ShadowHook patches the live mapped library immediately
    // (Chromium / Brave otherwise loads libaaudio.so lazily via dlopen).
    void* aaudioLib = dlopen("libaaudio.so", RTLD_NOW | RTLD_GLOBAL);
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Preloaded libaaudio.so handle=%p", aaudioLib);

    auto hook = [&](const char* sym, void* fn) -> bool {
        return sh.hookSymName("libaaudio.so", sym, fn, nullptr) != nullptr;
    };

    int count = 0;
    // Builder hooks
    count += hook("AAudioStreamBuilder_setDirection", reinterpret_cast<void*>(hookedSetDirection));
    count += hook("AAudioStreamBuilder_setSampleRate", reinterpret_cast<void*>(hookedSetSampleRate));
    count += hook("AAudioStreamBuilder_setChannelCount", reinterpret_cast<void*>(hookedSetChannelCount));
    count += hook("AAudioStreamBuilder_setSamplesPerFrame", reinterpret_cast<void*>(hookedSetSamplesPerFrame));
    count += hook("AAudioStreamBuilder_setChannelMask", reinterpret_cast<void*>(hookedSetChannelMask));
    count += hook("AAudioStreamBuilder_setFormat", reinterpret_cast<void*>(hookedSetFormat));
    count += hook("AAudioStreamBuilder_setSharingMode", reinterpret_cast<void*>(hookedSetSharingMode));
    count += hook("AAudioStreamBuilder_setPerformanceMode", reinterpret_cast<void*>(hookedSetPerformanceMode));
    count += hook("AAudioStreamBuilder_setBufferCapacityInFrames", reinterpret_cast<void*>(hookedSetBufferCapacityInFrames));
    count += hook("AAudioStreamBuilder_setFramesPerDataCallback", reinterpret_cast<void*>(hookedSetFramesPerDataCallback));
    count += hook("AAudioStreamBuilder_setInputPreset", reinterpret_cast<void*>(hookedSetInputPreset));
    count += hook("AAudioStreamBuilder_setUsage", reinterpret_cast<void*>(hookedSetUsage));
    count += hook("AAudioStreamBuilder_setContentType", reinterpret_cast<void*>(hookedSetContentType));
    count += hook("AAudioStreamBuilder_setDeviceId", reinterpret_cast<void*>(hookedSetDeviceId));
    count += hook("AAudioStreamBuilder_setSessionId", reinterpret_cast<void*>(hookedSetSessionId));
    count += hook("AAudioStreamBuilder_setDataCallback", reinterpret_cast<void*>(hookedSetDataCallback));
    const bool openOk = hook("AAudioStreamBuilder_openStream", reinterpret_cast<void*>(hookedOpenStream));
    count += openOk;
    count += hook("AAudioStreamBuilder_delete", reinterpret_cast<void*>(hookedBuilderDelete));

    // Stream lifecycle hooks
    const bool startOk = hook("AAudioStream_requestStart", reinterpret_cast<void*>(hookedRequestStart));
    count += startOk;
    count += hook("AAudioStream_requestStop", reinterpret_cast<void*>(hookedRequestStop));
    count += hook("AAudioStream_requestPause", reinterpret_cast<void*>(hookedRequestPause));
    count += hook("AAudioStream_requestFlush", reinterpret_cast<void*>(hookedRequestFlush));
    count += hook("AAudioStream_release", reinterpret_cast<void*>(hookedStreamRelease));
    count += hook("AAudioStream_close", reinterpret_cast<void*>(hookedStreamClose));
    const bool readOk = hook("AAudioStream_read", reinterpret_cast<void*>(hookedAAudioStreamRead));
    count += readOk;

    // Stream getters/setters/timing hooks (for pure-virtual stream handles)
    count += hook("AAudioStream_getState", reinterpret_cast<void*>(hookedGetState));
    count += hook("AAudioStream_waitForStateChange", reinterpret_cast<void*>(hookedWaitForStateChange));
    count += hook("AAudioStream_getDirection", reinterpret_cast<void*>(hookedGetDirection));
    count += hook("AAudioStream_getSampleRate", reinterpret_cast<void*>(hookedGetSampleRate));
    count += hook("AAudioStream_getHardwareSampleRate", reinterpret_cast<void*>(hookedGetHardwareSampleRate));
    count += hook("AAudioStream_getChannelCount", reinterpret_cast<void*>(hookedGetChannelCount));
    count += hook("AAudioStream_getHardwareChannelCount", reinterpret_cast<void*>(hookedGetHardwareChannelCount));
    count += hook("AAudioStream_getSamplesPerFrame", reinterpret_cast<void*>(hookedGetSamplesPerFrame));
    count += hook("AAudioStream_getChannelMask", reinterpret_cast<void*>(hookedGetChannelMask));
    count += hook("AAudioStream_getFormat", reinterpret_cast<void*>(hookedGetFormat));
    count += hook("AAudioStream_getHardwareFormat", reinterpret_cast<void*>(hookedGetHardwareFormat));
    count += hook("AAudioStream_getFramesPerBurst", reinterpret_cast<void*>(hookedGetFramesPerBurst));
    count += hook("AAudioStream_getFramesPerDataCallback", reinterpret_cast<void*>(hookedGetFramesPerDataCallback));
    count += hook("AAudioStream_getBufferCapacityInFrames", reinterpret_cast<void*>(hookedGetBufferCapacityInFrames));
    count += hook("AAudioStream_getBufferSizeInFrames", reinterpret_cast<void*>(hookedGetBufferSizeInFrames));
    count += hook("AAudioStream_setBufferSizeInFrames", reinterpret_cast<void*>(hookedSetBufferSizeInFrames));
    count += hook("AAudioStream_getPerformanceMode", reinterpret_cast<void*>(hookedGetPerformanceMode));
    count += hook("AAudioStream_getSharingMode", reinterpret_cast<void*>(hookedGetSharingMode));
    count += hook("AAudioStream_getDeviceId", reinterpret_cast<void*>(hookedGetDeviceId));
    count += hook("AAudioStream_getSessionId", reinterpret_cast<void*>(hookedGetSessionId));
    count += hook("AAudioStream_getInputPreset", reinterpret_cast<void*>(hookedGetInputPreset));
    count += hook("AAudioStream_getUsage", reinterpret_cast<void*>(hookedGetUsage));
    count += hook("AAudioStream_getContentType", reinterpret_cast<void*>(hookedGetContentType));
    count += hook("AAudioStream_getFramesRead", reinterpret_cast<void*>(hookedGetFramesRead));
    count += hook("AAudioStream_getFramesWritten", reinterpret_cast<void*>(hookedGetFramesWritten));
    count += hook("AAudioStream_getXRunCount", reinterpret_cast<void*>(hookedGetXRunCount));
    count += hook("AAudioStream_getTimestamp", reinterpret_cast<void*>(hookedGetTimestamp));

    const bool ok = openOk || startOk || readOk;
    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "Pure-virtual AAudio hooks installed: %d symbols hooked (open=%d start=%d read=%d)",
        count, openOk, startOk, readOk
    );
    return ok;
}

} // namespace hiresmic::hook
