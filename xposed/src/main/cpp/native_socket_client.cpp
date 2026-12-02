#include "native_socket_client.h"
#include "virtual_mic_protocol.h"

#include <android/log.h>
#include <arpa/inet.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <sys/un.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cmath>
#include <cstddef>
#include <cstring>

namespace hiresmic::hook {

namespace {
constexpr const char* kLogTag = "HiResMic-NativeHook";
constexpr float kPcm16ToFloat = 1.0f / 32768.0f;
constexpr float kFloatToPcm16 = 32767.0f;
constexpr int64_t kStaleTimeoutMs = 1500;

int64_t nowMs() {
    using namespace std::chrono;
    return duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}
} // namespace

NativeSocketClient& NativeSocketClient::instance() {
    static NativeSocketClient sInstance;
    return sInstance;
}

NativeSocketClient::~NativeSocketClient() {
    stop();
}

void NativeSocketClient::setTokenProvider(TokenProviderFn fn) {
    tokenProvider_.store(fn, std::memory_order_release);
}

void NativeSocketClient::ensureStarted() {
    bool expected = false;
    if (!started_.compare_exchange_strong(expected, true)) {
        return;
    }
    stopRequested_.store(false, std::memory_order_release);
    readerThread_ = std::thread(&NativeSocketClient::readerLoop, this);
    readerThread_.detach();
}

void NativeSocketClient::stop() {
    stopRequested_.store(true, std::memory_order_release);
    passthroughActive_.store(false, std::memory_order_release);
}

bool NativeSocketClient::isActive() const {
    if (!passthroughActive_.load(std::memory_order_acquire)) {
        return false;
    }
    const int64_t age = nowMs() - lastPacketTimeMs_.load(std::memory_order_acquire);
    return age >= 0 && age <= kStaleTimeoutMs;
}

bool NativeSocketClient::isConnectedAndEnabled() const {
    return connected_.load(std::memory_order_acquire) &&
        passthroughActive_.load(std::memory_order_acquire);
}

void NativeSocketClient::clearFifo() {
    std::lock_guard<std::mutex> lock(fifoMutex_);
    fifo_.clear();
    fifoReadPos_ = 0;
}

int NativeSocketClient::connectAbstractSocket(int* outErrno) {
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) {
        if (outErrno) *outErrno = errno;
        return -1;
    }

    struct timeval tv{};
    tv.tv_sec = 1;
    tv.tv_usec = 500000;
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));

    struct sockaddr_un addr{};
    addr.sun_family = AF_UNIX;
    const size_t nameLen = std::strlen(kAbstractSocketName);
    addr.sun_path[0] = '\0';
    std::memcpy(addr.sun_path + 1, kAbstractSocketName, nameLen);
    const socklen_t addrLen = static_cast<socklen_t>(offsetof(struct sockaddr_un, sun_path) + 1 + nameLen);

    if (connect(fd, reinterpret_cast<struct sockaddr*>(&addr), addrLen) != 0) {
        if (outErrno) *outErrno = errno;
        close(fd);
        return -1;
    }
    return fd;
}

int NativeSocketClient::connectLoopbackTcp(int* outErrno) {
    int fd = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) {
        if (outErrno) *outErrno = errno;
        return -1;
    }

    struct timeval tv{};
    tv.tv_sec = 1;
    tv.tv_usec = 500000;
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));

    int one = 1;
    setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));

    struct sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_port = htons(kLoopbackPort);
    inet_pton(AF_INET, kLoopbackHost, &addr.sin_addr);

    if (connect(fd, reinterpret_cast<struct sockaddr*>(&addr), sizeof(addr)) != 0) {
        if (outErrno) *outErrno = errno;
        close(fd);
        return -1;
    }
    return fd;
}

bool NativeSocketClient::sendFully(int fd, const void* buf, size_t len) {
    const auto* ptr = static_cast<const uint8_t*>(buf);
    size_t total = 0;
    while (total < len) {
        ssize_t n = send(fd, ptr + total, len - total, MSG_NOSIGNAL);
        if (n <= 0) {
            return false;
        }
        total += static_cast<size_t>(n);
    }
    return true;
}

