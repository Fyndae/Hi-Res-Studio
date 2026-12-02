#include "opensles_hook.h"
#include "native_socket_client.h"
#include "shadowhook_dyn.h"

#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>
#include <android/log.h>
#include <dlfcn.h>
#include <sys/resource.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstring>
#include <deque>
#include <memory>
#include <mutex>
#include <thread>
#include <unordered_map>

namespace hiresmic::hook {

namespace {

constexpr const char* kLogTag = "HiResMic-OpenSLHook";
constexpr size_t kMaxQueuedBuffers = 32;

struct QueuedBuffer {
    void* ptr = nullptr;
    SLuint32 sizeBytes = 0;
};

struct RecorderInfo {
    int32_t sampleRate = 48000;
    int32_t channels = 1;
    bool isFloat = false;
    double phaseState = 0.0;

    // SLObjectItf
    const SLObjectItf_* origObjVtable = nullptr;
    SLObjectItf_ wrappedObjVtable{};
    bool objWrapped = false;

    // SLAndroidSimpleBufferQueueItf
    SLAndroidSimpleBufferQueueItf bqItf = nullptr;
    const SLAndroidSimpleBufferQueueItf_* origBqVtable = nullptr;
    SLAndroidSimpleBufferQueueItf_ wrappedBqVtable{};
    bool bqWrapped = false;

    // SLRecordItf
    SLRecordItf recordItf = nullptr;
    const SLRecordItf_* origRecordVtable = nullptr;
    SLRecordItf_ wrappedRecordVtable{};
    bool recordWrapped = false;

    slAndroidSimpleBufferQueueCallback origCallback = nullptr;
    void* origContext = nullptr;
    std::deque<QueuedBuffer> queuedBuffers;
    SLuint32 completedIndex = 0;

    // Hardware-mic-free virtualization state (prevents Android AudioPolicyService from silencing HiResMic!)
    std::atomic<bool> virtualized{false};
    std::atomic<bool> stopRequested{false};
    std::atomic<SLuint32> virtualRecordState{SL_RECORDSTATE_STOPPED};
    std::condition_variable queueCv;
    std::thread virtualThread;

    void stopVirtualThread() {
        stopRequested.store(true, std::memory_order_release);
        queueCv.notify_all();
        if (virtualThread.joinable()) {
            if (virtualThread.get_id() == std::this_thread::get_id()) {
                virtualThread.detach();
            } else {
                virtualThread.join();
            }
        }
    }

    ~RecorderInfo() {
        stopVirtualThread();
    }
};

struct EngineInfo {
    const SLObjectItf_* origEngineObjVtable = nullptr;
    SLObjectItf_ wrappedEngineObjVtable{};
    bool objWrapped = false;

    const SLEngineItf_* origEngineVtable = nullptr;
    SLEngineItf_ wrappedEngineVtable{};
    bool itfWrapped = false;
};

std::mutex gSlMutex;
std::unordered_map<SLObjectItf, std::shared_ptr<EngineInfo>> gEnginesByObj;
std::unordered_map<SLEngineItf, std::shared_ptr<EngineInfo>> gEnginesByItf;
std::unordered_map<SLObjectItf, std::shared_ptr<RecorderInfo>> gRecordersByObj;
std::unordered_map<SLAndroidSimpleBufferQueueItf, std::shared_ptr<RecorderInfo>> gRecordersByBq;
std::unordered_map<SLRecordItf, std::shared_ptr<RecorderInfo>> gRecordersByRecord;

bool iidEquals(SLInterfaceID a, SLInterfaceID b) {
    if (a == b) return true;
    if (!a || !b) return false;
    return std::memcmp(a, b, sizeof(SLInterfaceID_)) == 0;
}

template <typename VtableT>
inline void replaceSlVtable(const VtableT* const* itf, const VtableT* newVtable) {
    if (itf && newVtable) {
        *const_cast<const VtableT**>(itf) = newVtable;
    }
}

// ---- Virtualized OpenSL ES capture loop (runs without touching real hardware mic!) ----

void virtualOpenSLCaptureLoop(std::shared_ptr<RecorderInfo> rec) {
    setpriority(PRIO_PROCESS, 0, -16);

    const int32_t rate = rec->sampleRate;
    const int32_t ch = rec->channels;
    const bool isFloat = rec->isFloat;
    const int32_t bytesPerFrame = ch * (isFloat ? 4 : 2);
    double phase = 0.0;

    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "Started virtualized OpenSL ES capture loop (%d Hz, %d ch, float=%d)",
        rate, ch, isFloat
    );

