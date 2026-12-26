using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Text.Json;
using NexusVR.Desktop.Protocol;

namespace NexusVR.Desktop.Services;

public sealed record HostTelemetrySnapshot(
    bool ServerRunning,
    bool ClientConnected,
    string ClientName,
    string ClientIp,
    string ConnectionMode,
    int WifiFreqMhz,
    int DisplayWidth,
    int DisplayHeight,
    int PreferredRefreshHz,
    string PreferredCodec,
    int TargetBitrateMbps,
    float ClientIpdMm,
    string SupportedCodecs,
    int RttMs,
    int TrackingHz,
    long PacketsReceived,
    float QuatX,
    float QuatY,
    float QuatZ,
    float QuatW,
    float YawDeg,
    float PitchDeg,
    float RollDeg,
    uint ButtonMask,
    float StickX,
    float StickY,
    bool VrSessionActive);

/// <summary>
/// Full NexusVR Protocol v1 Windows Host Server.
/// Runs UDP :50499 Discovery, TCP :50500 Control & Heartbeat, and UDP :50501 64-byte Telemetry receiver,
/// forwarding unthrottled 200+ Hz head and controller tracking directly to the OpenVR Shared Memory bridge.
/// </summary>
public sealed class NexusHostServer : IDisposable
{
    private readonly string _hostName = Environment.MachineName;
    private readonly int _requestedDiscoveryPort;
    private readonly int _requestedControlPort;
    private readonly int _requestedTrackingPort;
    private readonly NexusOpenVrBridge? _openVrBridge;
    private readonly DesktopGamepadService? _pcGamepad;
    private readonly NexusMediaStreamer? _mediaStreamer;
    private CancellationTokenSource? _cts;
    private UdpClient? _discoveryUdp;
    private UdpClient? _trackingUdp;
    private TcpListener? _controlTcp;

    private readonly object _lock = new();
    private readonly object _tcpWriteLock = new();
    private NetworkStream? _activeClientStream;
    private HostTelemetrySnapshot _latest = CreateEmptySnapshot(false);

    // Desktop-side recenter inverse quaternion
    private float _refInvX, _refInvY, _refInvZ, _refInvW = 1f;
    private float _rawQuatX, _rawQuatY, _rawQuatZ, _rawQuatW = 1f;
    private readonly StickPointerAimIntegrator _stickPointerAim = new();
    private long _lastAimTickTs = Stopwatch.GetTimestamp();

    public NexusHostServer(
        int discoveryPort = NexusProtocol.DefaultDiscoveryPort,
        int controlPort = NexusProtocol.DefaultControlPort,
        int trackingPort = NexusProtocol.DefaultTrackingPort,
        NexusOpenVrBridge? openVrBridge = null,
        DesktopGamepadService? pcGamepad = null,
        NexusMediaStreamer? mediaStreamer = null)
    {
        _requestedDiscoveryPort = discoveryPort;
        _requestedControlPort = controlPort;
        _requestedTrackingPort = trackingPort;
        _openVrBridge = openVrBridge;
        _pcGamepad = pcGamepad;
        _mediaStreamer = mediaStreamer;
    }

    public int DiscoveryPort { get; private set; }
    public int ControlPort { get; private set; }
    public int TrackingPort { get; private set; }

    /// <summary>
    /// Optional provider queried for Discovery and HELLO_ACK readiness.
    /// Defaults to querying SteamVR driver registration / active SHM state.
    /// </summary>
    public Func<bool>? SteamVrReadyProvider { get; set; }
    public bool ControllersEnabled { get; set; } = true;
    public bool StickPointerFallbackEnabled { get; set; } = true;

    public float StickPointerSensitivityDegPerSec
    {
        get => _stickPointerAim.SensitivityDegPerSec;
        set => _stickPointerAim.SensitivityDegPerSec = Math.Clamp(value, 45f, 260f);
    }

    public event Action<string>? LogMessage;
    public event Action<HostTelemetrySnapshot>? SnapshotUpdated;
    public event Action<bool>? TestEnvironmentRequested;
    public event Action<uint>? PointerTargetChanged;
    public event Action<bool>? StickPointerChanged;

    public void RecenterPointerAim() => _stickPointerAim.Recenter();