bool NativeSocketClient::recvFully(int fd, void* buf, size_t len) {
    auto* ptr = static_cast<uint8_t*>(buf);
    size_t total = 0;
    while (total < len) {
        ssize_t n = recv(fd, ptr + total, len - total, 0);
        if (n <= 0) {
            return false;
        }
        total += static_cast<size_t>(n);
    }
    return true;
}

bool NativeSocketClient::sendHandshake(int fd, const uint8_t token[32]) {
    VirtualMicHandshake hs{};
    hs.magic = kHandshakeMagic;
    hs.version = kHandshakeVersion;
    hs.reserved = 0;
    std::memcpy(hs.token, token, kSessionTokenBytes);
    return sendFully(fd, &hs, sizeof(hs));
}

void NativeSocketClient::pushNormalizedFrames(
    const float* interleaved,
    int32_t frames,
    int32_t sampleRate,
    int32_t channels
) {
    if (frames <= 0 || channels < 1 || channels > 2) return;

    std::lock_guard<std::mutex> lock(fifoMutex_);
    if (srcSampleRate_ != sampleRate || srcChannels_ != channels) {
        fifo_.clear();
        fifoReadPos_ = 0;
        srcSampleRate_ = sampleRate;
        srcChannels_ = channels;
    }

    if (fifoReadPos_ > 0 && fifoReadPos_ >= fifo_.size() / 2) {
        const size_t remaining = fifo_.size() - fifoReadPos_;
        if (remaining > 0) {
            std::memmove(fifo_.data(), fifo_.data() + fifoReadPos_, remaining * sizeof(float));
        }
        fifo_.resize(remaining);
        fifoReadPos_ = 0;
    }

    const size_t addFloats = static_cast<size_t>(frames) * static_cast<size_t>(channels);
    const size_t oldSize = fifo_.size();
    fifo_.resize(oldSize + addFloats);
    std::memcpy(fifo_.data() + oldSize, interleaved, addFloats * sizeof(float));

    const size_t maxBufferedFloats = static_cast<size_t>(sampleRate / 10) * static_cast<size_t>(channels);
    const size_t avail = fifo_.size() - fifoReadPos_;
    if (avail > maxBufferedFloats) {
        const size_t targetAvail = static_cast<size_t>(sampleRate / 25) * static_cast<size_t>(channels);
        size_t newPos = fifo_.size() - std::min(targetAvail, fifo_.size());
        newPos -= (newPos % static_cast<size_t>(channels));
        fifoReadPos_ = newPos;
    }
}

