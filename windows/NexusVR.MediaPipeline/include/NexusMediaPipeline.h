#pragma once

#include <cstdint>

#ifdef NEXUS_MEDIA_EXPORTS
#define NEXUS_MEDIA_API __declspec(dllexport)
#else
#define NEXUS_MEDIA_API __declspec(dllimport)
#endif

#ifdef __cplusplus
extern "C" {
#endif

constexpr int NEXUS_CODEC_H264 = 1;
constexpr int NEXUS_CODEC_HEVC = 2;
constexpr int NEXUS_CODEC_AV1  = 3;

/// Enumerates available hardware/software Media Foundation video encoders into a UTF-8 buffer.
NEXUS_MEDIA_API int NexusMedia_EnumEncoders(char* outBuf, int cap);

/// Creates a D3D11 VideoProcessor + Media Foundation NVENC/MFT low-latency encoder context.
NEXUS_MEDIA_API void* NexusMedia_Create(int width, int height, int fps, int bitrateMbps, int codecId);

/// Reconfigures target resolution, FPS, bitrate, or codec safely. Returns 0 on success.
NEXUS_MEDIA_API int NexusMedia_Configure(void* ctx, int width, int height, int fps, int bitrateMbps, int codecId);

/// Forces an immediate IDR / keyframe on the next encoded frame.
NEXUS_MEDIA_API void NexusMedia_RequestKeyFrame(void* ctx);

/// Copies the active MFT encoder friendly name into outBuf. Returns string length.
NEXUS_MEDIA_API int NexusMedia_GetActiveEncoderName(void* ctx, char* outBuf, int cap);

/// Encodes from a cross-process D3D11 shared texture HANDLE (vrserver -> desktop).
/// Return codes: 1 = encoded frame ready, 0 = encoder busy/no output yet, < 0 = error.
NEXUS_MEDIA_API int NexusMedia_EncodeFromSharedHandle(
    void* ctx,
    uint64_t sharedHandle,
    uint8_t* outBuf,
    int outBufCapacity,
    int* outBytes,
    int* outIsKeyFrame,
    int* outWidth,
    int* outHeight);

/// Fallback desktop capture via DXGI Output Duplication, duplicating desktop into Left/Right SBS eyes.
/// Return codes: 1 = encoded frame ready, 0 = no desktop change/timeout, < 0 = error.
NEXUS_MEDIA_API int NexusMedia_EncodeDesktopSbs(
    void* ctx,
    uint8_t* outBuf,
    int outBufCapacity,
    int* outBytes,
    int* outIsKeyFrame,
    int* outWidth,
    int* outHeight);

/// Encodes a synthetic GPU color-bar SBS test pattern (for self-tests & diagnostics).
NEXUS_MEDIA_API int NexusMedia_EncodeTestPattern(
    void* ctx,
    uint32_t frameIndex,
    uint8_t* outBuf,
    int outBufCapacity,
    int* outBytes,
    int* outIsKeyFrame);

/// Verifies that SBS duplication fills both Left and Right halves of the NV12 frame (non-zero luma).
NEXUS_MEDIA_API int NexusMedia_DebugVerifyDuplicateSbsLuma(
    void* ctx,
    uint8_t* outLeftY,
    uint8_t* outRightY);

/// Releases all encoder and D3D11 resources.
NEXUS_MEDIA_API void NexusMedia_Destroy(void* ctx);

/// Creates a WASAPI Loopback capture client on the default Windows audio output device.
NEXUS_MEDIA_API void* NexusAudio_Create();

/// Reads available system audio converted to 48 kHz 16-bit Stereo PCM.
/// Return codes: 1 = PCM bytes copied, 0 = silence/no new packet, < 0 = error/device invalidated.
NEXUS_MEDIA_API int NexusAudio_ReadPcm48kStereo(
    void* actx,
    uint8_t* outPcmBytes,
    int maxBytes,
    int* outBytes,
    int* outSampleRate,
    int* outChannels);

/// Releases WASAPI Loopback resources.
NEXUS_MEDIA_API void NexusAudio_Destroy(void* actx);

#ifdef __cplusplus
}
#endif
