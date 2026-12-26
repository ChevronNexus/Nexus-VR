#include "NexusMediaPipeline.h"

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <d3d11_1.h>
#include <dxgi1_2.h>
#include <mfapi.h>
#include <mfidl.h>
#include <mftransform.h>
#include <mferror.h>
#include <icodecapi.h>
#include <initguid.h>
#include <codecapi.h>

#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

namespace {

template <typename T>
void SafeRelease(T*& ptr) {
    if (ptr != nullptr) {
        ptr->Release();
        ptr = nullptr;
    }
}

GUID CodecIdToMfGuid(int codecId) {
    switch (codecId) {
        case NEXUS_CODEC_HEVC: return MFVideoFormat_HEVC;
        case NEXUS_CODEC_AV1:  return MFVideoFormat_AV1;
        case NEXUS_CODEC_H264:
        default:               return MFVideoFormat_H264;
    }
}

std::string WideToUtf8(const wchar_t* wstr) {
    if (!wstr || wstr[0] == L'\0') return {};
    int needed = WideCharToMultiByte(CP_UTF8, 0, wstr, -1, nullptr, 0, nullptr, nullptr);
    if (needed <= 1) return {};
    std::string out(static_cast<size_t>(needed - 1), '\0');
    WideCharToMultiByte(CP_UTF8, 0, wstr, -1, out.data(), needed, nullptr, nullptr);
    return out;
}

class TimerResolutionGuard {
public:
    TimerResolutionGuard() {
        winmmMod_ = LoadLibraryW(L"winmm.dll");
        if (winmmMod_) {
            beginFn_ = reinterpret_cast<PeriodFn>(GetProcAddress(winmmMod_, "timeBeginPeriod"));
            endFn_ = reinterpret_cast<PeriodFn>(GetProcAddress(winmmMod_, "timeEndPeriod"));
            if (beginFn_ && beginFn_(1) == 0) {
                active_ = true;
            }
        }
    }
    ~TimerResolutionGuard() {
        if (active_ && endFn_) {
            endFn_(1);
        }
        if (winmmMod_) {
            FreeLibrary(winmmMod_);
        }
    }
private:
    using PeriodFn = UINT (WINAPI*)(UINT);
    HMODULE winmmMod_ = nullptr;
    PeriodFn beginFn_ = nullptr;
    PeriodFn endFn_ = nullptr;
    bool active_ = false;
};

bool TryOpenSharedTexOnDevice(ID3D11Device* dev, HANDLE srcHandle, ID3D11Texture2D** outTex) {
    if (!dev || !srcHandle || !outTex) return false;
    *outTex = nullptr;
    if (SUCCEEDED(dev->OpenSharedResource(srcHandle, __uuidof(ID3D11Texture2D), reinterpret_cast<void**>(outTex)))
        && *outTex != nullptr) {
        return true;
    }
    ID3D11Device1* dev1 = nullptr;
    if (SUCCEEDED(dev->QueryInterface(__uuidof(ID3D11Device1), reinterpret_cast<void**>(&dev1))) && dev1) {
        HRESULT hr = dev1->OpenSharedResource1(srcHandle, __uuidof(ID3D11Texture2D), reinterpret_cast<void**>(outTex));
        dev1->Release();
        if (SUCCEEDED(hr) && *outTex != nullptr) {
            return true;
        }
    }
    return false;
}

class MfInitializer {
public:
    MfInitializer() {
        HRESULT hrCo = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
        comOwned_ = (hrCo == S_OK || hrCo == S_FALSE);
        HRESULT hrMf = MFStartup(MF_VERSION, MFSTARTUP_NOSOCKET);
        mfOwned_ = SUCCEEDED(hrMf);
    }
    ~MfInitializer() {
        if (mfOwned_) MFShutdown();
        if (comOwned_) CoUninitialize();
    }
private:
    bool comOwned_ = false;
    bool mfOwned_ = false;
};

struct VideoEncoderContext {
    TimerResolutionGuard timerGuard;
    std::mutex mutex;
    bool mfStarted = false;
    bool comStarted = false;

    int width = 1920;
    int height = 1080;
    int fps = 90;
    int bitrateMbps = 65;
    int codecId = NEXUS_CODEC_HEVC;

    // D3D11 + Video Processor + DXGI Device Manager
    UINT d3dVendorId = 0;
    ID3D11Device* d3dDevice = nullptr;
    ID3D11DeviceContext* d3dContext = nullptr;
    ID3D11VideoDevice* videoDevice = nullptr;
    ID3D11VideoContext* videoContext = nullptr;
    ID3D11VideoProcessorEnumerator* vpEnum = nullptr;
    ID3D11VideoProcessor* vp = nullptr;
    IMFDXGIDeviceManager* dxgiManager = nullptr;
    UINT dxgiResetToken = 0;

    // NV12 Encoder Input Surfaces
    ID3D11Texture2D* nv12Tex = nullptr;
    ID3D11Texture2D* nv12Staging = nullptr;
    ID3D11VideoProcessorOutputView* nv12OutView = nullptr;

    // Cached shared source handle (from vrserver), with cross-adapter Optimus fallback
    uint64_t cachedSharedHandle = 0;
    ID3D11Device* cachedSrcDev = nullptr;
    ID3D11DeviceContext* cachedSrcCtx = nullptr;
    bool cachedSrcSeparateDevice = false;
    ID3D11Texture2D* cachedSrcTex = nullptr;
    ID3D11Texture2D* cachedSrcStaging = nullptr;
    ID3D11Texture2D* cachedSrcUploadTex = nullptr;
    ID3D11VideoProcessorInputView* cachedSrcView = nullptr;
    uint32_t cachedSrcW = 0;
    uint32_t cachedSrcH = 0;

    // Desktop duplication fallback (supports Optimus dual-GPU adapters cleanly)
    ID3D11Device* deskCapDevice = nullptr;
    ID3D11DeviceContext* deskCapContext = nullptr;
    bool deskCapSeparateDevice = false;
    IDXGIOutputDuplication* deskDupl = nullptr;
    ID3D11Texture2D* deskCapStaging = nullptr;
    ID3D11Texture2D* deskLastTex = nullptr;
    ID3D11VideoProcessorInputView* deskLastView = nullptr;
    ID3D11VideoProcessorInputView* deskLastViewRight = nullptr;
    uint32_t deskW = 0;
    uint32_t deskH = 0;
    std::vector<uint8_t> deskCpuScratch;

    // Synthetic test pattern texture
    ID3D11Texture2D* testPatternTex = nullptr;
    ID3D11VideoProcessorInputView* testPatternView = nullptr;
    ID3D11VideoProcessorInputView* testPatternViewRight = nullptr;

    // Media Foundation Transform Encoder
    IMFTransform* mft = nullptr;
    IMFMediaEventGenerator* eventGen = nullptr;
    ICodecAPI* codecApi = nullptr;
    bool isAsyncMft = false;
    bool useDxgiInput = false;
    bool mftProvidesOutputSamples = false;
    DWORD mftOutputBufSize = 2 * 1024 * 1024;
    int pendingNeedInput = 0;
    bool forceKeyFrameNext = true;
    int64_t sampleTime100ns = 0;
    std::string activeEncoderName;

    ~VideoEncoderContext() {
        DestroyEncoderOnly();
        DestroyD3d();
        if (mfStarted) MFShutdown();
        if (comStarted) CoUninitialize();
    }

    void ReleaseCachedSharedSource() {
        SafeRelease(cachedSrcView);
        SafeRelease(cachedSrcUploadTex);
        SafeRelease(cachedSrcStaging);
        SafeRelease(cachedSrcTex);
        if (cachedSrcSeparateDevice) {
            SafeRelease(cachedSrcCtx);
            SafeRelease(cachedSrcDev);
        } else {
            cachedSrcCtx = nullptr;
            cachedSrcDev = nullptr;
        }
        cachedSrcSeparateDevice = false;
        cachedSharedHandle = 0;
        cachedSrcW = 0;
        cachedSrcH = 0;
    }

