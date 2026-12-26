using System.IO;
using System.IO.MemoryMappedFiles;
using System.Runtime.InteropServices;

namespace NexusVR.Desktop.Services;

[StructLayout(LayoutKind.Sequential, Pack = 8)]
public struct NexusDesktopToDriverBlock
{
    public uint Magic;                      // 0
    public uint StructVersion;              // 4
    public uint WriteSeq;                   // 8
    public uint ClientConnected;            // 12
    public ulong LastTelemetryTimestampNs;  // 16
    public ulong DesktopHeartbeatTickMs;    // 24
    public uint VrSessionActive;            // 32
    public uint TrackingMode;               // 36
    public uint ControllerEmulationMode;    // 40
    public uint DisplayWidth;               // 44
    public uint DisplayHeight;              // 48
    public float RefreshRateHz;             // 52
    public float FovHorizontalDeg;          // 56
    public float IpdMeters;                 // 60
    public float ControllerSpacingMeters;   // 64
    public float QuatX;                     // 68
    public float QuatY;                     // 72
    public float QuatZ;                     // 76
    public float QuatW;                     // 80
    public float GyroX;                     // 84
    public float GyroY;                     // 88
    public float GyroZ;                     // 92
    public float PosX;                      // 96
    public float PosY;                      // 100
    public float PosZ;                      // 104
    public uint ButtonMask;                 // 108
    public float LeftStickX;                // 112
    public float LeftStickY;                // 116
    public float RightStickX;               // 120
    public float RightStickY;               // 124
    public uint CtrlGyroValid;              // 128
    public float CtrlQuatX;                 // 132
    public float CtrlQuatY;                 // 136
    public float CtrlQuatZ;                 // 140
    public float CtrlQuatW;                 // 144
    public uint ControllersEnabled;         // 148
    public uint DefaultPointerTarget;       // 152 (0 = Right Hand, 1 = Left Hand, 2 = HMD Gaze)
    public uint Reserved2;                  // 156
}

public sealed record OpenVrDriverRuntimeStatus(
    bool ShmActive,
    bool DriverLoaded,
    bool DriverAlive,
    bool HmdActivated,
    int ControllersActivated,
    uint HmdObjectId,
    uint LeftControllerId,
    uint RightControllerId,
    uint SteamVrProcessId,
    ulong FramesSubmitted,
    ulong VirtualDisplayPresents,
    ulong PendingHapticLeftUs,
    ulong PendingHapticRightUs,
    ulong SharedTextureHandle = 0ul,
    uint FrameWidth = 0u,
    uint FrameHeight = 0u,
    uint FrameDxgiFormat = 0u,
    uint PresentFrameSeq = 0u,
    ulong LastPresentFrameId = 0ul)
{
    public static readonly OpenVrDriverRuntimeStatus Offline = new(
        ShmActive: false,
        DriverLoaded: false,
        DriverAlive: false,
        HmdActivated: false,
        ControllersActivated: 0,
        HmdObjectId: 0xFFFFFFFFu,
        LeftControllerId: 0xFFFFFFFFu,
        RightControllerId: 0xFFFFFFFFu,
        SteamVrProcessId: 0u,
        FramesSubmitted: 0ul,
        VirtualDisplayPresents: 0ul,
        PendingHapticLeftUs: 0ul,
        PendingHapticRightUs: 0ul,
        SharedTextureHandle: 0ul,
        FrameWidth: 0u,
        FrameHeight: 0u,
        FrameDxgiFormat: 0u,
        PresentFrameSeq: 0u,
        LastPresentFrameId: 0ul);
}

public sealed record OpenVrBridgeConfig(
    uint TrackingMode = 0u,
    uint ControllerEmulationMode = 0u,
    float FovHorizontalDeg = 100f,
    float IpdMm = 63.5f,
    float ControllerSpacingMeters = 0.34f,
    float RefreshRateHz = 90f,
    uint DisplayWidth = 2400u,
    uint DisplayHeight = 1080u,
    bool ControllersEnabled = true,
    uint DefaultPointerTarget = 0u);

/// <summary>
/// Lock-free Shared Memory IPC bridge between NexusVR.Desktop (C#) and driver_nexusvr.dll (C++).
/// Desktop writes offsets 0..127 and C++ driver writes offsets 128..255 with independent seqlocks.
/// </summary>
public sealed class NexusOpenVrBridge : IDisposable
{
    public const string DefaultMappingName = @"Local\NexusVR_DriverState_v1";
    public const uint DesktopMagic = 0x3156584Eu; // "NXV1"
    public const uint DriverMagic = 0x3144584Eu;  // "NXD1"
    public const uint StructVersion = 1u;
    public const int DesktopBlockBytes = 160;
    public const int DriverBlockOffset = 160;
    public const int TotalShmBytes = 320;