void NativeSocketClient::readerLoop() {
    std::vector<uint8_t> rawBuf;
    std::vector<float> floatBuf;

    bool loggedConnectFail = false;
    while (!stopRequested_.load(std::memory_order_acquire)) {
        uint8_t token[kSessionTokenBytes]{};
        TokenProviderFn provider = tokenProvider_.load(std::memory_order_acquire);
        if (!provider || !provider(token)) {
            passthroughActive_.store(false, std::memory_order_release);
            std::this_thread::sleep_for(std::chrono::milliseconds(350));
            continue;
        }

        int unixErr = 0;
        int tcpErr = 0;
        const char* transportLabel = "@hires_mic_pcm";
        // Prefer peer-UID-verified abstract UNIX socket first; fall back to authenticated loopback TCP
        int fd = connectAbstractSocket(&unixErr);
        if (fd < 0) {
            fd = connectLoopbackTcp(&tcpErr);
            transportLabel = "127.0.0.1:41920";
        }
        if (fd < 0) {
            if (!loggedConnectFail) {
                loggedConnectFail = true;
                __android_log_print(
                    ANDROID_LOG_WARN,
                    kLogTag,
                    "Waiting for HiResMic server (unix errno=%d [%s], tcp errno=%d [%s])",
                    unixErr, std::strerror(unixErr), tcpErr, std::strerror(tcpErr)
                );
            }
            passthroughActive_.store(false, std::memory_order_release);
            std::this_thread::sleep_for(std::chrono::milliseconds(300));
            continue;
        }

        if (!sendHandshake(fd, token)) {
            __android_log_print(ANDROID_LOG_WARN, kLogTag, "Failed sending auth handshake via %s", transportLabel);
            close(fd);
            passthroughActive_.store(false, std::memory_order_release);
            std::this_thread::sleep_for(std::chrono::milliseconds(300));
            continue;
        }

        loggedConnectFail = false;
        connected_.store(true, std::memory_order_release);
        __android_log_print(ANDROID_LOG_INFO, kLogTag, "Authenticated with HiResMic via %s", transportLabel);

        VirtualMicPacketHeader hdr{};
        while (!stopRequested_.load(std::memory_order_acquire)) {
            if (!recvFully(fd, &hdr, sizeof(hdr))) {
                break;
            }
            const uint32_t bps = (hdr.encoding == kEncodingPcm16) ? 2u
                : (hdr.encoding == kEncodingPcmFloat ? 4u : 0u);
            const uint64_t expectedBytes =
                static_cast<uint64_t>(hdr.frameCount) * static_cast<uint64_t>(hdr.channels) * static_cast<uint64_t>(bps);

            if (hdr.magic != kStreamMagic || hdr.version != kStreamVersion ||
                bps == 0u ||
                hdr.channels < 1 || hdr.channels > 2 ||
                hdr.sampleRate < 4000 || hdr.sampleRate > 384000 ||
                hdr.payloadBytes > kMaxPayloadBytes ||
                static_cast<uint64_t>(hdr.payloadBytes) != expectedBytes) {
                __android_log_print(ANDROID_LOG_WARN, kLogTag, "Invalid HRMC header; reconnecting");
                break;
            }

            const bool active = (hdr.flags & kFlagPassthroughActive) != 0;
            const bool isMuted = (hdr.flags & kFlagMuted) != 0;
            passthroughActive_.store(active, std::memory_order_release);
            muted_.store(isMuted, std::memory_order_release);
            lastPacketTimeMs_.store(nowMs(), std::memory_order_release);

            if (hdr.payloadBytes == 0) {
                if (!active) {
                    clearFifo();
                }
                continue;
            }

            if (rawBuf.size() < hdr.payloadBytes) {
                rawBuf.resize(hdr.payloadBytes);
            }
            if (!recvFully(fd, rawBuf.data(), hdr.payloadBytes)) {
                break;
            }

            if (!active) {
                continue;
            }

            const int32_t sampleCount = static_cast<int32_t>(hdr.frameCount) * static_cast<int32_t>(hdr.channels);
            if (sampleCount <= 0) continue;

            if (hdr.encoding == kEncodingPcm16) {
                floatBuf.resize(static_cast<size_t>(sampleCount));
                const auto* src16 = reinterpret_cast<const int16_t*>(rawBuf.data());
                for (int32_t i = 0; i < sampleCount; ++i) {
                    floatBuf[static_cast<size_t>(i)] = static_cast<float>(src16[i]) * kPcm16ToFloat;
                }
                pushNormalizedFrames(floatBuf.data(), static_cast<int32_t>(hdr.frameCount),
                                     static_cast<int32_t>(hdr.sampleRate), static_cast<int32_t>(hdr.channels));
            } else if (hdr.encoding == kEncodingPcmFloat) {
                const auto* srcF = reinterpret_cast<const float*>(rawBuf.data());
                pushNormalizedFrames(srcF, static_cast<int32_t>(hdr.frameCount),
                                     static_cast<int32_t>(hdr.sampleRate), static_cast<int32_t>(hdr.channels));
            }
        }

        close(fd);
        connected_.store(false, std::memory_order_release);
        passthroughActive_.store(false, std::memory_order_release);
        clearFifo();
        std::this_thread::sleep_for(std::chrono::milliseconds(300));
    }
}