    void ReleaseDesktopDupl() {
        SafeRelease(deskLastViewRight);
        SafeRelease(deskLastView);
        SafeRelease(deskLastTex);
        SafeRelease(deskCapStaging);
        SafeRelease(deskDupl);
        if (deskCapSeparateDevice) {
            SafeRelease(deskCapContext);
            SafeRelease(deskCapDevice);
        } else {
            deskCapContext = nullptr;
            deskCapDevice = nullptr;
        }
        deskCapSeparateDevice = false;
        deskW = 0;
        deskH = 0;
    }

    void DestroyEncoderOnly() {
        if (mft) {
            mft->ProcessMessage(MFT_MESSAGE_NOTIFY_END_OF_STREAM, 0);
            mft->ProcessMessage(MFT_MESSAGE_COMMAND_FLUSH, 0);
        }
        SafeRelease(codecApi);
        SafeRelease(eventGen);
        SafeRelease(mft);
        isAsyncMft = false;
        useDxgiInput = false;
        pendingNeedInput = 0;
        activeEncoderName.clear();
    }

    void DestroyD3d() {
        ReleaseCachedSharedSource();
        ReleaseDesktopDupl();
        SafeRelease(testPatternViewRight);
        SafeRelease(testPatternView);
        SafeRelease(testPatternTex);
        SafeRelease(nv12OutView);
        SafeRelease(nv12Staging);
        SafeRelease(nv12Tex);
        SafeRelease(vp);
        SafeRelease(vpEnum);
        SafeRelease(videoContext);
        SafeRelease(videoDevice);
        SafeRelease(dxgiManager);
        SafeRelease(d3dContext);
        SafeRelease(d3dDevice);
    }

    bool InitD3d(UINT preferVendorId = 0x10DE) {
        if (d3dDevice != nullptr) return true;

        UINT flags = D3D11_CREATE_DEVICE_VIDEO_SUPPORT | D3D11_CREATE_DEVICE_BGRA_SUPPORT;
        D3D_FEATURE_LEVEL levels[] = {
            D3D_FEATURE_LEVEL_11_1,
            D3D_FEATURE_LEVEL_11_0
        };

        IDXGIAdapter1* chosenAdapter = nullptr;
        IDXGIFactory1* factory = nullptr;
        if (SUCCEEDED(CreateDXGIFactory1(__uuidof(IDXGIFactory1), reinterpret_cast<void**>(&factory))) && factory) {
            IDXGIAdapter1* cand = nullptr;
            UINT bestScore = 0;
            for (UINT i = 0; factory->EnumAdapters1(i, &cand) != DXGI_ERROR_NOT_FOUND; ++i) {
                DXGI_ADAPTER_DESC1 desc{};
                cand->GetDesc1(&desc);
                if ((desc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE) != 0) {
                    cand->Release();
                    continue;
                }
                UINT score = (desc.VendorId == preferVendorId) ? 500
                    : ((desc.VendorId == 0x10DE) ? 300 : ((desc.VendorId == 0x1002) ? 200 : 100));
                if (score > bestScore) {
                    if (chosenAdapter) chosenAdapter->Release();
                    chosenAdapter = cand;
                    bestScore = score;
                } else {
                    cand->Release();
                }
            }
            factory->Release();
        }

        HRESULT hr = E_FAIL;
        if (chosenAdapter) {
            DXGI_ADAPTER_DESC1 desc{};
            chosenAdapter->GetDesc1(&desc);
            hr = D3D11CreateDevice(
                chosenAdapter, D3D_DRIVER_TYPE_UNKNOWN, nullptr, flags,
                levels, 2, D3D11_SDK_VERSION,
                &d3dDevice, nullptr, &d3dContext);
            if (SUCCEEDED(hr) && d3dDevice) {
                d3dVendorId = desc.VendorId;
            }
            chosenAdapter->Release();
        }
        if (FAILED(hr) || !d3dDevice) {
            hr = D3D11CreateDevice(
                nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, flags,
                levels, 2, D3D11_SDK_VERSION,
                &d3dDevice, nullptr, &d3dContext);
            if (SUCCEEDED(hr) && d3dDevice) {
                IDXGIDevice* xd = nullptr;
                IDXGIAdapter* xa = nullptr;
                if (SUCCEEDED(d3dDevice->QueryInterface(__uuidof(IDXGIDevice), reinterpret_cast<void**>(&xd))) && xd) {
                    if (SUCCEEDED(xd->GetAdapter(&xa)) && xa) {
                        DXGI_ADAPTER_DESC ad{};
                        xa->GetDesc(&ad);
                        d3dVendorId = ad.VendorId;
                        xa->Release();
                    }
                    xd->Release();
                }
            }
        }
        if (FAILED(hr) || !d3dDevice) {
            return false;
        }

        ID3D10Multithread* mt = nullptr;
        if (SUCCEEDED(d3dDevice->QueryInterface(__uuidof(ID3D10Multithread), reinterpret_cast<void**>(&mt))) && mt) {
            mt->SetMultithreadProtected(TRUE);
            mt->Release();
        }

        if (FAILED(MFCreateDXGIDeviceManager(&dxgiResetToken, &dxgiManager)) || !dxgiManager) {
            return false;
        }
        if (FAILED(dxgiManager->ResetDevice(d3dDevice, dxgiResetToken))) {
            return false;
        }

        if (FAILED(d3dDevice->QueryInterface(__uuidof(ID3D11VideoDevice), reinterpret_cast<void**>(&videoDevice))) || !videoDevice) {
            return false;
        }
        if (FAILED(d3dContext->QueryInterface(__uuidof(ID3D11VideoContext), reinterpret_cast<void**>(&videoContext))) || !videoContext) {
            return false;
        }

        return EnsureNv12Surfaces();
    }

    bool EnsureNv12Surfaces() {
        if (!d3dDevice || !videoDevice) return false;

        // Encoder dimensions must be even
        width = std::clamp((width + 1) & ~1, 640, 4096);
        height = std::clamp((height + 1) & ~1, 360, 2160);

        SafeRelease(nv12OutView);
        SafeRelease(nv12Staging);
        SafeRelease(nv12Tex);
        SafeRelease(vp);
        SafeRelease(vpEnum);

        D3D11_TEXTURE2D_DESC nvDesc{};
        nvDesc.Width = static_cast<UINT>(width);
        nvDesc.Height = static_cast<UINT>(height);
        nvDesc.MipLevels = 1;
        nvDesc.ArraySize = 1;
        nvDesc.Format = DXGI_FORMAT_NV12;
        nvDesc.SampleDesc.Count = 1;
        nvDesc.Usage = D3D11_USAGE_DEFAULT;
        nvDesc.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
        if (FAILED(d3dDevice->CreateTexture2D(&nvDesc, nullptr, &nv12Tex)) || !nv12Tex) {
            return false;
        }

        D3D11_TEXTURE2D_DESC stDesc = nvDesc;
        stDesc.Usage = D3D11_USAGE_STAGING;
        stDesc.BindFlags = 0;
        stDesc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
        if (FAILED(d3dDevice->CreateTexture2D(&stDesc, nullptr, &nv12Staging)) || !nv12Staging) {
            return false;
        }

        D3D11_VIDEO_PROCESSOR_CONTENT_DESC vpDesc{};
        vpDesc.InputFrameFormat = D3D11_VIDEO_FRAME_FORMAT_PROGRESSIVE;
        vpDesc.InputWidth = static_cast<UINT>(width);
        vpDesc.InputHeight = static_cast<UINT>(height);
        vpDesc.OutputWidth = static_cast<UINT>(width);
        vpDesc.OutputHeight = static_cast<UINT>(height);
        vpDesc.Usage = D3D11_VIDEO_USAGE_PLAYBACK_NORMAL;

        if (FAILED(videoDevice->CreateVideoProcessorEnumerator(&vpDesc, &vpEnum)) || !vpEnum) {
            return false;
        }
        if (FAILED(videoDevice->CreateVideoProcessor(vpEnum, 0, &vp)) || !vp) {
            return false;
        }

        D3D11_VIDEO_PROCESSOR_OUTPUT_VIEW_DESC outViewDesc{};
        outViewDesc.ViewDimension = D3D11_VPOV_DIMENSION_TEXTURE2D;
        outViewDesc.Texture2D.MipSlice = 0;
        if (FAILED(videoDevice->CreateVideoProcessorOutputView(nv12Tex, vpEnum, &outViewDesc, &nv12OutView)) || !nv12OutView) {
            return false;
        }
        return true;
    }

