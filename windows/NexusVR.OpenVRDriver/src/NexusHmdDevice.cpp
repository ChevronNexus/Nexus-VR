#include "NexusHmdDevice.hpp"

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <d3d11_1.h>
#include <dxgi1_2.h>

#include <algorithm>
#include <cmath>
#include <cstdio>

namespace nexus::driver {

namespace {
constexpr float kPi = 3.14159265358979323846f;
constexpr float kDegToRad = kPi / 180.0f;

float ClampSafe(float val, float lo, float hi, float fallback) {
    if (!std::isfinite(val)) return fallback;
    return std::clamp(val, lo, hi);
}

DXGI_FORMAT NormalizeExportFormat(DXGI_FORMAT fmt) {
    switch (fmt) {
        case DXGI_FORMAT_R8G8B8A8_TYPELESS:
        case DXGI_FORMAT_R8G8B8A8_UNORM_SRGB:
            return DXGI_FORMAT_R8G8B8A8_UNORM;
        case DXGI_FORMAT_B8G8R8A8_TYPELESS:
        case DXGI_FORMAT_B8G8R8A8_UNORM_SRGB:
            return DXGI_FORMAT_B8G8R8A8_UNORM;
        case DXGI_FORMAT_B8G8R8X8_TYPELESS:
        case DXGI_FORMAT_B8G8R8X8_UNORM_SRGB:
            return DXGI_FORMAT_B8G8R8X8_UNORM;
        default:
            return fmt;
    }
}

bool TryOpenSharedTexture(ID3D11Device* dev, HANDLE srcHandle, ID3D11Texture2D** outTex) {
    if (!dev || !srcHandle || !outTex) return false;
    *outTex = nullptr;
    HRESULT hr = dev->OpenSharedResource(srcHandle, __uuidof(ID3D11Texture2D), reinterpret_cast<void**>(outTex));
    if (SUCCEEDED(hr) && *outTex != nullptr) {
        return true;
    }
    ID3D11Device1* dev1 = nullptr;
    if (SUCCEEDED(dev->QueryInterface(__uuidof(ID3D11Device1), reinterpret_cast<void**>(&dev1))) && dev1) {
        hr = dev1->OpenSharedResource1(srcHandle, __uuidof(ID3D11Texture2D), reinterpret_cast<void**>(outTex));
        dev1->Release();
        if (SUCCEEDED(hr) && *outTex != nullptr) {
            return true;
        }
    }
    return false;
}
} // namespace

NexusHmdDevice::~NexusHmdDevice() {
    std::lock_guard<std::mutex> lock(captureMutex_);
    CleanupD3dCaptureLocked();
}

nexus::ipc::PresentedFrameInfo NexusHmdDevice::LatestPresentedFrame() const {
    std::lock_guard<std::mutex> lock(captureMutex_);
    nexus::ipc::PresentedFrameInfo info{};
    info.sharedTextureHandle = exportSharedHandle_;
    info.width = exportWidth_;
    info.height = exportHeight_;
    info.dxgiFormat = exportFormat_;
    info.presentFrameSeq = presentFrameSeq_;
    info.lastPresentFrameId = lastPresentFrameId_;
    return info;
}

void NexusHmdDevice::CleanupD3dCaptureLocked() {
    if (exportTex_) {
        exportTex_->Release();
        exportTex_ = nullptr;
    }
    if (d3dContext_) {
        d3dContext_->Release();
        d3dContext_ = nullptr;
    }
    if (d3dDevice_) {
        d3dDevice_->Release();
        d3dDevice_ = nullptr;
    }
    if (frameReadyEvent_) {
        CloseHandle(frameReadyEvent_);
        frameReadyEvent_ = nullptr;
    }
    exportSharedHandle_ = 0;
    exportWidth_ = 0;
    exportHeight_ = 0;
    exportFormat_ = 0;
}

bool NexusHmdDevice::EnsureCaptureDeviceForHandleLocked(HANDLE srcHandle, ID3D11Texture2D** outSrcTex) {
    if (outSrcTex == nullptr || srcHandle == nullptr) return false;
    *outSrcTex = nullptr;

    if (d3dDevice_ != nullptr) {
        if (TryOpenSharedTexture(d3dDevice_, srcHandle, outSrcTex)) {
            return true;
        }
        // Adapter mismatch or device reset: release and re-probe adapters
        if (exportTex_) { exportTex_->Release(); exportTex_ = nullptr; }
        if (d3dContext_) { d3dContext_->Release(); d3dContext_ = nullptr; }
        d3dDevice_->Release();
        d3dDevice_ = nullptr;
        exportSharedHandle_ = 0;
    }

    IDXGIFactory1* factory = nullptr;
    if (SUCCEEDED(CreateDXGIFactory1(__uuidof(IDXGIFactory1), reinterpret_cast<void**>(&factory))) && factory) {
        IDXGIAdapter1* adapter = nullptr;
        for (UINT idx = 0; factory->EnumAdapters1(idx, &adapter) != DXGI_ERROR_NOT_FOUND; ++idx) {
            ID3D11Device* candDev = nullptr;
            ID3D11DeviceContext* candCtx = nullptr;
            D3D_FEATURE_LEVEL fl = D3D_FEATURE_LEVEL_11_0;
            HRESULT hr = D3D11CreateDevice(
                adapter,
                D3D_DRIVER_TYPE_UNKNOWN,
                nullptr,
                D3D11_CREATE_DEVICE_BGRA_SUPPORT,
                &fl,
                1,
                D3D11_SDK_VERSION,
                &candDev,
                nullptr,
                &candCtx);
            adapter->Release();
            if (SUCCEEDED(hr) && candDev && candCtx) {
                if (TryOpenSharedTexture(candDev, srcHandle, outSrcTex)) {
                    d3dDevice_ = candDev;
                    d3dContext_ = candCtx;
                    factory->Release();
                    return true;
                }
                candCtx->Release();
                candDev->Release();
            }
        }
        factory->Release();
    }

    // Final fallback on WARP / default device (supports mock software test textures)
    D3D_FEATURE_LEVEL fl = D3D_FEATURE_LEVEL_11_0;
    if (SUCCEEDED(D3D11CreateDevice(
            nullptr,
            D3D_DRIVER_TYPE_HARDWARE,
            nullptr,
            D3D11_CREATE_DEVICE_BGRA_SUPPORT,
            &fl,
            1,
            D3D11_SDK_VERSION,
            &d3dDevice_,
            nullptr,
            &d3dContext_)) && d3dDevice_) {
        if (TryOpenSharedTexture(d3dDevice_, srcHandle, outSrcTex)) {
            return true;
        }
    }
    return false;
}

bool NexusHmdDevice::EnsureExportTextureLocked(uint32_t width, uint32_t height, uint32_t dxgiFormat) {
    if (!d3dDevice_ || width == 0 || height == 0) return false;
    if (exportTex_ != nullptr && exportWidth_ == width && exportHeight_ == height && exportFormat_ == dxgiFormat) {
        return true;
    }

    if (exportTex_) {
        exportTex_->Release();
        exportTex_ = nullptr;
    }
    exportSharedHandle_ = 0;

    D3D11_TEXTURE2D_DESC desc{};
    desc.Width = width;
    desc.Height = height;
    desc.MipLevels = 1;
    desc.ArraySize = 1;
    desc.Format = static_cast<DXGI_FORMAT>(dxgiFormat);
    desc.SampleDesc.Count = 1;
    desc.SampleDesc.Quality = 0;
    desc.Usage = D3D11_USAGE_DEFAULT;
    desc.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
    desc.MiscFlags = D3D11_RESOURCE_MISC_SHARED;

    ID3D11Texture2D* tex = nullptr;
    HRESULT hr = d3dDevice_->CreateTexture2D(&desc, nullptr, &tex);
    if (FAILED(hr) || !tex) {
        return false;
    }

    IDXGIResource* dxgiRes = nullptr;
    HANDLE sharedHandle = nullptr;
    if (SUCCEEDED(tex->QueryInterface(__uuidof(IDXGIResource), reinterpret_cast<void**>(&dxgiRes))) && dxgiRes) {
        hr = dxgiRes->GetSharedHandle(&sharedHandle);
        dxgiRes->Release();
    } else {
        hr = E_FAIL;
    }

    if (FAILED(hr) || sharedHandle == nullptr) {
        tex->Release();
        return false;
    }

    exportTex_ = tex;
    exportSharedHandle_ = static_cast<uint64_t>(reinterpret_cast<uintptr_t>(sharedHandle));
    exportWidth_ = width;
    exportHeight_ = height;
    exportFormat_ = dxgiFormat;
    return true;
}

void NexusHmdDevice::ConfigureDefaults(
    uint32_t displayWidth,
    uint32_t displayHeight,
    float refreshRateHz,
    float fovHorizontalDeg,
    float ipdMeters,
    float standingEyeHeightMeters,
    bool standbyTrackingAllowed) {
    displayWidth_ = std::clamp(displayWidth, 1280u, 7680u);
    displayHeight_ = std::clamp(displayHeight, 720u, 4320u);
    refreshRateHz_ = ClampSafe(refreshRateHz, 60.0f, 144.0f, 90.0f);
    fovHorizontalDeg_ = ClampSafe(fovHorizontalDeg, 70.0f, 130.0f, 100.0f);
    ipdMeters_ = ClampSafe(ipdMeters, 0.050f, 0.078f, 0.0635f);
    standingEyeHeightMeters_ = ClampSafe(standingEyeHeightMeters, 0.5f, 2.5f, 1.55f);
    standbyTrackingAllowed_ = standbyTrackingAllowed;
}

vr::EVRInitError NexusHmdDevice::Activate(uint32_t unObjectId) {
    objectId_ = unObjectId;
    propContainer_ = vr::VRProperties()->TrackedDeviceToPropertyContainer(objectId_);
    inStandby_ = false;

    LARGE_INTEGER freq{};
    LARGE_INTEGER now{};
    QueryPerformanceFrequency(&freq);
    QueryPerformanceCounter(&now);
    qpcFreq_ = static_cast<uint64_t>(freq.QuadPart > 0 ? freq.QuadPart : 1);
    vsyncStartQpc_ = static_cast<uint64_t>(now.QuadPart);

    auto* props = vr::VRProperties();
    props->SetStringProperty(propContainer_, vr::Prop_TrackingSystemName_String, "nexusvr");
    props->SetStringProperty(propContainer_, vr::Prop_ModelNumber_String, "NexusVR HMD");
    props->SetStringProperty(propContainer_, vr::Prop_SerialNumber_String, "NEXUSVR_HMD_001");
    props->SetStringProperty(propContainer_, vr::Prop_ManufacturerName_String, "Chevron Nexus");
    props->SetStringProperty(propContainer_, vr::Prop_RenderModelName_String, "generic_hmd");
    props->SetStringProperty(propContainer_, vr::Prop_DriverVersion_String, "1.0.0");

    props->SetFloatProperty(propContainer_, vr::Prop_UserIpdMeters_Float, ipdMeters_);
    props->SetFloatProperty(propContainer_, vr::Prop_UserHeadToEyeDepthMeters_Float, 0.0f);
    props->SetFloatProperty(propContainer_, vr::Prop_DisplayFrequency_Float, refreshRateHz_);
    props->SetFloatProperty(propContainer_, vr::Prop_SecondsFromVsyncToPhotons_Float, 0.011f);
    props->SetUint64Property(propContainer_, vr::Prop_CurrentUniverseId_Uint64, 2);

    props->SetBoolProperty(propContainer_, vr::Prop_IsOnDesktop_Bool, false);
    props->SetBoolProperty(propContainer_, vr::Prop_HasDisplayComponent_Bool, true);
    props->SetBoolProperty(propContainer_, vr::Prop_HasVirtualDisplayComponent_Bool, true);
    props->SetBoolProperty(propContainer_, vr::Prop_ReportsTimeSinceVSync_Bool, false);
    props->SetBoolProperty(propContainer_, vr::Prop_DriverDirectModeSendsVsyncEvents_Bool, false);
    props->SetBoolProperty(propContainer_, vr::Prop_CanUnifyCoordinateSystemWithHmd_Bool, true);
    props->SetBoolProperty(propContainer_, vr::Prop_BlockServerShutdown_Bool, false);
    props->SetInt32Property(propContainer_, vr::Prop_ExpectedControllerCount_Int32, 2);
    props->SetInt32Property(propContainer_, vr::Prop_HmdTrackingStyle_Int32, vr::HmdTrackingStyle_InsideOutCameras);

    UpdateFromIpc(nullptr, false);
    return vr::VRInitError_None;
}

void NexusHmdDevice::Deactivate() {
    {
        std::lock_guard<std::mutex> lock(captureMutex_);
        CleanupD3dCaptureLocked();
    }
    objectId_ = vr::k_unTrackedDeviceIndexInvalid;
    propContainer_ = vr::k_ulInvalidPropertyContainer;
}

void NexusHmdDevice::EnterStandby() {
    inStandby_ = true;
}

void* NexusHmdDevice::GetComponent(const char* pchComponentNameAndVersion) {
    if (pchComponentNameAndVersion == nullptr) {
        return nullptr;
    }
    if (std::strcmp(pchComponentNameAndVersion, vr::IVRDisplayComponent_Version) == 0) {
        return static_cast<vr::IVRDisplayComponent*>(this);
    }
    if (std::strcmp(pchComponentNameAndVersion, vr::IVRVirtualDisplay_Version) == 0) {
        return static_cast<vr::IVRVirtualDisplay*>(this);
    }
    return nullptr;
}

void NexusHmdDevice::DebugRequest(const char* pchRequest, char* pchResponseBuffer, uint32_t unResponseBufferSize) {
    if (pchResponseBuffer == nullptr || unResponseBufferSize == 0) {
        return;
    }
    if (pchRequest != nullptr && std::strcmp(pchRequest, "nexusvr_status") == 0) {
        std::snprintf(
            pchResponseBuffer,
            unResponseBufferSize,
            "ok width=%u height=%u hz=%.1f ipd=%.4f presents=%llu",
            displayWidth_,
            displayHeight_,
            refreshRateHz_,
            ipdMeters_,
            static_cast<unsigned long long>(VirtualDisplayPresents()));
    } else {
        pchResponseBuffer[0] = '\0';
    }
}

vr::DriverPose_t NexusHmdDevice::GetPose() {
    return latestPose_;
}

void NexusHmdDevice::UpdateFromIpc(const nexus::ipc::NexusDesktopToDriverBlock* desktop, bool desktopOnline) {
    vr::DriverPose_t pose{};
    pose.poseTimeOffset = 0.011;
    pose.qWorldFromDriverRotation = { 1.0, 0.0, 0.0, 0.0 };
    pose.qDriverFromHeadRotation = { 1.0, 0.0, 0.0, 0.0 };
    pose.willDriftInYaw = false;

    const bool hasPhone = desktopOnline && desktop != nullptr && desktop->clientConnected != 0u;
    if (hasPhone) {
        inStandby_ = false;
        const float nextIpd = ClampSafe(desktop->ipdMeters, 0.050f, 0.078f, ipdMeters_);
        if (std::fabs(nextIpd - ipdMeters_) > 0.0002f) {
            ipdMeters_ = nextIpd;
            if (IsActivated() && vr::VRProperties() != nullptr) {
                vr::VRProperties()->SetFloatProperty(propContainer_, vr::Prop_UserIpdMeters_Float, ipdMeters_);
            }
        }

        if (desktop->displayWidth >= 1280u && desktop->displayHeight >= 720u) {
            displayWidth_ = std::clamp(desktop->displayWidth, 1280u, 7680u);
            displayHeight_ = std::clamp(desktop->displayHeight, 720u, 4320u);
        }
        fovHorizontalDeg_ = ClampSafe(desktop->fovHorizontalDeg, 70.0f, 130.0f, fovHorizontalDeg_);
        refreshRateHz_ = ClampSafe(desktop->refreshRateHz, 60.0f, 144.0f, refreshRateHz_);

        double qx = std::isfinite(desktop->quatX) ? desktop->quatX : 0.0;
        double qy = std::isfinite(desktop->quatY) ? desktop->quatY : 0.0;
        double qz = std::isfinite(desktop->quatZ) ? desktop->quatZ : 0.0;
        double qw = std::isfinite(desktop->quatW) ? desktop->quatW : 1.0;
        const double norm = std::sqrt(qx * qx + qy * qy + qz * qz + qw * qw);
        if (norm > 1e-6) {
            qx /= norm;
            qy /= norm;
            qz /= norm;
            qw /= norm;
        } else {
            qx = qy = qz = 0.0;
            qw = 1.0;
        }

        const bool is3Dof = (desktop->trackingMode == 0u);
        pose.qRotation = { qw, qx, qy, qz };
        pose.vecAngularVelocity[0] = std::isfinite(desktop->gyroX) ? desktop->gyroX : 0.0;
        pose.vecAngularVelocity[1] = std::isfinite(desktop->gyroY) ? desktop->gyroY : 0.0;
        pose.vecAngularVelocity[2] = std::isfinite(desktop->gyroZ) ? desktop->gyroZ : 0.0;

        pose.vecPosition[0] = std::isfinite(desktop->posX) ? desktop->posX : 0.0;
        pose.vecPosition[1] = standingEyeHeightMeters_ + (std::isfinite(desktop->posY) ? desktop->posY : 0.0);
        pose.vecPosition[2] = std::isfinite(desktop->posZ) ? desktop->posZ : 0.0;

        pose.shouldApplyHeadModel = is3Dof;
        pose.poseIsValid = true;
        pose.deviceIsConnected = true;
        pose.result = vr::TrackingResult_Running_OK;
    } else {
        // Fallback neutral standing pose while waiting for Android device link
        pose.qRotation = { 1.0, 0.0, 0.0, 0.0 };
        pose.vecPosition[1] = standingEyeHeightMeters_;
        pose.shouldApplyHeadModel = true;
        pose.poseIsValid = standbyTrackingAllowed_;
        pose.deviceIsConnected = true;
        pose.result = standbyTrackingAllowed_
            ? vr::TrackingResult_Running_OK
            : vr::TrackingResult_Calibrating_InProgress;
    }

    latestPose_ = pose;
    if (IsActivated() && vr::VRServerDriverHost() != nullptr) {
        vr::VRServerDriverHost()->TrackedDevicePoseUpdated(
            objectId_,
            latestPose_,
            static_cast<uint32_t>(sizeof(vr::DriverPose_t)));
    }
}

void NexusHmdDevice::GetWindowBounds(int32_t* pnX, int32_t* pnY, uint32_t* pnWidth, uint32_t* pnHeight) {
    if (pnX) *pnX = 0;
    if (pnY) *pnY = 0;
    if (pnWidth) *pnWidth = displayWidth_;
    if (pnHeight) *pnHeight = displayHeight_;
}

bool NexusHmdDevice::IsDisplayOnDesktop() {
    return false;
}

bool NexusHmdDevice::IsDisplayRealDisplay() {
    return false;
}

void NexusHmdDevice::GetRecommendedRenderTargetSize(uint32_t* pnWidth, uint32_t* pnHeight) {
    if (pnWidth) *pnWidth = std::max<uint32_t>(640u, displayWidth_ / 2u);
    if (pnHeight) *pnHeight = std::max<uint32_t>(720u, displayHeight_);
}

void NexusHmdDevice::GetEyeOutputViewport(
    vr::EVREye eEye,
    uint32_t* pnX,
    uint32_t* pnY,
    uint32_t* pnWidth,
    uint32_t* pnHeight) {
    const uint32_t halfW = displayWidth_ / 2u;
    if (pnX) *pnX = (eEye == vr::Eye_Left) ? 0u : halfW;
    if (pnY) *pnY = 0u;
    if (pnWidth) *pnWidth = halfW;
    if (pnHeight) *pnHeight = displayHeight_;
}

void NexusHmdDevice::GetProjectionRaw(
    vr::EVREye /*eEye*/,
    float* pfLeft,
    float* pfRight,
    float* pfTop,
    float* pfBottom) {
    const float halfHorizRad = ClampSafe(fovHorizontalDeg_, 70.0f, 130.0f, 100.0f) * 0.5f * kDegToRad;
    const float tanH = std::tan(halfHorizRad);
    const float eyeW = static_cast<float>(std::max<uint32_t>(1u, displayWidth_ / 2u));
    const float eyeH = static_cast<float>(std::max<uint32_t>(1u, displayHeight_));
    const float tanV = tanH * (eyeH / eyeW);

    if (pfLeft) *pfLeft = -tanH;
    if (pfRight) *pfRight = tanH;
    if (pfTop) *pfTop = -tanV;
    if (pfBottom) *pfBottom = tanV;
}

vr::DistortionCoordinates_t NexusHmdDevice::ComputeDistortion(vr::EVREye /*eEye*/, float fU, float fV) {
    // Linear pass-through: lens barrel distortion is executed on-device by Android VRStereoRenderer
    vr::DistortionCoordinates_t coords{};
    coords.rfRed[0] = fU;
    coords.rfRed[1] = fV;
    coords.rfGreen[0] = fU;
    coords.rfGreen[1] = fV;
    coords.rfBlue[0] = fU;
    coords.rfBlue[1] = fV;
    return coords;
}

bool NexusHmdDevice::ComputeInverseDistortion(
    vr::HmdVector2_t* pResult,
    vr::EVREye /*eEye*/,
    uint32_t /*unChannel*/,
    float fU,
    float fV) {
    if (pResult == nullptr) {
        return false;
    }
    pResult->v[0] = fU;
    pResult->v[1] = fV;
    return true;
}

void NexusHmdDevice::Present(const vr::PresentInfo_t* pPresentInfo, uint32_t unPresentInfoSize) {
    if (pPresentInfo == nullptr || unPresentInfoSize < sizeof(vr::PresentInfo_t)) {
        return;
    }

    const uint64_t presents = presentCount_.fetch_add(1, std::memory_order_relaxed) + 1ULL;
    nexus::ipc::PresentedFrameInfo exported{};

    {
        std::lock_guard<std::mutex> lock(captureMutex_);
        lastPresentFrameId_ = pPresentInfo->nFrameId;

        if (pPresentInfo->backbufferTextureHandle != 0) {
            HANDLE srcHandle = reinterpret_cast<HANDLE>(static_cast<uintptr_t>(pPresentInfo->backbufferTextureHandle));
            ID3D11Texture2D* srcTex = nullptr;
            if (EnsureCaptureDeviceForHandleLocked(srcHandle, &srcTex) && srcTex != nullptr) {
                D3D11_TEXTURE2D_DESC srcDesc{};
                srcTex->GetDesc(&srcDesc);
                const DXGI_FORMAT exportFmt = NormalizeExportFormat(srcDesc.Format);
                if (EnsureExportTextureLocked(srcDesc.Width, srcDesc.Height, static_cast<uint32_t>(exportFmt))
                    && exportTex_ != nullptr && d3dContext_ != nullptr) {
                    IDXGIKeyedMutex* km = nullptr;
                    bool acquired = false;
                    if (SUCCEEDED(srcTex->QueryInterface(__uuidof(IDXGIKeyedMutex), reinterpret_cast<void**>(&km))) && km != nullptr) {
                        if (SUCCEEDED(km->AcquireSync(0, 10))) {
                            acquired = true;
                        }
                    }
                    if (km == nullptr || acquired) {
                        d3dContext_->CopyResource(exportTex_, srcTex);
                        d3dContext_->Flush();
                        ++presentFrameSeq_;
                    }
                    if (acquired && km != nullptr) {
                        km->ReleaseSync(0);
                    }
                    if (km != nullptr) {
                        km->Release();
                    }
                }
                srcTex->Release();
            }
        }

        if (frameReadyEvent_ == nullptr) {
            frameReadyEvent_ = CreateEventW(nullptr, FALSE, FALSE, nexus::ipc::kFrameReadyEventName);
        }

        exported.sharedTextureHandle = exportSharedHandle_;
        exported.width = exportWidth_;
        exported.height = exportHeight_;
        exported.dxgiFormat = exportFormat_;
        exported.presentFrameSeq = presentFrameSeq_;
        exported.lastPresentFrameId = lastPresentFrameId_;

        if (frameReadyEvent_ != nullptr) {
            SetEvent(frameReadyEvent_);
        }
    }

    if (ipc_ != nullptr) {
        ipc_->PublishPresentedFrame(presents, exported);
    }
}

void NexusHmdDevice::WaitForPresent() {
    // Pacing interval for virtual display backbuffer sync
    const DWORD sleepMs = (refreshRateHz_ > 1.0f) ? static_cast<DWORD>(std::max(1.0f, 1000.0f / refreshRateHz_)) : 11u;
    Sleep(std::min<DWORD>(sleepMs, 16u));
}

bool NexusHmdDevice::GetTimeSinceLastVsync(float* pfSecondsSinceLastVsync, uint64_t* pulFrameCounter) {
    LARGE_INTEGER now{};
    QueryPerformanceCounter(&now);
    const double elapsed = static_cast<double>(static_cast<uint64_t>(now.QuadPart) - vsyncStartQpc_)
        / static_cast<double>(qpcFreq_ > 0 ? qpcFreq_ : 1);
    const double framePeriod = 1.0 / static_cast<double>(refreshRateHz_ > 1.0f ? refreshRateHz_ : 90.0f);
    const uint64_t frameIdx = static_cast<uint64_t>(elapsed / framePeriod);
    const float sinceLast = static_cast<float>(elapsed - static_cast<double>(frameIdx) * framePeriod);

    if (pfSecondsSinceLastVsync) *pfSecondsSinceLastVsync = sinceLast;
    if (pulFrameCounter) *pulFrameCounter = frameIdx;
    return true;
}

} // namespace nexus::driver
