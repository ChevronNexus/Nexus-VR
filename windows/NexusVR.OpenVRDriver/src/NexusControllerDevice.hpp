#pragma once

#include "SharedIpc.hpp"

#include <cstdint>
#include <cstring>
#include <string>
#include <vector>
#include <openvr_driver.h>

namespace nexus::driver {

/**
 * Virtual Left/Right SteamVR controller tracked relative to HMD orientation.
 * Maps NexusVR Protocol buttonMask + analog joystick onto IVRDriverInput components.
 */
class NexusControllerDevice final : public vr::ITrackedDeviceServerDriver {
public:
    explicit NexusControllerDevice(vr::ETrackedControllerRole role);
    ~NexusControllerDevice() = default;

    void ConfigureDefaults(float standingEyeHeightMeters, float spacingMeters);

    /// Updates virtual controller 3D pose & SteamVR input components from HMD pose + IPC inputs.
    void UpdateFromIpc(
        const vr::DriverPose_t& hmdPose,
        const nexus::ipc::NexusDesktopToDriverBlock* desktop,
        bool desktopOnline);

    bool IsActivated() const { return objectId_ != vr::k_unTrackedDeviceIndexInvalid; }
    uint32_t ObjectId() const { return objectId_; }
    vr::PropertyContainerHandle_t ContainerHandle() const { return propContainer_; }
    vr::VRInputComponentHandle_t HapticHandle() const { return compHaptic_; }
    vr::ETrackedControllerRole Role() const { return role_; }
    const char* SerialNumber() const;

    // ── ITrackedDeviceServerDriver ───────────────────────────────────────
    vr::EVRInitError Activate(uint32_t unObjectId) override;
    void Deactivate() override;
    void EnterStandby() override;
    void* GetComponent(const char* pchComponentNameAndVersion) override;
    void DebugRequest(const char* pchRequest, char* pchResponseBuffer, uint32_t unResponseBufferSize) override;
    vr::DriverPose_t GetPose() override;

private:
    vr::ETrackedControllerRole role_;
    uint32_t objectId_ = vr::k_unTrackedDeviceIndexInvalid;
    vr::PropertyContainerHandle_t propContainer_ = vr::k_ulInvalidPropertyContainer;

    float standingEyeHeightMeters_ = 1.55f;
    float spacingMeters_ = 0.34f;
    vr::DriverPose_t latestPose_{};

    // Registered OpenVR driver input component handles
    vr::VRInputComponentHandle_t compTriggerClick_ = vr::k_ulInvalidInputComponentHandle;
    vr::VRInputComponentHandle_t compTriggerValue_ = vr::k_ulInvalidInputComponentHandle;
    vr::VRInputComponentHandle_t compGripClick_ = vr::k_ulInvalidInputComponentHandle;
    vr::VRInputComponentHandle_t compPrimaryClick_ = vr::k_ulInvalidInputComponentHandle;   // X (left) / A (right)
    vr::VRInputComponentHandle_t compSecondaryClick_ = vr::k_ulInvalidInputComponentHandle; // Y (left) / B (right)
    vr::VRInputComponentHandle_t compSystemClick_ = vr::k_ulInvalidInputComponentHandle;
    vr::VRInputComponentHandle_t compJoyClick_ = vr::k_ulInvalidInputComponentHandle;
    vr::VRInputComponentHandle_t compJoyX_ = vr::k_ulInvalidInputComponentHandle;
    vr::VRInputComponentHandle_t compJoyY_ = vr::k_ulInvalidInputComponentHandle;
    vr::VRInputComponentHandle_t compHaptic_ = vr::k_ulInvalidInputComponentHandle;
};

} // namespace nexus::driver
