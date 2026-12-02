#pragma once

#include <cstdint>

namespace hiresmic {

constexpr const char* kAbstractSocketName = "hires_mic_pcm";
constexpr const char* kLoopbackHost = "127.0.0.1";
constexpr uint16_t kLoopbackPort = 41920u;
constexpr const char* kScopeFilePath = "/data/local/tmp/hires_mic_scope.txt";

constexpr uint32_t kHandshakeMagic = 0x48524D41u; // "HRMA"
constexpr uint16_t kHandshakeVersion = 1u;
constexpr uint32_t kSessionTokenBytes = 32u;

constexpr uint32_t kStreamMagic = 0x48524D43u; // "HRMC"
constexpr uint16_t kStreamVersion = 1u;

constexpr uint16_t kFlagPassthroughActive = 1u << 0;
constexpr uint16_t kFlagMuted = 1u << 1;

constexpr uint16_t kEncodingPcm16 = 1u;
constexpr uint16_t kEncodingPcmFloat = 2u;

constexpr uint32_t kMaxPayloadBytes = 256u * 1024u;

#pragma pack(push, 1)
struct VirtualMicHandshake {
    uint32_t magic;
    uint16_t version;
    uint16_t reserved;
    uint8_t token[kSessionTokenBytes];
};

struct VirtualMicPacketHeader {
    uint32_t magic;
    uint16_t version;
    uint16_t flags;
    uint32_t sampleRate;
    uint16_t channels;
    uint16_t encoding;
    uint32_t frameCount;
    uint32_t payloadBytes;
};
#pragma pack(pop)

static_assert(sizeof(VirtualMicHandshake) == 40, "VirtualMicHandshake must be 40 bytes");
static_assert(sizeof(VirtualMicPacketHeader) == 24, "VirtualMicPacketHeader must be 24 bytes");

} // namespace hiresmic
