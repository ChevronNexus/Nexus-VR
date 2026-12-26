<div align="center">

<img src="./assets/NVR_NexusVR_Logo.jpg" alt="Nexus VR Logo" width="520" />

### Turn Your Smartphone into a High-Performance, Zero-Cloud PC VR Headset

[![Version](https://img.shields.io/badge/version-v0.5.6--beta-2B8DFF?style=for-the-badge)](https://github.com/ChevronNexus/Nexus-VR)
[![License: MIT](https://img.shields.io/badge/License-MIT-22C55E?style=for-the-badge)](LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(Compose%20%2B%20GLES%203.0)-38BDF8?style=for-the-badge&logo=android&logoColor=white)](./android)
[![Windows](https://img.shields.io/badge/Windows-WinUI%203%20%2B%20C%2B%2B%20OpenVR-0EA5E9?style=for-the-badge&logo=windows&logoColor=white)](./windows)
[![Local-First](https://img.shields.io/badge/Network-USB--C%20%7C%205%20GHz%20LAN%20Only-F59E0B?style=for-the-badge)](#why-nexus-vr)

<p>
  <a href="#for-whom">For Whom</a> •
  <a href="#why-nexus-vr">Why Nexus VR</a> •
  <a href="#how-it-works">How It Works</a> •
  <a href="#quick-start">Quick Start</a> •
  <a href="#architecture">Architecture</a> •
  <a href="#build-guide">Build Guide</a>
</p>

<img src="./assets/NexusVR_Step_Into_New_Worlds.png" alt="Nexus VR - Step Into New Worlds" width="660" />

</div>

---

<a id="for-whom"></a>
## 🎯 For Whom Is Nexus VR Built?

Nexus VR is designed for **three groups of people**:

| Audience | What You Get |
| :--- | :--- |
| **🎮 PC Gamers on a Budget** | Already have an Android phone with a gyroscope and a smartphone VR viewer (*Google Cardboard, BOBOVR, Gear VR, Shinecon*, etc.)? Play **SteamVR titles** or stream any **flat PC game** (*GTA V, Resident Evil, Call of Duty*) onto a giant curved stereo display in VR without buying a dedicated headset. |
| **🕹️ Gamepad & Controller Players** | Own a standard Xbox/XInput pad, DualShock/Pro Controller, or **Switch Pro / Cosmic Byte Blitz HID gamepad**? Use hardware gamepad gyro *or* **Right-Stick Pointer Aim** (even on controllers with **no gyro**) plus an interactive wireframe key-remapper. |
| **🛠️ Developers, Tinkerers & Privacy Advocates** | Inspect, modify, and extend the entire C++ **OpenVR driver**, **D3D11/Media Foundation encoder**, **WinUI 3 Bento host**, and **Kotlin/GLES Android client** with **zero accounts, zero cloud telemetry, and zero subscriptions**. |

---

<a id="why-nexus-vr"></a>
## 💡 Why Nexus VR?

Most mobile-to-PC VR streaming apps suffer from three frustrating problems:
1. **Closed-Source Paywalls & Cloud Telemetry:** You shouldn't need an account, license check, or cloud server to stream frames across a 1-meter USB cable or your home router.
2. **Unusable Lag on Slow Networks:** Letting traffic fall onto 2.4 GHz Wi-Fi or blasting unpaced UDP packets stalls video decoding, flashes the screen, and ruins comfort inside VR.
3. **Weak Gamepad & Non-VR Game Support:** Launching flat AAA games with anti-cheat/Denuvo through SteamVR Desktop Theater triggers crashes (like Steam Error 83), and non-gyro controllers leave you unable to aim VR pointers.

### Why Choose Nexus VR Instead?
* **🔒 100% Local-First & Open Source (MIT):** Everything runs directly between your Windows PC and your phone on your desk. No internet required.
* **⚡ Strict High-Speed Transports Only:** Allows **Wired USB-C IP Tethering** and verified **5 GHz Wi-Fi LAN (`>= 4900 MHz`)** while blocking 2.4 GHz Wi-Fi, Bluetooth PAN, and cellular relays.
* **🎮 Dual VR + Direct PC Screen Modes:** Runs a real C++ **SteamVR OpenVR HMD + Dual Controller driver** (`driver_nexusvr.dll`), *and* automatically streams **Direct Desktop Side-by-Side (SBS)** video + stereo audio whenever SteamVR is closed (so flat games work smoothly without Theater crashes).
* **🛡️ Built-In Wi-Fi Flicker Guard:** Automatically paces multi-fragment UDP video frames, tightens encoder keyframes (`~0.5s` GOP), and caps Wi-Fi bitrate safely at `35 Mbps` (while unlocking `65–150 Mbps` over USB-C) so heavy games stay fluid.

---

<a id="how-it-works"></a>
## ⚙️ How It Works

From turning your head to seeing the rendered frame takes just **4 simple steps** in a real-time local loop:

```mermaid
flowchart LR
    P["📱 Android Phone<br/>IMU (200 Hz) + Gamepad/Touch"] -->|"UDP :50501 Tracking<br/>TCP :50500 Control"| D["🖥️ Windows Desktop Host<br/>WinUI 3 Bento + Host Server"]
    D -->|"320-byte Shared Memory IPC"| O["🥽 OpenVR Driver<br/>SteamVR HMD + Left/Right Hands"]
    O -->|"Shared D3D11 SBS Texture"| E["🎞️ Native MediaPipeline<br/>NVENC / Intel QSV / AMD AMF + WASAPI"]
    W["🖼️ Windows Desktop Duplication<br/>(Direct SBS Fallback)"] --> E
    E -->|"UDP :50502 H.265/H.264/AV1 Video<br/>UDP :50503 48kHz Audio"| R["👁️ Phone MediaCodec + GLES 3.0<br/>Barrel Distortion + Lens Masking"]
```

1. **Connect Over USB-C or 5 GHz Wi-Fi:**
   * Plug in a data USB-C cable and turn on **USB Tethering**, or join your **5 GHz router** (`TCP :50500` handshake + automatic `/24` USB subnet discovery).
2. **Phone Streams Head & Controller Pose (`200 Hz`):**
   * The phone's IMU tracks your head orientation (`Game Rotation` or `Compass Fusion`) plus any Bluetooth/USB controller (`ControllerEngine`) or virtual touch buttons.
   * Your PC can also use local **Switch Pro HID (`0x30` 180 Hz Gyro)** or **XInput** gamepads directly (`DesktopGamepadService`), with **Right-Stick Pointer Aim** for controllers without a gyro.
3. **PC Renders & Hardware-Encodes Video + Audio:**
   * **SteamVR Mode:** `driver_nexusvr.dll` registers a virtual HMD and Left/Right controllers in SteamVR and exports each SBS frame via a shared D3D11 handle (`IVRVirtualDisplay`).
   * **Direct PC Screen Mode:** When SteamVR is closed (ideal for flat PC games), `NexusMediaPipeline.dll` captures your desktop via **DXGI Output Duplication**, duplicates it into Left/Right SBS eyes, and hardware-encodes it alongside **48 kHz WASAPI loopback audio**.
4. **Zero-Copy VR Display on Your Phone:**
   * `NexusMediaReceiver` decodes frames directly into a GPU `SurfaceTexture`, and `VRStereoRenderer` applies adjustable **IPD** and **radial barrel distortion (`k1`, `k2`)** on an AMOLED true-black canvas for your headset lenses.

---

<a id="quick-start"></a>
## 🚀 Quick Start

1. **Start Windows Host (`NexusVR.Desktop.exe`):**
   * Open **Nexus VR Desktop**, check **SteamVR & Optics** → click **Register Driver** (one-time OpenVR setup).
   * If using **USB Tethering** for the first time, click **Fix USB / Wi-Fi Firewall** on the Home Bento tile so Windows `Public` & `Private` profiles allow ports `50499–50503`.
2. **Open Nexus VR on Android:**
   * **USB-C (Lowest Latency):** Plug in a data USB-C cable → turn ON **Android USB Tethering** → wait for the green `USB` pill → **Connect → USB Auto-Connect**.
   * **5 GHz Wi-Fi:** Connect to your 5 GHz SSID → tap **Verify 5 GHz** if prompted → **Connect → Discover PC → Connect to PC**.
3. **Launch VR:**
   * Put your phone into your headset viewer and tap **LAUNCH PC VR** on the phone Home screen (`Recenter` and `Exit VR` stay accessible in the top bar).

---

<a id="architecture"></a>
## 🧩 Architecture & Features

### Windows Desktop Control Center (`windows/NexusVR.Desktop/`)
* **Bento Grid UI Dashboard:** Asymmetric dark-obsidian Bento tiles showing Headset Status, Head Tracking (`Yaw / Pitch / Roll`), USB/LAN IP + Firewall helper, Controller state, GPU/Stream telemetry, and SteamVR runtime health.
* **Live Controller Layout & Key Binding:** Interactive vector diagrams matching **Nintendo Switch Pro** and **XInput #1** outlines — click any button directly on the controller diagram to view or remap VR Trigger, Grip, A/B/X/Y, Menu, L3/R3, or VR Recenter.
* **Built-In 3D Virtual Environment (`WebView2`):** Live 3D studio diorama with **1st-Person Headset POV**, stereo alignment grid, live controller hand models, and real-time IPD/spacing sliders.

### Android VR Client (`android/`)
* **Optics & Display Customization:** Presets (*Cardboard Standard*, *Wide-FOV BOBOVR*, *Aspheric*), custom `k1`/`k2`/IPD sliders, orientation lock, render scale (`0.75x / 1.0x / 1.25x`), brightness boost, and AMOLED true-black lens masking.
* **Streaming & Recovery Controls:** Selector for **HEVC / H.264 / AV1**, `60 / 90 / 120 FPS` pacing cap, low-latency `MediaCodec` flags, late-frame drop, and instant IDR packet-loss recovery.
* **Diagnostics & Standalone 3D Test Room:** Built-in 120 Hz on-device 3D spatial calibration room + remote PC 1st-person environment launcher and live telemetry charts.

<details>
<summary><b>📂 Repository Directory Structure</b></summary>

```text
Nexus-VR/
├── android/                        # Kotlin + Jetpack Compose + OpenGL ES 3.0 Android client
│   ├── app/src/main/.../media/     # UDP video reassembler, MediaCodec decoder & AudioTrack
│   ├── app/src/main/.../network/   # Policy manager (USB/5GHz), UDP discovery, TCP/UDP link
│   ├── app/src/main/.../renderer/  # GLES SBS stereo + barrel distortion renderer & VR Activity
│   └── app/src/test/               # JUnit unit tests (protocol, tracking, controllers, video)
├── assets/                         # Logos and brand banners
├── Memory/                         # Engineering session history & architecture decisions
├── protocol/                       # PROTOCOL_SPEC.md (binary + JSON packet specifications)
├── tools/                          # Python protocol mock test host
└── windows/
    ├── NexusVR.Desktop/            # WinUI 3 (.NET 8) Bento UI host app & HID/XInput drivers
    ├── NexusVR.Desktop.Tests/      # xUnit suite (protocol, gamepad, stick aim, streamer)
    ├── NexusVR.MediaPipeline/      # C++ D3D11 + Media Foundation + WASAPI DLL + C++ test
    └── NexusVR.OpenVRDriver/       # C++ SteamVR / OpenVR virtual HMD & controller DLL + test
```

</details>

---

<a id="build-guide"></a>
## 🛠️ Building From Source

<details>
<summary><b>Prerequisites & Full Build Commands (Windows + Android)</b></summary>

### Prerequisites
* **Windows:** [.NET 8 SDK](https://dotnet.microsoft.com/), Windows App SDK (`net8.0-windows10.0.19041.0`), LLVM/Clang (`x86_64-pc-windows-msvc`), Windows 10/11 SDK headers (`xwin-sdk` or Visual Studio C++ Desktop workload)
* **Android:** JDK 17, Android SDK 34 (`compileSdk 34`, `minSdk 26`)

### Build & Test Commands
```powershell
# 1. Build & verify C++ OpenVR Driver (driver_nexusvr.dll + OpenVrMockHostTest.exe)
powershell -NoProfile -ExecutionPolicy Bypass -File .\windows\NexusVR.OpenVRDriver\build_driver.ps1

# 2. Build & verify Native C++ MediaPipeline (NexusMediaPipeline.dll + MediaPipelineTest.exe)
powershell -NoProfile -ExecutionPolicy Bypass -File .\windows\NexusVR.MediaPipeline\build_media.ps1

# 3. Run Desktop xUnit tests & build WinUI 3 host
dotnet test .\windows\NexusVR.Desktop.Tests\NexusVR.Desktop.Tests.csproj
dotnet build .\windows\NexusVR.Desktop\NexusVR.Desktop.csproj -c Debug -p:Platform=x64

# 4. Run Android unit tests & build Debug APK
cd android
.\gradlew.bat testDebugUnitTest assembleDebug
```

</details>

---

## 🌐 Chevron Nexus & License

* **Organization:** [github.com/ChevronNexus](https://github.com/ChevronNexus)
* **Website:** [ChevronNexus.com](https://www.ChevronNexus.com)
* **Protocol Spec:** [protocol/PROTOCOL_SPEC.md](./protocol/PROTOCOL_SPEC.md)
* **License:** Released under the [MIT License](./LICENSE).
