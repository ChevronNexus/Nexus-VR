# NexusVR Protocol v1 Specification

> **Transport:** IP-based sockets (`TCP` + `UDP`) unified across **Wired USB Tethering** and **5 GHz Wi-Fi LAN**.  
> **Strict Policy:** No 2.4 GHz Wi-Fi, no Bluetooth networking, no cellular data, no cloud relays.

---

## 1. Port Allocation

| Channel | Protocol | Default Port | Direction | Purpose |
| :--- | :--- | :--- | :--- | :--- |
| **Discovery** | UDP Broadcast | `50499` | Bidirectional | Local subnet PC host discovery |
| **Control** | TCP | `50500` | Bidirectional | Handshake, capabilities, start/stop VR, heartbeat RTT |
| **Tracking** | UDP | `50501` | Android -> PC | High-rate IMU Quaternion & Controller telemetry (200-500 Hz) |
| **Media Video** | UDP | `50502` | PC -> Android | Fragmented H.264 / HEVC / AV1 NAL frames |
| **Media Audio** | UDP | `50503` | PC -> Android | Low-latency PCM / Opus stereo audio |

---

## 2. Binary Endianness & Magic Header
* All multi-byte fields use **Little-Endian** byte order (native to both ARM64 Android and x86_64 Windows).
* Every packet begins with a 4-byte magic identifier: `0x4E 0x56 0x52 0x31` (`"NVR1"` -> `0x3152564E` LE).

---

## 3. Packet & Frame Types

### A. Discovery Beacon (`UDP :50499`)
* **Request (Android -> Broadcast / Gateway):**
  `NVR1` + JSON `{"type":"DISCOVER_HOST","protocolVersion":1,"deviceName":"..."}`
* **Response (Windows PC -> Android):**
  `NVR1` + JSON `{"type":"HOST_ANNOUNCE","protocolVersion":1,"hostName":"DESKTOP-VR","controlPort":50500,"trackingPort":50501,"videoPort":50502,"steamVrReady":true}`

### B. Control Channel Framing (`TCP :50500`)
Frame layout: `[4-byte uint32 magic "NVR1" LE]` + `[4-byte uint32 payloadLength LE]` + `[UTF-8 JSON body]` (max 64 KB).

* **Client -> Host (`HELLO_CLIENT`):**
```json
{
  "type": "HELLO_CLIENT",
  "protocolVersion": 1,
  "deviceName": "Android HMD",
  "connectionMode": "USB_TETHER | WIFI_5GHZ",
  "wifiFrequencyMhz": 5180,
  "displayWidth": 2400,
  "displayHeight": 1080,
  "preferredRefreshHz": 90,
  "supportedCodecs": ["H264", "HEVC"],
  "preferredCodec": "HEVC",
  "targetBitrateMbps": 65,
  "ipdMm": 63.5
}
```
* **Host -> Client (`HELLO_ACK`):**
```json
{
  "type": "HELLO_ACK",
  "accepted": true,
  "hostName": "NexusDesktop",
  "steamVrReady": true,
  "assignedTrackingPort": 50501,
  "assignedVideoPort": 50502,
  "message": "Connected"
}
```
* **Heartbeat (`HEARTBEAT_PING` / `HEARTBEAT_PONG`):**
  * Client sends `{"type":"HEARTBEAT_PING","clientTimeNs":123456789}`
  * Host echoes `{"type":"HEARTBEAT_PONG","clientTimeNs":123456789,"serverTimeNs":987654321}`

### C. Tracking Telemetry Packet (`UDP :50501` — 64 bytes fixed)
Sent at high frequency (200 Hz - 500 Hz) from Android `NexusConnectionEngine` to Windows `DeviceManager`:

| Offset | Size | Type | Field | Description |
| :--- | :--- | :--- | :--- | :--- |
| `0` | 4 | `uint32` | `magic` | `0x3152564E` (`"NVR1"` LE) |
| `4` | 1 | `uint8` | `packetType` | `0x01` = Head + Controller (64B), `0x02` = Head + Controller Gyro (88B) |
| `5` | 1 | `uint8` | `trackingFlags` | Bit 0: 3DoF valid, Bit 1: 6DoF valid, Bit 2: Recenter pulse, Bit 3: External Controller Gyro valid |
| `6` | 2 | `uint16` | `sequence` | Wrapping packet sequence counter |
| `8` | 8 | `int64` | `timestampNs` | Sensor hardware timestamp (`elapsedRealtimeNanos`) |
| `16` | 4 | `float32` | `quatX` | HMD Orientation Quaternion X |
| `20` | 4 | `float32` | `quatY` | HMD Orientation Quaternion Y |
| `24` | 4 | `float32` | `quatZ` | HMD Orientation Quaternion Z |
| `28` | 4 | `float32` | `quatW` | HMD Orientation Quaternion W |
| `32` | 4 | `float32` | `gyroX` | Angular velocity X (rad/s) for prediction |
| `36` | 4 | `float32` | `gyroY` | Angular velocity Y (rad/s) for prediction |
| `40` | 4 | `float32` | `gyroZ` | Angular velocity Z (rad/s) for prediction |
| `44` | 4 | `float32` | `posX` | Position X (meters, `0.0` in 3DoF) |
| `48` | 4 | `float32` | `posY` | Position Y (meters, `0.0` in 3DoF) |
| `52` | 4 | `float32` | `posZ` | Position Z (meters, `0.0` in 3DoF) |
| `56` | 4 | `uint32` | `buttonMask` | Packed digital button states (Touch + BT Gamepad) |
| `60` | 2 | `int16` | `leftStickX` | Normalized `[-32767, 32767]` |
| `62` | 2 | `int16` | `leftStickY` | Normalized `[-32767, 32767]` |

Optional Extended Tail (present when `packetType == 0x02`, total `88` bytes):
| Offset | Size | Type | Field | Description |
| :--- | :--- | :--- | :--- | :--- |
| `64` | 16 | `float32[4]` | `ctrlQuat(X,Y,Z,W)` | External Gamepad IMU Orientation Quaternion |
| `80` | 4 | `float32` | `rightStickX` | Right Analog Stick X (`[-1.0, 1.0]`) |
| `84` | 4 | `float32` | `rightStickY` | Right Analog Stick Y (`[-1.0, 1.0]`) |

### D. Media Video Fragment Packet (`UDP :50502` — 24-byte header + Annex-B chunk)
Sent from Windows PC -> Android when OpenVR `IVRVirtualDisplay::Present` or Desktop Mirror encodes a stereo frame:

| Offset | Size | Type | Field | Description |
| :--- | :--- | :--- | :--- | :--- |
| `0` | 4 | `uint32` | `magic` | `0x3152564E` (`"NVR1"` LE) |
| `4` | 1 | `uint8` | `packetType` | `0x10` = Video Fragment |
| `5` | 1 | `uint8` | `codec` | `0x01` = H.264 (AVC), `0x02` = H.265 (HEVC), `0x03` = AV1 |
| `6` | 1 | `uint8` | `flags` | Bit 0: Keyframe/IDR, Bit 1: Contains Codec Config (SPS/PPS/VPS) |
| `7` | 1 | `uint8` | `reserved` | `0` |
| `8` | 4 | `uint32` | `frameId` | Monotonically increasing encoded video frame ID |
| `12` | 2 | `uint16` | `fragmentIndex` | Zero-based fragment index (`0 .. fragmentCount - 1`) |
| `14` | 2 | `uint16` | `fragmentCount` | Total fragments comprising this frame (`>= 1`) |
| `16` | 2 | `uint16` | `videoWidth` | Encoded frame width in pixels (Side-by-Side stereo) |
| `18` | 2 | `uint16` | `videoHeight` | Encoded frame height in pixels |
| `20` | 4 | `uint32` | `payloadBytes` | Annex-B payload chunk size in bytes (`<= 1380`) |

### E. Media Audio Stream Packet (`UDP :50503` — 20-byte header + PCM payload)
Sent from Windows PC WASAPI Loopback -> Android:

| Offset | Size | Type | Field | Description |
| :--- | :--- | :--- | :--- | :--- |
| `0` | 4 | `uint32` | `magic` | `0x3152564E` (`"NVR1"` LE) |
| `4` | 1 | `uint8` | `packetType` | `0x20` = PCM Audio Frame |
| `5` | 1 | `uint8` | `channels` | `2` (Stereo) |
| `6` | 2 | `uint16` | `bitsPerSample` | `16` (Signed Little-Endian PCM) |
| `8` | 4 | `uint32` | `sampleRateHz` | `48000` |
| `12` | 4 | `uint32` | `sequence` | Wrapping audio packet sequence counter |
| `16` | 4 | `uint32` | `payloadBytes` | Number of PCM bytes immediately following |