    public HostTelemetrySnapshot Latest
    {
        get { lock (_lock) return _latest; }
    }

    public bool IsSteamVrReady()
    {
        if (SteamVrReadyProvider is not null)
        {
            return SteamVrReadyProvider();
        }
        return _openVrBridge?.ReadDriverStatus().DriverAlive == true ||
               !string.IsNullOrEmpty(SteamVrDriverRegistrar.GetRegisteredDriverPath());
    }

    public void Start()
    {
        if (_cts != null) return;
        _cts = new CancellationTokenSource();
        var ct = _cts.Token;

        DiscoveryPort = _requestedDiscoveryPort;
        ControlPort = _requestedControlPort;
        TrackingPort = _requestedTrackingPort;

        try
        {
            _discoveryUdp = new UdpClient(new IPEndPoint(IPAddress.Any, _requestedDiscoveryPort));
            if (_discoveryUdp.Client.LocalEndPoint is IPEndPoint discEp) DiscoveryPort = discEp.Port;
        }
        catch (Exception ex)
        {
            EmitLog($"Discovery bind warning: {ex.Message}");
        }

        try
        {
            _controlTcp = new TcpListener(IPAddress.Any, _requestedControlPort);
            _controlTcp.Start();
            if (_controlTcp.LocalEndpoint is IPEndPoint ctrlEp) ControlPort = ctrlEp.Port;
        }
        catch (Exception ex)
        {
            EmitLog($"Control TCP bind warning: {ex.Message}");
        }

        try
        {
            _trackingUdp = new UdpClient(new IPEndPoint(IPAddress.Any, _requestedTrackingPort));
            if (_trackingUdp.Client.LocalEndPoint is IPEndPoint trkEp) TrackingPort = trkEp.Port;
        }
        catch (Exception ex)
        {
            EmitLog($"Tracking UDP bind warning: {ex.Message}");
        }

        UpdateSnapshot(s => s with { ServerRunning = true });
        PushStateToOpenVrBridge(_latest, 0L, 0f, 0f, 0f, 0f, 0f, 0f);
        EmitLog($"NexusVR Protocol v1 host started ({_hostName}). Ports UDP :{DiscoveryPort}, TCP :{ControlPort}, UDP :{TrackingPort}");

        if (_discoveryUdp != null) _ = Task.Run(() => RunDiscoveryLoopAsync(_discoveryUdp, ct), ct);
        if (_controlTcp != null) _ = Task.Run(() => RunControlServerAsync(_controlTcp, ct), ct);
        if (_trackingUdp != null) _ = Task.Run(() => RunTrackingLoopAsync(_trackingUdp, ct), ct);
    }

    public void Stop()
    {
        _cts?.Cancel();
        _cts?.Dispose();
        _cts = null;

        try { _discoveryUdp?.Close(); } catch { }
        try { _trackingUdp?.Close(); } catch { }
        try { _controlTcp?.Stop(); } catch { }
        _mediaStreamer?.StopStreaming();

        _discoveryUdp = null;
        _trackingUdp = null;
        _controlTcp = null;

        lock (_lock)
        {
            _latest = CreateEmptySnapshot(false);
        }
        PushStateToOpenVrBridge(_latest, 0L, 0f, 0f, 0f, 0f, 0f, 0f);
        SnapshotUpdated?.Invoke(Latest);
        EmitLog("NexusVR Protocol host stopped.");
    }

    public void SetVrSessionActive(bool active)
    {
        UpdateSnapshot(s => s with { VrSessionActive = active });
        PushStateToOpenVrBridge(Latest, 0L, 0f, 0f, 0f, 0f, 0f, 0f);
        EmitLog(active ? "VR Session STARTED (OpenVR Driver IPC Active)." : "VR Session STOPPED.");
    }

    public void NotifySteamVrStatus(bool ready)
    {
        NetworkStream? stream;
        lock (_tcpWriteLock) stream = _activeClientStream;
        if (stream is null) return;

        string json = JsonSerializer.Serialize(new
        {
            type = "HOST_STATUS_UPDATE",
            steamVrReady = ready
        });
        _ = Task.Run(async () =>
        {
            try
            {
                await WriteFrameThreadSafeAsync(stream, json, CancellationToken.None);
            }
            catch
            {
                // Client disconnected concurrently
            }
        });
    }

