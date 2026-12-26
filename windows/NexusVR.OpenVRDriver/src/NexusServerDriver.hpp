#pragma once

#include "IpcBridge.hpp"
#include "NexusControllerDevice.hpp"
#include "NexusHmdDevice.hpp"

#include <atomic>
#include <cstdint>
#include <string>
#include <vector>
#include <openvr_driver.h>

namespace nexus::driver {

/**
 * Main OpenVR server device provider for Nexus VR.
 * Registers the virtual NexusVR HMD and Left/Right controllers with SteamVR vrserver
 * and bridges real-time Shared Memory telemetry + controller inputs every compositor frame.
 */
class NexusServerDriver final : public vr::IServerTrackedDeviceProvider {
public:
    NexusServerDriver() = default;
    ~NexusServerDriver() = default;

    vr::EVRInitError Init(vr::IVRDriverContext* pDriverContext) override;
    void Cleanup() override;
    const char* const* GetInterfaceVersions() override;
    void RunFrame() override;
    bool ShouldBlockStandbyMode() override;
    void EnterStandby() override;
    void LeaveStandby() override;

private:
    float ReadSettingFloat(const char* section, const char* key, float fallback);
    int32_t ReadSettingInt(const char* section, const char* key, int32_t fallback);
    bool ReadSettingBool(const char* section, const char* key, bool fallback);
    void LogMessage(const char* msg);

    nexus::ipc::SharedIpcClient ipc_;
    NexusHmdDevice hmd_;
    NexusControllerDevice leftCtrl_{ vr::TrackedControllerRole_LeftHand };
    NexusControllerDevice rightCtrl_{ vr::TrackedControllerRole_RightHand };

    uint64_t frameCount_ = 0;
    uint64_t pendingHapticLeftUs_ = 0;
    uint64_t pendingHapticRightUs_ = 0;
};

} // namespace nexus::driver