    private readonly object _writeLock = new();
    private MemoryMappedFile? _mmf;
    private MemoryMappedViewAccessor? _accessor;
    private uint _localWriteSeq;
    private OpenVrBridgeConfig _config = new();

    public NexusOpenVrBridge(string mappingName = DefaultMappingName)
    {
        if (Marshal.SizeOf<NexusDesktopToDriverBlock>() != DesktopBlockBytes)
        {
            throw new InvalidOperationException($"Desktop SHM struct size mismatch: {Marshal.SizeOf<NexusDesktopToDriverBlock>()}");
        }

        try
        {
            _mmf = MemoryMappedFile.CreateOrOpen(mappingName, TotalShmBytes, MemoryMappedFileAccess.ReadWrite);
            _accessor = _mmf.CreateViewAccessor(0, TotalShmBytes, MemoryMappedFileAccess.ReadWrite);
            _localWriteSeq = _accessor.ReadUInt32(8) & ~1u;
        }
        catch
        {
            _mmf?.Dispose();
            _mmf = null;
            _accessor = null;
        }
    }

    public bool IsInitialized => _accessor is not null;

    public OpenVrBridgeConfig Config
    {
        get { lock (_writeLock) return _config; }
        set { lock (_writeLock) _config = value; }
    }

    public void PublishTelemetry(
        bool clientConnected,
        bool vrSessionActive,
        long telemetryTimestampNs,
        uint clientDisplayWidth,
        uint clientDisplayHeight,
        float clientRefreshHz,
        float qx, float qy, float qz, float qw,
        float gx, float gy, float gz,
        float px, float py, float pz,
        uint buttonMask,
        float stickX,
        float stickY,
        bool ctrlGyroValid = false,
        float cqx = 0f, float cqy = 0f, float cqz = 0f, float cqw = 1f,
        float rStickX = 0f,
        float rStickY = 0f)
    {
        if (_accessor is null) return;

        lock (_writeLock)
        {
            var cfg = _config;
            uint w = clientDisplayWidth >= 1280u ? clientDisplayWidth : cfg.DisplayWidth;
            uint h = clientDisplayHeight >= 720u ? clientDisplayHeight : cfg.DisplayHeight;
            float hz = clientRefreshHz >= 60f ? clientRefreshHz : cfg.RefreshRateHz;

            uint oddSeq = _localWriteSeq + 1u;
            var block = new NexusDesktopToDriverBlock
            {
                Magic = DesktopMagic,
                StructVersion = StructVersion,
                WriteSeq = oddSeq,
                ClientConnected = clientConnected ? 1u : 0u,
                LastTelemetryTimestampNs = (ulong)Math.Max(0L, telemetryTimestampNs),
                DesktopHeartbeatTickMs = unchecked((ulong)Environment.TickCount64),
                VrSessionActive = vrSessionActive ? 1u : 0u,
                TrackingMode = cfg.TrackingMode,
                ControllerEmulationMode = cfg.ControllerEmulationMode,
                DisplayWidth = w,
                DisplayHeight = h,
                RefreshRateHz = hz,
                FovHorizontalDeg = cfg.FovHorizontalDeg,
                IpdMeters = Math.Clamp(cfg.IpdMm / 1000f, 0.050f, 0.078f),
                ControllerSpacingMeters = Math.Clamp(cfg.ControllerSpacingMeters, 0.15f, 0.80f),
                QuatX = qx,
                QuatY = qy,
                QuatZ = qz,
                QuatW = qw,
                GyroX = gx,
                GyroY = gy,
                GyroZ = gz,
                PosX = px,
                PosY = py,
                PosZ = pz,
                ButtonMask = buttonMask,
                LeftStickX = stickX,
                LeftStickY = stickY,
                RightStickX = rStickX,
                RightStickY = rStickY,
                CtrlGyroValid = (cfg.ControllersEnabled && ctrlGyroValid) ? 1u : 0u,
                CtrlQuatX = cfg.ControllersEnabled ? cqx : 0f,
                CtrlQuatY = cfg.ControllersEnabled ? cqy : 0f,
                CtrlQuatZ = cfg.ControllersEnabled ? cqz : 0f,
                CtrlQuatW = cfg.ControllersEnabled ? cqw : 1f,
                ControllersEnabled = cfg.ControllersEnabled ? 1u : 0u,
                DefaultPointerTarget = cfg.DefaultPointerTarget
            };

            _accessor.Write(8, oddSeq);
            Thread.MemoryBarrier();
            _accessor.Write(0, ref block);
            Thread.MemoryBarrier();
            uint evenSeq = oddSeq + 1u;
            _accessor.Write(8, evenSeq);
            _localWriteSeq = evenSeq;
        }
    }

