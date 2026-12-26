<p align="center">
  <img src="./assets/NVR_NexusVR_Logo.jpg" alt="Nexus VR" width="440" />
</p>

<h1 align="center">Nexus VR</h1>

<p align="center">
  Use your Android phone as a PC VR headset over USB-C or 5 GHz Wi-Fi.<br/>
  No accounts, no cloud relays, no subscriptions.
</p>

---

Nexus VR connects an Android smartphone in a basic headset shell (Cardboard, BOBOVR, Gear VR, etc.) to a Windows PC. It works both as a virtual headset and Dual Touch controller in SteamVR, and as a direct side-by-side stereo mirror for normal desktop games.

I built this because most phone-to-PC VR tools either lock basic features behind paid tiers, phone home to cloud servers, or fall apart as soon as you try playing non-VR games or using everyday controllers. Everything in Nexus VR stays on your desk and your local network.

## Who is this for?

* **PC gamers who already own a decent phone** — If you want to try SteamVR or play flat PC games on a huge curved VR screen without dropping money on a dedicated headset, a phone + lens holder is plenty to start with.
* **People using regular gamepads** — Works with Switch Pro HID gamepads (full gyro, like the Cosmic Byte Blitz in Switch mode), standard XInput/Xbox pads, and even **controllers with no gyro** (the right analog stick can steer the SteamVR laser pointer instead). You can remap buttons straight from a visual layout diagram on either PC or Android.
* **Tinkerers and C++ / Kotlin / .NET devs** — The whole stack is open source under MIT: the OpenVR C++ driver, the Media Foundation encoder/WASAPI audio DLL, the WinUI 3 host app, and the Android Compose + OpenGL ES client.

## Why does it work the way it does?

* **No 2.4 GHz Wi-Fi, Bluetooth networking, or internet.** 2.4 GHz chokes quickly on high-framerate video and causes constant macroblock flicker and head-tracking lag. The app enforces either **USB-C IP tethering** or a verified **5 GHz LAN**.
* **Safe Wi-Fi bitrate + fast recovery.** Over Wi-Fi, heavy GPU games like GTA V will saturate router buffers if you blast uncapped 65+ Mbps streams. Nexus VR automatically caps Wi-Fi streams around 35 Mbps with micro-paced UDP fragments and ~0.5s keyframes, while letting wired USB-C run up to 150 Mbps.
* **Desktop SBS fallback for flat games.** Launching flat Denuvo or anti-cheat games (like Resident Evil 4 or Call of Duty: Modern Warfare) inside SteamVR Desktop Theater triggers crashes like Steam Error 83. Close SteamVR and hit *Launch PC VR* in the app instead — the host mirrors your screen side-by-side via DXGI directly.

## How it works

1. **Phone sends pose and inputs (200 Hz):** The Android app reads head orientation from the phone IMU and inputs from touch overlays or any paired controller, sending 64/88-byte UDP packets (`:50501`) alongside a lightweight TCP control channel (`:50500`).
2. **Windows host routes to SteamVR or Desktop capture:** Tracking flows over lock-free 320-byte shared memory (`Local\NexusVR_DriverState_v1`) into `driver_nexusvr.dll`, which exposes a virtual HMD and Left/Right Touch controllers to SteamVR.
3. **Hardware encoder streams SBS video + audio:** Either the OpenVR compositor shared D3D11 texture (`IVRVirtualDisplay`) or DXGI Desktop Duplication is converted to NV12 on GPU, encoded in low-latency H.265 / H.264 / AV1 (`NVENC`, `Intel QSV`, or `AMD AMF`), and streamed over UDP (`:50502`) along with 48 kHz WASAPI loopback audio (`:50503`).
4. **Phone decodes straight to OpenGL ES:** `MediaCodec` decodes frames zero-copy onto a `SurfaceTexture`, and the shader renders left and right halves through tunable barrel distortion (`k1`, `k2`, IPD) on an AMOLED black background.

<p align="center">
  <img src="./assets/NexusVR_Step_Into_New_Worlds.png" alt="Nexus VR - Step Into New Worlds" width="600" />
</p>

## Getting started

1. **Windows host:** Build and launch `NexusVR.Desktop.exe`. In **SteamVR & Optics**, click **Register Driver** once so SteamVR sees `driver_nexusvr.dll`.
2. **Firewall (important for USB tethering):** Windows treats Android USB RNDIS adapters as `Public` networks. Click **Fix USB / Wi-Fi Firewall** on the Desktop Home screen once to allow ports `50499–50503`.
3. **Connect your phone:**
   * *USB-C:* Plug in a data cable, enable **USB Tethering** in Android settings, then open **Connect → USB Auto-Connect** in the phone app.
   * *5 GHz Wi-Fi:* Put both devices on the same 5 GHz LAN, tap **Discover PC** (or enter your PC IPv4), and hit **Connect to PC**.
4. Tap **Launch PC VR** on your phone and drop it into your headset.

## Repo layout

* `android/` — Kotlin, Jetpack Compose UI, OpenGL ES 3.0 SBS distortion renderer, `MediaCodec` + `AudioTrack` receiver, unit tests (`v0.5.6-beta`)
* `windows/NexusVR.Desktop/` — WinUI 3 (.NET 8) host app with Bento dashboard, 3D WebView2 room preview, Switch Pro / XInput listeners, and live key-binding diagram
* `windows/NexusVR.OpenVRDriver/` — C++ SteamVR HMD + dual controller driver and Shared Memory IPC
* `windows/NexusVR.MediaPipeline/` — C++ D3D11 VideoProcessor, Media Foundation encoder, DXGI desktop duplication, and WASAPI audio capture DLL
* `windows/NexusVR.Desktop.Tests/` — xUnit tests for protocol, gamepad parsing, stick pointer aim, and host/streamer logic
* `protocol/` — [PROTOCOL_SPEC.md](./protocol/PROTOCOL_SPEC.md) covering all packet headers and JSON control frames
* `tools/` — Simple Python test host for checking tracking/protocol without the full Windows build

## Building from source

You'll need **.NET 8 SDK** (with Windows App SDK `10.0.19041.0`), **LLVM/Clang (`x86_64-pc-windows-msvc`)** + Windows SDK (`xwin-sdk`) for the native DLLs, and **Android SDK 34 / JDK 17** for the APK.

```powershell
# C++ OpenVR Driver + mock host test
powershell -NoProfile -ExecutionPolicy Bypass -File .\windows\NexusVR.OpenVRDriver\build_driver.ps1

# C++ D3D11 / Media Foundation / WASAPI pipeline + test
powershell -NoProfile -ExecutionPolicy Bypass -File .\windows\NexusVR.MediaPipeline\build_media.ps1

# Desktop tests + WinUI 3 build
dotnet test .\windows\NexusVR.Desktop.Tests\NexusVR.Desktop.Tests.csproj
dotnet build .\windows\NexusVR.Desktop\NexusVR.Desktop.csproj -c Debug -p:Platform=x64

# Android unit tests + debug APK
cd android
.\gradlew.bat testDebugUnitTest assembleDebug
```

---

Part of [Chevron Nexus](https://github.com/ChevronNexus) ([ChevronNexus.com](https://www.ChevronNexus.com)). Licensed under [MIT](./LICENSE).