    auto nextWake = std::chrono::steady_clock::now();
    bool loggedFirst = false;

    while (!rec->stopRequested.load(std::memory_order_acquire)) {
        QueuedBuffer buf{};
        slAndroidSimpleBufferQueueCallback origCb = nullptr;
        void* origCtx = nullptr;
        SLAndroidSimpleBufferQueueItf callerBq = nullptr;

        {
            std::unique_lock<std::mutex> lock(gSlMutex);
            rec->queueCv.wait_for(lock, std::chrono::milliseconds(20), [&]() {
                return rec->stopRequested.load(std::memory_order_acquire) || !rec->queuedBuffers.empty();
            });
            if (rec->stopRequested.load(std::memory_order_acquire)) {
                break;
            }
            if (rec->queuedBuffers.empty()) {
                nextWake = std::chrono::steady_clock::now();
                continue;
            }
            buf = rec->queuedBuffers.front();
            rec->queuedBuffers.pop_front();
            rec->completedIndex++;
            origCb = rec->origCallback;
            origCtx = rec->origContext;
            callerBq = rec->bqItf;
        }

        if (!buf.ptr || buf.sizeBytes == 0 || bytesPerFrame <= 0) {
            continue;
        }

        const int32_t frames = static_cast<int32_t>(buf.sizeBytes / static_cast<SLuint32>(bytesPerFrame));
        if (frames <= 0) continue;

        const auto periodNs = std::chrono::nanoseconds(
            (static_cast<int64_t>(frames) * 1000000000LL) / static_cast<int64_t>(rate)
        );
        const auto now = std::chrono::steady_clock::now();
        if (now - nextWake > std::chrono::milliseconds(80) || nextWake.time_since_epoch().count() == 0) {
            nextWake = now + periodNs;
        } else {
            nextWake += periodNs;
        }
        if (nextWake > now) {
            std::this_thread::sleep_until(nextWake);
        }

        if (rec->stopRequested.load(std::memory_order_acquire)) {
            break;
        }

        const bool replaced = NativeSocketClient::instance().pullResampled(
            buf.ptr,
            frames,
            rate,
            ch,
            isFloat,
            &phase
        );
        if (!replaced) {
            std::memset(buf.ptr, 0, buf.sizeBytes);
        } else if (!loggedFirst) {
            loggedFirst = true;
            __android_log_print(
                ANDROID_LOG_INFO,
                kLogTag,
                "First virtualized OpenSL ES capture buffer delivered (%d Hz, %d ch, float=%d, frames=%d)",
                rate, ch, isFloat, frames
            );
        }

        if (origCb && callerBq) {
            origCb(callerBq, origCtx);
        }
    }

    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Stopped virtualized OpenSL ES capture loop");
}

// ---- Wrapped SLRecordItf methods ----

SLresult wrappedRecordSetRecordState(SLRecordItf self, SLuint32 state) {
    std::shared_ptr<RecorderInfo> rec;
    const SLRecordItf_* orig = nullptr;
    {
        std::lock_guard<std::mutex> lock(gSlMutex);
        auto it = gRecordersByRecord.find(self);
        if (it != gRecordersByRecord.end() && it->second) {
            rec = it->second;
            orig = rec->origRecordVtable;
        }
    }
    if (!orig || !orig->SetRecordState) return SL_RESULT_INTERNAL_ERROR;

    if (rec && state == SL_RECORDSTATE_RECORDING &&
        (NativeSocketClient::instance().isActive() || NativeSocketClient::instance().isConnectedAndEnabled())) {
        // Virtualize! Do NOT start real OpenSL ES hardware capture so Android never silences HiResMic!
        rec->stopVirtualThread();
        rec->stopRequested.store(false, std::memory_order_release);
        rec->virtualized.store(true, std::memory_order_release);
        rec->virtualRecordState.store(SL_RECORDSTATE_RECORDING, std::memory_order_release);
        rec->virtualThread = std::thread(virtualOpenSLCaptureLoop, rec);
        return SL_RESULT_SUCCESS;
    }

    if (rec && rec->virtualized.load(std::memory_order_acquire)) {
        if (state == SL_RECORDSTATE_STOPPED || state == SL_RECORDSTATE_PAUSED) {
            rec->virtualRecordState.store(state, std::memory_order_release);
            rec->stopVirtualThread();
            if (state == SL_RECORDSTATE_STOPPED) {
                rec->virtualized.store(false, std::memory_order_release);
            }
            return SL_RESULT_SUCCESS;
        }
    }

    return orig->SetRecordState(self, state);
}

SLresult wrappedRecordGetRecordState(SLRecordItf self, SLuint32* pState) {
    std::shared_ptr<RecorderInfo> rec;
    const SLRecordItf_* orig = nullptr;
    {
        std::lock_guard<std::mutex> lock(gSlMutex);
        auto it = gRecordersByRecord.find(self);
        if (it != gRecordersByRecord.end() && it->second) {
            rec = it->second;
            orig = rec->origRecordVtable;
        }
    }
    if (rec && rec->virtualized.load(std::memory_order_acquire)) {
        if (pState) {
            *pState = rec->virtualRecordState.load(std::memory_order_acquire);
        }
        return SL_RESULT_SUCCESS;
    }
    if (!orig || !orig->GetRecordState) return SL_RESULT_INTERNAL_ERROR;
    return orig->GetRecordState(self, pState);
}

// ---- Wrapped SLAndroidSimpleBufferQueueItf methods ----

void proxySimpleBufferQueueCallback(SLAndroidSimpleBufferQueueItf caller, void* /*pContext*/) {
    std::shared_ptr<RecorderInfo> rec;
    slAndroidSimpleBufferQueueCallback origCb = nullptr;
    void* origCtx = nullptr;
    QueuedBuffer buf{};
    int32_t rate = 48000;
    int32_t ch = 1;
    bool isFloat = false;
    double phase = 0.0;

    {
        std::lock_guard<std::mutex> lock(gSlMutex);
        auto it = gRecordersByBq.find(caller);
        if (it == gRecordersByBq.end() || !it->second) {
            return;
        }
        rec = it->second;
        origCb = rec->origCallback;
        origCtx = rec->origContext;
        rate = rec->sampleRate;
        ch = rec->channels;
        isFloat = rec->isFloat;
        phase = rec->phaseState;
        if (!rec->queuedBuffers.empty()) {
            buf = rec->queuedBuffers.front();
            rec->queuedBuffers.pop_front();
        }
    }

    if (buf.ptr && buf.sizeBytes > 0) {
        const int32_t bytesPerFrame = ch * (isFloat ? 4 : 2);
        if (bytesPerFrame > 0) {
            const int32_t frames = static_cast<int32_t>(buf.sizeBytes / static_cast<SLuint32>(bytesPerFrame));
            const bool replaced = NativeSocketClient::instance().pullResampled(
                buf.ptr,
                frames,
                rate,
                ch,
                isFloat,
                &phase
            );
            if (replaced) {
                static std::atomic<bool> loggedOnce{false};
                if (!loggedOnce.exchange(true, std::memory_order_relaxed)) {
                    __android_log_print(
                        ANDROID_LOG_INFO,
                        kLogTag,
                        "First OpenSL ES capture buffer replaced (%d Hz, %d ch, float=%d, frames=%d)",
                        rate, ch, isFloat, frames
                    );
                }
            }
            std::lock_guard<std::mutex> lock(gSlMutex);
            rec->phaseState = phase;
        }
    }

    if (origCb) {
        origCb(caller, origCtx);
    }
}

SLresult wrappedBqEnqueue(SLAndroidSimpleBufferQueueItf self, const void* pBuffer, SLuint32 size) {
    std::shared_ptr<RecorderInfo> rec;
    const SLAndroidSimpleBufferQueueItf_* orig = nullptr;
    bool isVirt = false;
    {
        std::lock_guard<std::mutex> lock(gSlMutex);
        auto it = gRecordersByBq.find(self);
        if (it != gRecordersByBq.end() && it->second) {
            rec = it->second;
            orig = rec->origBqVtable;
            isVirt = rec->virtualized.load(std::memory_order_acquire);
            if (pBuffer && size > 0) {
                if (rec->queuedBuffers.size() >= kMaxQueuedBuffers) {
                    rec->queuedBuffers.pop_front();
                }
                rec->queuedBuffers.push_back(QueuedBuffer{const_cast<void*>(pBuffer), size});
            }
        }
    }
    if (rec && isVirt) {
        rec->queueCv.notify_one();
        return SL_RESULT_SUCCESS;
    }
    if (!orig || !orig->Enqueue) return SL_RESULT_INTERNAL_ERROR;
    return orig->Enqueue(self, pBuffer, size);
}

SLresult wrappedBqClear(SLAndroidSimpleBufferQueueItf self) {
    std::shared_ptr<RecorderInfo> rec;
    const SLAndroidSimpleBufferQueueItf_* orig = nullptr;
    bool isVirt = false;
    {
        std::lock_guard<std::mutex> lock(gSlMutex);
        auto it = gRecordersByBq.find(self);
        if (it != gRecordersByBq.end() && it->second) {
            rec = it->second;
            orig = rec->origBqVtable;
            isVirt = rec->virtualized.load(std::memory_order_acquire);
            rec->queuedBuffers.clear();
        }
    }
    if (orig && orig->Clear) {
        orig->Clear(self);
    }
    if (rec && isVirt) {
        return SL_RESULT_SUCCESS;
    }
    return (orig && orig->Clear) ? SL_RESULT_SUCCESS : SL_RESULT_INTERNAL_ERROR;
}

SLresult wrappedBqGetState(SLAndroidSimpleBufferQueueItf self, SLAndroidSimpleBufferQueueState* pState) {
    std::shared_ptr<RecorderInfo> rec;
    const SLAndroidSimpleBufferQueueItf_* orig = nullptr;
    bool isVirt = false;
    SLuint32 count = 0;
    SLuint32 index = 0;
    {
        std::lock_guard<std::mutex> lock(gSlMutex);
        auto it = gRecordersByBq.find(self);
        if (it != gRecordersByBq.end() && it->second) {
            rec = it->second;
            orig = rec->origBqVtable;
            isVirt = rec->virtualized.load(std::memory_order_acquire);
            count = static_cast<SLuint32>(rec->queuedBuffers.size());
            index = rec->completedIndex;
        }
    }
    if (rec && isVirt) {
        if (pState) {
            pState->count = count;
            pState->index = index;
        }
        return SL_RESULT_SUCCESS;
    }
    if (!orig || !orig->GetState) return SL_RESULT_INTERNAL_ERROR;
    return orig->GetState(self, pState);
}

SLresult wrappedBqRegisterCallback(
    SLAndroidSimpleBufferQueueItf self,
    slAndroidSimpleBufferQueueCallback callback,
    void* pContext
) {
    std::shared_ptr<RecorderInfo> rec;
    const SLAndroidSimpleBufferQueueItf_* orig = nullptr;
    bool isVirt = false;
    {
        std::lock_guard<std::mutex> lock(gSlMutex);
        auto it = gRecordersByBq.find(self);
        if (it != gRecordersByBq.end() && it->second) {
            rec = it->second;
            orig = rec->origBqVtable;
            rec->origCallback = callback;
            rec->origContext = pContext;
            isVirt = rec->virtualized.load(std::memory_order_acquire);
        }
    }
    if (rec && isVirt) {
        return SL_RESULT_SUCCESS;
    }
    if (!orig || !orig->RegisterCallback) return SL_RESULT_INTERNAL_ERROR;
    if (!callback) {
        return orig->RegisterCallback(self, nullptr, nullptr);
    }
    return orig->RegisterCallback(self, proxySimpleBufferQueueCallback, nullptr);
}

// ---- Wrapped Recorder SLObjectItf methods ----

SLresult wrappedRecorderGetInterface(SLObjectItf self, const SLInterfaceID iid, void* pInterface) {
    std::shared_ptr<RecorderInfo> rec;
    const SLObjectItf_* orig = nullptr;
    {
        std::lock_guard<std::mutex> lock(gSlMutex);
        auto it = gRecordersByObj.find(self);
        if (it != gRecordersByObj.end() && it->second) {
            rec = it->second;
            orig = rec->origObjVtable;
        }
    }
    if (!orig || !orig->GetInterface) return SL_RESULT_INTERNAL_ERROR;

    const SLresult res = orig->GetInterface(self, iid, pInterface);
    if (res == SL_RESULT_SUCCESS && rec && pInterface) {
        if (iidEquals(iid, SL_IID_ANDROIDSIMPLEBUFFERQUEUE)) {
            auto* bqPtr = static_cast<SLAndroidSimpleBufferQueueItf*>(pInterface);
            SLAndroidSimpleBufferQueueItf bq = *bqPtr;
            if (bq && *bq) {
                std::lock_guard<std::mutex> lock(gSlMutex);
                if (!rec->bqWrapped && *bq != &rec->wrappedBqVtable) {
                    rec->bqItf = bq;
                    rec->origBqVtable = *bq;
                    rec->wrappedBqVtable = **bq;
                    rec->wrappedBqVtable.Enqueue = wrappedBqEnqueue;
                    rec->wrappedBqVtable.Clear = wrappedBqClear;
                    rec->wrappedBqVtable.GetState = wrappedBqGetState;
                    rec->wrappedBqVtable.RegisterCallback = wrappedBqRegisterCallback;
                    replaceSlVtable(bq, &rec->wrappedBqVtable);
                    rec->bqWrapped = true;
                    gRecordersByBq[bq] = rec;
                    __android_log_print(
                        ANDROID_LOG_INFO,
                        kLogTag,
                        "Wrapped OpenSL ES AudioRecorder BufferQueue (%d Hz, %d ch, float=%d)",
                        rec->sampleRate,
                        rec->channels,
                        rec->isFloat
                    );
                }
            }
        } else if (iidEquals(iid, SL_IID_RECORD)) {
            auto* recItfPtr = static_cast<SLRecordItf*>(pInterface);
            SLRecordItf recItf = *recItfPtr;
            if (recItf && *recItf) {
                std::lock_guard<std::mutex> lock(gSlMutex);
                if (!rec->recordWrapped && *recItf != &rec->wrappedRecordVtable) {
                    rec->recordItf = recItf;
                    rec->origRecordVtable = *recItf;
                    rec->wrappedRecordVtable = **recItf;
                    rec->wrappedRecordVtable.SetRecordState = wrappedRecordSetRecordState;
                    rec->wrappedRecordVtable.GetRecordState = wrappedRecordGetRecordState;
                    replaceSlVtable(recItf, &rec->wrappedRecordVtable);
                    rec->recordWrapped = true;
                    gRecordersByRecord[recItf] = rec;
                    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Wrapped OpenSL ES SLRecordItf for virtualization");
                }
            }
        }
    }
    return res;
}

void wrappedRecorderDestroy(SLObjectItf self) {
    std::shared_ptr<RecorderInfo> rec;
    const SLObjectItf_* orig = nullptr;
    {
        std::lock_guard<std::mutex> lock(gSlMutex);
        auto it = gRecordersByObj.find(self);
        if (it != gRecordersByObj.end() && it->second) {
            rec = it->second;
            orig = rec->origObjVtable;
            gRecordersByObj.erase(it);
            for (auto bqIt = gRecordersByBq.begin(); bqIt != gRecordersByBq.end();) {
                if (bqIt->second == rec) {
                    if (rec->origBqVtable && bqIt->first) {
                        replaceSlVtable(bqIt->first, rec->origBqVtable);
                    }
                    bqIt = gRecordersByBq.erase(bqIt);
                } else {
                    ++bqIt;
                }
            }
            for (auto rIt = gRecordersByRecord.begin(); rIt != gRecordersByRecord.end();) {
                if (rIt->second == rec) {
                    if (rec->origRecordVtable && rIt->first) {
                        replaceSlVtable(rIt->first, rec->origRecordVtable);
                    }
                    rIt = gRecordersByRecord.erase(rIt);
                } else {
                    ++rIt;
                }
            }
        }
    }
    if (rec) {
        rec->stopVirtualThread();
    }
    if (orig && orig->Destroy) {
        replaceSlVtable(self, orig);
        orig->Destroy(self);
    }
}

// ---- Wrapped SLEngineItf::CreateAudioRecorder ----

SLresult wrappedCreateAudioRecorder(
    SLEngineItf self,
    SLObjectItf* pRecorder,
    SLDataSource* pAudioSrc,
    SLDataSink* pAudioSnk,
    SLuint32 numInterfaces,
    const SLInterfaceID* pInterfaceIds,
    const SLboolean* pInterfaceRequired
) {
    std::shared_ptr<EngineInfo> eng;
    const SLEngineItf_* orig = nullptr;
    {
        std::lock_guard<std::mutex> lock(gSlMutex);
        auto it = gEnginesByItf.find(self);
        if (it != gEnginesByItf.end() && it->second) {
            eng = it->second;
            orig = eng->origEngineVtable;
        }
    }
    if (!orig || !orig->CreateAudioRecorder) return SL_RESULT_INTERNAL_ERROR;

    const SLresult res = orig->CreateAudioRecorder(
        self, pRecorder, pAudioSrc, pAudioSnk, numInterfaces, pInterfaceIds, pInterfaceRequired
    );
    if (res == SL_RESULT_SUCCESS && pRecorder && *pRecorder && **pRecorder) {
        SLObjectItf recObj = *pRecorder;
        auto rec = std::make_shared<RecorderInfo>();

        if (pAudioSnk && pAudioSnk->pFormat) {
            const auto* baseFmt = static_cast<const SLuint32*>(pAudioSnk->pFormat);
            if (*baseFmt == SL_DATAFORMAT_PCM) {
                const auto* pcm = static_cast<const SLDataFormat_PCM*>(pAudioSnk->pFormat);
                rec->sampleRate = static_cast<int32_t>(pcm->samplesPerSec / 1000u);
                rec->channels = static_cast<int32_t>(pcm->numChannels);
                rec->isFloat = false;
            } else if (*baseFmt == SL_ANDROID_DATAFORMAT_PCM_EX) {
                const auto* pcmEx = static_cast<const SLAndroidDataFormat_PCM_EX*>(pAudioSnk->pFormat);
                rec->sampleRate = static_cast<int32_t>(pcmEx->sampleRate / 1000u);
                rec->channels = static_cast<int32_t>(pcmEx->numChannels);
                rec->isFloat = (pcmEx->representation == SL_ANDROID_PCM_REPRESENTATION_FLOAT);
            }
        }
        if (rec->sampleRate <= 0) rec->sampleRate = 48000;
        if (rec->channels < 1 || rec->channels > 2) rec->channels = 1;

        std::lock_guard<std::mutex> lock(gSlMutex);
        if (gRecordersByObj.find(recObj) == gRecordersByObj.end()) {
            rec->origObjVtable = *recObj;
            rec->wrappedObjVtable = **recObj;
            rec->wrappedObjVtable.GetInterface = wrappedRecorderGetInterface;
            rec->wrappedObjVtable.Destroy = wrappedRecorderDestroy;
            replaceSlVtable(recObj, &rec->wrappedObjVtable);
            rec->objWrapped = true;
            gRecordersByObj[recObj] = rec;
        }
    }
    return res;
}

// ---- Wrapped Engine SLObjectItf methods ----

SLresult wrappedEngineGetInterface(SLObjectItf self, const SLInterfaceID iid, void* pInterface) {
    std::shared_ptr<EngineInfo> eng;
    const SLObjectItf_* orig = nullptr;
    {
        std::lock_guard<std::mutex> lock(gSlMutex);
        auto it = gEnginesByObj.find(self);
        if (it != gEnginesByObj.end() && it->second) {
            eng = it->second;
            orig = eng->origEngineObjVtable;
        }
    }
    if (!orig || !orig->GetInterface) return SL_RESULT_INTERNAL_ERROR;

    const SLresult res = orig->GetInterface(self, iid, pInterface);
    if (res == SL_RESULT_SUCCESS && eng && pInterface && iidEquals(iid, SL_IID_ENGINE)) {
        auto* engItfPtr = static_cast<SLEngineItf*>(pInterface);
        SLEngineItf engItf = *engItfPtr;
        if (engItf && *engItf) {
            std::lock_guard<std::mutex> lock(gSlMutex);
            if (!eng->itfWrapped && *engItf != &eng->wrappedEngineVtable) {
                eng->origEngineVtable = *engItf;
                eng->wrappedEngineVtable = **engItf;
                eng->wrappedEngineVtable.CreateAudioRecorder = wrappedCreateAudioRecorder;
                replaceSlVtable(engItf, &eng->wrappedEngineVtable);
                eng->itfWrapped = true;
                gEnginesByItf[engItf] = eng;
            }
        }
    }
    return res;
}

void wrappedEngineDestroy(SLObjectItf self) {
    std::shared_ptr<EngineInfo> eng;
    const SLObjectItf_* orig = nullptr;
    {
        std::lock_guard<std::mutex> lock(gSlMutex);
        auto it = gEnginesByObj.find(self);
        if (it != gEnginesByObj.end() && it->second) {
            eng = it->second;
            orig = eng->origEngineObjVtable;
            gEnginesByObj.erase(it);
            for (auto eIt = gEnginesByItf.begin(); eIt != gEnginesByItf.end();) {
                if (eIt->second == eng) {
                    if (eng->origEngineVtable && eIt->first) {
                        replaceSlVtable(eIt->first, eng->origEngineVtable);
                    }
                    eIt = gEnginesByItf.erase(eIt);
                } else {
                    ++eIt;
                }
            }
        }
    }
    if (orig && orig->Destroy) {
        replaceSlVtable(self, orig);
        orig->Destroy(self);
    }
}

SLresult hookedSlCreateEngine(
    SLObjectItf* pEngine,
    SLuint32 numOptions,
    const SLEngineOption* pEngineOptions,
    SLuint32 numInterfaces,
    const SLInterfaceID* pInterfaceIds,
    const SLboolean* pInterfaceRequired
) {
    DYN_SH_STACK_SCOPE();

    const SLresult res = DYN_SH_CALL_PREV(
        hookedSlCreateEngine,
        pEngine,
        numOptions,
        pEngineOptions,
        numInterfaces,
        pInterfaceIds,
        pInterfaceRequired
    );
    if (res == SL_RESULT_SUCCESS && pEngine && *pEngine && **pEngine) {
        SLObjectItf engObj = *pEngine;
        std::lock_guard<std::mutex> lock(gSlMutex);
        if (gEnginesByObj.find(engObj) == gEnginesByObj.end()) {
            auto eng = std::make_shared<EngineInfo>();
            eng->origEngineObjVtable = *engObj;
            eng->wrappedEngineObjVtable = **engObj;
            eng->wrappedEngineObjVtable.GetInterface = wrappedEngineGetInterface;
            eng->wrappedEngineObjVtable.Destroy = wrappedEngineDestroy;
            replaceSlVtable(engObj, &eng->wrappedEngineObjVtable);
            eng->objWrapped = true;
            gEnginesByObj[engObj] = eng;
        }
    }
    return res;
}

} // namespace

bool installOpenSLESHooks() {
    const auto& sh = shadowHookApi();
    if (!sh.hookSymName) return false;

    void* slLib = dlopen("libOpenSLES.so", RTLD_NOW | RTLD_GLOBAL);
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Preloaded libOpenSLES.so handle=%p", slLib);

    void* stub = sh.hookSymName(
        "libOpenSLES.so",
        "slCreateEngine",
        reinterpret_cast<void*>(hookedSlCreateEngine),
        nullptr
    );
    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "OpenSL ES hook installed: slCreateEngine=%d",
        stub != nullptr
    );
    return stub != nullptr;
}

} // namespace hiresmic::hook
