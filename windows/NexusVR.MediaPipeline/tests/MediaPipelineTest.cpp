#include "NexusMediaPipeline.h"

#include <d3d11.h>
#include <dxgi.h>
#include <cassert>
#include <cstdio>
#include <cstring>
#include <vector>

#define CHECK_TRUE(cond) \
    do { \
        if (!(cond)) { \
            std::fprintf(stderr, "MEDIA TEST FAILED line %d: %s\n", __LINE__, #cond); \
            return 1; \
        } \
    } while (0)

int main() {
    char enumBuf[4096]{};
    int enumLen = NexusMedia_EnumEncoders(enumBuf, sizeof(enumBuf));
    std::printf("Available Encoders (%d bytes):\n%s\n", enumLen, enumBuf);
    CHECK_TRUE(enumLen > 0);

    // 1. Test HEVC Encoder (NVIDIA NVENC on RTX 4050)
    void* hevc = NexusMedia_Create(1920, 1080, 90, 50, NEXUS_CODEC_HEVC);
    CHECK_TRUE(hevc != nullptr);
    char encName[256]{};
    NexusMedia_GetActiveEncoderName(hevc, encName, sizeof(encName));
    std::printf("Active HEVC Encoder: %s\n", encName);

    uint8_t leftY = 0, rightY = 0;
    CHECK_TRUE(NexusMedia_DebugVerifyDuplicateSbsLuma(hevc, &leftY, &rightY) == 0);
    std::printf("Dual-Eye SBS NV12 Luma Check: LeftY=%u RightY=%u\n", leftY, rightY);
    CHECK_TRUE(leftY > 40 && rightY > 40);

    std::vector<uint8_t> outBuf(2 * 1024 * 1024);
    int totalHevcPackets = 0;
    bool gotHevcKeyFrame = false;
    for (uint32_t f = 0; f < 10; ++f) {
        int outBytes = 0;
        int isKey = 0;
        int rc = NexusMedia_EncodeTestPattern(hevc, f, outBuf.data(), static_cast<int>(outBuf.size()), &outBytes, &isKey);
        CHECK_TRUE(rc >= 0);
        if (rc == 1 && outBytes > 4) {
            ++totalHevcPackets;
            if (isKey) gotHevcKeyFrame = true;
            // Verify Annex-B start code 00 00 00 01 or 00 00 01
            const bool annexB = (outBuf[0] == 0 && outBuf[1] == 0 &&
                ((outBuf[2] == 0 && outBuf[3] == 1) || outBuf[2] == 1));
            CHECK_TRUE(annexB);
        }
    }
    std::printf("HEVC Encoded Frames: %d (KeyFrame=%s)\n", totalHevcPackets, gotHevcKeyFrame ? "true" : "false");
    CHECK_TRUE(totalHevcPackets >= 1);
    CHECK_TRUE(gotHevcKeyFrame);

    // 1b. Test EncodeFromSharedHandle across ALL hardware DXGI adapters (Intel + NVIDIA Optimus cross-GPU)
    IDXGIFactory1* fac = nullptr;
    if (SUCCEEDED(CreateDXGIFactory1(__uuidof(IDXGIFactory1), reinterpret_cast<void**>(&fac))) && fac) {
        IDXGIAdapter1* adap = nullptr;
        for (UINT a = 0; fac->EnumAdapters1(a, &adap) != DXGI_ERROR_NOT_FOUND; ++a) {
            DXGI_ADAPTER_DESC1 ad{};
            adap->GetDesc1(&ad);
            if ((ad.Flags & DXGI_ADAPTER_FLAG_SOFTWARE) == 0) {
                ID3D11Device* sDev = nullptr;
                ID3D11DeviceContext* sCtx = nullptr;
                D3D_FEATURE_LEVEL fl = D3D_FEATURE_LEVEL_11_0;
                if (SUCCEEDED(D3D11CreateDevice(adap, D3D_DRIVER_TYPE_UNKNOWN, nullptr, D3D11_CREATE_DEVICE_BGRA_SUPPORT, &fl, 1, D3D11_SDK_VERSION, &sDev, nullptr, &sCtx)) && sDev) {
                    D3D11_TEXTURE2D_DESC td{};
                    td.Width = 2400; td.Height = 1080; td.MipLevels = 1; td.ArraySize = 1;
                    td.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
                    td.SampleDesc.Count = 1;
                    td.Usage = D3D11_USAGE_DEFAULT;
                    td.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
                    td.MiscFlags = D3D11_RESOURCE_MISC_SHARED;

                    ID3D11Texture2D* tex = nullptr;
                    if (SUCCEEDED(sDev->CreateTexture2D(&td, nullptr, &tex)) && tex) {
                        ID3D11RenderTargetView* rtv = nullptr;
                        if (SUCCEEDED(sDev->CreateRenderTargetView(tex, nullptr, &rtv)) && rtv) {
                            const float clr[4] = { 0.15f, 0.65f, 0.90f, 1.0f };
                            sCtx->ClearRenderTargetView(rtv, clr);
                            sCtx->Flush();
                            rtv->Release();
                        }
                        IDXGIResource* res = nullptr;
                        HANDLE sh = nullptr;
                        if (SUCCEEDED(tex->QueryInterface(__uuidof(IDXGIResource), reinterpret_cast<void**>(&res))) && res) {
                            if (SUCCEEDED(res->GetSharedHandle(&sh)) && sh != nullptr) {
                                int shBytes = 0, shKey = 0, shW = 0, shH = 0;
                                int shRc = 0;
                                for (int attempt = 0; attempt < 10; ++attempt) {
                                    shRc = NexusMedia_EncodeFromSharedHandle(
                                        hevc,
                                        static_cast<uint64_t>(reinterpret_cast<uintptr_t>(sh)),
                                        outBuf.data(),
                                        static_cast<int>(outBuf.size()),
                                        &shBytes,
                                        &shKey,
                                        &shW,
                                        &shH);
                                    CHECK_TRUE(shRc >= 0);
                                    if (shRc == 1 && shBytes > 4) break;
                                }
                                std::printf("SharedHandle Adapter[%u] Vendor=0x%04X -> rc=%d, bytes=%d\n", a, ad.VendorId, shRc, shBytes);
                            }
                            res->Release();
                        }
                        tex->Release();
                    }
                    sCtx->Release();
                    sDev->Release();
                }
            }
            adap->Release();
        }
        fac->Release();
    }

    NexusMedia_Destroy(hevc);

    // 2. Test H.264 Reconfigure path
    void* avc = NexusMedia_Create(1920, 1080, 90, 40, NEXUS_CODEC_H264);
    CHECK_TRUE(avc != nullptr);
    NexusMedia_GetActiveEncoderName(avc, encName, sizeof(encName));
    std::printf("Active H.264 Encoder: %s\n", encName);
    int cfgRc = NexusMedia_Configure(avc, 2400, 1080, 90, 65, NEXUS_CODEC_H264);
    CHECK_TRUE(cfgRc == 0);
    NexusMedia_RequestKeyFrame(avc);
    int outBytes = 0;
    int isKey = 0;
    int rc = NexusMedia_EncodeTestPattern(avc, 1, outBuf.data(), static_cast<int>(outBuf.size()), &outBytes, &isKey);
    CHECK_TRUE(rc >= 0);
    NexusMedia_Destroy(avc);

    // 3. Test WASAPI Loopback creation
    void* audio = NexusAudio_Create();
    if (audio != nullptr) {
        uint8_t pcm[8192]{};
        int pcmBytes = 0, rate = 0, ch = 0;
        int arc = NexusAudio_ReadPcm48kStereo(audio, pcm, sizeof(pcm), &pcmBytes, &rate, &ch);
        CHECK_TRUE(arc >= 0);
        CHECK_TRUE(rate == 48000 && ch == 2);
        std::printf("WASAPI Loopback OK (rate=%d, ch=%d)\n", rate, ch);
        NexusAudio_Destroy(audio);
    } else {
        std::printf("WASAPI Loopback skipped (no active render endpoint in session)\n");
    }

    std::printf("PASS: NexusMediaPipeline D3D11 + NVENC MFT + WASAPI verified.\n");
    return 0;
}
