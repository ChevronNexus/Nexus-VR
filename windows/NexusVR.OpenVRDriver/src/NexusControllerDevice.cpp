#include "NexusControllerDevice.hpp"

#include <algorithm>
#include <cmath>
#include <cstdio>

namespace nexus::driver {

namespace {
float SafeStick(float v) {
    return std::isfinite(v) ? std::clamp(v, -1.0f, 1.0f) : 0.0f;
}

vr::HmdQuaternion_t MultiplyQuat(const vr::HmdQuaternion_t& a, const vr::HmdQuaternion_t& b) {
    return {
        a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z,
        a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y,
        a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x,
        a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w
    };
}

void RotateVecByQuat(const vr::HmdQuaternion_t& q, const double v[3], double out[3]) {
    const double qx = q.x, qy = q.y, qz = q.z, qw = q.w;
    const double ix = qw * v[0] + qy * v[2] - qz * v[1];
    const double iy = qw * v[1] + qz * v[0] - qx * v[2];
    const double iz = qw * v[2] + qx * v[1] - qy * v[0];
    const double iw = -qx * v[0] - qy * v[1] - qz * v[2];
    out[0] = ix * qw + iw * -qx + iy * -qz - iz * -qy;
    out[1] = iy * qw + iw * -qy + iz * -qx - ix * -qz;
    out[2] = iz * qw + iw * -qz + ix * -qy - iy * -qx;
}
} // namespace

NexusControllerDevice::NexusControllerDevice(vr::ETrackedControllerRole role)
    : role_(role) {
}

void NexusControllerDevice::ConfigureDefaults(float standingEyeHeightMeters, float spacingMeters) {
    standingEyeHeightMeters_ = std::clamp(standingEyeHeightMeters, 0.5f, 2.5f);
    spacingMeters_ = std::clamp(spacingMeters, 0.15f, 0.80f);
}

const char* NexusControllerDevice::SerialNumber() const {
    return (role_ == vr::TrackedControllerRole_LeftHand) ? "NEXUSVR_CTRL_LEFT" : "NEXUSVR_CTRL_RIGHT";
}

vr::EVRInitError NexusControllerDevice::Activate(uint32_t unObjectId) {
    objectId_ = unObjectId;
    propContainer_ = vr::VRProperties()->TrackedDeviceToPropertyContainer(objectId_);

    const bool isLeft = (role_ == vr::TrackedControllerRole_LeftHand);
    auto* props = vr::VRProperties();
    props->SetStringProperty(propContainer_, vr::Prop_TrackingSystemName_String, "nexusvr");
    props->SetStringProperty(propContainer_, vr::Prop_ManufacturerName_String, "Chevron Nexus");
    props->SetStringProperty(propContainer_, vr::Prop_ModelNumber_String, isLeft ? "NexusVR Touch Left" : "NexusVR Touch Right");
    props->SetStringProperty(propContainer_, vr::Prop_SerialNumber_String, SerialNumber());
    props->SetStringProperty(propContainer_, vr::Prop_RenderModelName_String, isLeft ? "oculus_quest_plus_controller_left" : "oculus_quest_plus_controller_right");
    props->SetStringProperty(propContainer_, vr::Prop_ControllerType_String, "nexusvr_oculus_touch");
    props->SetStringProperty(propContainer_, vr::Prop_InputProfilePath_String, "{nexusvr}/resources/input/nexusvr_oculus_touch_profile.json");
    props->SetInt32Property(propContainer_, vr::Prop_ControllerRoleHint_Int32, static_cast<int32_t>(role_));

    auto* input = vr::VRDriverInput();
    if (input != nullptr) {
        input->CreateBooleanComponent(propContainer_, "/input/trigger/click", &compTriggerClick_);
        input->CreateScalarComponent(propContainer_, "/input/trigger/value", &compTriggerValue_, vr::VRScalarType_Absolute, vr::VRScalarUnits_NormalizedOneSided);
        input->CreateBooleanComponent(propContainer_, "/input/grip/click", &compGripClick_);

        if (isLeft) {
            input->CreateBooleanComponent(propContainer_, "/input/x/click", &compPrimaryClick_);
            input->CreateBooleanComponent(propContainer_, "/input/y/click", &compSecondaryClick_);
            input->CreateBooleanComponent(propContainer_, "/input/system/click", &compSystemClick_);
        } else {
            input->CreateBooleanComponent(propContainer_, "/input/a/click", &compPrimaryClick_);
            input->CreateBooleanComponent(propContainer_, "/input/b/click", &compSecondaryClick_);
        }

        input->CreateBooleanComponent(propContainer_, "/input/joystick/click", &compJoyClick_);
        input->CreateScalarComponent(propContainer_, "/input/joystick/x", &compJoyX_, vr::VRScalarType_Absolute, vr::VRScalarUnits_NormalizedTwoSided);
        input->CreateScalarComponent(propContainer_, "/input/joystick/y", &compJoyY_, vr::VRScalarType_Absolute, vr::VRScalarUnits_NormalizedTwoSided);
        input->CreateHapticComponent(propContainer_, "/output/haptic", &compHaptic_);
    }

    vr::DriverPose_t neutral{};
    neutral.qWorldFromDriverRotation = { 1.0, 0.0, 0.0, 0.0 };
    neutral.qDriverFromHeadRotation = { 1.0, 0.0, 0.0, 0.0 };
    neutral.qRotation = { 1.0, 0.0, 0.0, 0.0 };
    neutral.vecPosition[1] = standingEyeHeightMeters_;
    UpdateFromIpc(neutral, nullptr, false);

    return vr::VRInitError_None;
}

void NexusControllerDevice::Deactivate() {
    objectId_ = vr::k_unTrackedDeviceIndexInvalid;
    propContainer_ = vr::k_ulInvalidPropertyContainer;
    compTriggerClick_ = vr::k_ulInvalidInputComponentHandle;
    compTriggerValue_ = vr::k_ulInvalidInputComponentHandle;
    compGripClick_ = vr::k_ulInvalidInputComponentHandle;
    compPrimaryClick_ = vr::k_ulInvalidInputComponentHandle;
    compSecondaryClick_ = vr::k_ulInvalidInputComponentHandle;
    compSystemClick_ = vr::k_ulInvalidInputComponentHandle;
    compJoyClick_ = vr::k_ulInvalidInputComponentHandle;
    compJoyX_ = vr::k_ulInvalidInputComponentHandle;
    compJoyY_ = vr::k_ulInvalidInputComponentHandle;
    compHaptic_ = vr::k_ulInvalidInputComponentHandle;
}

void NexusControllerDevice::EnterStandby() {
}

void* NexusControllerDevice::GetComponent(const char* /*pchComponentNameAndVersion*/) {
    return nullptr;
}

void NexusControllerDevice::DebugRequest(const char* /*pchRequest*/, char* pchResponseBuffer, uint32_t unResponseBufferSize) {
    if (pchResponseBuffer && unResponseBufferSize > 0) {
        pchResponseBuffer[0] = '\0';
    }
}

vr::DriverPose_t NexusControllerDevice::GetPose() {
    return latestPose_;
}

void NexusControllerDevice::UpdateFromIpc(
    const vr::DriverPose_t& hmdPose,
    const nexus::ipc::NexusDesktopToDriverBlock* desktop,
    bool desktopOnline) {
    const bool isLeft = (role_ == vr::TrackedControllerRole_LeftHand);
    const bool hasDesktop = desktopOnline && desktop != nullptr;
    const bool ctrlEnabled = !hasDesktop || (desktop->controllersEnabled != 0u);

    if (!ctrlEnabled) {
        vr::DriverPose_t offPose{};
        offPose.poseTimeOffset = 0.011;
        offPose.qWorldFromDriverRotation = { 1.0, 0.0, 0.0, 0.0 };
        offPose.qDriverFromHeadRotation = { 1.0, 0.0, 0.0, 0.0 };
        offPose.qRotation = { 1.0, 0.0, 0.0, 0.0 };
        offPose.poseIsValid = false;
        offPose.deviceIsConnected = false;
        offPose.result = vr::TrackingResult_Uninitialized;
        latestPose_ = offPose;

        if (IsActivated()) {
            if (vr::VRServerDriverHost() != nullptr) {
                vr::VRServerDriverHost()->TrackedDevicePoseUpdated(
                    objectId_,
                    latestPose_,
                    static_cast<uint32_t>(sizeof(vr::DriverPose_t)));
            }
            if (auto* input = vr::VRDriverInput(); input != nullptr) {
                if (compTriggerClick_) input->UpdateBooleanComponent(compTriggerClick_, false, 0.0);
                if (compTriggerValue_) input->UpdateScalarComponent(compTriggerValue_, 0.0f, 0.0);
                if (compGripClick_) input->UpdateBooleanComponent(compGripClick_, false, 0.0);
                if (compPrimaryClick_) input->UpdateBooleanComponent(compPrimaryClick_, false, 0.0);
                if (compSecondaryClick_) input->UpdateBooleanComponent(compSecondaryClick_, false, 0.0);
                if (compSystemClick_) input->UpdateBooleanComponent(compSystemClick_, false, 0.0);
                if (compJoyClick_) input->UpdateBooleanComponent(compJoyClick_, false, 0.0);
                if (compJoyX_) input->UpdateScalarComponent(compJoyX_, 0.0f, 0.0);
                if (compJoyY_) input->UpdateScalarComponent(compJoyY_, 0.0f, 0.0);
            }
        }
        return;
    }

    if (hasDesktop && std::isfinite(desktop->controllerSpacingMeters)) {
        spacingMeters_ = std::clamp(desktop->controllerSpacingMeters, 0.15f, 0.80f);
    }

    // Extract horizontal yaw from HMD quaternion so controllers sit naturally in front of player
    const auto& hq = hmdPose.qRotation;
    const double siny = 2.0 * (hq.w * hq.y + hq.x * hq.z);
    const double cosy = 1.0 - 2.0 * (hq.y * hq.y + hq.z * hq.z);
    const double halfYaw = 0.5 * std::atan2(siny, cosy);
    const vr::HmdQuaternion_t yawQuat{ std::cos(halfYaw), 0.0, std::sin(halfYaw), 0.0 };

    const double sideOffset = isLeft ? -(spacingMeters_ * 0.5) : (spacingMeters_ * 0.5);
    const float sx = hasDesktop ? SafeStick(isLeft ? desktop->leftStickX : desktop->rightStickX) : 0.0f;
    const float sy = hasDesktop ? SafeStick(isLeft ? desktop->leftStickY : desktop->rightStickY) : 0.0f;

    const double localPos[3] = {
        sideOffset + static_cast<double>(sx) * 0.06,
        -0.30,
        -0.38 - static_cast<double>(sy) * 0.06
    };
    double worldDelta[3]{};
    RotateVecByQuat(yawQuat, localPos, worldDelta);

    vr::DriverPose_t pose{};
    pose.poseTimeOffset = 0.011;
    pose.qWorldFromDriverRotation = { 1.0, 0.0, 0.0, 0.0 };
    pose.qDriverFromHeadRotation = { 1.0, 0.0, 0.0, 0.0 };
    pose.vecPosition[0] = hmdPose.vecPosition[0] + worldDelta[0];
    pose.vecPosition[1] = hmdPose.vecPosition[1] + worldDelta[1];
    pose.vecPosition[2] = hmdPose.vecPosition[2] + worldDelta[2];

    // Subtle natural tilt matching HMD yaw + forward gaze pitch;
    // when external gamepad gyro (phone-paired OR PC-paired) is active, drive the selected pointer hand!
    const uint32_t ptrTarget = hasDesktop ? desktop->defaultPointerTarget : nexus::ipc::PointerRightHand;
    const bool useGyroOnThisHand = (ptrTarget == nexus::ipc::PointerRightHand && !isLeft) ||
        (ptrTarget == nexus::ipc::PointerLeftHand && isLeft);

    if (useGyroOnThisHand && hasDesktop && desktop->ctrlGyroValid != 0u) {
        double cqx = std::isfinite(desktop->ctrlQuatX) ? desktop->ctrlQuatX : 0.0;
        double cqy = std::isfinite(desktop->ctrlQuatY) ? desktop->ctrlQuatY : 0.0;
        double cqz = std::isfinite(desktop->ctrlQuatZ) ? desktop->ctrlQuatZ : 0.0;
        double cqw = std::isfinite(desktop->ctrlQuatW) ? desktop->ctrlQuatW : 1.0;
        const double cn = std::sqrt(cqx * cqx + cqy * cqy + cqz * cqz + cqw * cqw);
        if (cn > 1e-6) {
            const vr::HmdQuaternion_t ctrlQ{ cqw / cn, cqx / cn, cqy / cn, cqz / cn };
            pose.qRotation = MultiplyQuat(yawQuat, ctrlQ);
        } else {
            const vr::HmdQuaternion_t slightPitch{ 0.996195, -0.087156, 0.0, 0.0 };
            pose.qRotation = MultiplyQuat(yawQuat, slightPitch);
        }
    } else {
        const vr::HmdQuaternion_t slightPitch{ 0.996195, -0.087156, 0.0, 0.0 }; // -10 deg pitch
        pose.qRotation = MultiplyQuat(yawQuat, slightPitch);
    }
    pose.poseIsValid = hmdPose.poseIsValid;
    pose.deviceIsConnected = true;
    pose.result = hmdPose.result;

    latestPose_ = pose;

    if (!IsActivated()) {
        return;
    }

    if (vr::VRServerDriverHost() != nullptr) {
        vr::VRServerDriverHost()->TrackedDevicePoseUpdated(
            objectId_,
            latestPose_,
            static_cast<uint32_t>(sizeof(vr::DriverPose_t)));
    }

    auto* input = vr::VRDriverInput();
    if (input == nullptr) {
        return;
    }

    const uint32_t btnMask = (hasDesktop && desktop->clientConnected != 0u) ? desktop->buttonMask : 0u;
    const bool trigger = (btnMask & nexus::ipc::kBtnTrigger) != 0u;
    const bool grip = (btnMask & nexus::ipc::kBtnGrip) != 0u;

    if (compTriggerClick_) input->UpdateBooleanComponent(compTriggerClick_, trigger, 0.0);
    if (compTriggerValue_) input->UpdateScalarComponent(compTriggerValue_, trigger ? 1.0f : 0.0f, 0.0);
    if (compGripClick_) input->UpdateBooleanComponent(compGripClick_, grip, 0.0);

    if (isLeft) {
        if (compPrimaryClick_) input->UpdateBooleanComponent(compPrimaryClick_, (btnMask & nexus::ipc::kBtnX) != 0u, 0.0);
        if (compSecondaryClick_) input->UpdateBooleanComponent(compSecondaryClick_, (btnMask & nexus::ipc::kBtnY) != 0u, 0.0);
        if (compSystemClick_) input->UpdateBooleanComponent(compSystemClick_, (btnMask & nexus::ipc::kBtnMenu) != 0u, 0.0);
        if (compJoyClick_) input->UpdateBooleanComponent(compJoyClick_, (btnMask & nexus::ipc::kBtnThumbL) != 0u, 0.0);
    } else {
        if (compPrimaryClick_) input->UpdateBooleanComponent(compPrimaryClick_, (btnMask & nexus::ipc::kBtnA) != 0u, 0.0);
        if (compSecondaryClick_) input->UpdateBooleanComponent(compSecondaryClick_, (btnMask & nexus::ipc::kBtnB) != 0u, 0.0);
        if (compJoyClick_) input->UpdateBooleanComponent(compJoyClick_, (btnMask & nexus::ipc::kBtnThumbR) != 0u, 0.0);
    }

    if (compJoyX_) input->UpdateScalarComponent(compJoyX_, hasDesktop ? sx : 0.0f, 0.0);
    if (compJoyY_) input->UpdateScalarComponent(compJoyY_, hasDesktop ? sy : 0.0f, 0.0);
}

} // namespace nexus::driver
