using System.Buffers.Binary;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using NexusVR.Desktop.Protocol;

namespace NexusVR.Desktop.Services;

public sealed record MediaStreamStats(
    bool StreamingActive,
    string SourceMode,
    string ActiveEncoder,
    string CodecLabel,
    int Width,
    int Height,
    int VideoFps,
    int BitrateMbps,
    long VideoFramesSent,
    bool AudioActive,
    long AudioPacketsSent);

/// <summary>
/// Manages real-time GPU D3D11 / Media Foundation hardware video encoding (UDP :50502)
/// and WASAPI Loopback stereo PCM audio streaming (UDP :50503) to the connected Android HMD.
/// </summary>
public sealed class NexusMediaStreamer : IDisposable
{
    private const string FrameReadyEventName = @"Local\NexusVR_FrameReady_v1";

    [DllImport("winmm.dll", EntryPoint = "timeBeginPeriod")]
    private static extern uint TimeBeginPeriod(uint periodMs);

    [DllImport("winmm.dll", EntryPoint = "timeEndPeriod")]
    private static extern uint TimeEndPeriod(uint periodMs);

    [DllImport("NexusMediaPipeline.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr NexusMedia_Create(int width, int height, int fps, int bitrateMbps, int codecId);

    [DllImport("NexusMediaPipeline.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int NexusMedia_Configure(IntPtr ctx, int width, int height, int fps, int bitrateMbps, int codecId);

    [DllImport("NexusMediaPipeline.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern void NexusMedia_RequestKeyFrame(IntPtr ctx);

    [DllImport("NexusMediaPipeline.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int NexusMedia_GetActiveEncoderName(IntPtr ctx, [Out] byte[] outBuf, int cap);

    [DllImport("NexusMediaPipeline.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int NexusMedia_EncodeFromSharedHandle(
        IntPtr ctx,
        ulong sharedHandle,
        [Out] byte[] outBuf,
        int outBufCapacity,
        out int outBytes,
        out int outIsKeyFrame,
        out int outWidth,
        out int outHeight);

    [DllImport("NexusMediaPipeline.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int NexusMedia_EncodeDesktopSbs(
        IntPtr ctx,
        [Out] byte[] outBuf,
        int outBufCapacity,
        out int outBytes,
        out int outIsKeyFrame,
        out int outWidth,
        out int outHeight);

    [DllImport("NexusMediaPipeline.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern void NexusMedia_Destroy(IntPtr ctx);

    [DllImport("NexusMediaPipeline.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr NexusAudio_Create();

    [DllImport("NexusMediaPipeline.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern int NexusAudio_ReadPcm48kStereo(
        IntPtr actx,
        [Out] byte[] outPcmBytes,
        int maxBytes,
        out int outBytes,
        out int outSampleRate,
        out int outChannels);

    [DllImport("NexusMediaPipeline.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern void NexusAudio_Destroy(IntPtr actx);

    private readonly NexusOpenVrBridge _openVrBridge;
    private readonly object _cfgLock = new();
    private CancellationTokenSource? _cts;
    private Task? _videoTask;
    private Task? _audioTask;

    private string _targetIp = "";
    private int _videoPort = NexusProtocol.DefaultVideoPort;
    private int _audioPort = NexusProtocol.DefaultAudioPort;
    private int _width = 1920;
    private int _height = 1080;
    private int _fps = 90;
    private int _bitrateMbps = 65;
    private byte _codecId = NexusProtocol.VideoCodecHevc;
    private bool _mirrorDesktopFallback = true;
    private bool _audioEnabled = true;
    private bool _wifiSafeGuard = true;
    private bool _isWifiTransport = false;
    private int _requestedBitrateMbps = 65;
    private volatile bool _pendingReconfigure;
    private volatile bool _pendingKeyFrame;
    private MediaStreamStats _stats = new(false, "Idle", "None", "HEVC", 1920, 1080, 0, 65, 0, false, 0);

    public NexusMediaStreamer(NexusOpenVrBridge openVrBridge)
    {
        _openVrBridge = openVrBridge;
    }

    public event Action<MediaStreamStats>? StatsUpdated;
    public event Action<string>? LogMessage;

    public MediaStreamStats CurrentStats
    {
        get { lock (_cfgLock) return _stats; }
    }

    public void UpdateEncodingSettings(
        int width,
        int height,
        int fps,
        int bitrateMbps,
        byte codecId,
        bool mirrorDesktopFallback,
        bool audioEnabled,
        bool wifiSafeGuard = true)
    {
        lock (_cfgLock)
        {
            int evenW = Math.Clamp((width + 1) & ~1, 1280, 3840);
            int evenH = Math.Clamp((height + 1) & ~1, 720, 2160);
            int clampedFps = Math.Clamp(fps, 30, 120);
            _requestedBitrateMbps = Math.Clamp(bitrateMbps, 15, 150);
            _wifiSafeGuard = wifiSafeGuard;
            // Over Wi-Fi, cap bitrate smoothly to 35 Mbps to prevent router TX bufferbloat & GTA 5 GPU stall flicker
            int effectiveBr = (_isWifiTransport && _wifiSafeGuard)
                ? Math.Min(_requestedBitrateMbps, 35)
                : _requestedBitrateMbps;

            if (_width != evenW || _height != evenH || _fps != clampedFps || _bitrateMbps != effectiveBr || _codecId != codecId)
            {
                _width = evenW;
                _height = evenH;
                _fps = clampedFps;
                _bitrateMbps = effectiveBr;
                _codecId = codecId;
                _pendingReconfigure = true;
            }
            _mirrorDesktopFallback = mirrorDesktopFallback;
            _audioEnabled = audioEnabled;
            _stats = _stats with { BitrateMbps = effectiveBr, CodecLabel = CodecLabel(_codecId) };
        }
    }

    public void SetTransportIsWifi(bool isWifi)
    {
        lock (_cfgLock)
        {
            if (_isWifiTransport == isWifi) return;
            _isWifiTransport = isWifi;
            UpdateEncodingSettings(_width, _height, _fps, _requestedBitrateMbps, _codecId, _mirrorDesktopFallback, _audioEnabled, _wifiSafeGuard);
        }
    }

    public void UpdateClientProfile(int width, int height, int fps, int bitrateMbps, byte codecId)
    {
        lock (_cfgLock)
        {
            UpdateEncodingSettings(width, height, fps, bitrateMbps, codecId, _mirrorDesktopFallback, _audioEnabled, _wifiSafeGuard);
        }
    }

    public void RequestKeyFrame()
    {
        _pendingKeyFrame = true;
    }

    public void StartStreaming(string targetIp, int videoPort = NexusProtocol.DefaultVideoPort, int audioPort = NexusProtocol.DefaultAudioPort)
    {
        if (string.IsNullOrWhiteSpace(targetIp)) return;
        StopStreaming();

        lock (_cfgLock)
        {
            _targetIp = targetIp.Trim();
            _videoPort = videoPort > 0 ? videoPort : NexusProtocol.DefaultVideoPort;
            _audioPort = audioPort > 0 ? audioPort : NexusProtocol.DefaultAudioPort;
        }

        _cts = new CancellationTokenSource();
        var ct = _cts.Token;
        _videoTask = Task.Factory.StartNew(() => VideoLoop(ct), ct, TaskCreationOptions.LongRunning, TaskScheduler.Default);
        _audioTask = Task.Factory.StartNew(() => AudioLoop(ct), ct, TaskCreationOptions.LongRunning, TaskScheduler.Default);
    }

    public void StopStreaming()
    {
        _cts?.Cancel();
        try { _videoTask?.Wait(500); } catch { }
        try { _audioTask?.Wait(500); } catch { }
        _cts?.Dispose();
        _cts = null;
        _videoTask = null;
        _audioTask = null;

        lock (_cfgLock)
        {
            _stats = _stats with { StreamingActive = false, SourceMode = "Idle", VideoFps = 0, AudioActive = false };
        }
        StatsUpdated?.Invoke(CurrentStats);
    }

    private void VideoLoop(CancellationToken ct)
    {
        IntPtr encCtx = IntPtr.Zero;
        UdpClient? udp = null;
        EventWaitHandle? frameReadyEvt = null;
        bool timerActive = false;

        try
        {
            timerActive = TimeBeginPeriod(1) == 0;
            int w, h, fps, br;
            byte codec;
            string ip;
            int port;
            lock (_cfgLock)
            {
                w = _width;
                h = _height;
                fps = _fps;
                br = _bitrateMbps;
                codec = _codecId;
                ip = _targetIp;
                port = _videoPort;
            }

            encCtx = NexusMedia_Create(w, h, fps, br, codec);
            if (encCtx == IntPtr.Zero)
            {
                EmitLog("Video encoder initialization failed (NexusMedia_Create returned null).");
                return;
            }

            byte[] nameBytes = new byte[256];
            int nameLen = NexusMedia_GetActiveEncoderName(encCtx, nameBytes, nameBytes.Length);
            string encName = nameLen > 0 ? Encoding.UTF8.GetString(nameBytes, 0, nameLen) : "Hardware Encoder";
            EmitLog($"Media streamer ready: {encName} -> {ip}:{port} ({w}x{h} @ {fps}Hz, {br} Mbps)");

            udp = new UdpClient();
            udp.Client.SendBufferSize = 2 * 1024 * 1024;
            var endpoint = new IPEndPoint(IPAddress.Parse(ip), port);

            try { frameReadyEvt = new EventWaitHandle(false, EventResetMode.AutoReset, FrameReadyEventName); } catch { }

            byte[] encodedBuf = new byte[2 * 1024 * 1024];
            byte[] datagramBuf = new byte[NexusProtocol.VideoFragmentHeaderBytes + NexusProtocol.MaxVideoFragmentPayloadBytes];
            uint frameId = 0;
            uint lastPresentSeq = 0;
            ulong lastFailedHandle = 0;
            long lastSteamVrPresentTicks = 0;
            long lastSteamVrRetryTicks = 0;
            int steamVrConsecutiveErrors = 0;
            bool steamVrErrorLogged = false;
            string? lastLoggedSource = null;
            long totalFrames = 0;
            int windowFrames = 0;
            var sw = Stopwatch.StartNew();
            var paceSw = Stopwatch.StartNew();

            while (!ct.IsCancellationRequested)
            {
                if (_pendingReconfigure)
                {
                    _pendingReconfigure = false;
                    lock (_cfgLock)
                    {
                        w = _width;
                        h = _height;
                        fps = _fps;
                        br = _bitrateMbps;
                        codec = _codecId;
                    }
                    NexusMedia_Configure(encCtx, w, h, fps, br, codec);
                    NexusMedia_GetActiveEncoderName(encCtx, nameBytes, nameBytes.Length);
                    encName = Encoding.UTF8.GetString(nameBytes, 0, Array.IndexOf(nameBytes, (byte)0) is int idx and > 0 ? idx : 0);
                }

                if (_pendingKeyFrame)
                {
                    _pendingKeyFrame = false;
                    NexusMedia_RequestKeyFrame(encCtx);
                }

                var drv = _openVrBridge.ReadDriverStatus();
                bool mirrorDesk;
                lock (_cfgLock) mirrorDesk = _mirrorDesktopFallback;

                long nowTicks = Environment.TickCount64;
                if (drv.SharedTextureHandle != lastFailedHandle)
                {
                    steamVrConsecutiveErrors = 0;
                    steamVrErrorLogged = false;
                }
                if (drv.PresentFrameSeq != lastPresentSeq && drv.PresentFrameSeq != 0)
                {
                    lastSteamVrPresentTicks = nowTicks;
                }

                bool hasSteamVrHandle = drv.DriverAlive && drv.SharedTextureHandle != 0ul;
                if (hasSteamVrHandle && steamVrConsecutiveErrors >= 3 && (nowTicks - lastSteamVrRetryTicks) > 3000)
                {
                    steamVrConsecutiveErrors = 0;
                    lastSteamVrRetryTicks = nowTicks;
                }

                bool trySteamVr = hasSteamVrHandle && steamVrConsecutiveErrors < 3 &&
                    (drv.PresentFrameSeq != lastPresentSeq ||
                     !mirrorDesk ||
                     (lastSteamVrPresentTicks > 0 && (nowTicks - lastSteamVrPresentTicks) < 600));

                int rc = 0;
                int outBytes = 0;
                int isKey = 0;
                int outW = w;
                int outH = h;
                string sourceMode = string.Empty;
                bool encodedAttempted = false;

                if (trySteamVr)
                {
                    if (drv.PresentFrameSeq == lastPresentSeq)
                    {
                        frameReadyEvt?.WaitOne(Math.Clamp(1000 / Math.Clamp(fps, 30, 120), 2, 6));
                        drv = _openVrBridge.ReadDriverStatus();
                        nowTicks = Environment.TickCount64;
                    }

                    if (drv.PresentFrameSeq != lastPresentSeq && drv.SharedTextureHandle != 0ul)
                    {
                        lastPresentSeq = drv.PresentFrameSeq;
                        lastSteamVrPresentTicks = nowTicks;
                        rc = NexusMedia_EncodeFromSharedHandle(
                            encCtx, drv.SharedTextureHandle, encodedBuf, encodedBuf.Length,
                            out outBytes, out isKey, out outW, out outH);

                        if (rc >= 0)
                        {
                            steamVrConsecutiveErrors = 0;
                            steamVrErrorLogged = false;
                            sourceMode = "SteamVR Compositor";
                            encodedAttempted = true;
                        }
                        else
                        {
                            steamVrConsecutiveErrors++;
                            lastFailedHandle = drv.SharedTextureHandle;
                            lastSteamVrRetryTicks = nowTicks;
                            if (!steamVrErrorLogged)
                            {
                                steamVrErrorLogged = true;
                                EmitLog($"SteamVR shared capture failed (rc={rc}, handle=0x{drv.SharedTextureHandle:X}); switching to Desktop SBS Mirror.");
                            }
                        }
                    }
                }

                if (!encodedAttempted && mirrorDesk)
                {
                    double targetMs = 1000.0 / Math.Clamp(fps, 30, 90);
                    double elapsedFrameMs = paceSw.Elapsed.TotalMilliseconds;
                    if (elapsedFrameMs < targetMs - 1.5)
                    {
                        Thread.Sleep((int)(targetMs - elapsedFrameMs));
                    }
                    paceSw.Restart();

                    rc = NexusMedia_EncodeDesktopSbs(
                        encCtx, encodedBuf, encodedBuf.Length,
                        out outBytes, out isKey, out outW, out outH);
                    sourceMode = drv.DriverAlive ? "Desktop SBS Mirror (SteamVR Standby)" : "Desktop SBS Mirror";
                    encodedAttempted = true;
                }
                else if (!encodedAttempted)
                {
                    sourceMode = "Standby (Waiting SteamVR)";
                    Thread.Sleep(15);
                    UpdateStats(true, sourceMode, encName, CodecLabel(codec), w, h, 0, br, totalFrames, _audioEnabled);
                    continue;
                }

                if (!string.Equals(lastLoggedSource, sourceMode, StringComparison.Ordinal))
                {
                    lastLoggedSource = sourceMode;
                    EmitLog($"Video capture source active: {sourceMode}");
                }

                if (rc == 1 && outBytes > 0)
                {
                    byte flags = isKey != 0 ? (byte)(NexusProtocol.VideoFlagKeyFrame | NexusProtocol.VideoFlagConfig) : (byte)0;
                    bool paceWifi;
                    lock (_cfgLock) paceWifi = _isWifiTransport;
                    SendFragmentedFrame(
                        udp, endpoint, datagramBuf,
                        ++frameId, codec, flags,
                        (ushort)outW, (ushort)outH,
                        encodedBuf.AsSpan(0, outBytes),
                        microPaceForWifi: paceWifi);

                    totalFrames++;
                    windowFrames++;
                }

                if (sw.ElapsedMilliseconds >= 500)
                {
                    int measuredFps = (int)Math.Round(windowFrames * 1000.0 / sw.ElapsedMilliseconds);
                    windowFrames = 0;
                    sw.Restart();
                    UpdateStats(true, sourceMode, encName, CodecLabel(codec), outW, outH, measuredFps, br, totalFrames, _audioEnabled);
                }
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex)
        {
            EmitLog($"Video streaming stopped: {ex.Message}");
        }
        finally
        {
            if (timerActive) { try { TimeEndPeriod(1); } catch { } }
            try { frameReadyEvt?.Dispose(); } catch { }
            try { udp?.Dispose(); } catch { }
            if (encCtx != IntPtr.Zero) NexusMedia_Destroy(encCtx);
        }
    }

    private void AudioLoop(CancellationToken ct)
    {
        IntPtr audioCtx = IntPtr.Zero;
        UdpClient? udp = null;

        try
        {
            audioCtx = NexusAudio_Create();
            if (audioCtx == IntPtr.Zero)
            {
                EmitLog("WASAPI Loopback audio capture unavailable on default render device.");
                return;
            }

            string ip;
            int port;
            lock (_cfgLock)
            {
                ip = _targetIp;
                port = _audioPort;
            }

            udp = new UdpClient();
            var endpoint = new IPEndPoint(IPAddress.Parse(ip), port);

            byte[] pcmBuf = new byte[16384];
            byte[] pktBuf = new byte[NexusProtocol.AudioPacketHeaderBytes + 3840];
            uint seq = 0;

            while (!ct.IsCancellationRequested)
            {
                bool enabled;
                lock (_cfgLock) enabled = _audioEnabled;
                if (!enabled)
                {
                    Thread.Sleep(25);
                    continue;
                }

                int rc = NexusAudio_ReadPcm48kStereo(audioCtx, pcmBuf, pcmBuf.Length, out int pcmBytes, out int rate, out int ch);
                if (rc == 1 && pcmBytes > 0)
                {
                    int offset = 0;
                    while (offset < pcmBytes)
                    {
                        int chunk = Math.Min(3840, pcmBytes - offset);
                        BuildAudioHeader(pktBuf, (byte)ch, 16, (uint)rate, ++seq, (uint)chunk);
                        Buffer.BlockCopy(pcmBuf, offset, pktBuf, NexusProtocol.AudioPacketHeaderBytes, chunk);
                        udp.Send(pktBuf, NexusProtocol.AudioPacketHeaderBytes + chunk, endpoint);
                        offset += chunk;
                    }
                    lock (_cfgLock)
                    {
                        _stats = _stats with { AudioActive = true, AudioPacketsSent = seq };
                    }
                }
                else if (rc < 0)
                {
                    // Device change / reset: brief wait and recreate
                    NexusAudio_Destroy(audioCtx);
                    audioCtx = IntPtr.Zero;
                    Thread.Sleep(250);
                    audioCtx = NexusAudio_Create();
                    if (audioCtx == IntPtr.Zero) break;
                }
                else
                {
                    Thread.Sleep(5);
                }
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex)
        {
            EmitLog($"Audio streamer stopped: {ex.Message}");
        }
        finally
        {
            try { udp?.Dispose(); } catch { }
            if (audioCtx != IntPtr.Zero) NexusAudio_Destroy(audioCtx);
        }
    }

    internal static List<byte[]> FragmentVideoFrame(
        uint frameId,
        byte codec,
        byte flags,
        ushort width,
        ushort height,
        ReadOnlySpan<byte> payload)
    {
        int maxChunk = NexusProtocol.MaxVideoFragmentPayloadBytes;
        int totalFragments = Math.Max(1, (payload.Length + maxChunk - 1) / maxChunk);
        var list = new List<byte[]>(totalFragments);

        for (int i = 0; i < totalFragments; i++)
        {
            int offset = i * maxChunk;
            int chunkLen = Math.Min(maxChunk, payload.Length - offset);
            byte[] datagram = new byte[NexusProtocol.VideoFragmentHeaderBytes + chunkLen];
            WriteVideoFragmentHeader(datagram, codec, flags, frameId, (ushort)i, (ushort)totalFragments, width, height, (uint)chunkLen);
            if (chunkLen > 0)
            {
                payload.Slice(offset, chunkLen).CopyTo(datagram.AsSpan(NexusProtocol.VideoFragmentHeaderBytes));
            }
            list.Add(datagram);
        }
        return list;
    }

    internal static void WriteVideoFragmentHeader(
        Span<byte> dst,
        byte codec,
        byte flags,
        uint frameId,
        ushort fragIdx,
        ushort fragCount,
        ushort width,
        ushort height,
        uint payloadBytes)
    {
        BinaryPrimitives.WriteUInt32LittleEndian(dst.Slice(0, 4), NexusProtocol.MagicLe);
        dst[4] = NexusProtocol.PacketTypeVideoFragment;
        dst[5] = codec;
        dst[6] = flags;
        dst[7] = 0;
        BinaryPrimitives.WriteUInt32LittleEndian(dst.Slice(8, 4), frameId);
        BinaryPrimitives.WriteUInt16LittleEndian(dst.Slice(12, 2), fragIdx);
        BinaryPrimitives.WriteUInt16LittleEndian(dst.Slice(14, 2), fragCount);
        BinaryPrimitives.WriteUInt16LittleEndian(dst.Slice(16, 2), width);
        BinaryPrimitives.WriteUInt16LittleEndian(dst.Slice(18, 2), height);
        BinaryPrimitives.WriteUInt32LittleEndian(dst.Slice(20, 4), payloadBytes);
    }

    internal static void BuildAudioHeader(
        Span<byte> dst,
        byte channels,
        ushort bitsPerSample,
        uint sampleRateHz,
        uint sequence,
        uint payloadBytes)
    {
        BinaryPrimitives.WriteUInt32LittleEndian(dst.Slice(0, 4), NexusProtocol.MagicLe);
        dst[4] = NexusProtocol.PacketTypeAudioPcm;
        dst[5] = channels;
        BinaryPrimitives.WriteUInt16LittleEndian(dst.Slice(6, 2), bitsPerSample);
        BinaryPrimitives.WriteUInt32LittleEndian(dst.Slice(8, 4), sampleRateHz);
        BinaryPrimitives.WriteUInt32LittleEndian(dst.Slice(12, 4), sequence);
        BinaryPrimitives.WriteUInt32LittleEndian(dst.Slice(16, 4), payloadBytes);
    }

    private static void SendFragmentedFrame(
        UdpClient udp,
        IPEndPoint endpoint,
        byte[] scratchDatagram,
        uint frameId,
        byte codec,
        byte flags,
        ushort width,
        ushort height,
        ReadOnlySpan<byte> payload,
        bool microPaceForWifi = false)
    {
        int maxChunk = NexusProtocol.MaxVideoFragmentPayloadBytes;
        int totalFragments = Math.Max(1, (payload.Length + maxChunk - 1) / maxChunk);
        long paceStepTicks = (long)(Stopwatch.Frequency * 0.00009); // ~90 us every batch of 6 packets
        for (int i = 0; i < totalFragments; i++)
        {
            int offset = i * maxChunk;
            int chunkLen = Math.Min(maxChunk, payload.Length - offset);
            WriteVideoFragmentHeader(scratchDatagram, codec, flags, frameId, (ushort)i, (ushort)totalFragments, width, height, (uint)chunkLen);
            payload.Slice(offset, chunkLen).CopyTo(scratchDatagram.AsSpan(NexusProtocol.VideoFragmentHeaderBytes));
            udp.Send(scratchDatagram, NexusProtocol.VideoFragmentHeaderBytes + chunkLen, endpoint);

            if (microPaceForWifi && totalFragments > 10 && ((i + 1) % 6 == 0) && i + 1 < totalFragments)
            {
                long target = Stopwatch.GetTimestamp() + paceStepTicks;
                while (Stopwatch.GetTimestamp() < target) { }
            }
        }
    }

    private void UpdateStats(
        bool streaming,
        string sourceMode,
        string encoderName,
        string codecLabel,
        int width,
        int height,
        int fps,
        int bitrateMbps,
        long framesSent,
        bool audioEnabled)
    {
        MediaStreamStats snap;
        lock (_cfgLock)
        {
            _stats = _stats with
            {
                StreamingActive = streaming,
                SourceMode = sourceMode,
                ActiveEncoder = encoderName,
                CodecLabel = codecLabel,
                Width = width,
                Height = height,
                VideoFps = fps,
                BitrateMbps = bitrateMbps,
                VideoFramesSent = framesSent,
                AudioActive = audioEnabled && _stats.AudioActive
            };
            snap = _stats;
        }
        StatsUpdated?.Invoke(snap);
    }

    private static string CodecLabel(byte codecId) => codecId switch
    {
        NexusProtocol.VideoCodecHevc => "HEVC",
        NexusProtocol.VideoCodecAv1 => "AV1",
        _ => "H.264"
    };

    private void EmitLog(string msg) => LogMessage?.Invoke($"[{DateTime.Now:HH:mm:ss}] {msg}");

    public void Dispose() => StopStreaming();
}