    public OpenVrDriverRuntimeStatus ReadDriverStatus()
    {
        if (_accessor is null) return OpenVrDriverRuntimeStatus.Offline;

        try
        {
            for (int attempt = 0; attempt < 16; attempt++)
            {
                uint seq1 = _accessor.ReadUInt32(DriverBlockOffset + 8);
                Thread.MemoryBarrier();
                if ((seq1 & 1u) != 0u)
                {
                    Thread.Yield();
                    continue;
                }

                uint magic = _accessor.ReadUInt32(DriverBlockOffset + 0);
                uint version = _accessor.ReadUInt32(DriverBlockOffset + 4);
                uint loaded = _accessor.ReadUInt32(DriverBlockOffset + 12);
                uint hmdAct = _accessor.ReadUInt32(DriverBlockOffset + 16);
                uint ctrls = _accessor.ReadUInt32(DriverBlockOffset + 20);
                uint hmdId = _accessor.ReadUInt32(DriverBlockOffset + 24);
                uint leftId = _accessor.ReadUInt32(DriverBlockOffset + 28);
                uint rightId = _accessor.ReadUInt32(DriverBlockOffset + 32);
                uint pid = _accessor.ReadUInt32(DriverBlockOffset + 36);
                ulong frames = _accessor.ReadUInt64(DriverBlockOffset + 40);
                ulong tickMs = _accessor.ReadUInt64(DriverBlockOffset + 48);
                ulong presents = _accessor.ReadUInt64(DriverBlockOffset + 56);
                ulong hapL = _accessor.ReadUInt64(DriverBlockOffset + 64);
                ulong hapR = _accessor.ReadUInt64(DriverBlockOffset + 72);
                ulong sharedHandle = _accessor.ReadUInt64(DriverBlockOffset + 80);
                uint frmW = _accessor.ReadUInt32(DriverBlockOffset + 88);
                uint frmH = _accessor.ReadUInt32(DriverBlockOffset + 92);
                uint frmFmt = _accessor.ReadUInt32(DriverBlockOffset + 96);
                uint frmSeq = _accessor.ReadUInt32(DriverBlockOffset + 100);
                ulong lastFid = _accessor.ReadUInt64(DriverBlockOffset + 104);

                Thread.MemoryBarrier();
                uint seq2 = _accessor.ReadUInt32(DriverBlockOffset + 8);
                if (seq1 != seq2) continue;

                if (magic != DriverMagic || version != StructVersion)
                {
                    return OpenVrDriverRuntimeStatus.Offline with { ShmActive = true };
                }

                ulong nowMs = unchecked((ulong)Environment.TickCount64);
                bool alive = loaded != 0u && tickMs > 0ul && nowMs >= tickMs && (nowMs - tickMs) < 5000ul;
                return new OpenVrDriverRuntimeStatus(
                    ShmActive: true,
                    DriverLoaded: loaded != 0u,
                    DriverAlive: alive,
                    HmdActivated: hmdAct != 0u,
                    ControllersActivated: (int)ctrls,
                    HmdObjectId: hmdId,
                    LeftControllerId: leftId,
                    RightControllerId: rightId,
                    SteamVrProcessId: pid,
                    FramesSubmitted: frames,
                    VirtualDisplayPresents: presents,
                    PendingHapticLeftUs: hapL,
                    PendingHapticRightUs: hapR,
                    SharedTextureHandle: sharedHandle,
                    FrameWidth: frmW,
                    FrameHeight: frmH,
                    FrameDxgiFormat: frmFmt,
                    PresentFrameSeq: frmSeq,
                    LastPresentFrameId: lastFid);
            }
        }
        catch
        {
            // Ignore transient view access exceptions during teardown
        }
        return OpenVrDriverRuntimeStatus.Offline;
    }

    public void Dispose()
    {
        lock (_writeLock)
        {
            _accessor?.Dispose();
            _accessor = null;
            _mmf?.Dispose();
            _mmf = null;
        }
    }
}
