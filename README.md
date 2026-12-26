# Nexus VR

Local-first open-source software by **Chevron Nexus** that turns any modern Android smartphone into a PC VR headset over **Wired USB-C IP Tethering** or **5 GHz Wi-Fi LAN**.

No accounts. No cloud servers. Complete local ownership.

---

## Core Architecture

* **Android VR Client (`android/`)**
  * Built in Kotlin + Jetpack Compose + OpenGL ES 3.0 (`minSdk 26`, `targetSdk 34`).
  * High-rate 3DoF/fusion IMU head tracking (`TrackingEngine`), Side-by-Side (SBS) radial barrel distortion renderer (`VRStereoRenderer`), zero-copy `MediaCodec` video decoder + low-latency `AudioTrack` (`NexusMediaReceiver`), and hardware gamepad + external IMU support (`ControllerEngine`).
* **Windows Desktop Control Center (`windows/NexusVR.Desktop/`)**
  * WinUI 3 (.NET 8) Bento Grid UI host managing protocol discovery (`UDP :50499`), control channel (`TCP :50500`), high-rate telemetry (`UDP :50501`), 3D room diorama preview (`WebView2`), Windows PC gamepad Switch Pro `0x30` HID / XInput drivers (`DesktopGamepadService`), Right-Stick Pointer Aim for non-gyro gamepads (`StickPointerAim`), and live interactive controller layout & key binding (`ControllerLayoutControl`).
* **SteamVR OpenVR Driver (`windows/NexusVR.OpenVRDriver/`)**
  * Native C++ `driver_nexusvr.dll` implementing `IServerTrackedDeviceProvider`, `NexusHmdDevice`, `NexusControllerDevice` (dual controllers + configurable pointer target), `IVRVirtualDisplay` D3D11 shared texture capture, and lock-free Shared Memory IPC (`Local\NexusVR_DriverState_v1`).
* **Native Windows Media Pipeline (`windows/NexusVR.MediaPipeline/`)**
  * Native C++ `NexusMediaPipeline.dll` providing D3D11 `ID3D11VideoProcessor` RGBA/BGRA-to-NV12 conversion, Media Foundation hardware HEVC / H.264 / AV1 low-latency encoding (NVENC / Intel QSV / AMD AMF), DXGI Desktop Duplication SBS fallback, and WASAPI loopback 48 kHz stereo PCM audio streaming (`UDP :50502` / `:50503`).

---

## Strict Local-First Connection Policy

Nexus VR strictly allows only low-latency direct local transports:
- **Wired USB-C IP Tethering** (`rndis` / `ncm` / `usb` / `eth`) with automatic `/24` unicast subnet discovery & Windows Remote NDIS firewall helper
- **Direct 5 GHz Wi-Fi LAN** (`>= 4900 MHz`) with Wi-Fi Flicker Guard (`35 Mbps` smooth cap + UDP micro-pacing)
- **Blocked:** 2.4 GHz Wi-Fi, Bluetooth PAN, cellular data, and internet/cloud relays

---

## Repository Layout

```text
.
├── android/                        # Android app, Gradle build, GLES stereo renderer & unit tests
├── assets/                         # Brand artwork & logo assets
├── Memory/                         # Engineering session logs & architecture notes
├── protocol/                       # Shared NexusVR Protocol v1 binary & JSON specification
├── tools/                          # Standalone Python protocol test host
└── windows/
    ├── NexusVR.Desktop/            # WinUI 3 Bento Grid host app (C# / .NET 8)
    ├── NexusVR.Desktop.Tests/      # xUnit test suite for protocol, gamepad, aim & streamer
    ├── NexusVR.MediaPipeline/      # C++ D3D11 / Media Foundation / WASAPI capture DLL + tests
    └── NexusVR.OpenVRDriver/       # C++ SteamVR / OpenVR driver DLL + mock host test
```

---

## Building From Source

### Prerequisites (Windows Host)
* **.NET 8 SDK** + Windows App SDK (`net8.0-windows10.0.19041.0`)
* **LLVM/Clang-cl (`x86_64-pc-windows-msvc`)** + Windows SDK (`xwin-sdk`) for native C++ DLLs
* **Android Studio / JDK 17 / Android SDK 34** for the Android APK

### Build Commands
```powershell
# 1. Build & test OpenVR C++ Driver
powershell -NoProfile -ExecutionPolicy Bypass -File .\windows\NexusVR.OpenVRDriver\build_driver.ps1

# 2. Build & test Native C++ MediaPipeline DLL
powershell -NoProfile -ExecutionPolicy Bypass -File .\windows\NexusVR.MediaPipeline\build_media.ps1

# 3. Test & build Windows Desktop Host
dotnet test .\windows\NexusVR.Desktop.Tests\NexusVR.Desktop.Tests.csproj
dotnet build .\windows\NexusVR.Desktop\NexusVR.Desktop.csproj -c Debug -p:Platform=x64

# 4. Test & build Android Debug APK
cd android
.\gradlew.bat testDebugUnitTest assembleDebug
```

---

## Links & License

* Website: [ChevronNexus.com](https://www.ChevronNexus.com)
* GitHub: [github.com/ChevronNexus](https://github.com/ChevronNexus)
* Licensed under the [MIT License](LICENSE).