    void ApplyLowLatencyCodecParams(ICodecAPI* api, int targetBitrateMbps, int targetFps) {
        if (!api) return;

        const ULONG meanBps = static_cast<ULONG>(std::clamp(targetBitrateMbps, 5, 200)) * 1000000UL;

        VARIANT v{};
        VariantInit(&v);
        v.vt = VT_BOOL;
        v.boolVal = VARIANT_TRUE;
        api->SetValue(&CODECAPI_AVLowLatencyMode, &v);

        VariantInit(&v);
        v.vt = VT_UI4;
        v.ulVal = eAVEncCommonRateControlMode_CBR;
        api->SetValue(&CODECAPI_AVEncCommonRateControlMode, &v);

        VariantInit(&v);
        v.vt = VT_UI4;
        v.ulVal = meanBps;
        api->SetValue(&CODECAPI_AVEncCommonMeanBitRate, &v);

        VariantInit(&v);
        v.vt = VT_UI4;
        v.ulVal = meanBps + (meanBps / 5);
        api->SetValue(&CODECAPI_AVEncCommonMaxBitRate, &v);

        // Tight 0.25s VBV buffer prevents huge IDR spikes from dropping UDP fragments on Wi-Fi
        VariantInit(&v);
        v.vt = VT_UI4;
        v.ulVal = std::max<ULONG>(meanBps / 4, 2000000UL);
        api->SetValue(&CODECAPI_AVEncCommonBufferSize, &v);

        // 0.5-second IDR GOP for fast Wi-Fi packet-loss recovery without prolonged flicker
        VariantInit(&v);
        v.vt = VT_UI4;
        v.ulVal = static_cast<ULONG>(std::clamp(targetFps / 2, 20, 60));
        api->SetValue(&CODECAPI_AVEncMPVGOPSize, &v);

        VariantInit(&v);
        v.vt = VT_UI4;
        v.ulVal = 0; // Zero B-frames for minimum motion-to-photon latency
        api->SetValue(&CODECAPI_AVEncMPVDefaultBPictureCount, &v);
    }

    bool TryActivateMft(IMFActivate* act, const GUID& outSubtype, bool allowD3dManager) {
        DestroyEncoderOnly();

        WCHAR* friendlyName = nullptr;
        UINT32 fnLen = 0;
        if (SUCCEEDED(act->GetAllocatedString(MFT_FRIENDLY_NAME_Attribute, &friendlyName, &fnLen)) && friendlyName) {
            activeEncoderName = WideToUtf8(friendlyName);
            CoTaskMemFree(friendlyName);
        }

        if (FAILED(act->ActivateObject(__uuidof(IMFTransform), reinterpret_cast<void**>(&mft))) || !mft) {
            DestroyEncoderOnly();
            return false;
        }

        IMFAttributes* attrs = nullptr;
        if (SUCCEEDED(mft->GetAttributes(&attrs)) && attrs) {
            UINT32 asyncVal = 0;
            if (SUCCEEDED(attrs->GetUINT32(MF_TRANSFORM_ASYNC, &asyncVal)) && asyncVal != 0) {
                isAsyncMft = true;
                attrs->SetUINT32(MF_TRANSFORM_ASYNC_UNLOCK, TRUE);
            }
            attrs->Release();
        }

        if (isAsyncMft) {
            if (FAILED(mft->QueryInterface(__uuidof(IMFMediaEventGenerator), reinterpret_cast<void**>(&eventGen))) || !eventGen) {
                DestroyEncoderOnly();
                return false;
            }
        }

        useDxgiInput = false;
        if (allowD3dManager && dxgiManager != nullptr) {
            if (SUCCEEDED(mft->ProcessMessage(MFT_MESSAGE_SET_D3D_MANAGER, reinterpret_cast<ULONG_PTR>(dxgiManager)))) {
                useDxgiInput = true;
            }
        }

        mft->QueryInterface(__uuidof(ICodecAPI), reinterpret_cast<void**>(&codecApi));
        ApplyLowLatencyCodecParams(codecApi, bitrateMbps, fps);

        IMFMediaType* outType = nullptr;
        if (FAILED(MFCreateMediaType(&outType)) || !outType) {
            DestroyEncoderOnly();
            return false;
        }
        outType->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video);
        outType->SetGUID(MF_MT_SUBTYPE, outSubtype);
        outType->SetUINT32(MF_MT_AVG_BITRATE, static_cast<UINT32>(std::clamp(bitrateMbps, 5, 200) * 1000000));
        outType->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive);
        if (outSubtype == MFVideoFormat_HEVC) {
            outType->SetUINT32(MF_MT_MPEG2_PROFILE, eAVEncH265VProfile_Main_420_8);
        } else if (outSubtype == MFVideoFormat_H264) {
            outType->SetUINT32(MF_MT_MPEG2_PROFILE, eAVEncH264VProfile_High);
        }
        MFSetAttributeSize(outType, MF_MT_FRAME_SIZE, static_cast<UINT32>(width), static_cast<UINT32>(height));
        MFSetAttributeRatio(outType, MF_MT_FRAME_RATE, static_cast<UINT32>(fps), 1);
        MFSetAttributeRatio(outType, MF_MT_PIXEL_ASPECT_RATIO, 1, 1);

        HRESULT hrOut = mft->SetOutputType(0, outType, 0);
        outType->Release();
        if (FAILED(hrOut)) {
            DestroyEncoderOnly();
            return false;
        }

