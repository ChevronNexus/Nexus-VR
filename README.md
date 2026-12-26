<div align="center">

<img src="./assets/NVR_NexusVR_Logo.jpg" alt="Nexus VR Logo" width="460" />

<h1>Nexus VR</h1>

<p>
  <strong>Turn any Android phone into a local-first PC VR headset over USB-C or 5 GHz Wi-Fi.</strong><br/>
  No cloud relays, no logins, no subscriptions.
</p>

[![Version](https://img.shields.io/badge/release-v0.5.6--beta-2B8DFF?style=flat-square)](https://github.com/ChevronNexus/Nexus-VR)
[![License: MIT](https://img.shields.io/badge/license-MIT-22C55E?style=flat-square)](./LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20Compose%20%2B%20GLES3-38BDF8?style=flat-square&logo=android&logoColor=white)](./android)
[![Windows](https://img.shields.io/badge/Windows-WinUI%203%20%2B%20OpenVR-0EA5E9?style=flat-square&logo=windows&logoColor=white)](./windows)
[![Network](https://img.shields.io/badge/transport-USB--C%20%7C%205%20GHz%20LAN-F59E0B?style=flat-square)](#why-nexus-vr)

<p>
  <a href="#who-this-is-for">Who It's For</a> &nbsp;•&nbsp;
  <a href="#why-nexus-vr">Why It Exists</a> &nbsp;•&nbsp;
  <a href="#how-it-works">How It Works</a> &nbsp;•&nbsp;
  <a href="#getting-started">Getting Started</a> &nbsp;•&nbsp;
  <a href="#repo-map">Repo Structure</a> &nbsp;•&nbsp;
  <a href="#building-from-source">Build Guide</a>
</p>

</div>

---

Nexus VR links an Android phone inside any mobile VR shell (Google Cardboard, BOBOVR, Gear VR, etc.) directly to your Windows PC. It acts as both a **SteamVR headset + Dual Touch controllers** and a **direct Side-by-Side desktop screen** for playing standard PC games in VR.

I built this because most phone-to-PC VR tools lock basic settings behind subscriptions, require cloud accounts, or fall apart on everyday controllers and non-VR games. Everything here runs directly over your USB cable or 5 GHz home router.

<a id="who-this-is-for"></a>
## Who this is for

| Group | How it helps |
| :--- | :--- |
| **PC gamers with an Android phone** | Reuse a phone you already own with a simple lens holder to play SteamVR titles or giant curved-screen PC games without buying a dedicated headset. |
| **Controller & non-gyro gamepad users** | Works with Switch Pro HID gamepads (full 180 Hz gyro, like Cosmic Byte Blitz in Switch mode), Xbox/XInput controllers, and **gamepads with no gyro** via Right-Stick Pointer Aim and clickable key-remapping diagrams. |
| **C++ / Kotlin / .NET developers** | Clean, inspectable MIT-licensed codebase spanning an OpenVR C++ driver, a D3D11/Media Foundation encoder DLL, a WinUI 3 Bento desktop host, and an OpenGL ES 3.0 Android client. |

<a id="why-nexus-vr"></a>
## Why Nexus VR?

* **No 2.4 GHz Wi-Fi, Bluetooth networking, or internet.** 2.4 GHz saturates fast under real-time video and causes bad stutter and macroblock flashing. Nexus VR strictly allows **USB-C IP Tethering** or verified **5 GHz Wi-Fi (`>= 4900 MHz`)**.
* **Stable Wi-Fi streaming on heavy GPU games.** Blasting uncapped 65+ Mbps frames while playing games like GTA V overwhelms router queues. When connected over Wi-Fi, the host automatically enables **Wi-Fi Flicker Guard** (`35 Mbps` cap, ~0.5s keyframes, micro-paced UDP fragments, and instant IDR recovery on packet loss), while leaving USB-C uncapped up to `150 Mbps`.
* **Built-in fix for flat-game crashes (Steam Error 83).** Non-VR Denuvo/anti-cheat games (like Resident Evil 4 or Call of Duty: Modern Warfare) fail if Steam tries to launch them inside SteamVR Desktop Theater. Close SteamVR and tap `Launch PC VR` instead — the host switches to direct DXGI Desktop Side-by-Side capture automatically.

<a id="how-it-works"></a>
## How it works

```mermaid
flowchart LR
    P["Android Phone<br/>IMU (200 Hz) + Gamepad / Touch"] -->|"UDP :50501 Tracking<br/>TCP :50500 Control"| D["Windows Desktop Host<br/>WinUI 3 Bento + Host Server"]
    D -->|"320-byte Shared Memory IPC"| O["OpenVR Driver<br/>SteamVR HMD + Left / Right Hands"]
    O -->|"Shared D3D11 SBS Texture"| E["Native MediaPipeline<br/>NVENC / Intel QSV / AMD AMF + WASAPI"]
    W["Windows Desktop Duplication<br/>Direct SBS Fallback"] --> E
    E -->|"UDP :50502 H.265 / H.264 / AV1<br/>UDP :50503 48kHz Audio"| R["Phone MediaCodec + GLES 3.0<br/>Barrel Distortion + Lens Masking"]
```

1. **Phone sends head pose and inputs (`200 Hz`):** `TrackingEngine` streams phone IMU orientation plus touch controls or paired gamepads over `UDP :50501`, alongside a `TCP :50500` control link.
2. **Host feeds OpenVR or captures desktop:** Poses sync across lock-free 320-byte shared memory (`Local\NexusVR_DriverState_v1`) to `driver_nexusvr.dll`. Local PC Switch Pro / XInput controllers merge cleanly in real time.
3. **Hardware video + audio encoding:** `NexusMediaPipeline.dll` grabs either SteamVR compositor textures (`IVRVirtualDisplay`) or your Windows monitor (`DXGI Output Duplication`), converts to NV12 on GPU, and streams hardware H.265/H.264/AV1 video (`:50502`) + WASAPI 48 kHz stereo audio (`:50503`).
4. **Zero-copy lens distortion on phone:** Android decodes frames straight into a GPU `SurfaceTexture` and renders left/right eye views through tunable barrel distortion (`k1`, `k2`, IPD) on a true-black AMOLED background.

<a id="getting-started"></a>
## Getting started

> [!IMPORTANT]
> Windows marks newly plugged Android USB tethering adapters (`Remote NDIS`) as **Public** networks. On the Desktop **Home** card, click <kbd>Fix USB / Wi-Fi Firewall</kbd> once to open ports `50499–50503` for both `Public` and `Private` profiles.

1. Launch `NexusVR.Desktop.exe`, open **SteamVR & Optics**, and click <kbd>Register Driver</kbd> once.
2. Install the Android app (`v0.5.6-beta`) and connect using one of the two local paths:
   * **USB-C:** Plug in a data cable, enable **USB Tethering** in Android settings, wait for the green `USB` pill, and tap **Connect → USB Auto-Connect**.
   * **5 GHz Wi-Fi:** Join the same 5 GHz LAN as your PC, tap **Verify 5 GHz** if Android asks for Location permission, then tap **Discover PC → Connect to PC**.
3. Place your phone inside the viewer and tap <kbd>Launch PC VR</kbd>.

> [!TIP]
> Using a gamepad without a gyro (e.g., an XInput 2.4 GHz dongle)? Go to **Controllers** on PC or phone and leave **Right-Stick Pointer Aim** enabled so tilting the right thumbstick steers your SteamVR pointer beam.

<a id="repo-map"></a>
## Repo structure

```text
Nexus-VR/
├── android/                        # Kotlin + Jetpack Compose + OpenGL ES 3.0 Android client
│   ├── app/src/main/.../media/     # UDP video reassembler, MediaCodec decoder & AudioTrack
│   ├── app/src/main/.../network/   # Policy manager (USB/5GHz), UDP discovery, TCP/UDP link
│   ├── app/src/main/.../renderer/  # GLES SBS stereo + barrel distortion renderer & VR Activity
│   └── app/src/test/               # JUnit unit tests (protocol, tracking, controllers, video)
├── assets/                         # Brand logos & artwork
├── Memory/                         # Engineering session history & architecture decisions
├── protocol/                       # PROTOCOL_SPEC.md (binary + JSON packet specifications)
├── tools/                          # Standalone Python protocol mock test host
└── windows/
    ├── NexusVR.Desktop/            # WinUI 3 (.NET 8) Bento UI host app & HID/XInput drivers
    ├── NexusVR.Desktop.Tests/      # xUnit suite (protocol, gamepad, stick aim, streamer)
    ├── NexusVR.MediaPipeline/      # C++ D3D11 + Media Foundation + WASAPI DLL + C++ test
    └── NexusVR.OpenVRDriver/       # C++ SteamVR / OpenVR virtual HMD & controller DLL + test
```

<a id="building-from-source"></a>
## Building from source

Requires **.NET 8 SDK** (Windows App SDK `10.0.19041.0`), **LLVM/Clang (`x86_64-pc-windows-msvc`)** + Windows SDK (`xwin-sdk`) for the native C++ DLLs, and **Android SDK 34 / JDK 17** for the Android APK.

<details>
<summary>Show all Windows, OpenVR Driver, MediaPipeline, and Android build commands</summary>

```powershell
# 1. C++ OpenVR Driver + mock host test
powershell -NoProfile -ExecutionPolicy Bypass -File .\windows\NexusVR.OpenVRDriver\build_driver.ps1

# 2. C++ D3D11 / Media Foundation / WASAPI pipeline + test
powershell -NoProfile -ExecutionPolicy Bypass -File .\windows\NexusVR.MediaPipeline\build_media.ps1

# 3. Desktop tests + WinUI 3 build
dotnet test .\windows\NexusVR.Desktop.Tests\NexusVR.Desktop.Tests.csproj
dotnet build .\windows\NexusVR.Desktop\NexusVR.Desktop.csproj -c Debug -p:Platform=x64

# 4. Android unit tests + debug APK
cd android
.\gradlew.bat testDebugUnitTest assembleDebug
```

</details>

---

<p align="center">
  Built by <a href="https://github.com/ChevronNexus">Chevron Nexus</a> • <a href="https://www.ChevronNexus.com">ChevronNexus.com</a> • <a href="./protocol/PROTOCOL_SPEC.md">Protocol Spec</a> • <a href="./LICENSE">MIT License</a>
</p>
