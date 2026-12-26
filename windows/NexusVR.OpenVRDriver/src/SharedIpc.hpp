#pragma once

#include <cstddef>
#include <cstdint>

namespace nexus::ipc {

constexpr uint32_t kDesktopMagic = 0x3156584Eu; // "NXV1" Little-Endian
constexpr uint32_t kDriverMagic  = 0x3144584Eu; // "NXD1" Little-Endian
constexpr uint32_t kStructVersion = 1u;
constexpr wchar_t kSharedMemoryName[] = L"Local\\NexusVR_DriverState_v1";
constexpr wchar_t kFrameReadyEventName[] = L"Local\\NexusVR_FrameReady_v1";

// Controller button bitmasks matching NexusProtocol.cs / NexusProtocol.kt / PROTOCOL_SPEC.md
constexpr uint32_t kBtnTrigger   = 1u << 0;
constexpr uint32_t kBtnGrip      = 1u << 1;
constexpr uint32_t kBtnA         = 1u << 2;
constexpr uint32_t kBtnB         = 1u << 3;
constexpr uint32_t kBtnX         = 1u << 4;
constexpr uint32_t kBtnY         = 1u << 5;
constexpr uint32_t kBtnMenu      = 1u << 6;
constexpr uint32_t kBtnThumbL    = 1u << 7;
constexpr uint32_t kBtnThumbR    = 1u << 8;
constexpr uint32_t kBtnDpadUp    = 1u << 9;
constexpr uint32_t kBtnDpadDown  = 1u << 10;
constexpr uint32_t kBtnDpadLeft  = 1u << 11;
constexpr uint32_t kBtnDpadRight = 1u << 12;

enum ControllerEmulationMode : uint32_t {
    EmulationDualOculusTouch = 0u,
    EmulationHtcViveWand     = 1u,
    EmulationSingle3Dof      = 2u,
};

enum DefaultPointerTarget : uint32_t {
    PointerRightHand = 0u,
    PointerLeftHand  = 1u,
    PointerHeadGaze  = 2u,
};

#pragma pack(push, 8)

/// Written exclusively by NexusVR.Desktop (C#) under seqlock writeSeq.
/// Exact 128-byte aligned layout mirrored in NexusOpenVrBridge.cs.
struct NexusDesktopToDriverBlock {
    uint32_t magic;                     // 0
    uint32_t structVersion;             // 4
    uint32_t writeSeq;                  // 8  (odd = write in progress, even = committed)
    uint32_t clientConnected;           // 12
    uint64_t lastTelemetryTimestampNs;  // 16
    uint64_t desktopHeartbeatTickMs;    // 24
    uint32_t vrSessionActive;           // 32
    uint32_t trackingMode;              // 36 (0 = 3DoF, 1 = 6DoF)
    uint32_t controllerEmulationMode;   // 40
    uint32_t displayWidth;              // 44
    uint32_t displayHeight;             // 48
    float    refreshRateHz;             // 52
    float    fovHorizontalDeg;          // 56
    float    ipdMeters;                 // 60
    float    controllerSpacingMeters;   // 64
    float    quatX;                     // 68
    float    quatY;                     // 72
    float    quatZ;                     // 76
    float    quatW;                     // 80
    float    gyroX;                     // 84
    float    gyroY;                     // 88
    float    gyroZ;                     // 92
    float    posX;                      // 96
    float    posY;                      // 100
    float    posZ;                      // 104
    uint32_t buttonMask;                // 108
    float    leftStickX;                // 112
    float    leftStickY;                // 116
    float    rightStickX;               // 120
    float    rightStickY;               // 124
    uint32_t ctrlGyroValid;             // 128
    float    ctrlQuatX;                 // 132
    float    ctrlQuatY;                 // 136
    float    ctrlQuatZ;                 // 140
    float    ctrlQuatW;                 // 144
    uint32_t controllersEnabled;        // 148 (1 = enabled, 0 = disabled/hidden in SteamVR)
    uint32_t defaultPointerTarget;      // 152 (0 = Right Hand, 1 = Left Hand, 2 = HMD Gaze)
    uint32_t reserved2;                 // 156
};

/// Written exclusively by driver_nexusvr.dll (C++) under seqlock driverSeq.
/// Cacheline-isolated from NexusDesktopToDriverBlock.
struct NexusDriverToDesktopBlock {
    uint32_t driverMagic;               // 0  (offset 160 in SHM)
    uint32_t structVersion;             // 4  (164)
    uint32_t driverSeq;                 // 8  (168)
    uint32_t driverLoaded;              // 12 (172)
    uint32_t hmdActivated;              // 16 (176)
    uint32_t controllersActivated;      // 20 (180)
    uint32_t hmdObjectId;               // 24 (184)
    uint32_t leftControllerId;          // 28 (188)
    uint32_t rightControllerId;         // 32 (192)
    uint32_t steamVrProcessId;          // 36 (196)
    uint64_t framesSubmitted;           // 40 (200)
    uint64_t driverLastTickMs;          // 48 (208)
    uint64_t virtualDisplayPresents;    // 56 (216)
    uint64_t pendingHapticLeftUs;       // 64 (224)
    uint64_t pendingHapticRightUs;      // 72 (232)
    uint64_t sharedTextureHandle;       // 80 (240) - Legacy D3D11 shared texture HANDLE
    uint32_t frameWidth;                // 88 (248)
    uint32_t frameHeight;               // 92 (252)
    uint32_t frameDxgiFormat;           // 96 (256)
    uint32_t presentFrameSeq;           // 100 (260) - Incremented by Present() copy
    uint64_t lastPresentFrameId;        // 104 (264) - PresentInfo_t::nFrameId
    uint8_t  reserved[48];              // 112..159 (272..319)
};

struct NexusSharedIpcMemory {
    NexusDesktopToDriverBlock desktop;
    NexusDriverToDesktopBlock driver;
};

#pragma pack(pop)

static_assert(sizeof(NexusDesktopToDriverBlock) == 160, "Desktop block must stay 160 bytes");
static_assert(sizeof(NexusDriverToDesktopBlock) == 160, "Driver block must stay 160 bytes");
static_assert(sizeof(NexusSharedIpcMemory) == 320, "Total SHM must stay 320 bytes");
static_assert(offsetof(NexusSharedIpcMemory, driver) == 160, "Driver block must start at offset 160");
static_assert(offsetof(NexusDesktopToDriverBlock, quatX) == 68, "quatX alignment check");
static_assert(offsetof(NexusDesktopToDriverBlock, ctrlGyroValid) == 128, "ctrlGyroValid alignment check");
static_assert(offsetof(NexusDriverToDesktopBlock, framesSubmitted) == 40, "framesSubmitted alignment check");

} // namespace nexus::ipc