        // Negotiate NV12 input type from MFT's available list or construct explicitly
        bool inputOk = false;
        for (DWORD idx = 0; idx < 32; ++idx) {
            IMFMediaType* availIn = nullptr;
            if (FAILED(mft->GetInputAvailableType(0, idx, &availIn)) || !availIn) break;
            GUID sub{};
            if (SUCCEEDED(availIn->GetGUID(MF_MT_SUBTYPE, &sub)) && sub == MFVideoFormat_NV12) {
                MFSetAttributeSize(availIn, MF_MT_FRAME_SIZE, static_cast<UINT32>(width), static_cast<UINT32>(height));
                MFSetAttributeRatio(availIn, MF_MT_FRAME_RATE, static_cast<UINT32>(fps), 1);
                availIn->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive);
                MFSetAttributeRatio(availIn, MF_MT_PIXEL_ASPECT_RATIO, 1, 1);
                if (SUCCEEDED(mft->SetInputType(0, availIn, 0))) {
                    inputOk = true;
                    availIn->Release();
                    break;
                }
            }
            availIn->Release();
        }

        if (!inputOk) {
            IMFMediaType* inType = nullptr;
            if (SUCCEEDED(MFCreateMediaType(&inType)) && inType) {
                inType->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video);
                inType->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_NV12);
                inType->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive);
                MFSetAttributeSize(inType, MF_MT_FRAME_SIZE, static_cast<UINT32>(width), static_cast<UINT32>(height));
                MFSetAttributeRatio(inType, MF_MT_FRAME_RATE, static_cast<UINT32>(fps), 1);
                MFSetAttributeRatio(inType, MF_MT_PIXEL_ASPECT_RATIO, 1, 1);
                if (SUCCEEDED(mft->SetInputType(0, inType, 0))) {
                    inputOk = true;
                }
                inType->Release();
            }
        }

        if (!inputOk) {
            DestroyEncoderOnly();
            return false;
        }

        MFT_OUTPUT_STREAM_INFO outInfo{};
        if (SUCCEEDED(mft->GetOutputStreamInfo(0, &outInfo))) {
            mftProvidesOutputSamples = (outInfo.dwFlags & MFT_OUTPUT_STREAM_PROVIDES_SAMPLES) != 0;
            if (outInfo.cbSize > mftOutputBufSize) {
                mftOutputBufSize = outInfo.cbSize;
            }
        }

        if (FAILED(mft->ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0))) {
            DestroyEncoderOnly();
            return false;
        }
        if (FAILED(mft->ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, 0))) {
            DestroyEncoderOnly();
            return false;
        }

        // Re-apply codec API properties after stream start (NVENC respects these reliably here)
        ApplyLowLatencyCodecParams(codecApi, bitrateMbps, fps);
        forceKeyFrameNext = true;
        sampleTime100ns = 0;
        pendingNeedInput = 0;
        return true;
    }

    bool SetupEncoderMft(bool hardwareVendorOnly = false) {
        const GUID requestedGuid = CodecIdToMfGuid(codecId);
        const GUID fallbackGuids[2] = { requestedGuid, MFVideoFormat_H264 };
        const int tryCount = (requestedGuid == MFVideoFormat_H264) ? 1 : 2;
        const UINT32 flags = MFT_ENUM_FLAG_HARDWARE | MFT_ENUM_FLAG_ASYNCMFT | MFT_ENUM_FLAG_SYNCMFT | MFT_ENUM_FLAG_SORTANDFILTER;

        // Pass 0: prefer hardware MFT with zero-copy DXGI Device Manager; Pass 1: CPU staging fallback.
        for (int pass = 0; pass < 2; ++pass) {
            const bool allowD3d = (pass == 0);
            for (int gIdx = 0; gIdx < tryCount; ++gIdx) {
                MFT_REGISTER_TYPE_INFO outReg{ MFMediaType_Video, fallbackGuids[gIdx] };
                IMFActivate** activates = nullptr;
                UINT32 count = 0;
                HRESULT hr = MFTEnumEx(
                    MFT_CATEGORY_VIDEO_ENCODER,
                    flags,
                    nullptr,
                    &outReg,
                    &activates,
                    &count);
                if (FAILED(hr) || count == 0 || !activates) continue;

                bool activated = false;
                for (UINT32 i = 0; i < count; ++i) {
                    if (!activated && activates[i] != nullptr) {
                        bool allowCandidate = true;
                        if (hardwareVendorOnly) {
                            WCHAR* fn = nullptr;
                            UINT32 fnLen = 0;
                            if (SUCCEEDED(activates[i]->GetAllocatedString(MFT_FRIENDLY_NAME_Attribute, &fn, &fnLen)) && fn) {
                                std::string n = WideToUtf8(fn);
                                CoTaskMemFree(fn);
                                allowCandidate = (n.find("NVIDIA") != std::string::npos ||
                                                  n.find("Intel") != std::string::npos ||
                                                  n.find("AMD") != std::string::npos);
                            } else {
                                allowCandidate = false;
                            }
                        }
                        if (allowCandidate) {
                            activated = TryActivateMft(activates[i], fallbackGuids[gIdx], allowD3d);
                        }
                    }
                    if (activates[i]) activates[i]->Release();
                }
                CoTaskMemFree(activates);
                if (activated) return true;
            }
        }
        return false;
    }

    bool PumpEvents(DWORD waitMs) {
        if (!isAsyncMft || !eventGen) return true;
        auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(waitMs);
        while (true) {
            IMFMediaEvent* ev = nullptr;
            HRESULT hr = eventGen->GetEvent(MF_EVENT_FLAG_NO_WAIT, &ev);
            if (hr == MF_E_NO_EVENTS_AVAILABLE) {
                if (pendingNeedInput > 0 || std::chrono::steady_clock::now() >= deadline) {
                    break;
                }
                Sleep(1);
                continue;
            }
            if (FAILED(hr) || !ev) break;
            MediaEventType met = MEUnknown;
            ev->GetType(&met);
            ev->Release();

            if (met == METransformNeedInput) {
                ++pendingNeedInput;
            } else if (met == METransformHaveOutput) {
                return true;
            }
        }
        return true;
    }

    bool BlitTextureToNv12(
        ID3D11VideoProcessorInputView* view,
        ID3D11VideoProcessorInputView* viewRight,
        uint32_t srcW,
        uint32_t srcH,
        bool duplicateSbs) {
        if (!videoContext || !vp || !nv12OutView || !view || srcW == 0 || srcH == 0) return false;

        RECT srcRect{ 0, 0, static_cast<LONG>(srcW), static_cast<LONG>(srcH) };

        if (duplicateSbs && viewRight != nullptr) {
            // Single-pass dual-stream SBS blit: draws Left Eye [0..w/2) and Right Eye [w/2..w) simultaneously
            RECT fullOut{ 0, 0, width, height };
            RECT leftDst{ 0, 0, width / 2, height };
            RECT rightDst{ width / 2, 0, width, height };

            videoContext->VideoProcessorSetOutputTargetRect(vp, TRUE, &fullOut);
            for (UINT s = 0; s < 2; ++s) {
                videoContext->VideoProcessorSetStreamSourceRect(vp, s, TRUE, &srcRect);
                videoContext->VideoProcessorSetStreamFrameFormat(vp, s, D3D11_VIDEO_FRAME_FORMAT_PROGRESSIVE);
            }
            videoContext->VideoProcessorSetStreamDestRect(vp, 0, TRUE, &leftDst);
            videoContext->VideoProcessorSetStreamDestRect(vp, 1, TRUE, &rightDst);

            D3D11_VIDEO_PROCESSOR_STREAM streams[2]{};
            streams[0].Enable = TRUE;
            streams[0].pInputSurface = view;
            streams[1].Enable = TRUE;
            streams[1].pInputSurface = viewRight;
            if (FAILED(videoContext->VideoProcessorBlt(vp, nv12OutView, 0, 2, streams))) {
                return false;
            }
            // Disable stream 1 so subsequent full-frame OpenVR SBS blits don't keep sampling it
            D3D11_VIDEO_PROCESSOR_STREAM disableS1{};
            disableS1.Enable = FALSE;
            videoContext->VideoProcessorSetStreamDestRect(vp, 1, FALSE, nullptr);
        } else {
            RECT fullDst{ 0, 0, width, height };
            videoContext->VideoProcessorSetOutputTargetRect(vp, TRUE, &fullDst);
            videoContext->VideoProcessorSetStreamSourceRect(vp, 0, TRUE, &srcRect);
            videoContext->VideoProcessorSetStreamFrameFormat(vp, 0, D3D11_VIDEO_FRAME_FORMAT_PROGRESSIVE);
            videoContext->VideoProcessorSetStreamDestRect(vp, 0, TRUE, &fullDst);

            D3D11_VIDEO_PROCESSOR_STREAM stream{};
            stream.Enable = TRUE;
            stream.pInputSurface = view;
            if (FAILED(videoContext->VideoProcessorBlt(vp, nv12OutView, 0, 1, &stream))) return false;
        }
        d3dContext->Flush();
        return true;
    }

    IMFSample* CreateInputSampleFromNv12() {
        IMFSample* sample = nullptr;
        if (FAILED(MFCreateSample(&sample)) || !sample) return nullptr;

        IMFMediaBuffer* buf = nullptr;
        if (useDxgiInput && nv12Tex != nullptr) {
            if (FAILED(MFCreateDXGISurfaceBuffer(__uuidof(ID3D11Texture2D), nv12Tex, 0, FALSE, &buf))) {
                sample->Release();
                return nullptr;
            }
        } else if (nv12Tex != nullptr && nv12Staging != nullptr) {
            d3dContext->CopyResource(nv12Staging, nv12Tex);
            D3D11_MAPPED_SUBRESOURCE mapped{};
            if (FAILED(d3dContext->Map(nv12Staging, 0, D3D11_MAP_READ, 0, &mapped))) {
                sample->Release();
                return nullptr;
            }
            const DWORD nv12Bytes = static_cast<DWORD>(width * height * 3 / 2);
            if (SUCCEEDED(MFCreateMemoryBuffer(nv12Bytes, &buf)) && buf) {
                BYTE* dst = nullptr;
                if (SUCCEEDED(buf->Lock(&dst, nullptr, nullptr)) && dst) {
                    const uint8_t* srcY = static_cast<const uint8_t*>(mapped.pData);
                    for (int y = 0; y < height; ++y) {
                        std::memcpy(dst + static_cast<size_t>(y) * width, srcY + static_cast<size_t>(y) * mapped.RowPitch, width);
                    }
                    const uint8_t* srcUV = srcY + static_cast<size_t>(height) * mapped.RowPitch;
                    BYTE* dstUV = dst + static_cast<size_t>(width) * height;
                    for (int y = 0; y < height / 2; ++y) {
                        std::memcpy(dstUV + static_cast<size_t>(y) * width, srcUV + static_cast<size_t>(y) * mapped.RowPitch, width);
                    }
                    buf->Unlock();
                    buf->SetCurrentLength(nv12Bytes);
                }
            }
            d3dContext->Unmap(nv12Staging, 0);
        }

        if (!buf) {
            sample->Release();
            return nullptr;
        }

        const int64_t dur = 10000000LL / std::max(1, fps);
        sample->AddBuffer(buf);
        sample->SetSampleTime(sampleTime100ns);
        sample->SetSampleDuration(dur);
        sampleTime100ns += dur;
        buf->Release();
        return sample;
    }

    int PullEncodedOutput(uint8_t* outBuf, int outCap, int* outBytes, int* outKeyFrame) {
        if (!mft) return -1;
        *outBytes = 0;
        *outKeyFrame = 0;

        MFT_OUTPUT_DATA_BUFFER outData{};
        IMFMediaBuffer* allocBuf = nullptr;
        if (!mftProvidesOutputSamples) {
            if (FAILED(MFCreateSample(&outData.pSample)) || !outData.pSample) return -2;
            if (FAILED(MFCreateMemoryBuffer(mftOutputBufSize, &allocBuf)) || !allocBuf) {
                outData.pSample->Release();
                return -2;
            }
            outData.pSample->AddBuffer(allocBuf);
        }

        DWORD status = 0;
        HRESULT hr = mft->ProcessOutput(0, 1, &outData, &status);
        if (hr == MF_E_TRANSFORM_STREAM_CHANGE) {
            IMFMediaType* newOut = nullptr;
            if (SUCCEEDED(mft->GetOutputAvailableType(0, 0, &newOut)) && newOut) {
                mft->SetOutputType(0, newOut, 0);
                newOut->Release();
            }
            SafeRelease(allocBuf);
            SafeRelease(outData.pSample);
            SafeRelease(outData.pEvents);
            return 0;
        }
        if (hr == MF_E_TRANSFORM_NEED_MORE_INPUT) {
            SafeRelease(allocBuf);
            SafeRelease(outData.pSample);
            SafeRelease(outData.pEvents);
            return 0;
        }
        if (FAILED(hr) || !outData.pSample) {
            SafeRelease(allocBuf);
            SafeRelease(outData.pSample);
            SafeRelease(outData.pEvents);
            return -3;
        }

        UINT32 cleanPt = 0;
        if (SUCCEEDED(outData.pSample->GetUINT32(MFSampleExtension_CleanPoint, &cleanPt)) && cleanPt != 0) {
            *outKeyFrame = 1;
        }

        IMFMediaBuffer* contiguous = nullptr;
        if (SUCCEEDED(outData.pSample->ConvertToContiguousBuffer(&contiguous)) && contiguous) {
            BYTE* ptr = nullptr;
            DWORD len = 0;
            if (SUCCEEDED(contiguous->Lock(&ptr, nullptr, &len)) && ptr && len > 0) {
                if (static_cast<int>(len) <= outCap) {
                    std::memcpy(outBuf, ptr, len);
                    *outBytes = static_cast<int>(len);
                }
                contiguous->Unlock();
            }
            contiguous->Release();
        }

        SafeRelease(allocBuf);
        SafeRelease(outData.pSample);
        SafeRelease(outData.pEvents);
        return (*outBytes > 0) ? 1 : 0;
    }

    int EncodeCurrentNv12(uint8_t* outBuf, int outCap, int* outBytes, int* outKeyFrame) {
        if (!mft) return -1;

        if (forceKeyFrameNext && codecApi != nullptr) {
            VARIANT v{};
            VariantInit(&v);
            v.vt = VT_UI4;
            v.ulVal = 1;
            codecApi->SetValue(&CODECAPI_AVEncVideoForceKeyFrame, &v);
            forceKeyFrameNext = false;
        }

        if (isAsyncMft) {
            PumpEvents(15);
            if (pendingNeedInput <= 0) {
                int pulled = PullEncodedOutput(outBuf, outCap, outBytes, outKeyFrame);
                if (pulled > 0) return pulled;
                PumpEvents(15);
            }
        }

        IMFSample* inSample = CreateInputSampleFromNv12();
        if (!inSample) return -4;

        HRESULT hr = mft->ProcessInput(0, inSample, 0);
        inSample->Release();
        if (isAsyncMft && SUCCEEDED(hr) && pendingNeedInput > 0) {
            --pendingNeedInput;
        }
        if (FAILED(hr) && hr != MF_E_NOTACCEPTING) {
            return -5;
        }

        if (isAsyncMft) {
            for (int attempt = 0; attempt < 25; ++attempt) {
                IMFMediaEvent* ev = nullptr;
                HRESULT ehr = eventGen->GetEvent(MF_EVENT_FLAG_NO_WAIT, &ev);
                if (SUCCEEDED(ehr) && ev) {
                    MediaEventType met = MEUnknown;
                    ev->GetType(&met);
                    ev->Release();
                    if (met == METransformNeedInput) {
                        ++pendingNeedInput;
                    } else if (met == METransformHaveOutput) {
                        return PullEncodedOutput(outBuf, outCap, outBytes, outKeyFrame);
                    }
                } else {
                    Sleep(1);
                }
            }
            return 0;
        }

        return PullEncodedOutput(outBuf, outCap, outBytes, outKeyFrame);
    }
};

} // namespace

