#pragma once

#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace hiresmic::hook {

using TokenProviderFn = bool (*)(uint8_t outToken[32]);

/**
 * Authenticated background reader & real-time resampler/channel-matcher
 * shared across AAudio and OpenSL ES native hooks inside a hooked target process.
 * Prefers @hires_mic_pcm abstract UNIX socket with authenticated loopback TCP fallback.
 */
class NativeSocketClient {
public:
    static NativeSocketClient& instance();

    void setTokenProvider(TokenProviderFn fn);
    void ensureStarted();
    void stop();

    bool isActive() const;
    bool isConnectedAndEnabled() const;

    bool pullResampled(
        void* dst,
        int32_t targetFrames,
        int32_t targetRate,
        int32_t targetChannels,
        bool targetIsFloat,
        double* phaseState
    );

private:
    NativeSocketClient() = default;
    ~NativeSocketClient();

    void readerLoop();
    int connectAbstractSocket(int* outErrno);
    int connectLoopbackTcp(int* outErrno);
    static bool sendFully(int fd, const void* buf, size_t len);
    static bool recvFully(int fd, void* buf, size_t len);
    static bool sendHandshake(int fd, const uint8_t token[32]);
    void clearFifo();
    void pushNormalizedFrames(const float* interleaved, int32_t frames, int32_t sampleRate, int32_t channels);

    std::atomic<TokenProviderFn> tokenProvider_{nullptr};
    std::atomic<bool> started_{false};
    std::atomic<bool> stopRequested_{false};
    std::atomic<bool> connected_{false};
    std::atomic<bool> passthroughActive_{false};
    std::atomic<bool> muted_{false};
    std::atomic<int64_t> lastPacketTimeMs_{0};

    std::thread readerThread_;

    mutable std::mutex fifoMutex_;
    std::vector<float> fifo_;
    size_t fifoReadPos_ = 0;
    int32_t srcSampleRate_ = 48000;
    int32_t srcChannels_ = 2;
};

} // namespace hiresmic::hook