    public void PublishHeartbeatToOpenVr()
    {
        PushStateToOpenVrBridge(Latest, 0L, 0f, 0f, 0f, 0f, 0f, 0f);
    }

    public void RecenterDesktopView()
    {
        float norm = MathF.Sqrt(_rawQuatX * _rawQuatX + _rawQuatY * _rawQuatY + _rawQuatZ * _rawQuatZ + _rawQuatW * _rawQuatW);
        if (norm < 1e-5f) norm = 1f;
        _refInvX = -_rawQuatX / norm;
        _refInvY = -_rawQuatY / norm;
        _refInvZ = -_rawQuatZ / norm;
        _refInvW = _rawQuatW / norm;
        EmitLog("Desktop 3D & OpenVR headset orientation recentered.");
    }

    private async Task RunDiscoveryLoopAsync(UdpClient discoveryUdp, CancellationToken ct)
    {
        try
        {
            while (!ct.IsCancellationRequested)
            {
                var result = await discoveryUdp.ReceiveAsync(ct);
                var jsonStr = NexusControlCodec.DecodeDiscoveryDatagram(result.Buffer);
                if (jsonStr is null) continue;

                using var doc = JsonDocument.Parse(jsonStr);
                if (!doc.RootElement.TryGetProperty("type", out var typeProp)) continue;
                if (typeProp.GetString() != "DISCOVER_HOST") continue;

                string dev = doc.RootElement.TryGetProperty("deviceName", out var dProp)
                    ? dProp.GetString() ?? "Android HMD"
                    : "Android HMD";

                EmitLog($"Discovery beacon from {result.RemoteEndPoint.Address} ({dev})");

                string replyJson = JsonSerializer.Serialize(new
                {
                    type = "HOST_ANNOUNCE",
                    protocolVersion = NexusProtocol.ProtocolVersion,
                    hostName = _hostName,
                    controlPort = ControlPort,
                    trackingPort = TrackingPort,
                    videoPort = NexusProtocol.DefaultVideoPort,
                    steamVrReady = IsSteamVrReady()
                });
                byte[] replyBytes = NexusControlCodec.EncodeDiscoveryDatagram(replyJson);
                await discoveryUdp.SendAsync(replyBytes, result.RemoteEndPoint, ct);
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex)
        {
            EmitLog($"Discovery listener ended: {ex.Message}");
        }
    }

    private async Task RunControlServerAsync(TcpListener controlTcp, CancellationToken ct)
    {
        try
        {
            while (!ct.IsCancellationRequested)
            {
                var client = await controlTcp.AcceptTcpClientAsync(ct);
                client.NoDelay = true;
                _ = Task.Run(() => HandleControlClientAsync(client, ct), ct);
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex)
        {
            EmitLog($"Control TCP server stopped: {ex.Message}");
        }
    }

    private async Task HandleControlClientAsync(TcpClient client, CancellationToken ct)
    {
        string remoteIp = (client.Client.RemoteEndPoint as IPEndPoint)?.Address.ToString() ?? "Unknown";
        EmitLog($"Android HMD connecting from {remoteIp}...");

        try
        {
            using (client)
            await using (var stream = client.GetStream())
            {
                string helloRaw = await NexusControlCodec.ReadFrameAsync(stream, ct);
                using var helloDoc = JsonDocument.Parse(helloRaw);
                var root = helloDoc.RootElement;

                string deviceName = GetStr(root, "deviceName", "Android VR HMD");
                string connMode = GetStr(root, "connectionMode", "WIFI_5GHZ");
                int wifiFreq = GetInt(root, "wifiFrequencyMhz", 0);
                int dispW = GetInt(root, "displayWidth", 1920);
                int dispH = GetInt(root, "displayHeight", 1080);
                int hz = GetInt(root, "preferredRefreshHz", 90);
                int fpsCap = GetInt(root, "receivingFpsCap", 0);
                int ptrTarget = GetInt(root, "defaultPointerTarget", -1);
                int stickAimPref = GetInt(root, "stickPointerAim", -1);
                if (stickAimPref >= 0)
                {
                    bool en = stickAimPref != 0;
                    StickPointerFallbackEnabled = en;
                    StickPointerChanged?.Invoke(en);
                }
                if (fpsCap >= 30) hz = Math.Clamp(fpsCap, 30, 120);
                if (ptrTarget is >= 0 and <= 2 && _openVrBridge is not null)
                {
                    _openVrBridge.Config = _openVrBridge.Config with { DefaultPointerTarget = (uint)ptrTarget };
                    PointerTargetChanged?.Invoke((uint)ptrTarget);
                }
                string codec = GetStr(root, "preferredCodec", "HEVC");
                int bitrate = GetInt(root, "targetBitrateMbps", 65);
                float ipd = GetFloat(root, "ipdMm", 63.5f);

                string codecsStr = "H.264";
                if (root.TryGetProperty("supportedCodecs", out var arr) && arr.ValueKind == JsonValueKind.Array)
                {
                    codecsStr = string.Join(", ", arr.EnumerateArray().Select(x => x.GetString()).Where(x => x != null));
                }

                UpdateSnapshot(s => s with
                {
                    ClientConnected = true,
                    ClientName = deviceName,
                    ClientIp = remoteIp,
                    ConnectionMode = connMode,
                    WifiFreqMhz = wifiFreq,
                    DisplayWidth = dispW,
                    DisplayHeight = dispH,
                    PreferredRefreshHz = hz,
                    PreferredCodec = codec,
                    TargetBitrateMbps = bitrate,
                    ClientIpdMm = ipd,
                    SupportedCodecs = string.IsNullOrEmpty(codecsStr) ? codec : codecsStr
                });

                lock (_tcpWriteLock) _activeClientStream = stream;

                bool vrReady = IsSteamVrReady();
                string ackJson = JsonSerializer.Serialize(new
                {
                    type = "HELLO_ACK",
                    accepted = true,
                    hostName = _hostName,
                    steamVrReady = vrReady,
                    assignedTrackingPort = TrackingPort,
                    assignedVideoPort = NexusProtocol.DefaultVideoPort,
                    message = vrReady ? "Connected • SteamVR Driver Ready" : "Connected to Nexus VR Desktop"
                });
                await WriteFrameThreadSafeAsync(stream, ackJson, ct);
                byte mappedCodec = codec.Contains("264", StringComparison.OrdinalIgnoreCase)
                    ? NexusProtocol.VideoCodecH264
                    : codec.Contains("AV1", StringComparison.OrdinalIgnoreCase)
                        ? NexusProtocol.VideoCodecAv1
                        : NexusProtocol.VideoCodecHevc;
                bool isWifiConn = connMode.Contains("WIFI", StringComparison.OrdinalIgnoreCase);
                _mediaStreamer?.SetTransportIsWifi(isWifiConn);
                _mediaStreamer?.UpdateClientProfile(
                    Math.Clamp((dispW + 1) & ~1, 1280, 2560),
                    Math.Clamp((dispH + 1) & ~1, 720, 1440),
                    Math.Clamp(hz, 60, 120),
                    Math.Clamp(bitrate, 15, 150),
                    mappedCodec);
                PushStateToOpenVrBridge(Latest, 0L, 0f, 0f, 0f, 0f, 0f, 0f);
                EmitLog($"Connected: {deviceName} ({remoteIp}) via {connMode} [{dispW}x{dispH} @ {hz}Hz, {codec}]");

                while (!ct.IsCancellationRequested && client.Connected)
                {
                    string msgRaw = await NexusControlCodec.ReadFrameAsync(stream, ct);
                    using var msgDoc = JsonDocument.Parse(msgRaw);
                    var mRoot = msgDoc.RootElement;
                    string msgType = GetStr(mRoot, "type", "");

                    if (msgType == "HEARTBEAT_PING")
                    {
                        long clientTs = mRoot.TryGetProperty("clientTimeNs", out var tsEl) ? tsEl.GetInt64() : 0L;
                        string pong = JsonSerializer.Serialize(new
                        {
                            type = "HEARTBEAT_PONG",
                            clientTimeNs = clientTs,
                            serverTimeNs = Stopwatch.GetTimestamp(),
                            steamVrReady = IsSteamVrReady()
                        });
                        await WriteFrameThreadSafeAsync(stream, pong, ct);
                        UpdateSnapshot(s => s with { RttMs = Math.Max(1, s.RttMs == 0 ? 2 : s.RttMs) });
                    }
                    else if (msgType == "START_VR_STREAM")
                    {
                        int vidPort = GetInt(mRoot, "videoPort", NexusProtocol.DefaultVideoPort);
                        int audPort = GetInt(mRoot, "audioPort", NexusProtocol.DefaultAudioPort);
                        UpdateSnapshot(s => s with { VrSessionActive = true });
                        PushStateToOpenVrBridge(Latest, 0L, 0f, 0f, 0f, 0f, 0f, 0f);
                        _mediaStreamer?.StartStreaming(remoteIp, vidPort, audPort);
                        EmitLog($"Android initiated VR tracking & media stream ({remoteIp}:{vidPort}/{audPort}).");
                    }
                    else if (msgType == "REQUEST_IDR")
                    {
                        _mediaStreamer?.RequestKeyFrame();
                    }
                    else if (msgType == "STOP_VR_STREAM")
                    {
                        _mediaStreamer?.StopStreaming();
                        UpdateSnapshot(s => s with { VrSessionActive = false });
                        PushStateToOpenVrBridge(Latest, 0L, 0f, 0f, 0f, 0f, 0f, 0f);
                    }
                    else if (msgType == "RECENTER_REQUEST")
                    {
                        RecenterDesktopView();
                        RecenterPointerAim();
                    }
                    else if (msgType == "RECENTER_POINTER")
                    {
                        RecenterPointerAim();
                        EmitLog("Recentered Right-Stick Controller Pointer Aim.");
                    }
                    else if (msgType == "SET_STICK_POINTER_AIM")
                    {
                        bool enabled = GetInt(mRoot, "enabled", 1) != 0;
                        StickPointerFallbackEnabled = enabled;
                        if (!enabled) RecenterPointerAim();
                        StickPointerChanged?.Invoke(enabled);
                        EmitLog($"Right-Stick Pointer Aim (No-Gyro fallback): {(enabled ? "Enabled" : "Disabled")}.");
                    }
                    else if (msgType == "SET_POINTER_TARGET")
                    {
                        int target = GetInt(mRoot, "target", 0);
                        uint clamped = (uint)Math.Clamp(target, 0, 2);
                        if (_openVrBridge is not null)
                        {
                            _openVrBridge.Config = _openVrBridge.Config with { DefaultPointerTarget = clamped };
                            PushStateToOpenVrBridge(Latest, 0L, 0f, 0f, 0f, 0f, 0f, 0f);
                        }
                        PointerTargetChanged?.Invoke(clamped);
                        EmitLog($"Default SteamVR pointer switched to {(clamped == 1 ? "Left Controller" : clamped == 2 ? "HMD Gaze" : "Right Controller")}.");
                    }
                    else if (msgType == "SET_STREAM_PROFILE")
                    {
                        int streamFpsCap = GetInt(mRoot, "receivingFpsCap", 0);
                        if (streamFpsCap >= 30 && _mediaStreamer is not null)
                        {
                            var st = _mediaStreamer.CurrentStats;
                            byte c = st.CodecLabel.Contains("264") ? NexusProtocol.VideoCodecH264
                                : st.CodecLabel.Contains("AV1") ? NexusProtocol.VideoCodecAv1
                                : NexusProtocol.VideoCodecHevc;
                            _mediaStreamer.UpdateClientProfile(st.Width, st.Height, Math.Clamp(streamFpsCap, 30, 120), st.BitrateMbps, c);
                            EmitLog($"Updated host video pacing target to {streamFpsCap} FPS per Android client setting.");
                        }
                    }
                    else if (msgType == "START_ENV_FIRST_PERSON")
                    {
                        TestEnvironmentRequested?.Invoke(true);
                        EmitLog("Android launched PC 1st-Person 3D Test Environment.");
                    }
                    else if (msgType == "STOP_ENV_FIRST_PERSON")
                    {
                        TestEnvironmentRequested?.Invoke(false);
                    }
                }
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex)
        {
            EmitLog($"Client {remoteIp} disconnected: {ex.Message}");
        }
        finally
        {
            _mediaStreamer?.StopStreaming();
            lock (_tcpWriteLock) _activeClientStream = null;
            UpdateSnapshot(s => s with
            {
                ClientConnected = false,
                TrackingHz = 0,
                RttMs = 0,
                VrSessionActive = false
            });
            PushStateToOpenVrBridge(Latest, 0L, 0f, 0f, 0f, 0f, 0f, 0f);
        }
    }

    private async Task WriteFrameThreadSafeAsync(NetworkStream stream, string json, CancellationToken ct)
    {
        byte[] frame = NexusControlCodec.EncodeFrame(json);
        // TcpListener's NetworkStream supports a single writer cleanly via Semaphore or lock-protected sync/flush;
        // encode beforehand and write atomically under semaphore or brief lock.
        lock (_tcpWriteLock)
        {
            stream.Write(frame, 0, frame.Length);
            stream.Flush();
        }
        await Task.CompletedTask;
    }

    private async Task RunTrackingLoopAsync(UdpClient trackingUdp, CancellationToken ct)
    {
        try
        {
            long totalPackets = 0;
            long windowPackets = 0;
            var sw = Stopwatch.StartNew();
            long lastUiPushMs = -16;

            while (!ct.IsCancellationRequested)
            {
                var result = await trackingUdp.ReceiveAsync(ct);
                if (!TrackingTelemetryPacket.TryParse(result.Buffer, out var pkt)) continue;

                totalPackets++;
                windowPackets++;

                _rawQuatX = pkt.QuatX;
                _rawQuatY = pkt.QuatY;
                _rawQuatZ = pkt.QuatZ;
                _rawQuatW = pkt.QuatW;

                // Apply optional desktop recenter offset: q = refInv * raw
                var (qx, qy, qz, qw) = MultiplyNormalized(
                    _refInvX, _refInvY, _refInvZ, _refInvW,
                    pkt.QuatX, pkt.QuatY, pkt.QuatZ, pkt.QuatW);

                float sx = pkt.LeftStickX / 32767f;
                float sy = pkt.LeftStickY / 32767f;

                bool ctrlActive = ControllersEnabled;
                var pcPad = ctrlActive ? _pcGamepad?.Current : null;
                uint mergedBtns = ctrlActive ? (pkt.ButtonMask | (pcPad?.Connected == true ? pcPad.ButtonMask : 0u)) : 0u;
                float mergedLx = !ctrlActive ? 0f : (MathF.Abs(sx) > 0.01f ? sx : (pcPad?.Connected == true ? pcPad.LeftStickX : 0f));
                float mergedLy = !ctrlActive ? 0f : (MathF.Abs(sy) > 0.01f ? sy : (pcPad?.Connected == true ? pcPad.LeftStickY : 0f));
                float mergedRx = !ctrlActive ? 0f : (MathF.Abs(pkt.RightStickX) > 0.01f ? pkt.RightStickX : (pcPad?.Connected == true ? pcPad.RightStickX : 0f));
                float mergedRy = !ctrlActive ? 0f : (MathF.Abs(pkt.RightStickY) > 0.01f ? pkt.RightStickY : (pcPad?.Connected == true ? pcPad.RightStickY : 0f));

                var (ctrlGyro, cqx, cqy, cqz, cqw, passRx, passRy) = ResolveControllerAimAndSticks(
                    ctrlActive, pkt.CtrlGyroValid, pkt.CtrlQuatX, pkt.CtrlQuatY, pkt.CtrlQuatZ, pkt.CtrlQuatW, pcPad, mergedRx, mergedRy);

                // Forward every tracking packet immediately (~200+ Hz, unthrottled) to OpenVR SHM
                var snapRef = Latest;
                _openVrBridge?.PublishTelemetry(
                    clientConnected: snapRef.ClientConnected,
                    vrSessionActive: snapRef.VrSessionActive,
                    telemetryTimestampNs: pkt.TimestampNs,
                    clientDisplayWidth: (uint)Math.Max(0, snapRef.DisplayWidth),
                    clientDisplayHeight: (uint)Math.Max(0, snapRef.DisplayHeight),
                    clientRefreshHz: snapRef.PreferredRefreshHz,
                    qx: qx, qy: qy, qz: qz, qw: qw,
                    gx: pkt.GyroX, gy: pkt.GyroY, gz: pkt.GyroZ,
                    px: pkt.PosX, py: pkt.PosY, pz: pkt.PosZ,
                    buttonMask: mergedBtns,
                    stickX: mergedLx,
                    stickY: mergedLy,
                    ctrlGyroValid: ctrlGyro,
                    cqx: cqx,
                    cqy: cqy,
                    cqz: cqz,
                    cqw: cqw,
                    rStickX: passRx,
                    rStickY: passRy);

                long elapsedMs = sw.ElapsedMilliseconds;
                int measuredHz = snapRef.TrackingHz;
                if (elapsedMs >= 500)
                {
                    measuredHz = (int)Math.Round(windowPackets * 1000.0 / elapsedMs);
                    windowPackets = 0;
                    sw.Restart();
                }

                // Throttle managed UI snapshot notifications to ~60 Hz
                if (elapsedMs - lastUiPushMs >= 16 || lastUiPushMs > elapsedMs)
                {
                    lastUiPushMs = elapsedMs;
                    var (yaw, pitch, roll) = ExtractEuler(qx, qy, qz, qw);

                    UpdateSnapshot(s => s with
                    {
                        TrackingHz = measuredHz,
                        PacketsReceived = totalPackets,
                        QuatX = qx,
                        QuatY = qy,
                        QuatZ = qz,
                        QuatW = qw,
                        YawDeg = yaw,
                        PitchDeg = pitch,
                        RollDeg = roll,
                        ButtonMask = mergedBtns,
                        StickX = mergedLx,
                        StickY = mergedLy
                    });
                }
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex)
        {
            EmitLog($"Tracking UDP receiver ended: {ex.Message}");
        }
    }

    private void PushStateToOpenVrBridge(
        HostTelemetrySnapshot snap,
        long timestampNs,
        float gx, float gy, float gz,
        float px, float py, float pz)
    {
        bool ctrlActive = ControllersEnabled;
        var pc = ctrlActive ? _pcGamepad?.Current : null;
        bool pcOn = ctrlActive && pc?.Connected == true;
        uint btns = ctrlActive ? (snap.ButtonMask | (pcOn ? pc!.ButtonMask : 0u)) : 0u;
        float lx = !ctrlActive ? 0f : (MathF.Abs(snap.StickX) > 0.01f ? snap.StickX : (pcOn ? pc!.LeftStickX : 0f));
        float ly = !ctrlActive ? 0f : (MathF.Abs(snap.StickY) > 0.01f ? snap.StickY : (pcOn ? pc!.LeftStickY : 0f));
        float rx = pcOn ? pc!.RightStickX : 0f;
        float ry = pcOn ? pc!.RightStickY : 0f;

        var (ctrlValid, cqx, cqy, cqz, cqw, passRx, passRy) = ResolveControllerAimAndSticks(
            ctrlActive, false, 0f, 0f, 0f, 1f, pc, rx, ry);

        _openVrBridge?.PublishTelemetry(
            clientConnected: snap.ClientConnected,
            vrSessionActive: snap.VrSessionActive,
            telemetryTimestampNs: timestampNs,
            clientDisplayWidth: (uint)Math.Max(0, snap.DisplayWidth),
            clientDisplayHeight: (uint)Math.Max(0, snap.DisplayHeight),
            clientRefreshHz: snap.PreferredRefreshHz,
            qx: snap.QuatX, qy: snap.QuatY, qz: snap.QuatZ, qw: snap.QuatW,
            gx: gx, gy: gy, gz: gz,
            px: px, py: py, pz: pz,
            buttonMask: btns,
            stickX: lx,
            stickY: ly,
            ctrlGyroValid: ctrlValid,
            cqx: cqx,
            cqy: cqy,
            cqz: cqz,
            cqw: cqw,
            rStickX: passRx,
            rStickY: passRy);
    }

    private (bool valid, float qx, float qy, float qz, float qw, float rx, float ry) ResolveControllerAimAndSticks(
        bool ctrlActive,
        bool pktGyroValid, float pQx, float pQy, float pQz, float pQw,
        DesktopGamepadSnapshot? pcPad,
        float rightStickX, float rightStickY)
    {
        long now = Stopwatch.GetTimestamp();
        float dt = (float)(now - _lastAimTickTs) / Stopwatch.Frequency;
        _lastAimTickTs = now;

        if (!ctrlActive)
        {
            return (false, 0f, 0f, 0f, 1f, 0f, 0f);
        }
        if (pktGyroValid)
        {
            return (true, pQx, pQy, pQz, pQw, rightStickX, rightStickY);
        }
        if (pcPad?.GyroActive == true)
        {
            return (true, pcPad.QuatX, pcPad.QuatY, pcPad.QuatZ, pcPad.QuatW, rightStickX, rightStickY);
        }
        if (StickPointerFallbackEnabled)
        {
            var (vx, vy, vz, vw) = _stickPointerAim.Update(rightStickX, rightStickY, dt);
            return (true, vx, vy, vz, vw, 0f, 0f);
        }
        return (false, 0f, 0f, 0f, 1f, rightStickX, rightStickY);
    }

    private void UpdateSnapshot(Func<HostTelemetrySnapshot, HostTelemetrySnapshot> mutator)
    {
        HostTelemetrySnapshot updated;
        lock (_lock)
        {
            _latest = mutator(_latest);
            updated = _latest;
        }
        SnapshotUpdated?.Invoke(updated);
    }

    private void EmitLog(string msg)
    {
        string stamped = $"[{DateTime.Now:HH:mm:ss}] {msg}";
        LogMessage?.Invoke(stamped);
    }

    private static (float, float, float, float) MultiplyNormalized(
        float ax, float ay, float az, float aw,
        float bx, float by, float bz, float bw)
    {
        float rx = aw * bx + ax * bw + ay * bz - az * by;
        float ry = aw * by - ax * bz + ay * bw + az * bx;
        float rz = aw * bz + ax * by - ay * bx + az * bw;
        float rw = aw * bw - ax * bx - ay * by - az * bz;
        float n = MathF.Sqrt(rx * rx + ry * ry + rz * rz + rw * rw);
        if (n < 1e-6f) return (0f, 0f, 0f, 1f);
        return (rx / n, ry / n, rz / n, rw / n);
    }

    private static (float yaw, float pitch, float roll) ExtractEuler(float x, float y, float z, float w)
    {
        float fx = -2f * (x * z + w * y);
        float fy = -2f * (y * z - w * x);
        float fz = -(1f - 2f * (x * x + y * y));
        float ry = 2f * (x * y + w * z);
        float uy = 1f - 2f * (x * x + z * z);

        float pitch = MathF.Asin(Math.Clamp(fy, -1f, 1f)) * (180f / MathF.PI);
        float yaw = MathF.Atan2(fx, -fz) * (180f / MathF.PI);
        float roll = -MathF.Atan2(ry, uy) * (180f / MathF.PI);
        return (yaw, pitch, roll);
    }

    private static string GetStr(JsonElement el, string prop, string fallback) =>
        el.TryGetProperty(prop, out var v) && v.ValueKind == JsonValueKind.String ? (v.GetString() ?? fallback) : fallback;

    private static int GetInt(JsonElement el, string prop, int fallback) =>
        el.TryGetProperty(prop, out var v) && v.ValueKind == JsonValueKind.Number ? v.GetInt32() : fallback;

    private static float GetFloat(JsonElement el, string prop, float fallback) =>
        el.TryGetProperty(prop, out var v) && v.ValueKind == JsonValueKind.Number ? v.GetSingle() : fallback;

    private static HostTelemetrySnapshot CreateEmptySnapshot(bool running) => new(
        ServerRunning: running,
        ClientConnected: false,
        ClientName: "No Headset Connected",
        ClientIp: "—",
        ConnectionMode: "Waiting for USB / 5 GHz Wi-Fi",
        WifiFreqMhz: 0,
        DisplayWidth: 0,
        DisplayHeight: 0,
        PreferredRefreshHz: 90,
        PreferredCodec: "HEVC",
        TargetBitrateMbps: 65,
        ClientIpdMm: 63.5f,
        SupportedCodecs: "H.264, HEVC",
        RttMs: 0,
        TrackingHz: 0,
        PacketsReceived: 0,
        QuatX: 0f, QuatY: 0f, QuatZ: 0f, QuatW: 1f,
        YawDeg: 0f, PitchDeg: 0f, RollDeg: 0f,
        ButtonMask: 0u,
        StickX: 0f, StickY: 0f,
        VrSessionActive: false);

    public void Dispose() => Stop();
}
