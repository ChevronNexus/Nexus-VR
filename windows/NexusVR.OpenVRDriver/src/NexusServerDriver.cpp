#include "NexusServerDriver.hpp"

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>

#include <cstring>

namespace nexus::driver {

namespace {
constexpr const char* kSettingsSection = "driver_nexusvr";
} // namespace

float NexusServerDriver::ReadSettingFloat(const char* section, const char* key, float fallback) {
    auto* settings = vr::VRSettings();
    if (settings == nullptr) return fallback;
    vr::EVRSettingsError err = vr::VRSettingsError_None;
    const float v = settings->GetFloat(section, key, &err);
    return (err == vr::VRSettingsError_None && v > 0.0f) ? v : fallback;
}

int32_t NexusServerDriver::ReadSettingInt(const char* section, const char* key, int32_t fallback) {
    auto* settings = vr::VRSettings();
    if (settings == nullptr) return fallback;
    vr::EVRSettingsError err = vr::VRSettingsError_None;
    const int32_t v = settings->GetInt32(section, key, &err);
    return (err == vr::VRSettingsError_None && v > 0) ? v : fallback;
}

bool NexusServerDriver::ReadSettingBool(const char* section, const char* key, bool fallback) {
    auto* settings = vr::VRSettings();
    if (settings == nullptr) return fallback;
    vr::EVRSettingsError err = vr::VRSettingsError_None;
    const bool v = settings->GetBool(section, key, &err);
    return (err == vr::VRSettingsError_None) ? v : fallback;
}

void NexusServerDriver::LogMessage(const char* msg) {
    if (msg != nullptr && vr::VRDriverLog() != nullptr) {
        vr::VRDriverLog()->Log(msg);
    }
}

vr::EVRInitError NexusServerDriver::Init(vr::IVRDriverContext* pDriverContext) {
    VR_INIT_SERVER_DRIVER_CONTEXT(pDriverContext);

    if (!ReadSettingBool(kSettingsSection, "enable", true)) {
        LogMessage("NexusVR driver disabled in settings.");
        VR_CLEANUP_SERVER_DRIVER_CONTEXT();
        return vr::VRInitError_Driver_Failed;
    }

    const uint32_t dispW = static_cast<uint32_t>(ReadSettingInt(kSettingsSection, "displayWidth", 2400));
    const uint32_t dispH = static_cast<uint32_t>(ReadSettingInt(kSettingsSection, "displayHeight", 1080));
    const float hz = ReadSettingFloat(kSettingsSection, "refreshRateHz", 90.0f);
    const float fov = ReadSettingFloat(kSettingsSection, "fovHorizontalDeg", 100.0f);
    const float ipd = ReadSettingFloat(kSettingsSection, "ipdMeters", 0.0635f);
    const float eyeHeight = ReadSettingFloat(kSettingsSection, "standingEyeHeightMeters", 1.55f);
    const float spacing = ReadSettingFloat(kSettingsSection, "controllerSpacingMeters", 0.34f);
    const bool standbyOk = ReadSettingBool(kSettingsSection, "standbyTrackingAllowed", true);

    hmd_.ConfigureDefaults(dispW, dispH, hz, fov, ipd, eyeHeight, standbyOk);
    leftCtrl_.ConfigureDefaults(eyeHeight, spacing);
    rightCtrl_.ConfigureDefaults(eyeHeight, spacing);

    hmd_.SetIpcBridge(&ipc_);
    ipc_.OpenOrCreate();
    frameCount_ = 0;
    pendingHapticLeftUs_ = 0;
    pendingHapticRightUs_ = 0;

    auto* host = vr::VRServerDriverHost();
    if (host == nullptr) {
        LogMessage("NexusVR driver failed: VRServerDriverHost unavailable.");
        return vr::VRInitError_Init_InterfaceNotFound;
    }

    const bool hmdAdded = host->TrackedDeviceAdded("NEXUSVR_HMD_001", vr::TrackedDeviceClass_HMD, &hmd_);
    const bool leftAdded = host->TrackedDeviceAdded(leftCtrl_.SerialNumber(), vr::TrackedDeviceClass_Controller, &leftCtrl_);
    const bool rightAdded = host->TrackedDeviceAdded(rightCtrl_.SerialNumber(), vr::TrackedDeviceClass_Controller, &rightCtrl_);

    if (!hmdAdded) {
        LogMessage("NexusVR driver failed to register HMD device.");
        return vr::VRInitError_Driver_Failed;
    }

    LogMessage("NexusVR OpenVR Driver initialized (HMD + Dual Controllers + SharedMemory IPC).");

    const uint32_t ctrlCount = (leftAdded && leftCtrl_.IsActivated() ? 1u : 0u)
        + (rightAdded && rightCtrl_.IsActivated() ? 1u : 0u);
    ipc_.WriteDriverStatus(
        true,
        hmd_.IsActivated(),
        ctrlCount,
        hmd_.ObjectId(),
        leftCtrl_.ObjectId(),
        rightCtrl_.ObjectId(),
        frameCount_,
        hmd_.VirtualDisplayPresents(),
        pendingHapticLeftUs_,
        pendingHapticRightUs_);

    return vr::VRInitError_None;
}

void NexusServerDriver::Cleanup() {
    hmd_.Deactivate();
    leftCtrl_.Deactivate();
    rightCtrl_.Deactivate();
    ipc_.WriteDriverStatus(
        false,
        false,
        0,
        vr::k_unTrackedDeviceIndexInvalid,
        vr::k_unTrackedDeviceIndexInvalid,
        vr::k_unTrackedDeviceIndexInvalid,
        frameCount_,
        hmd_.VirtualDisplayPresents(),
        pendingHapticLeftUs_,
        pendingHapticRightUs_);
    ipc_.Close();
    VR_CLEANUP_SERVER_DRIVER_CONTEXT();
}

const char* const* NexusServerDriver::GetInterfaceVersions() {
    return vr::k_InterfaceVersions;
}

void NexusServerDriver::RunFrame() {
    nexus::ipc::NexusDesktopToDriverBlock desktop{};
    const bool hasDesktop = ipc_.ReadDesktopState(desktop);

    // Check heartbeat freshness (< 5000 ms old) if desktop reported a tick timestamp
    bool desktopOnline = hasDesktop;
    if (hasDesktop && desktop.desktopHeartbeatTickMs > 0) {
        const uint64_t nowMs = GetTickCount64();
        if (nowMs > desktop.desktopHeartbeatTickMs && (nowMs - desktop.desktopHeartbeatTickMs) > 5000ULL) {
            desktopOnline = false;
        }
    }

    hmd_.UpdateFromIpc(desktopOnline ? &desktop : nullptr, desktopOnline);
    const vr::DriverPose_t hmdPose = hmd_.GetPose();
    const nexus::ipc::NexusDesktopToDriverBlock* ptr = desktopOnline ? &desktop : nullptr;

    leftCtrl_.UpdateFromIpc(hmdPose, ptr, desktopOnline);
    rightCtrl_.UpdateFromIpc(hmdPose, ptr, desktopOnline);

    if (vr::VRServerDriverHost() != nullptr) {
        vr::VREvent_t ev{};
        while (vr::VRServerDriverHost()->PollNextEvent(&ev, static_cast<uint32_t>(sizeof(ev)))) {
            if (ev.eventType == vr::VREvent_Input_HapticVibration) {
                const uint64_t durUs = static_cast<uint64_t>(
                    ev.data.hapticVibration.fDurationSeconds > 0.0f
                        ? ev.data.hapticVibration.fDurationSeconds * 1000000.0f
                        : 0.0f);
                if (ev.data.hapticVibration.containerHandle == leftCtrl_.ContainerHandle()) {
                    pendingHapticLeftUs_ += durUs;
                } else if (ev.data.hapticVibration.containerHandle == rightCtrl_.ContainerHandle()) {
                    pendingHapticRightUs_ += durUs;
                }
            }
        }
    }

    ++frameCount_;
    const uint32_t ctrlCount = (leftCtrl_.IsActivated() ? 1u : 0u) + (rightCtrl_.IsActivated() ? 1u : 0u);
    ipc_.WriteDriverStatus(
        true,
        hmd_.IsActivated(),
        ctrlCount,
        hmd_.ObjectId(),
        leftCtrl_.ObjectId(),
        rightCtrl_.ObjectId(),
        frameCount_,
        hmd_.VirtualDisplayPresents(),
        pendingHapticLeftUs_,
        pendingHapticRightUs_,
        hmd_.LatestPresentedFrame());
}

bool NexusServerDriver::ShouldBlockStandbyMode() {
    return false;
}

void NexusServerDriver::EnterStandby() {
}

void NexusServerDriver::LeaveStandby() {
}

} // namespace nexus::driver