bool NativeSocketClient::pullResampled(
    void* dst,
    int32_t targetFrames,
    int32_t targetRate,
    int32_t targetChannels,
    bool targetIsFloat,
    double* phaseState
) {
    if (!dst || targetFrames <= 0 || targetRate <= 0 || targetChannels < 1 || targetChannels > 2) {
        return false;
    }
    if (!isActive()) {
        return false;
    }

    if (muted_.load(std::memory_order_acquire)) {
        const size_t totalBytes = static_cast<size_t>(targetFrames) *
            static_cast<size_t>(targetChannels) *
            (targetIsFloat ? sizeof(float) : sizeof(int16_t));
        std::memset(dst, 0, totalBytes);
        return true;
    }

    std::lock_guard<std::mutex> lock(fifoMutex_);
    const int32_t inCh = srcChannels_;
    const int32_t inRate = srcSampleRate_;
    const size_t availFloats = fifo_.size() - fifoReadPos_;
    const int32_t availFrames = static_cast<int32_t>(availFloats / static_cast<size_t>(inCh));

    if (availFrames <= 0) {
        const size_t totalBytes = static_cast<size_t>(targetFrames) *
            static_cast<size_t>(targetChannels) *
            (targetIsFloat ? sizeof(float) : sizeof(int16_t));
        std::memset(dst, 0, totalBytes);
        return true;
    }

    const float* src = fifo_.data() + fifoReadPos_;
    const double step = static_cast<double>(inRate) / static_cast<double>(targetRate);
    double pos = (phaseState != nullptr) ? *phaseState : 0.0;

    auto* outF = targetIsFloat ? static_cast<float*>(dst) : nullptr;
    auto* out16 = targetIsFloat ? nullptr : static_cast<int16_t*>(dst);

    int32_t consumedFrames = 0;
    for (int32_t f = 0; f < targetFrames; ++f) {
        int32_t idx0 = static_cast<int32_t>(pos);
        if (idx0 >= availFrames) {
            if (outF) {
                for (int32_t c = 0; c < targetChannels; ++c) {
                    outF[f * targetChannels + c] = 0.0f;
                }
            } else {
                for (int32_t c = 0; c < targetChannels; ++c) {
                    out16[f * targetChannels + c] = 0;
                }
            }
            consumedFrames = availFrames;
            pos = static_cast<double>(availFrames);
            continue;
        }
        const int32_t idx1 = std::min(idx0 + 1, availFrames - 1);
        const float frac = static_cast<float>(pos - static_cast<double>(idx0));

        if (targetChannels == 1) {
            float v0, v1;
            if (inCh == 2) {
                v0 = 0.5f * (src[idx0 * 2] + src[idx0 * 2 + 1]);
                v1 = 0.5f * (src[idx1 * 2] + src[idx1 * 2 + 1]);
            } else {
                v0 = src[idx0];
                v1 = src[idx1];
            }
            const float sample = std::clamp(v0 + frac * (v1 - v0), -1.0f, 1.0f);
            if (outF) {
                outF[f] = sample;
            } else {
                out16[f] = static_cast<int16_t>(std::lrintf(sample * kFloatToPcm16));
            }
        } else {
            for (int32_t c = 0; c < 2; ++c) {
                const int32_t srcC = (inCh == 2) ? c : 0;
                const float v0 = src[idx0 * inCh + srcC];
                const float v1 = src[idx1 * inCh + srcC];
                const float sample = std::clamp(v0 + frac * (v1 - v0), -1.0f, 1.0f);
                if (outF) {
                    outF[f * 2 + c] = sample;
                } else {
                    out16[f * 2 + c] = static_cast<int16_t>(std::lrintf(sample * kFloatToPcm16));
                }
            }
        }

        pos += step;
        consumedFrames = std::min(availFrames, static_cast<int32_t>(pos));
    }

    fifoReadPos_ += static_cast<size_t>(consumedFrames) * static_cast<size_t>(inCh);
    if (fifoReadPos_ >= fifo_.size()) {
        fifo_.clear();
        fifoReadPos_ = 0;
    }

    if (phaseState != nullptr) {
        *phaseState = std::max(0.0, pos - static_cast<double>(consumedFrames));
    }
    return true;
}

} // namespace hiresmic::hook