extern "C" {

NEXUS_MEDIA_API int NexusMedia_EnumEncoders(char* outBuf, int cap) {
    if (!outBuf || cap <= 1) return 0;
    MfInitializer mf;

    MFT_REGISTER_TYPE_INFO types[3] = {
        { MFMediaType_Video, MFVideoFormat_HEVC },
        { MFMediaType_Video, MFVideoFormat_H264 },
        { MFMediaType_Video, MFVideoFormat_AV1 }
    };
    const char* labels[3] = { "HEVC", "H264", "AV1" };

    std::string combined;
    for (int t = 0; t < 3; ++t) {
        IMFActivate** acts = nullptr;
        UINT32 count = 0;
        if (SUCCEEDED(MFTEnumEx(
                MFT_CATEGORY_VIDEO_ENCODER,
                MFT_ENUM_FLAG_HARDWARE | MFT_ENUM_FLAG_ASYNCMFT | MFT_ENUM_FLAG_SYNCMFT | MFT_ENUM_FLAG_SORTANDFILTER,
                nullptr, &types[t], &acts, &count)) && acts) {
            for (UINT32 i = 0; i < count; ++i) {
                WCHAR* wname = nullptr;
                UINT32 wlen = 0;
                if (acts[i] && SUCCEEDED(acts[i]->GetAllocatedString(MFT_FRIENDLY_NAME_Attribute, &wname, &wlen)) && wname) {
                    combined += labels[t];
                    combined += ": ";
                    combined += WideToUtf8(wname);
                    combined += "\n";
                    CoTaskMemFree(wname);
                }
                if (acts[i]) acts[i]->Release();
            }
            CoTaskMemFree(acts);
        }
    }

    int copyLen = static_cast<int>(std::min<size_t>(combined.size(), static_cast<size_t>(cap - 1)));
    std::memcpy(outBuf, combined.data(), static_cast<size_t>(copyLen));
    outBuf[copyLen] = '\0';
    return copyLen;
}

NEXUS_MEDIA_API void* NexusMedia_Create(int width, int height, int fps, int bitrateMbps, int codecId) {
    auto* ctx = new VideoEncoderContext();
    HRESULT hrCo = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    ctx->comStarted = (hrCo == S_OK || hrCo == S_FALSE);
    HRESULT hrMf = MFStartup(MF_VERSION, MFSTARTUP_NOSOCKET);
    ctx->mfStarted = SUCCEEDED(hrMf);

    ctx->width = std::clamp(width, 640, 4096);
    ctx->height = std::clamp(height, 360, 2160);
    ctx->fps = std::clamp(fps, 30, 144);
    ctx->bitrateMbps = std::clamp(bitrateMbps, 5, 200);
    ctx->codecId = codecId;

    if (!ctx->InitD3d(0x10DE)) {
        delete ctx;
        return nullptr;
    }

    // Try discrete NVIDIA hardware encoder first; on Optimus laptops where Intel QuickSync owns MFT encode,
    // re-align D3D11 device to Intel (0x8086) for zero-copy MFT + zero-copy Desktop Duplication.
    if (!ctx->SetupEncoderMft(true) || (ctx->activeEncoderName.find("Intel") != std::string::npos && ctx->d3dVendorId != 0x8086)) {
        ctx->DestroyEncoderOnly();
        ctx->DestroyD3d();
        if (!ctx->InitD3d(0x8086) || !ctx->SetupEncoderMft(true)) {
            ctx->DestroyEncoderOnly();
            ctx->DestroyD3d();
            if (!ctx->InitD3d(0x10DE) || !ctx->SetupEncoderMft(false)) {
                delete ctx;
                return nullptr;
            }
        }
    }
    return ctx;
}

NEXUS_MEDIA_API int NexusMedia_Configure(void* rawCtx, int width, int height, int fps, int bitrateMbps, int codecId) {
    auto* ctx = static_cast<VideoEncoderContext*>(rawCtx);
    if (!ctx) return -1;
    std::lock_guard<std::mutex> lock(ctx->mutex);

    ctx->width = std::clamp(width, 640, 4096);
    ctx->height = std::clamp(height, 360, 2160);
    ctx->fps = std::clamp(fps, 30, 144);
    ctx->bitrateMbps = std::clamp(bitrateMbps, 5, 200);
    ctx->codecId = codecId;

    if (!ctx->EnsureNv12Surfaces()) return -2;
    if (!ctx->SetupEncoderMft(true) && !ctx->SetupEncoderMft(false)) return -3;
    return 0;
}

NEXUS_MEDIA_API void NexusMedia_RequestKeyFrame(void* rawCtx) {
    auto* ctx = static_cast<VideoEncoderContext*>(rawCtx);
    if (!ctx) return;
    std::lock_guard<std::mutex> lock(ctx->mutex);
    ctx->forceKeyFrameNext = true;
}

NEXUS_MEDIA_API int NexusMedia_GetActiveEncoderName(void* rawCtx, char* outBuf, int cap) {
    auto* ctx = static_cast<VideoEncoderContext*>(rawCtx);
    if (!ctx || !outBuf || cap <= 1) return 0;
    std::lock_guard<std::mutex> lock(ctx->mutex);
    int len = static_cast<int>(std::min<size_t>(ctx->activeEncoderName.size(), static_cast<size_t>(cap - 1)));
    std::memcpy(outBuf, ctx->activeEncoderName.data(), static_cast<size_t>(len));
    outBuf[len] = '\0';
    return len;
}

NEXUS_MEDIA_API int NexusMedia_EncodeFromSharedHandle(
    void* rawCtx,
    uint64_t sharedHandle,
    uint8_t* outBuf,
    int outBufCapacity,
    int* outBytes,
    int* outIsKeyFrame,
    int* outWidth,
    int* outHeight) {
    auto* ctx = static_cast<VideoEncoderContext*>(rawCtx);
    if (!ctx || !sharedHandle || !outBuf || outBufCapacity <= 0 || !outBytes || !outIsKeyFrame) return -1;

    std::lock_guard<std::mutex> lock(ctx->mutex);
    if (outWidth) *outWidth = ctx->width;
    if (outHeight) *outHeight = ctx->height;

    if (ctx->cachedSharedHandle != sharedHandle || ctx->cachedSrcTex == nullptr) {
        ctx->ReleaseCachedSharedSource();
        HANDLE h = reinterpret_cast<HANDLE>(static_cast<uintptr_t>(sharedHandle));
        if (TryOpenSharedTexOnDevice(ctx->d3dDevice, h, &ctx->cachedSrcTex) && ctx->cachedSrcTex != nullptr) {
            ctx->cachedSrcDev = ctx->d3dDevice;
            ctx->cachedSrcCtx = ctx->d3dContext;
            ctx->cachedSrcSeparateDevice = false;
        } else {
            // Optimus / dual-GPU fallback: open shared handle on whichever adapter owns it (e.g., RTX 4050 vs Intel UHD)
            IDXGIFactory1* fac = nullptr;
            if (SUCCEEDED(CreateDXGIFactory1(__uuidof(IDXGIFactory1), reinterpret_cast<void**>(&fac))) && fac) {
                IDXGIAdapter1* adap = nullptr;
                for (UINT a = 0; !ctx->cachedSrcTex && fac->EnumAdapters1(a, &adap) != DXGI_ERROR_NOT_FOUND; ++a) {
                    DXGI_ADAPTER_DESC1 ad{};
                    adap->GetDesc1(&ad);
                    if ((ad.Flags & DXGI_ADAPTER_FLAG_SOFTWARE) == 0) {
                        ID3D11Device* capDev = nullptr;
                        ID3D11DeviceContext* capCtx = nullptr;
                        D3D_FEATURE_LEVEL fl = D3D_FEATURE_LEVEL_11_0;
                        if (SUCCEEDED(D3D11CreateDevice(adap, D3D_DRIVER_TYPE_UNKNOWN, nullptr, D3D11_CREATE_DEVICE_BGRA_SUPPORT, &fl, 1, D3D11_SDK_VERSION, &capDev, nullptr, &capCtx)) && capDev) {
                            ID3D11Texture2D* opened = nullptr;
                            if (TryOpenSharedTexOnDevice(capDev, h, &opened) && opened != nullptr) {
                                ctx->cachedSrcTex = opened;
                                ctx->cachedSrcDev = capDev;
                                ctx->cachedSrcCtx = capCtx;
                                ctx->cachedSrcSeparateDevice = true;
                            } else {
                                capCtx->Release();
                                capDev->Release();
                            }
                        }
                    }
                    adap->Release();
                }
                fac->Release();
            }
        }

        if (!ctx->cachedSrcTex) {
            return -2;
        }

        D3D11_TEXTURE2D_DESC sd{};
        ctx->cachedSrcTex->GetDesc(&sd);
        ctx->cachedSrcW = sd.Width;
        ctx->cachedSrcH = sd.Height;

        ID3D11Texture2D* vpTex = ctx->cachedSrcTex;
        if (ctx->cachedSrcSeparateDevice) {
            D3D11_TEXTURE2D_DESC st{};
            st.Width = sd.Width;
            st.Height = sd.Height;
            st.MipLevels = 1;
            st.ArraySize = 1;
            st.Format = sd.Format;
            st.SampleDesc.Count = 1;
            st.Usage = D3D11_USAGE_STAGING;
            st.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
            if (FAILED(ctx->cachedSrcDev->CreateTexture2D(&st, nullptr, &ctx->cachedSrcStaging)) || !ctx->cachedSrcStaging) {
                ctx->ReleaseCachedSharedSource();
                return -2;
            }

            D3D11_TEXTURE2D_DESC ut{};
            ut.Width = sd.Width;
            ut.Height = sd.Height;
            ut.MipLevels = 1;
            ut.ArraySize = 1;
            ut.Format = sd.Format;
            ut.SampleDesc.Count = 1;
            ut.Usage = D3D11_USAGE_DEFAULT;
            ut.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
            if (FAILED(ctx->d3dDevice->CreateTexture2D(&ut, nullptr, &ctx->cachedSrcUploadTex)) || !ctx->cachedSrcUploadTex) {
                ctx->ReleaseCachedSharedSource();
                return -2;
            }
            vpTex = ctx->cachedSrcUploadTex;
        }

        D3D11_VIDEO_PROCESSOR_INPUT_VIEW_DESC ivDesc{};
        ivDesc.FourCC = 0;
        ivDesc.ViewDimension = D3D11_VPIV_DIMENSION_TEXTURE2D;
        ivDesc.Texture2D.MipSlice = 0;
        ivDesc.Texture2D.ArraySlice = 0;
        if (FAILED(ctx->videoDevice->CreateVideoProcessorInputView(vpTex, ctx->vpEnum, &ivDesc, &ctx->cachedSrcView))) {
            ctx->ReleaseCachedSharedSource();
            return -3;
        }
        ctx->cachedSharedHandle = sharedHandle;
    }

    if (ctx->cachedSrcSeparateDevice && ctx->cachedSrcStaging && ctx->cachedSrcUploadTex && ctx->cachedSrcCtx) {
        IDXGIKeyedMutex* km = nullptr;
        bool acquired = false;
        if (SUCCEEDED(ctx->cachedSrcTex->QueryInterface(__uuidof(IDXGIKeyedMutex), reinterpret_cast<void**>(&km))) && km != nullptr) {
            if (SUCCEEDED(km->AcquireSync(0, 5))) {
                acquired = true;
            }
        }
        if (km == nullptr || acquired) {
            ctx->cachedSrcCtx->CopyResource(ctx->cachedSrcStaging, ctx->cachedSrcTex);
            ctx->cachedSrcCtx->Flush();
            D3D11_MAPPED_SUBRESOURCE mapped{};
            if (SUCCEEDED(ctx->cachedSrcCtx->Map(ctx->cachedSrcStaging, 0, D3D11_MAP_READ, 0, &mapped))) {
                ctx->d3dContext->UpdateSubresource(ctx->cachedSrcUploadTex, 0, nullptr, mapped.pData, mapped.RowPitch, 0);
                ctx->cachedSrcCtx->Unmap(ctx->cachedSrcStaging, 0);
            }
        }
        if (acquired && km != nullptr) {
            km->ReleaseSync(0);
        }
        if (km != nullptr) {
            km->Release();
        }
    }

    if (!ctx->BlitTextureToNv12(ctx->cachedSrcView, nullptr, ctx->cachedSrcW, ctx->cachedSrcH, false)) {
        return -4;
    }
    return ctx->EncodeCurrentNv12(outBuf, outBufCapacity, outBytes, outIsKeyFrame);
}

NEXUS_MEDIA_API int NexusMedia_EncodeDesktopSbs(
    void* rawCtx,
    uint8_t* outBuf,
    int outBufCapacity,
    int* outBytes,
    int* outIsKeyFrame,
    int* outWidth,
    int* outHeight) {
    auto* ctx = static_cast<VideoEncoderContext*>(rawCtx);
    if (!ctx || !outBuf || outBufCapacity <= 0 || !outBytes || !outIsKeyFrame) return -1;

    std::lock_guard<std::mutex> lock(ctx->mutex);
    if (outWidth) *outWidth = ctx->width;
    if (outHeight) *outHeight = ctx->height;

    if (!ctx->deskDupl) {
        // First try primary adapter attached to ctx->d3dDevice; on Optimus laptops, search all adapters for Output 0
        IDXGIDevice* dxgiDev = nullptr;
        IDXGIAdapter* mainAdapter = nullptr;
        IDXGIOutput* output = nullptr;
        if (SUCCEEDED(ctx->d3dDevice->QueryInterface(__uuidof(IDXGIDevice), reinterpret_cast<void**>(&dxgiDev))) && dxgiDev) {
            if (SUCCEEDED(dxgiDev->GetAdapter(&mainAdapter)) && mainAdapter) {
                if (SUCCEEDED(mainAdapter->EnumOutputs(0, &output)) && output) {
                    IDXGIOutput1* out1 = nullptr;
                    if (SUCCEEDED(output->QueryInterface(__uuidof(IDXGIOutput1), reinterpret_cast<void**>(&out1))) && out1) {
                        if (SUCCEEDED(out1->DuplicateOutput(ctx->d3dDevice, &ctx->deskDupl))) {
                            ctx->deskCapDevice = ctx->d3dDevice;
                            ctx->deskCapContext = ctx->d3dContext;
                            ctx->deskCapSeparateDevice = false;
                        }
                        out1->Release();
                    }
                    output->Release();
                }
                mainAdapter->Release();
            }
            dxgiDev->Release();
        }

        if (!ctx->deskDupl) {
            IDXGIFactory1* fac = nullptr;
            if (SUCCEEDED(CreateDXGIFactory1(__uuidof(IDXGIFactory1), reinterpret_cast<void**>(&fac))) && fac) {
                IDXGIAdapter1* adap = nullptr;
                for (UINT a = 0; !ctx->deskDupl && fac->EnumAdapters1(a, &adap) != DXGI_ERROR_NOT_FOUND; ++a) {
                    IDXGIOutput* out = nullptr;
                    if (SUCCEEDED(adap->EnumOutputs(0, &out)) && out) {
                        ID3D11Device* capDev = nullptr;
                        ID3D11DeviceContext* capCtx = nullptr;
                        D3D_FEATURE_LEVEL fl = D3D_FEATURE_LEVEL_11_0;
                        if (SUCCEEDED(D3D11CreateDevice(adap, D3D_DRIVER_TYPE_UNKNOWN, nullptr, D3D11_CREATE_DEVICE_BGRA_SUPPORT, &fl, 1, D3D11_SDK_VERSION, &capDev, nullptr, &capCtx)) && capDev) {
                            IDXGIOutput1* out1 = nullptr;
                            if (SUCCEEDED(out->QueryInterface(__uuidof(IDXGIOutput1), reinterpret_cast<void**>(&out1))) && out1) {
                                if (SUCCEEDED(out1->DuplicateOutput(capDev, &ctx->deskDupl))) {
                                    ctx->deskCapDevice = capDev;
                                    ctx->deskCapContext = capCtx;
                                    ctx->deskCapSeparateDevice = true;
                                } else {
                                    capCtx->Release();
                                    capDev->Release();
                                }
                                out1->Release();
                            }
                        }
                        out->Release();
                    }
                    adap->Release();
                }
                fac->Release();
            }
        }
        if (!ctx->deskDupl) return -2;

        DXGI_OUTDUPL_DESC dd{};
        ctx->deskDupl->GetDesc(&dd);
        ctx->deskW = dd.ModeDesc.Width;
        ctx->deskH = dd.ModeDesc.Height;

        D3D11_TEXTURE2D_DESC td{};
        td.Width = ctx->deskW;
        td.Height = ctx->deskH;
        td.MipLevels = 1;
        td.ArraySize = 1;
        td.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
        td.SampleDesc.Count = 1;
        td.Usage = D3D11_USAGE_DEFAULT;
        td.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
        if (FAILED(ctx->d3dDevice->CreateTexture2D(&td, nullptr, &ctx->deskLastTex)) || !ctx->deskLastTex) {
            ctx->ReleaseDesktopDupl();
            return -3;
        }
        if (ctx->deskCapSeparateDevice) {
            D3D11_TEXTURE2D_DESC st{};
            st.Width = ctx->deskW;
            st.Height = ctx->deskH;
            st.MipLevels = 1;
            st.ArraySize = 1;
            st.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
            st.SampleDesc.Count = 1;
            st.Usage = D3D11_USAGE_STAGING;
            st.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
            if (FAILED(ctx->deskCapDevice->CreateTexture2D(&st, nullptr, &ctx->deskCapStaging)) || !ctx->deskCapStaging) {
                ctx->ReleaseDesktopDupl();
                return -3;
            }
        }
        D3D11_VIDEO_PROCESSOR_INPUT_VIEW_DESC iv{};
        iv.ViewDimension = D3D11_VPIV_DIMENSION_TEXTURE2D;
        if (FAILED(ctx->videoDevice->CreateVideoProcessorInputView(ctx->deskLastTex, ctx->vpEnum, &iv, &ctx->deskLastView)) ||
            FAILED(ctx->videoDevice->CreateVideoProcessorInputView(ctx->deskLastTex, ctx->vpEnum, &iv, &ctx->deskLastViewRight))) {
            ctx->ReleaseDesktopDupl();
            return -3;
        }
    }

    DXGI_OUTDUPL_FRAME_INFO fi{};
    IDXGIResource* deskRes = nullptr;
    HRESULT hr = ctx->deskDupl->AcquireNextFrame(1, &fi, &deskRes);
    if (SUCCEEDED(hr) && deskRes) {
        ID3D11Texture2D* frameTex = nullptr;
        if (SUCCEEDED(deskRes->QueryInterface(__uuidof(ID3D11Texture2D), reinterpret_cast<void**>(&frameTex))) && frameTex) {
            if (!ctx->deskCapSeparateDevice) {
                ctx->d3dContext->CopyResource(ctx->deskLastTex, frameTex);
            } else if (ctx->deskCapStaging && ctx->deskCapContext) {
                ctx->deskCapContext->CopyResource(ctx->deskCapStaging, frameTex);
                D3D11_MAPPED_SUBRESOURCE mapped{};
                if (SUCCEEDED(ctx->deskCapContext->Map(ctx->deskCapStaging, 0, D3D11_MAP_READ, 0, &mapped))) {
                    ctx->d3dContext->UpdateSubresource(ctx->deskLastTex, 0, nullptr, mapped.pData, mapped.RowPitch, 0);
                    ctx->deskCapContext->Unmap(ctx->deskCapStaging, 0);
                }
            }
            frameTex->Release();
        }
        deskRes->Release();
        ctx->deskDupl->ReleaseFrame();
    } else if (hr == DXGI_ERROR_ACCESS_LOST) {
        ctx->ReleaseDesktopDupl();
        return 0;
    } else if (hr != DXGI_ERROR_WAIT_TIMEOUT) {
        return -4;
    }

    if (!ctx->BlitTextureToNv12(ctx->deskLastView, ctx->deskLastViewRight, ctx->deskW, ctx->deskH, true)) {
        return -5;
    }
    return ctx->EncodeCurrentNv12(outBuf, outBufCapacity, outBytes, outIsKeyFrame);
}

NEXUS_MEDIA_API int NexusMedia_EncodeTestPattern(
    void* rawCtx,
    uint32_t frameIndex,
    uint8_t* outBuf,
    int outBufCapacity,
    int* outBytes,
    int* outIsKeyFrame) {
    auto* ctx = static_cast<VideoEncoderContext*>(rawCtx);
    if (!ctx || !outBuf || outBufCapacity <= 0 || !outBytes || !outIsKeyFrame) return -1;
    std::lock_guard<std::mutex> lock(ctx->mutex);

    if (!ctx->testPatternTex) {
        D3D11_TEXTURE2D_DESC td{};
        td.Width = static_cast<UINT>(ctx->width);
        td.Height = static_cast<UINT>(ctx->height);
        td.MipLevels = 1;
        td.ArraySize = 1;
        td.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
        td.SampleDesc.Count = 1;
        td.Usage = D3D11_USAGE_DEFAULT;
        td.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
        if (FAILED(ctx->d3dDevice->CreateTexture2D(&td, nullptr, &ctx->testPatternTex)) || !ctx->testPatternTex) return -2;

        D3D11_VIDEO_PROCESSOR_INPUT_VIEW_DESC iv{};
        iv.ViewDimension = D3D11_VPIV_DIMENSION_TEXTURE2D;
        if (FAILED(ctx->videoDevice->CreateVideoProcessorInputView(ctx->testPatternTex, ctx->vpEnum, &iv, &ctx->testPatternView)) ||
            FAILED(ctx->videoDevice->CreateVideoProcessorInputView(ctx->testPatternTex, ctx->vpEnum, &iv, &ctx->testPatternViewRight))) {
            SafeRelease(ctx->testPatternView);
            SafeRelease(ctx->testPatternTex);
            return -2;
        }
    }

    ID3D11RenderTargetView* rtv = nullptr;
    if (SUCCEEDED(ctx->d3dDevice->CreateRenderTargetView(ctx->testPatternTex, nullptr, &rtv)) && rtv) {
        const float pulse = static_cast<float>(frameIndex % 60u) / 60.0f;
        const float rgba[4] = { 0.08f, 0.35f + 0.45f * pulse, 0.85f, 1.0f };
        ctx->d3dContext->ClearRenderTargetView(rtv, rgba);
        rtv->Release();
    }

    if (!ctx->BlitTextureToNv12(ctx->testPatternView, nullptr, static_cast<uint32_t>(ctx->width), static_cast<uint32_t>(ctx->height), false)) {
        return -3;
    }
    return ctx->EncodeCurrentNv12(outBuf, outBufCapacity, outBytes, outIsKeyFrame);
}

NEXUS_MEDIA_API int NexusMedia_DebugVerifyDuplicateSbsLuma(
    void* rawCtx,
    uint8_t* outLeftY,
    uint8_t* outRightY) {
    auto* ctx = static_cast<VideoEncoderContext*>(rawCtx);
    if (!ctx || !outLeftY || !outRightY) return -1;
    std::lock_guard<std::mutex> lock(ctx->mutex);

    if (!ctx->testPatternTex) {
        D3D11_TEXTURE2D_DESC td{};
        td.Width = static_cast<UINT>(ctx->width);
        td.Height = static_cast<UINT>(ctx->height);
        td.MipLevels = 1;
        td.ArraySize = 1;
        td.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
        td.SampleDesc.Count = 1;
        td.Usage = D3D11_USAGE_DEFAULT;
        td.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
        if (FAILED(ctx->d3dDevice->CreateTexture2D(&td, nullptr, &ctx->testPatternTex)) || !ctx->testPatternTex) return -2;

        D3D11_VIDEO_PROCESSOR_INPUT_VIEW_DESC iv{};
        iv.ViewDimension = D3D11_VPIV_DIMENSION_TEXTURE2D;
        if (FAILED(ctx->videoDevice->CreateVideoProcessorInputView(ctx->testPatternTex, ctx->vpEnum, &iv, &ctx->testPatternView)) ||
            FAILED(ctx->videoDevice->CreateVideoProcessorInputView(ctx->testPatternTex, ctx->vpEnum, &iv, &ctx->testPatternViewRight))) {
            return -2;
        }
    }

    ID3D11RenderTargetView* rtv = nullptr;
    if (SUCCEEDED(ctx->d3dDevice->CreateRenderTargetView(ctx->testPatternTex, nullptr, &rtv)) && rtv) {
        const float rgba[4] = { 0.8f, 0.8f, 0.8f, 1.0f };
        ctx->d3dContext->ClearRenderTargetView(rtv, rgba);
        rtv->Release();
    }

    if (!ctx->BlitTextureToNv12(ctx->testPatternView, ctx->testPatternViewRight, static_cast<uint32_t>(ctx->width), static_cast<uint32_t>(ctx->height), true)) {
        return -3;
    }

    ctx->d3dContext->CopyResource(ctx->nv12Staging, ctx->nv12Tex);
    D3D11_MAPPED_SUBRESOURCE mapped{};
    if (FAILED(ctx->d3dContext->Map(ctx->nv12Staging, 0, D3D11_MAP_READ, 0, &mapped))) {
        return -4;
    }
    const uint8_t* yPlane = static_cast<const uint8_t*>(mapped.pData);
    const size_t rowY = static_cast<size_t>(ctx->height / 2) * mapped.RowPitch;
    *outLeftY = yPlane[rowY + static_cast<size_t>(ctx->width / 4)];
    *outRightY = yPlane[rowY + static_cast<size_t>(ctx->width * 3 / 4)];
    ctx->d3dContext->Unmap(ctx->nv12Staging, 0);
    return 0;
}

NEXUS_MEDIA_API void NexusMedia_Destroy(void* rawCtx) {
    auto* ctx = static_cast<VideoEncoderContext*>(rawCtx);
    delete ctx;
}

} // extern "C"
