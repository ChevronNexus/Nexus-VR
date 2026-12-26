#pragma once

#include "IpcBridge.hpp"
#include "SharedIpc.hpp"

#include <atomic>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>
#include <openvr_driver.h>

struct ID3D11Device;
struct ID3D11DeviceContext;
struct ID3D11Texture2D;

namespace nexus::driver {

/**
 * Virtual HMD tracked device exposing OpenVR Display and VirtualDisplay components.
 * Consumes recentered orientation + optical parameters from NexusVR.Desktop via SHM
 * and exports presented SteamVR frames as a D3D11 shared texture.
 */
class NexusHmdDevice final
    : public vr::ITrackedDeviceServerDriver
    , public vr::IVRDisplayComponent
    , public vr::IVRVirtualDisplay {
public:
    NexusHmdDevice() = default;
    ~NexusHmdDevice();

    void SetIpcBridge(nexus::ipc::SharedIpcClient* ipc) { ipc_ = ipc; }
    nexus::ipc::PresentedFrameInfo LatestPresentedFrame() const;

    /// Initializes default optics from SteamVR settings prior to activation.
    void ConfigureDefaults(
        uint32_t displayWidth,
        uint32_t displayHeight,
        float refreshRateHz,
        float fovHorizontalDeg,
        float ipdMeters,
        float standingEyeHeightMeters,
        bool standbyTrackingAllowed);

    /// Updates active HMD pose & dynamic IPD/display settings from desktop IPC.
    void UpdateFromIpc(const nexus::ipc::NexusDesktopToDriverBlock* desktop, bool desktopOnline);

    bool IsActivated() const { return objectId_ != vr::k_unTrackedDeviceIndexInvalid; }
    uint32_t ObjectId() const { return objectId_; }
    uint64_t VirtualDisplayPresents() const { return presentCount_.load(std::memory_order_relaxed); }

    // ── ITrackedDeviceServerDriver ───────────────────────────────────────
    vr::EVRInitError Activate(uint32_t unObjectId) override;
    void Deactivate() override;
    void EnterStandby() override;
    void* GetComponent(const char* pchComponentNameAndVersion) override;
    void DebugRequest(const char* pchRequest, char* pchResponseBuffer, uint32_t unResponseBufferSize) override;
    vr::DriverPose_t GetPose() override;

    // ── IVRDisplayComponent ──────────────────────────────────────────────
    void GetWindowBounds(int32_t* pnX, int32_t* pnY, uint32_t* pnWidth, uint32_t* pnHeight) override;
    bool IsDisplayOnDesktop() override;
    bool IsDisplayRealDisplay() override;
    void GetRecommendedRenderTargetSize(uint32_t* pnWidth, uint32_t* pnHeight) override;
    void GetEyeOutputViewport(vr::EVREye eEye, uint32_t* pnX, uint32_t* pnY, uint32_t* pnWidth, uint32_t* pnHeight) override;
    void GetProjectionRaw(vr::EVREye eEye, float* pfLeft, float* pfRight, float* pfTop, float* pfBottom) override;
    vr::DistortionCoordinates_t ComputeDistortion(vr::EVREye eEye, float fU, float fV) override;
    bool ComputeInverseDistortion(vr::HmdVector2_t* pResult, vr::EVREye eEye, uint32_t unChannel, float fU, float fV) override;

    // ── IVRVirtualDisplay ────────────────────────────────────────────────
    void Present(const vr::PresentInfo_t* pPresentInfo, uint32_t unPresentInfoSize) override;
    void WaitForPresent() override;
    bool GetTimeSinceLastVsync(float* pfSecondsSinceLastVsync, uint64_t* pulFrameCounter) override;

private:
    uint32_t objectId_ = vr::k_unTrackedDeviceIndexInvalid;
    vr::PropertyContainerHandle_t propContainer_ = vr::k_ulInvalidPropertyContainer;

    uint32_t displayWidth_ = 2400;
    uint32_t displayHeight_ = 1080;
    float refreshRateHz_ = 90.0f;
    float fovHorizontalDeg_ = 100.0f;
    float ipdMeters_ = 0.0635f;
    float standingEyeHeightMeters_ = 1.55f;
    bool standbyTrackingAllowed_ = true;
    bool inStandby_ = false;

    vr::DriverPose_t latestPose_{};
    std::atomic<uint64_t> presentCount_{0};
    uint64_t vsyncStartQpc_ = 0;
    uint64_t qpcFreq_ = 0;

    nexus::ipc::SharedIpcClient* ipc_ = nullptr;
    mutable std::mutex captureMutex_;
    ID3D11Device* d3dDevice_ = nullptr;
    ID3D11DeviceContext* d3dContext_ = nullptr;
    ID3D11Texture2D* exportTex_ = nullptr;
    uint64_t exportSharedHandle_ = 0;
    uint32_t exportWidth_ = 0;
    uint32_t exportHeight_ = 0;
    uint32_t exportFormat_ = 0;
    uint32_t presentFrameSeq_ = 0;
    uint64_t lastPresentFrameId_ = 0;
    HANDLE frameReadyEvent_ = nullptr;

    void CleanupD3dCaptureLocked();
    bool EnsureCaptureDeviceForHandleLocked(HANDLE srcHandle, ID3D11Texture2D** outSrcTex);
    bool EnsureExportTextureLocked(uint32_t width, uint32_t height, uint32_t dxgiFormat);
};

} // namespace nexus::driver
