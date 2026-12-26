#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <d3d11.h>
#include <dxgi.h>

#include "SharedIpc.hpp"

#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <string>
#include <unordered_map>
#include <vector>
#include <openvr_driver.h>

#define NEXUS_CHECK(cond) \
    do { \
        if (!(cond)) { \
            std::fprintf(stderr, "CHECK FAILED at line %d: %s\n", __LINE__, #cond); \
            std::exit(10); \
        } \
    } while (0)

namespace {

class MockDriverLog final : public vr::IVRDriverLog {
public:
    std::vector<std::string> logs;
    void Log(const char* pchLogMessage) override {
        if (pchLogMessage) logs.emplace_back(pchLogMessage);
    }
};

class MockSettings final : public vr::IVRSettings {
public:
    const char* GetSettingsErrorNameFromEnum(vr::EVRSettingsError) override { return "None"; }
    void SetBool(const char*, const char*, bool, vr::EVRSettingsError* e) override { if (e) *e = vr::VRSettingsError_None; }
    void SetInt32(const char*, const char*, int32_t, vr::EVRSettingsError* e) override { if (e) *e = vr::VRSettingsError_None; }
    void SetFloat(const char*, const char*, float, vr::EVRSettingsError* e) override { if (e) *e = vr::VRSettingsError_None; }
    void SetString(const char*, const char*, const char*, vr::EVRSettingsError* e) override { if (e) *e = vr::VRSettingsError_None; }
    bool GetBool(const char*, const char* key, vr::EVRSettingsError* e) override {
        if (e) *e = vr::VRSettingsError_None;
        if (std::strcmp(key, "enable") == 0 || std::strcmp(key, "standbyTrackingAllowed") == 0) return true;
        return false;
    }
    int32_t GetInt32(const char*, const char* key, vr::EVRSettingsError* e) override {
        if (e) *e = vr::VRSettingsError_None;
        if (std::strcmp(key, "displayWidth") == 0) return 2400;
        if (std::strcmp(key, "displayHeight") == 0) return 1080;
        return 0;
    }
    float GetFloat(const char*, const char* key, vr::EVRSettingsError* e) override {
        if (e) *e = vr::VRSettingsError_None;
        if (std::strcmp(key, "refreshRateHz") == 0) return 90.0f;
        if (std::strcmp(key, "fovHorizontalDeg") == 0) return 100.0f;
        if (std::strcmp(key, "ipdMeters") == 0) return 0.0635f;
        if (std::strcmp(key, "standingEyeHeightMeters") == 0) return 1.55f;
        if (std::strcmp(key, "controllerSpacingMeters") == 0) return 0.34f;
        return 0.0f;
    }
    void GetString(const char*, const char*, char* pchValue, uint32_t len, vr::EVRSettingsError* e) override {
        if (pchValue && len > 0) pchValue[0] = '\0';
        if (e) *e = vr::VRSettingsError_UnsetSettingHasNoDefault;
    }
    void RemoveSection(const char*, vr::EVRSettingsError* e) override { if (e) *e = vr::VRSettingsError_None; }
    void RemoveKeyInSection(const char*, const char*, vr::EVRSettingsError* e) override { if (e) *e = vr::VRSettingsError_None; }
};

class MockProperties final : public vr::IVRProperties {
public:
    std::map<std::pair<vr::PropertyContainerHandle_t, vr::ETrackedDeviceProperty>, std::string> stringProps;
    std::map<std::pair<vr::PropertyContainerHandle_t, vr::ETrackedDeviceProperty>, float> floatProps;
    std::map<std::pair<vr::PropertyContainerHandle_t, vr::ETrackedDeviceProperty>, bool> boolProps;

    vr::ETrackedPropertyError ReadPropertyBatch(vr::PropertyContainerHandle_t, vr::PropertyRead_t* batch, uint32_t count) override {
        for (uint32_t i = 0; i < count; ++i) batch[i].eError = vr::TrackedProp_UnknownProperty;
        return vr::TrackedProp_UnknownProperty;
    }

    vr::ETrackedPropertyError WritePropertyBatch(vr::PropertyContainerHandle_t h, vr::PropertyWrite_t* batch, uint32_t count) override {
        for (uint32_t i = 0; i < count; ++i) {
            auto& w = batch[i];
            if (w.unTag == vr::k_unStringPropertyTag && w.pvBuffer) {
                stringProps[{h, w.prop}] = static_cast<const char*>(w.pvBuffer);
            } else if (w.unTag == vr::k_unFloatPropertyTag && w.pvBuffer && w.unBufferSize == sizeof(float)) {
                floatProps[{h, w.prop}] = *static_cast<const float*>(w.pvBuffer);
            } else if (w.unTag == vr::k_unBoolPropertyTag && w.pvBuffer && w.unBufferSize == sizeof(bool)) {
                boolProps[{h, w.prop}] = *static_cast<const bool*>(w.pvBuffer);
            }
            w.eError = vr::TrackedProp_Success;
        }
        return vr::TrackedProp_Success;
    }

    const char* GetPropErrorNameFromEnum(vr::ETrackedPropertyError) override { return "Success"; }
    vr::PropertyContainerHandle_t TrackedDeviceToPropertyContainer(vr::TrackedDeviceIndex_t nDevice) override {
        return 0x1000ULL + static_cast<vr::PropertyContainerHandle_t>(nDevice);
    }
};

class MockDriverInput final : public vr::IVRDriverInput {
public:
    vr::VRInputComponentHandle_t nextHandle = 1;
    std::unordered_map<vr::VRInputComponentHandle_t, std::string> names;
    std::unordered_map<std::string, bool> boolValues;
    std::unordered_map<std::string, float> scalarValues;

    vr::EVRInputError CreateBooleanComponent(vr::PropertyContainerHandle_t h, const char* name, vr::VRInputComponentHandle_t* out) override {
        auto id = nextHandle++;
        names[id] = std::to_string(h) + ":" + name;
        if (out) *out = id;
        return vr::VRInputError_None;
    }
    vr::EVRInputError UpdateBooleanComponent(vr::VRInputComponentHandle_t h, bool val, double) override {
        auto it = names.find(h);
        if (it != names.end()) boolValues[it->second] = val;
        return vr::VRInputError_None;
    }
    vr::EVRInputError CreateScalarComponent(vr::PropertyContainerHandle_t h, const char* name, vr::VRInputComponentHandle_t* out, vr::EVRScalarType, vr::EVRScalarUnits) override {
        auto id = nextHandle++;
        names[id] = std::to_string(h) + ":" + name;
        if (out) *out = id;
        return vr::VRInputError_None;
    }
    vr::EVRInputError UpdateScalarComponent(vr::VRInputComponentHandle_t h, float val, double) override {
        auto it = names.find(h);
        if (it != names.end()) scalarValues[it->second] = val;
        return vr::VRInputError_None;
    }
    vr::EVRInputError CreateHapticComponent(vr::PropertyContainerHandle_t h, const char* name, vr::VRInputComponentHandle_t* out) override {
        auto id = nextHandle++;
        names[id] = std::to_string(h) + ":" + name;
        if (out) *out = id;
        return vr::VRInputError_None;
    }
    vr::EVRInputError CreateSkeletonComponent(vr::PropertyContainerHandle_t, const char*, const char*, const char*, vr::EVRSkeletalTrackingLevel, const vr::VRBoneTransform_t*, uint32_t, vr::VRInputComponentHandle_t*) override { return vr::VRInputError_None; }
    vr::EVRInputError UpdateSkeletonComponent(vr::VRInputComponentHandle_t, vr::EVRSkeletalMotionRange, const vr::VRBoneTransform_t*, uint32_t) override { return vr::VRInputError_None; }
    vr::EVRInputError CreatePoseComponent(vr::PropertyContainerHandle_t, const char*, vr::VRInputComponentHandle_t*) override { return vr::VRInputError_None; }
    vr::EVRInputError UpdatePoseComponent(vr::VRInputComponentHandle_t, const vr::HmdMatrix34_t*, double) override { return vr::VRInputError_None; }
    vr::EVRInputError CreateEyeTrackingComponent(vr::PropertyContainerHandle_t, const char*, vr::VRInputComponentHandle_t*) override { return vr::VRInputError_None; }
    vr::EVRInputError UpdateEyeTrackingComponent(vr::VRInputComponentHandle_t, const vr::VREyeTrackingData_t*, double) override { return vr::VRInputError_None; }
};

class MockDriverManager final : public vr::IVRDriverManager {
public:
    uint32_t GetDriverCount() const override { return 1; }
    uint32_t GetDriverName(vr::DriverId_t, char* v, uint32_t s) override {
        if (v && s > 7) std::memcpy(v, "nexusvr", 8);
        return 8;
    }
    vr::DriverHandle_t GetDriverHandle(const char*) override { return 1; }
    bool IsEnabled(vr::DriverId_t) const override { return true; }
};

class MockResources final : public vr::IVRResources {
public:
    uint32_t LoadSharedResource(const char*, char*, uint32_t) override { return 0; }
    uint32_t GetResourceFullPath(const char*, const char*, char* p, uint32_t s) override {
        if (p && s > 0) p[0] = '\0';
        return 1;
    }
};

class MockServerDriverHost final : public vr::IVRServerDriverHost {
public:
    struct AddedDevice {
        std::string serial;
        vr::ETrackedDeviceClass deviceClass;
        vr::ITrackedDeviceServerDriver* driver;
        uint32_t objectId;
    };
    std::vector<AddedDevice> devices;
    std::unordered_map<uint32_t, vr::DriverPose_t> latestPoses;
    std::vector<vr::VREvent_t> queuedEvents;

    bool TrackedDeviceAdded(const char* serial, vr::ETrackedDeviceClass cls, vr::ITrackedDeviceServerDriver* drv) override {
        const uint32_t id = static_cast<uint32_t>(devices.size());
        devices.push_back({ serial ? serial : "", cls, drv, id });
        return drv->Activate(id) == vr::VRInitError_None;
    }
    void TrackedDevicePoseUpdated(uint32_t id, const vr::DriverPose_t& pose, uint32_t sz) override {
        NEXUS_CHECK(sz == sizeof(vr::DriverPose_t));
        latestPoses[id] = pose;
    }
    void VsyncEvent(double) override {}
    void VendorSpecificEvent(uint32_t, vr::EVREventType, const vr::VREvent_Data_t&, double) override {}
    bool IsExiting() override { return false; }
    bool PollNextEvent(vr::VREvent_t* ev, uint32_t sz) override {
        if (queuedEvents.empty() || !ev || sz < sizeof(vr::VREvent_t)) return false;
        *ev = queuedEvents.back();
        queuedEvents.pop_back();
        return true;
    }
    void GetRawTrackedDevicePoses(float, vr::TrackedDevicePose_t*, uint32_t) override {}
    void RequestRestart(const char*, const char*, const char*, const char*) override {}
    uint32_t GetFrameTimings(vr::Compositor_FrameTiming*, uint32_t) override { return 0; }
    void SetDisplayEyeToHead(uint32_t, const vr::HmdMatrix34_t&, const vr::HmdMatrix34_t&) override {}
    void SetDisplayProjectionRaw(uint32_t, const vr::HmdRect2_t&, const vr::HmdRect2_t&) override {}
    void SetRecommendedRenderTargetSize(uint32_t, uint32_t, uint32_t) override {}
};

class MockDriverContext final : public vr::IVRDriverContext {
public:
    MockDriverLog log;
    MockSettings settings;
    MockProperties props;
    MockDriverInput input;
    MockDriverManager manager;
    MockResources resources;
    MockServerDriverHost host;

    void* GetGenericInterface(const char* ver, vr::EVRInitError* err) override {
        if (err) *err = vr::VRInitError_None;
        if (std::strcmp(ver, vr::IVRDriverLog_Version) == 0) return &log;
        if (std::strcmp(ver, vr::IVRSettings_Version) == 0) return &settings;
        if (std::strcmp(ver, vr::IVRProperties_Version) == 0) return &props;
        if (std::strcmp(ver, vr::IVRDriverInput_Version) == 0) return &input;
        if (std::strcmp(ver, vr::IVRDriverManager_Version) == 0) return &manager;
        if (std::strcmp(ver, vr::IVRResources_Version) == 0) return &resources;
        if (std::strcmp(ver, vr::IVRServerDriverHost_Version) == 0) return &host;
        if (err) *err = vr::VRInitError_Init_InterfaceNotFound;
        return nullptr;
    }

    vr::DriverHandle_t GetDriverHandle() override { return 0xCAFE; }
};

void WriteDesktopTestBlock(volatile nexus::ipc::NexusSharedIpcMemory* shm) {
    auto* d = &shm->desktop;
    d->magic = nexus::ipc::kDesktopMagic;
    d->structVersion = nexus::ipc::kStructVersion;
    d->writeSeq = 1u;
    std::atomic_thread_fence(std::memory_order_release);

    const float halfAngle = 45.0f * 3.14159265f / 360.0f;
    d->clientConnected = 1u;
    d->lastTelemetryTimestampNs = 123456789ULL;
    d->desktopHeartbeatTickMs = GetTickCount64();
    d->vrSessionActive = 1u;
    d->trackingMode = 0u;
    d->controllerEmulationMode = nexus::ipc::EmulationDualOculusTouch;
    d->displayWidth = 2560u;
    d->displayHeight = 1440u;
    d->refreshRateHz = 90.0f;
    d->fovHorizontalDeg = 100.0f;
    d->ipdMeters = 0.068f;
    d->controllerSpacingMeters = 0.36f;
    d->quatX = 0.0f;
    d->quatY = std::sin(halfAngle);
    d->quatZ = 0.0f;
    d->quatW = std::cos(halfAngle);
    d->gyroX = 0.0f;
    d->gyroY = 0.1f;
    d->gyroZ = 0.0f;
    d->posX = 0.0f;
    d->posY = 0.0f;
    d->posZ = 0.0f;
    d->buttonMask = nexus::ipc::kBtnTrigger | nexus::ipc::kBtnA | nexus::ipc::kBtnX;
    d->leftStickX = 0.5f;
    d->leftStickY = -0.25f;
    d->ctrlGyroValid = 1u;
    const float ctrlPitch = 30.0f * 3.14159265f / 360.0f;
    d->ctrlQuatX = std::sin(ctrlPitch);
    d->ctrlQuatY = 0.0f;
    d->ctrlQuatZ = 0.0f;
    d->ctrlQuatW = std::cos(ctrlPitch);
    d->controllersEnabled = 1u;

    std::atomic_thread_fence(std::memory_order_release);
    d->writeSeq = 2u;
}

} // namespace

int wmain(int argc, wchar_t** argv) {
    const wchar_t* dllPath = (argc > 1) ? argv[1] : L"driver_nexusvr.dll";
    HMODULE mod = LoadLibraryW(dllPath);
    if (!mod) {
        std::fprintf(stderr, "FAIL: Could not load %ls (err=%lu)\n", dllPath, GetLastError());
        return 1;
    }

    using FactoryFn = void* (*)(const char*, int*);
    auto factory = reinterpret_cast<FactoryFn>(GetProcAddress(mod, "HmdDriverFactory"));
    if (!factory) {
        std::fprintf(stderr, "FAIL: HmdDriverFactory export missing\n");
        return 2;
    }

    int initErr = 0;
    auto* provider = static_cast<vr::IServerTrackedDeviceProvider*>(
        factory(vr::IServerTrackedDeviceProvider_Version, &initErr));
    if (!provider || initErr != vr::VRInitError_None) {
        std::fprintf(stderr, "FAIL: HmdDriverFactory returned err=%d\n", initErr);
        return 3;
    }

    // Create SHM before driver runs, simulating NexusVR.Desktop
    HANDLE shmHandle = CreateFileMappingW(
        INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE, 0,
        sizeof(nexus::ipc::NexusSharedIpcMemory), nexus::ipc::kSharedMemoryName);
    NEXUS_CHECK(shmHandle != nullptr);
    auto* shm = static_cast<volatile nexus::ipc::NexusSharedIpcMemory*>(
        MapViewOfFile(shmHandle, FILE_MAP_ALL_ACCESS, 0, 0, sizeof(nexus::ipc::NexusSharedIpcMemory)));
    NEXUS_CHECK(shm != nullptr);
    std::memset(const_cast<nexus::ipc::NexusSharedIpcMemory*>(shm), 0, sizeof(nexus::ipc::NexusSharedIpcMemory));
    WriteDesktopTestBlock(shm);

    MockDriverContext ctx;
    vr::EVRInitError driverErr = provider->Init(&ctx);
    NEXUS_CHECK(driverErr == vr::VRInitError_None);
    NEXUS_CHECK(ctx.host.devices.size() == 3);
    NEXUS_CHECK(ctx.host.devices[0].deviceClass == vr::TrackedDeviceClass_HMD);
    NEXUS_CHECK(ctx.host.devices[1].deviceClass == vr::TrackedDeviceClass_Controller);
    NEXUS_CHECK(ctx.host.devices[2].deviceClass == vr::TrackedDeviceClass_Controller);

    // Queue a haptic pulse for the left controller
    vr::VREvent_t haptic{};
    haptic.eventType = vr::VREvent_Input_HapticVibration;
    haptic.data.hapticVibration.containerHandle = ctx.props.TrackedDeviceToPropertyContainer(ctx.host.devices[1].objectId);
    haptic.data.hapticVibration.fDurationSeconds = 0.015f;
    ctx.host.queuedEvents.push_back(haptic);

    provider->RunFrame();

    // Verify HMD Pose
    const vr::DriverPose_t hmdPose = ctx.host.latestPoses[0];
    NEXUS_CHECK(hmdPose.poseIsValid);
    NEXUS_CHECK(hmdPose.deviceIsConnected);
    NEXUS_CHECK(std::fabs(hmdPose.vecPosition[1] - 1.55) < 0.01);
    NEXUS_CHECK(std::fabs(hmdPose.qRotation.y - std::sin(45.0 * 3.14159265 / 360.0)) < 0.001);

    // Verify IVRDisplayComponent + IVRVirtualDisplay
    auto* display = static_cast<vr::IVRDisplayComponent*>(
        ctx.host.devices[0].driver->GetComponent(vr::IVRDisplayComponent_Version));
    NEXUS_CHECK(display != nullptr);
    int32_t wx = -1, wy = -1;
    uint32_t ww = 0, wh = 0;
    display->GetWindowBounds(&wx, &wy, &ww, &wh);
    NEXUS_CHECK(wx == 0 && wy == 0 && ww == 2560 && wh == 1440);

    uint32_t rx = 0, ry = 0, rw = 0, rh = 0;
    display->GetEyeOutputViewport(vr::Eye_Right, &rx, &ry, &rw, &rh);
    NEXUS_CHECK(rx == 1280 && ry == 0 && rw == 1280 && rh == 1440);

    float l = 0, r = 0, t = 0, b = 0;
    display->GetProjectionRaw(vr::Eye_Left, &l, &r, &t, &b);
    NEXUS_CHECK(l < 0.0f && r > 0.0f && t < 0.0f && b > 0.0f);

    const vr::DistortionCoordinates_t dist = display->ComputeDistortion(vr::Eye_Left, 0.25f, 0.75f);
    NEXUS_CHECK(std::fabs(dist.rfGreen[0] - 0.25f) < 1e-5f && std::fabs(dist.rfGreen[1] - 0.75f) < 1e-5f);

    auto* vdisp = static_cast<vr::IVRVirtualDisplay*>(
        ctx.host.devices[0].driver->GetComponent(vr::IVRVirtualDisplay_Version));
    NEXUS_CHECK(vdisp != nullptr);

    // Create a real D3D11 shared texture (simulating SteamVR vrcompositor SBS backbuffer)
    ID3D11Device* mockDev = nullptr;
    ID3D11Texture2D* mockTex = nullptr;
    HANDLE mockSharedHandle = nullptr;
    D3D_FEATURE_LEVEL fl = D3D_FEATURE_LEVEL_11_0;
    HRESULT d3dHr = D3D11CreateDevice(
        nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, D3D11_CREATE_DEVICE_BGRA_SUPPORT,
        &fl, 1, D3D11_SDK_VERSION, &mockDev, nullptr, nullptr);
    if (SUCCEEDED(d3dHr) && mockDev) {
        D3D11_TEXTURE2D_DESC td{};
        td.Width = 2560;
        td.Height = 1440;
        td.MipLevels = 1;
        td.ArraySize = 1;
        td.Format = DXGI_FORMAT_R8G8B8A8_UNORM_SRGB;
        td.SampleDesc.Count = 1;
        td.Usage = D3D11_USAGE_DEFAULT;
        td.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
        td.MiscFlags = D3D11_RESOURCE_MISC_SHARED;
        if (SUCCEEDED(mockDev->CreateTexture2D(&td, nullptr, &mockTex)) && mockTex) {
            IDXGIResource* res = nullptr;
            if (SUCCEEDED(mockTex->QueryInterface(__uuidof(IDXGIResource), reinterpret_cast<void**>(&res))) && res) {
                res->GetSharedHandle(&mockSharedHandle);
                res->Release();
            }
        }
    }

    vr::PresentInfo_t pinfo{};
    pinfo.backbufferTextureHandle = static_cast<uint64_t>(reinterpret_cast<uintptr_t>(mockSharedHandle));
    pinfo.nFrameId = 1;
    vdisp->Present(&pinfo, sizeof(pinfo));
    provider->RunFrame();
    if (mockSharedHandle != nullptr) {
        NEXUS_CHECK(shm->driver.sharedTextureHandle != 0ULL);
        NEXUS_CHECK(shm->driver.frameWidth == 2560u);
        NEXUS_CHECK(shm->driver.frameHeight == 1440u);
        NEXUS_CHECK(shm->driver.presentFrameSeq >= 1u);
        NEXUS_CHECK(shm->driver.lastPresentFrameId == 1ULL);
    }
    if (mockTex) mockTex->Release();
    if (mockDev) mockDev->Release();

    // Verify Controller inputs propagated to IVRDriverInput
    const auto leftCont = std::to_string(ctx.props.TrackedDeviceToPropertyContainer(ctx.host.devices[1].objectId));
    const auto rightCont = std::to_string(ctx.props.TrackedDeviceToPropertyContainer(ctx.host.devices[2].objectId));
    NEXUS_CHECK(ctx.input.boolValues[leftCont + ":/input/trigger/click"] == true);
    NEXUS_CHECK(ctx.input.boolValues[leftCont + ":/input/x/click"] == true);
    NEXUS_CHECK(ctx.input.boolValues[rightCont + ":/input/a/click"] == true);
    NEXUS_CHECK(std::fabs(ctx.input.scalarValues[leftCont + ":/input/joystick/x"] - 0.5f) < 0.001f);
    // Verify Right Controller rotation incorporates ctrlQuatX (non-default pitch)
    const vr::DriverPose_t rightPose = ctx.host.latestPoses[ctx.host.devices[2].objectId];
    NEXUS_CHECK(std::fabs(rightPose.qRotation.x) > 0.20);

    // Switch Default Pointer to Left Hand (1) via SHM and verify Left Controller receives ctrlQuatX
    shm->desktop.writeSeq = 3u;
    std::atomic_thread_fence(std::memory_order_release);
    shm->desktop.defaultPointerTarget = nexus::ipc::PointerLeftHand;
    std::atomic_thread_fence(std::memory_order_release);
    shm->desktop.writeSeq = 4u;
    provider->RunFrame();
    const vr::DriverPose_t leftPtrPose = ctx.host.latestPoses[ctx.host.devices[1].objectId];
    const vr::DriverPose_t rightNeutralPose = ctx.host.latestPoses[ctx.host.devices[2].objectId];
    NEXUS_CHECK(std::fabs(leftPtrPose.qRotation.x) > 0.20);
    NEXUS_CHECK(std::fabs(rightNeutralPose.qRotation.x) < 0.10);

    // Verify Driver -> Desktop SHM status feedback
    NEXUS_CHECK(shm->driver.driverMagic == nexus::ipc::kDriverMagic);
    NEXUS_CHECK(shm->driver.driverLoaded == 1u);
    NEXUS_CHECK(shm->driver.hmdActivated == 1u);
    NEXUS_CHECK(shm->driver.controllersActivated == 2u);
    NEXUS_CHECK(shm->driver.framesSubmitted >= 2u);
    NEXUS_CHECK(shm->driver.virtualDisplayPresents == 1u);
    NEXUS_CHECK(shm->driver.pendingHapticLeftUs >= 14900ULL);

    // Toggle controllers OFF via SHM and verify driver disconnects controller poses cleanly
    shm->desktop.writeSeq = 5u;
    std::atomic_thread_fence(std::memory_order_release);
    shm->desktop.controllersEnabled = 0u;
    std::atomic_thread_fence(std::memory_order_release);
    shm->desktop.writeSeq = 6u;
    provider->RunFrame();
    NEXUS_CHECK(!ctx.host.latestPoses[ctx.host.devices[1].objectId].deviceIsConnected);
    NEXUS_CHECK(!ctx.host.latestPoses[ctx.host.devices[2].objectId].deviceIsConnected);
    NEXUS_CHECK(!ctx.host.latestPoses[ctx.host.devices[2].objectId].poseIsValid);

    provider->Cleanup();
    NEXUS_CHECK(shm->driver.driverLoaded == 0u);

    UnmapViewOfFile(const_cast<nexus::ipc::NexusSharedIpcMemory*>(shm));
    CloseHandle(shmHandle);
    FreeLibrary(mod);

    std::printf("PASS: OpenVR driver HMD + Dual Controllers + IVRVirtualDisplay + SharedMemory IPC verified.\n");
    return 0;
}
