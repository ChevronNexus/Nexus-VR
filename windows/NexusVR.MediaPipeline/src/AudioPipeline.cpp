#include "NexusMediaPipeline.h"

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <mmdeviceapi.h>
#include <audioclient.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <mutex>

namespace {

template <typename T>
void SafeRelease(T*& p) {
    if (p) {
        p->Release();
        p = nullptr;
    }
}

struct WasapiLoopbackContext {
    std::mutex mutex;
    bool comOwned = false;
    IMMDeviceEnumerator* enumerator = nullptr;
    IMMDevice* device = nullptr;
    IAudioClient* audioClient = nullptr;
    IAudioCaptureClient* captureClient = nullptr;
    WAVEFORMATEX* mixFmt = nullptr;
    bool isFloat = false;
    bool started = false;
    uint32_t srcRate = 48000;
    uint16_t srcChannels = 2;
    uint16_t bitsPerSample = 32;

    ~WasapiLoopbackContext() {
        Cleanup();
        if (comOwned) CoUninitialize();
    }

    void Cleanup() {
        if (audioClient && started) {
            audioClient->Stop();
            started = false;
        }
        SafeRelease(captureClient);
        SafeRelease(audioClient);
        if (mixFmt) {
            CoTaskMemFree(mixFmt);
            mixFmt = nullptr;
        }
        SafeRelease(device);
        SafeRelease(enumerator);
    }

    bool Init() {
        HRESULT hrCo = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
        comOwned = (hrCo == S_OK || hrCo == S_FALSE);

        if (FAILED(CoCreateInstance(
                __uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL,
                __uuidof(IMMDeviceEnumerator), reinterpret_cast<void**>(&enumerator))) || !enumerator) {
            return false;
        }
        if (FAILED(enumerator->GetDefaultAudioEndpoint(eRender, eConsole, &device)) || !device) {
            return false;
        }
        if (FAILED(device->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, reinterpret_cast<void**>(&audioClient))) || !audioClient) {
            return false;
        }
        if (FAILED(audioClient->GetMixFormat(&mixFmt)) || !mixFmt) {
            return false;
        }

        srcRate = mixFmt->nSamplesPerSec;
        srcChannels = mixFmt->nChannels;
        bitsPerSample = mixFmt->wBitsPerSample;

        isFloat = (mixFmt->wFormatTag == WAVE_FORMAT_IEEE_FLOAT);
        if (mixFmt->wFormatTag == WAVE_FORMAT_EXTENSIBLE && mixFmt->cbSize >= 22) {
            const auto* ext = reinterpret_cast<const WAVEFORMATEXTENSIBLE*>(mixFmt);
            if (IsEqualGUID(ext->SubFormat, KSDATAFORMAT_SUBTYPE_IEEE_FLOAT)) {
                isFloat = true;
            }
        }

        // 20 ms loopback buffer
        const REFERENCE_TIME bufDuration = 200000;
        if (FAILED(audioClient->Initialize(
                AUDCLNT_SHAREMODE_SHARED,
                AUDCLNT_STREAMFLAGS_LOOPBACK,
                bufDuration,
                0,
                mixFmt,
                nullptr))) {
            return false;
        }

        if (FAILED(audioClient->GetService(__uuidof(IAudioCaptureClient), reinterpret_cast<void**>(&captureClient))) || !captureClient) {
            return false;
        }
        if (FAILED(audioClient->Start())) {
            return false;
        }
        started = true;
        return true;
    }
};

inline int16_t FloatToInt16(float sample) {
    float clamped = std::clamp(sample, -1.0f, 1.0f);
    return static_cast<int16_t>(clamped * 32767.0f);
}

} // namespace

extern "C" {

NEXUS_MEDIA_API void* NexusAudio_Create() {
    auto* ctx = new WasapiLoopbackContext();
    if (!ctx->Init()) {
        delete ctx;
        return nullptr;
    }
    return ctx;
}

NEXUS_MEDIA_API int NexusAudio_ReadPcm48kStereo(
    void* rawCtx,
    uint8_t* outPcmBytes,
    int maxBytes,
    int* outBytes,
    int* outSampleRate,
    int* outChannels) {
    auto* ctx = static_cast<WasapiLoopbackContext*>(rawCtx);
    if (!ctx || !outPcmBytes || maxBytes < 4 || !outBytes) return -1;

    std::lock_guard<std::mutex> lock(ctx->mutex);
    *outBytes = 0;
    if (outSampleRate) *outSampleRate = 48000;
    if (outChannels) *outChannels = 2;

    if (!ctx->captureClient) return -2;

    UINT32 packetFrames = 0;
    HRESULT hr = ctx->captureClient->GetNextPacketSize(&packetFrames);
    if (hr == AUDCLNT_E_DEVICE_INVALIDATED) return -3;
    if (FAILED(hr) || packetFrames == 0) return 0;

    BYTE* data = nullptr;
    UINT32 framesRead = 0;
    DWORD flags = 0;
    hr = ctx->captureClient->GetBuffer(&data, &framesRead, &flags, nullptr, nullptr);
    if (hr == AUDCLNT_E_DEVICE_INVALIDATED) return -3;
    if (FAILED(hr)) return 0;

    int16_t* dst = reinterpret_cast<int16_t*>(outPcmBytes);
    const int maxOutFrames = maxBytes / 4; // 2 channels * int16_t
    int writtenFrames = 0;

    if ((flags & AUDCLNT_BUFFERFLAGS_SILENT) != 0 || data == nullptr) {
        // Do not flood UDP during pure silence
        ctx->captureClient->ReleaseBuffer(framesRead);
        return 0;
    }

    const int srcCh = std::max<int>(1, ctx->srcChannels);
    const double ratio = static_cast<double>(ctx->srcRate) / 48000.0;
    const int estOutFrames = std::min(maxOutFrames, static_cast<int>(static_cast<double>(framesRead) / ratio));

    for (int i = 0; i < estOutFrames; ++i) {
        const uint32_t srcIdx = std::min<uint32_t>(framesRead - 1, static_cast<uint32_t>(i * ratio));
        float l = 0.0f;
        float r = 0.0f;
        if (ctx->isFloat && ctx->bitsPerSample == 32) {
            const float* f = reinterpret_cast<const float*>(data) + srcIdx * srcCh;
            l = f[0];
            r = (srcCh >= 2) ? f[1] : f[0];
        } else if (!ctx->isFloat && ctx->bitsPerSample == 16) {
            const int16_t* s = reinterpret_cast<const int16_t*>(data) + srcIdx * srcCh;
            l = static_cast<float>(s[0]) / 32768.0f;
            r = static_cast<float>((srcCh >= 2) ? s[1] : s[0]) / 32768.0f;
        }
        dst[i * 2 + 0] = FloatToInt16(l);
        dst[i * 2 + 1] = FloatToInt16(r);
        ++writtenFrames;
    }

    ctx->captureClient->ReleaseBuffer(framesRead);
    *outBytes = writtenFrames * 4;
    return (*outBytes > 0) ? 1 : 0;
}

NEXUS_MEDIA_API void NexusAudio_Destroy(void* rawCtx) {
    auto* ctx = static_cast<WasapiLoopbackContext*>(rawCtx);
    delete ctx;
}

} // extern "C"
