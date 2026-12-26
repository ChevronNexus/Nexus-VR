using System.Buffers.Binary;
using System.Diagnostics;
using System.Runtime.InteropServices;
using NexusVR.Desktop.Protocol;

namespace NexusVR.Desktop.Services;

public sealed record DesktopGamepadSnapshot(
    bool Connected,
    string DeviceName,
    string TransportMode,
    bool GyroSupported,
    bool GyroActive,
    int GyroRateHz,
    uint ButtonMask,
    float LeftStickX,
    float LeftStickY,
    float RightStickX,
    float RightStickY,
    float QuatX,
    float QuatY,
    float QuatZ,
    float QuatW,
    float YawDeg,
    float PitchDeg,
    float RollDeg,
    bool IsCalibratingGyro = false,
    float CalibrationProgress = 1f,
    bool GyroCalibrated = false)
{
    public static readonly DesktopGamepadSnapshot Disconnected = new(
        Connected: false,
        DeviceName: "No PC Gamepad Detected",
        TransportMode: "Scanning XInput & Switch Pro HID",
        GyroSupported: false,
        GyroActive: false,
        GyroRateHz: 0,
        ButtonMask: 0u,
        LeftStickX: 0f,
        LeftStickY: 0f,
        RightStickX: 0f,
        RightStickY: 0f,
        QuatX: 0f,
        QuatY: 0f,
        QuatZ: 0f,
        QuatW: 1f,
        YawDeg: 0f,
        PitchDeg: 0f,
        RollDeg: 0f,
        IsCalibratingGyro: false,
        CalibrationProgress: 0f,
        GyroCalibrated: false);
}

public static class DesktopGamepadKeyMapper
{
    public const uint RecenterSentinelBit = 1u << 30;

    public static readonly (string Key, string Label, uint Bit)[] SourceInputs =
    {
        ("A", "Button A (Bottom)", NexusProtocol.BtnA),
        ("B", "Button B (Right)", NexusProtocol.BtnB),
        ("X", "Button X (Left)", NexusProtocol.BtnX),
        ("Y", "Button Y (Top)", NexusProtocol.BtnY),
        ("RT", "Right Shoulder / ZR (Trigger)", NexusProtocol.BtnTrigger),
        ("LT", "Left Shoulder / ZL (Grip)", NexusProtocol.BtnGrip),
        ("Menu", "Start / + / Menu", NexusProtocol.BtnMenu),
        ("L3", "Left Stick Click (L3)", NexusProtocol.BtnThumbL),
        ("R3", "Right Stick Click (R3)", NexusProtocol.BtnThumbR),
    };

    public static readonly (string Label, uint Bit)[] TargetActions =
    {
        ("VR Trigger", NexusProtocol.BtnTrigger),
        ("VR Grip", NexusProtocol.BtnGrip),
        ("VR Button A", NexusProtocol.BtnA),
        ("VR Button B", NexusProtocol.BtnB),
        ("VR Button X", NexusProtocol.BtnX),
        ("VR Button Y", NexusProtocol.BtnY),
        ("VR Menu / System", NexusProtocol.BtnMenu),
        ("VR Thumbstick L3", NexusProtocol.BtnThumbL),
        ("VR Thumbstick R3", NexusProtocol.BtnThumbR),
        ("Recenter VR + Gyro", RecenterSentinelBit),
        ("Unmapped (None)", 0u),
    };

    public static string FormatShortTag(uint bit) => bit switch
    {
        NexusProtocol.BtnTrigger => "TRG",
        NexusProtocol.BtnGrip => "GRP",
        NexusProtocol.BtnA => "VR A",
        NexusProtocol.BtnB => "VR B",
        NexusProtocol.BtnX => "VR X",
        NexusProtocol.BtnY => "VR Y",
        NexusProtocol.BtnMenu => "MENU",
        NexusProtocol.BtnThumbL => "L3",
        NexusProtocol.BtnThumbR => "R3",
        RecenterSentinelBit => "RECENTER",
        0u => "OFF",
        _ => "CUSTOM"
    };

    public static Dictionary<uint, uint> CreatePreset(string presetName)
    {
        var map = new Dictionary<uint, uint>();
        foreach (var src in SourceInputs) map[src.Bit] = src.Bit;

        switch (presetName)
        {
            case "swap_trigger_grip":
                map[NexusProtocol.BtnTrigger] = NexusProtocol.BtnGrip;
                map[NexusProtocol.BtnGrip] = NexusProtocol.BtnTrigger;
                break;
            case "swap_ab_xy":
                map[NexusProtocol.BtnA] = NexusProtocol.BtnX;
                map[NexusProtocol.BtnB] = NexusProtocol.BtnY;
                map[NexusProtocol.BtnX] = NexusProtocol.BtnA;
                map[NexusProtocol.BtnY] = NexusProtocol.BtnB;
                break;
            case "one_hand_right":
                map[NexusProtocol.BtnTrigger] = NexusProtocol.BtnTrigger;
                map[NexusProtocol.BtnGrip] = NexusProtocol.BtnGrip;
                map[NexusProtocol.BtnY] = RecenterSentinelBit;
                break;
        }
        return map;
    }

    public static uint Apply(uint rawMask, IReadOnlyDictionary<uint, uint> mapping, out bool recenterPressed)
    {
        recenterPressed = false;
        if (rawMask == 0u) return 0u;
        uint mapped = 0u;
        foreach (var src in SourceInputs)
        {
            if ((rawMask & src.Bit) == 0u) continue;
            uint target = mapping.TryGetValue(src.Bit, out uint t) ? t : src.Bit;
            if (target == RecenterSentinelBit)
            {
                recenterPressed = true;
            }
            else if (target != 0u)
            {
                mapped |= target;
            }
        }
        // Pass through D-Pad bits directly
        uint dpadBits = NexusProtocol.BtnDpadUp | NexusProtocol.BtnDpadDown | NexusProtocol.BtnDpadLeft | NexusProtocol.BtnDpadRight;
        mapped |= (rawMask & dpadBits);
        return mapped;
    }
}

/// <summary>
/// 6-axis complementary IMU integrator for Windows desktop controllers (Switch Pro / Blitz Tri-Mode).
/// Converts controller frame (+X right, +Y forward, +Z up) into OpenVR frame (+X right, +Y up, -Z forward).
/// </summary>
public sealed class DesktopImuIntegrator
{
    private readonly object _lock = new();
    private float _rawX, _rawY, _rawZ, _rawW = 1f;
    private float _refInvX, _refInvY, _refInvZ, _refInvW = 1f;
    private float _biasX, _biasY, _biasZ;
    private double _calSumX, _calSumY, _calSumZ;
    private int _calTarget = 45;
    private int _calCount;
    private bool _biasCalibrated;
    private bool _autoRecentered;

    public bool IsCalibrating { get { lock (_lock) return !_biasCalibrated; } }
    public bool BiasCalibrated { get { lock (_lock) return _biasCalibrated; } }
    public float CalibrationProgress
    {
        get { lock (_lock) return _biasCalibrated ? 1f : Math.Clamp(_calCount / (float)Math.Max(1, _calTarget), 0f, 1f); }
    }

    public void StartCalibration(int targetSamples = 75)
    {
        lock (_lock)
        {
            _calTarget = Math.Max(20, targetSamples);
            _calSumX = 0;
            _calSumY = 0;
            _calSumZ = 0;
            _calCount = 0;
            _biasCalibrated = false;
            _autoRecentered = false;
        }
    }

    public (float qx, float qy, float qz, float qw) UpdateSample(
        float gxRad, float gyRad, float gzRad,
        float axMs2, float ayMs2, float azMs2,
        float dtSec)
    {
        lock (_lock)
        {
            // Capture stationary gyro bias over _calTarget samples
            if (!_biasCalibrated)
            {
                float mag = MathF.Sqrt(gxRad * gxRad + gyRad * gyRad + gzRad * gzRad);
                if (mag < 0.35f)
                {
                    _calSumX += gxRad;
                    _calSumY += gyRad;
                    _calSumZ += gzRad;
                    _calCount++;
                    if (_calCount >= _calTarget)
                    {
                        _biasX = (float)(_calSumX / _calCount);
                        _biasY = (float)(_calSumY / _calCount);
                        _biasZ = (float)(_calSumZ / _calCount);
                        _biasCalibrated = true;
                    }
                }
            }

            float cgx = gxRad - _biasX;
            float cgy = gyRad - _biasY;
            float cgz = gzRad - _biasZ;

            if (dtSec > 0f && dtSec < 0.1f)
            {
                // Controller (+X right, +Y forward, +Z up) -> OpenVR (+X right, +Y up, -Z forward)
                float vx = cgx;
                float vy = cgz;
                float vz = -cgy;

                float halfDt = 0.5f * dtSec;
                float nx = _rawX + halfDt * (_rawW * vx + _rawY * vz - _rawZ * vy);
                float ny = _rawY + halfDt * (_rawW * vy - _rawX * vz + _rawZ * vx);
                float nz = _rawZ + halfDt * (_rawW * vz + _rawX * vy - _rawY * vx);
                float nw = _rawW + halfDt * (-_rawX * vx - _rawY * vy - _rawZ * vz);

                float norm = MathF.Sqrt(nx * nx + ny * ny + nz * nz + nw * nw);
                if (norm < 1e-6f) norm = 1f;
                nx /= norm; ny /= norm; nz /= norm; nw /= norm;

                // Gravity complementary tilt stabilization when accel is near 1g
                float avx = axMs2;
                float avy = azMs2;
                float avz = -ayMs2;
                float aMag = MathF.Sqrt(avx * avx + avy * avy + avz * avz);
                if (aMag is >= 7.5f and <= 12.2f)
                {
                    float ux = avx / aMag;
                    float uy = avy / aMag;
                    float uz = avz / aMag;

                    float wx = 2f * (nx * nz + nw * ny) * uz + (1f - 2f * (ny * ny + nz * nz)) * ux + 2f * (nx * ny - nw * nz) * uy;
                    float wy = 2f * (ny * nz - nw * nx) * uz + 2f * (nx * ny + nw * nz) * ux + (1f - 2f * (nx * nx + nz * nz)) * uy;
                    float wz = (1f - 2f * (nx * nx + ny * ny)) * uz + 2f * (nx * nz - nw * ny) * ux + 2f * (ny * nz + nw * nx) * uy;

                    float angle = MathF.Acos(Math.Clamp(wy, -1f, 1f));
                    if (angle > 0.005f)
                    {
                        float cx = -wz;
                        float cz = wx;
                        float cLen = MathF.Sqrt(cx * cx + cz * cz);
                        if (cLen > 1e-5f)
                        {
                            float halfCorr = 0.02f * angle * 0.5f;
                            float s = MathF.Sin(halfCorr) / cLen;
                            float c = MathF.Cos(halfCorr);
                            (nx, ny, nz, nw) = MultiplyNormalized(cx * s, 0f, cz * s, c, nx, ny, nz, nw);
                        }
                    }
                }

                _rawX = nx; _rawY = ny; _rawZ = nz; _rawW = nw;
            }

            if (!_autoRecentered && _biasCalibrated)
            {
                _autoRecentered = true;
                SetReferenceLocked();
            }

            return MultiplyNormalized(_refInvX, _refInvY, _refInvZ, _refInvW, _rawX, _rawY, _rawZ, _rawW);
        }
    }

    public void Recenter()
    {
        lock (_lock)
        {
            _autoRecentered = true;
            SetReferenceLocked();
        }
    }

    public void Reset()
    {
        lock (_lock)
        {
            _rawX = 0f; _rawY = 0f; _rawZ = 0f; _rawW = 1f;
            _refInvX = 0f; _refInvY = 0f; _refInvZ = 0f; _refInvW = 1f;
            _biasX = 0f; _biasY = 0f; _biasZ = 0f;
            _calSumX = 0; _calSumY = 0; _calSumZ = 0;
            _calCount = 0;
            _biasCalibrated = false;
            _autoRecentered = false;
        }
    }

    private void SetReferenceLocked()
    {
        float n = MathF.Sqrt(_rawX * _rawX + _rawY * _rawY + _rawZ * _rawZ + _rawW * _rawW);
        if (n < 1e-6f) n = 1f;
        _refInvX = -_rawX / n;
        _refInvY = -_rawY / n;
        _refInvZ = -_rawZ / n;
        _refInvW = _rawW / n;
    }

    public static (float x, float y, float z, float w) MultiplyNormalized(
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

    public static (float yaw, float pitch, float roll) ExtractEulerDeg(float x, float y, float z, float w)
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
}

public readonly record struct SwitchProSample(
    float AccelX, float AccelY, float AccelZ,
    float GyroX, float GyroY, float GyroZ);

public readonly record struct SwitchProParsedReport(
    byte ReportId,
    uint ButtonMask,
    float LeftStickX,
    float LeftStickY,
    float RightStickX,
    float RightStickY,
    SwitchProSample[] ImuSamples);

/// <summary>
/// Pure parser for Nintendo Switch Pro / Cosmic Byte Blitz (Y+HOME) HID reports (0x30 Full IMU & 0x3F Basic).
/// </summary>
public static class SwitchProReportParser
{
    public const ushort NintendoVendorId = 0x057E;
    public const ushort SwitchProProductId = 0x2009;
    public const float AccelScaleMs2PerLsb = 9.80665f / 4096.0f;
    public const float GyroScaleRadPerLsb = 0.070f * (MathF.PI / 180.0f);

    public static bool TryParseReport(
        ReadOnlySpan<byte> report,
        int leftCenterX,
        int leftCenterY,
        int rightCenterX,
        int rightCenterY,
        out SwitchProParsedReport parsed,
        out int rawLx,
        out int rawLy,
        out int rawRx,
        out int rawRy)
    {
        parsed = default;
        rawLx = leftCenterX;
        rawLy = leftCenterY;
        rawRx = rightCenterX;
        rawRy = rightCenterY;

        if (report.Length < 12) return false;
        byte id = report[0];

        if (id == 0x30 || id == 0x21)
        {
            uint mask = MapFullButtons(report[3], report[4], report[5]);
            rawLx = report[6] | ((report[7] & 0x0F) << 8);
            rawLy = (report[7] >> 4) | (report[8] << 4);
            rawRx = report[9] | ((report[10] & 0x0F) << 8);
            rawRy = (report[10] >> 4) | (report[11] << 4);

            float lx = Normalize12BitStick(rawLx, leftCenterX);
            float ly = Normalize12BitStick(rawLy, leftCenterY);
            float rx = Normalize12BitStick(rawRx, rightCenterX);
            float ry = Normalize12BitStick(rawRy, rightCenterY);

            SwitchProSample[] imu = Array.Empty<SwitchProSample>();
            if (id == 0x30 && report.Length >= 49)
            {
                imu = new SwitchProSample[3];
                for (int s = 0; s < 3; s++)
                {
                    int off = 13 + s * 12;
                    short ax = BinaryPrimitives.ReadInt16LittleEndian(report.Slice(off + 0, 2));
                    short ay = BinaryPrimitives.ReadInt16LittleEndian(report.Slice(off + 2, 2));
                    short az = BinaryPrimitives.ReadInt16LittleEndian(report.Slice(off + 4, 2));
                    short gx = BinaryPrimitives.ReadInt16LittleEndian(report.Slice(off + 6, 2));
                    short gy = BinaryPrimitives.ReadInt16LittleEndian(report.Slice(off + 8, 2));
                    short gz = BinaryPrimitives.ReadInt16LittleEndian(report.Slice(off + 10, 2));

                    imu[s] = new SwitchProSample(
                        ax * AccelScaleMs2PerLsb,
                        ay * AccelScaleMs2PerLsb,
                        az * AccelScaleMs2PerLsb,
                        gx * GyroScaleRadPerLsb,
                        gy * GyroScaleRadPerLsb,
                        gz * GyroScaleRadPerLsb);
                }
            }

            parsed = new SwitchProParsedReport(id, mask, lx, ly, rx, ry, imu);
            return true;
        }

        if (id == 0x3F && report.Length >= 12)
        {
            // Basic HID report (prior to 0x30 IMU mode activation)
            ushort b = BinaryPrimitives.ReadUInt16LittleEndian(report.Slice(1, 2));
            uint mask = 0u;
            if ((b & 0x0001) != 0) mask |= NexusProtocol.BtnA;       // Bottom
            if ((b & 0x0002) != 0) mask |= NexusProtocol.BtnB;       // Right
            if ((b & 0x0004) != 0) mask |= NexusProtocol.BtnX;       // Left
            if ((b & 0x0008) != 0) mask |= NexusProtocol.BtnY;       // Top
            if ((b & 0x0010) != 0 || (b & 0x0040) != 0) mask |= NexusProtocol.BtnGrip;    // L / ZL
            if ((b & 0x0020) != 0 || (b & 0x0080) != 0) mask |= NexusProtocol.BtnTrigger; // R / ZR
            if ((b & 0x0100) != 0 || (b & 0x0200) != 0 || (b & 0x1000) != 0) mask |= NexusProtocol.BtnMenu;
            if ((b & 0x0400) != 0) mask |= NexusProtocol.BtnThumbL;
            if ((b & 0x0800) != 0) mask |= NexusProtocol.BtnThumbR;

            byte hat = report[3];
            mask |= MapHatDpad(hat);

            float lx = Normalize16BitStick(BinaryPrimitives.ReadUInt16LittleEndian(report.Slice(4, 2)));
            float ly = -Normalize16BitStick(BinaryPrimitives.ReadUInt16LittleEndian(report.Slice(6, 2)));
            float rx = Normalize16BitStick(BinaryPrimitives.ReadUInt16LittleEndian(report.Slice(8, 2)));
            float ry = -Normalize16BitStick(BinaryPrimitives.ReadUInt16LittleEndian(report.Slice(10, 2)));

            parsed = new SwitchProParsedReport(id, mask, lx, ly, rx, ry, Array.Empty<SwitchProSample>());
            return true;
        }

        return false;
    }

    private static uint MapFullButtons(byte b3, byte b4, byte b5)
    {
        uint mask = 0u;
        // Map physical Xbox/Cosmic Byte button positions (Bottom=A, Right=B, Left=X, Top=Y)
        if ((b3 & 0x04) != 0) mask |= NexusProtocol.BtnA; // Switch B (bottom)
        if ((b3 & 0x08) != 0) mask |= NexusProtocol.BtnB; // Switch A (right)
        if ((b3 & 0x01) != 0) mask |= NexusProtocol.BtnX; // Switch Y (left)
        if ((b3 & 0x02) != 0) mask |= NexusProtocol.BtnY; // Switch X (top)

        if ((b3 & 0x80) != 0) mask |= NexusProtocol.BtnTrigger; // ZR
        if ((b3 & 0x40) != 0 || (b5 & 0x40) != 0 || (b5 & 0x80) != 0) mask |= NexusProtocol.BtnGrip; // R / L / ZL

        if ((b4 & 0x01) != 0 || (b4 & 0x02) != 0 || (b4 & 0x10) != 0) mask |= NexusProtocol.BtnMenu; // - / + / Home
        if ((b4 & 0x08) != 0) mask |= NexusProtocol.BtnThumbL;
        if ((b4 & 0x04) != 0) mask |= NexusProtocol.BtnThumbR;

        if ((b5 & 0x02) != 0) mask |= NexusProtocol.BtnDpadUp;
        if ((b5 & 0x01) != 0) mask |= NexusProtocol.BtnDpadDown;
        if ((b5 & 0x08) != 0) mask |= NexusProtocol.BtnDpadLeft;
        if ((b5 & 0x04) != 0) mask |= NexusProtocol.BtnDpadRight;
        return mask;
    }

    private static uint MapHatDpad(byte hat) => hat switch
    {
        0 => NexusProtocol.BtnDpadUp,
        1 => NexusProtocol.BtnDpadUp | NexusProtocol.BtnDpadRight,
        2 => NexusProtocol.BtnDpadRight,
        3 => NexusProtocol.BtnDpadDown | NexusProtocol.BtnDpadRight,
        4 => NexusProtocol.BtnDpadDown,
        5 => NexusProtocol.BtnDpadDown | NexusProtocol.BtnDpadLeft,
        6 => NexusProtocol.BtnDpadLeft,
        7 => NexusProtocol.BtnDpadUp | NexusProtocol.BtnDpadLeft,
        _ => 0u
    };

    private static float Normalize12BitStick(int raw, int center)
    {
        float v = (raw - center) / 1450f;
        return MathF.Abs(v) < 0.08f ? 0f : Math.Clamp(v, -1f, 1f);
    }

    private static float Normalize16BitStick(ushort raw)
    {
        float v = (raw - 32768f) / 32767f;
        return MathF.Abs(v) < 0.08f ? 0f : Math.Clamp(v, -1f, 1f);
    }
}

/// <summary>
/// Polls Windows PC-connected gamepads directly:
/// 1. Nintendo Switch Pro / Cosmic Byte Blitz (Y+HOME BT or USB Switch mode) via Win32 HID Report 0x30 (buttons + sticks + 180Hz IMU).
/// 2. Standard PC XInput controllers (2.4 GHz dongle / USB-C / BT X-Input) via xinput1_4.dll.
/// </summary>
public sealed class DesktopGamepadService : IDisposable
{
    private readonly object _lock = new();
    private readonly DesktopImuIntegrator _imu = new();
    private readonly Dictionary<uint, uint> _keyMap = DesktopGamepadKeyMapper.CreatePreset("standard");
    private CancellationTokenSource? _cts;
    private DesktopGamepadSnapshot _current = DesktopGamepadSnapshot.Disconnected;
    private long _lastUiEventMs;
    private bool _prevRecenterMappedDown;

    public event Action<DesktopGamepadSnapshot>? SnapshotUpdated;
    public event Action? RecenterRequested;

    public DesktopGamepadSnapshot Current
    {
        get { lock (_lock) return _current; }
    }

    public IReadOnlyDictionary<uint, uint> CurrentKeyMapping
    {
        get { lock (_lock) return new Dictionary<uint, uint>(_keyMap); }
    }

    public void Start()
    {
        if (_cts != null) return;
        _cts = new CancellationTokenSource();
        var ct = _cts.Token;
        _ = Task.Run(() => RunServiceLoopAsync(ct), ct);
    }

    public void Stop()
    {
        _cts?.Cancel();
        _cts?.Dispose();
        _cts = null;
        _imu.Reset();
        UpdateSnapshot(DesktopGamepadSnapshot.Disconnected, forceNotify: true);
    }

    public void RecenterGyro()
    {
        _imu.Recenter();
    }

    public void CalibrateGyro()
    {
        _imu.StartCalibration(75);
    }

    public void ApplyKeyMappingPreset(string presetName)
    {
        var preset = DesktopGamepadKeyMapper.CreatePreset(presetName);
        lock (_lock)
        {
            _keyMap.Clear();
            foreach (var kv in preset) _keyMap[kv.Key] = kv.Value;
        }
    }

    public void SetKeyMapping(uint sourceBit, uint targetBit)
    {
        lock (_lock)
        {
            _keyMap[sourceBit] = targetBit;
        }
    }

    private uint MapButtons(uint rawMask)
    {
        bool recenterDown;
        uint mapped;
        lock (_lock)
        {
            mapped = DesktopGamepadKeyMapper.Apply(rawMask, _keyMap, out recenterDown);
        }
        if (recenterDown && !_prevRecenterMappedDown)
        {
            RecenterRequested?.Invoke();
        }
        _prevRecenterMappedDown = recenterDown;
        return mapped;
    }

    private async Task RunServiceLoopAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            // Priority 1: Check for Switch Pro / Cosmic Byte Blitz in Gyro HID mode (0x057E:0x2009)
            string? switchPath = FindSwitchProHidPath(out ushort inLen, out ushort outLen, out bool isBluetooth);
            if (!string.IsNullOrEmpty(switchPath))
            {
                await Task.Run(() => RunSwitchProHidBlocking(switchPath, inLen, outLen, isBluetooth, ct), ct)
                    .ConfigureAwait(false);
                _imu.Reset();
                UpdateSnapshot(DesktopGamepadSnapshot.Disconnected, forceNotify: true);
                continue;
            }

            // Priority 2: Poll XInput slots 0..3 (2.4 GHz Dongle / Wired / BT X-Input)
            if (TryPollAnyXInput(out var xSnap))
            {
                UpdateSnapshot(xSnap with { ButtonMask = MapButtons(xSnap.ButtonMask) }, forceNotify: false);
                await Task.Delay(8, ct).ConfigureAwait(false);
                continue;
            }

            UpdateSnapshot(DesktopGamepadSnapshot.Disconnected, forceNotify: false);
            await Task.Delay(750, ct).ConfigureAwait(false);
        }
    }

    private void RunSwitchProHidBlocking(
        string devicePath,
        ushort inLen,
        ushort outLen,
        bool isBluetooth,
        CancellationToken ct)
    {
        IntPtr handle = CreateFileW(
            devicePath,
            GenericRead | GenericWrite,
            FileShareRead | FileShareWrite,
            IntPtr.Zero,
            OpenExisting,
            0,
            IntPtr.Zero);

        if (handle == InvalidHandle)
        {
            // Retry read-only if another exclusive service holds write handle
            handle = CreateFileW(
                devicePath,
                GenericRead,
                FileShareRead | FileShareWrite,
                IntPtr.Zero,
                OpenExisting,
                0,
                IntPtr.Zero);
            if (handle == InvalidHandle) return;
        }

        try
        {
            byte pktCounter = 0;
            int outSize = Math.Max(49, (int)outLen);

            if (!isBluetooth)
            {
                SendUsbHandshake(handle, outSize, 0x02);
                Thread.Sleep(40);
                SendUsbHandshake(handle, outSize, 0x04);
                Thread.Sleep(40);
            }

            // Enable 0x30 Full Report mode + IMU + Player 1 solid LED
            SendSubcommand(handle, outSize, ref pktCounter, 0x03, 0x30);
            Thread.Sleep(35);
            SendSubcommand(handle, outSize, ref pktCounter, 0x40, 0x01);
            Thread.Sleep(35);
            SendSubcommand(handle, outSize, ref pktCounter, 0x30, 0x01);

            byte[] readBuf = new byte[Math.Max(64, (int)inLen)];
            bool stickCentered = false;
            int lxC = 2048, lyC = 2048, rxC = 2048, ryC = 2048;

            var rateSw = Stopwatch.StartNew();
            int imuSamplesInWindow = 0;
            int measuredGyroHz = 0;
            long lastSubcmdReenableMs = 0;

            using var reg = ct.Register(() => CancelIoEx(handle, IntPtr.Zero));

            while (!ct.IsCancellationRequested)
            {
                if (!ReadFile(handle, readBuf, (uint)readBuf.Length, out uint bytesRead, IntPtr.Zero))
                {
                    break;
                }
                if (bytesRead < 12) continue;

                var span = readBuf.AsSpan(0, (int)bytesRead);

                // If controller reverted to 0x3F basic mode, re-enable 0x30 IMU mode cleanly
                if (span[0] == 0x3F && rateSw.ElapsedMilliseconds - lastSubcmdReenableMs > 1500)
                {
                    lastSubcmdReenableMs = rateSw.ElapsedMilliseconds;
                    SendSubcommand(handle, outSize, ref pktCounter, 0x03, 0x30);
                    SendSubcommand(handle, outSize, ref pktCounter, 0x40, 0x01);
                }

                if (!SwitchProReportParser.TryParseReport(
                    span, lxC, lyC, rxC, ryC,
                    out var parsed, out int rLx, out int rLy, out int rRx, out int rRy))
                {
                    continue;
                }

                if (!stickCentered && parsed.ReportId == 0x30)
                {
                    lxC = rLx; lyC = rLy; rxC = rRx; ryC = rRy;
                    stickCentered = true;
                }

                float qx = _current.QuatX, qy = _current.QuatY, qz = _current.QuatZ, qw = _current.QuatW;
                bool gyroActive = parsed.ImuSamples.Length > 0;
                if (gyroActive)
                {
                    const float dtPerSubSample = 0.005f; // ~200 Hz (3 samples per ~15ms HID frame)
                    for (int s = 0; s < parsed.ImuSamples.Length; s++)
                    {
                        var smp = parsed.ImuSamples[s];
                        (qx, qy, qz, qw) = _imu.UpdateSample(
                            smp.GyroX, smp.GyroY, smp.GyroZ,
                            smp.AccelX, smp.AccelY, smp.AccelZ,
                            dtPerSubSample);
                        imuSamplesInWindow++;
                    }
                }

                if (rateSw.ElapsedMilliseconds >= 1000)
                {
                    measuredGyroHz = (int)Math.Round(imuSamplesInWindow * 1000.0 / Math.Max(1, rateSw.ElapsedMilliseconds));
                    imuSamplesInWindow = 0;
                    rateSw.Restart();
                }

                var (yaw, pitch, roll) = DesktopImuIntegrator.ExtractEulerDeg(qx, qy, qz, qw);
                string transport = isBluetooth ? "Switch Pro BT HID (0x30 IMU)" : "Switch Pro USB HID (0x30 IMU)";

                UpdateSnapshot(new DesktopGamepadSnapshot(
                    Connected: true,
                    DeviceName: "Cosmic Byte / Pro Controller",
                    TransportMode: gyroActive ? transport : "Switch Pro HID (Basic 0x3F)",
                    GyroSupported: true,
                    GyroActive: gyroActive,
                    GyroRateHz: measuredGyroHz,
                    ButtonMask: MapButtons(parsed.ButtonMask),
                    LeftStickX: parsed.LeftStickX,
                    LeftStickY: parsed.LeftStickY,
                    RightStickX: parsed.RightStickX,
                    RightStickY: parsed.RightStickY,
                    QuatX: qx, QuatY: qy, QuatZ: qz, QuatW: qw,
                    YawDeg: yaw, PitchDeg: pitch, RollDeg: roll,
                    IsCalibratingGyro: gyroActive && _imu.IsCalibrating,
                    CalibrationProgress: _imu.CalibrationProgress,
                    GyroCalibrated: _imu.BiasCalibrated), forceNotify: false);
            }
        }
        catch (OperationCanceledException) { }
        catch
        {
            // Device disconnected; outer loop falls back cleanly
        }
        finally
        {
            CloseHandle(handle);
        }
    }

    private void UpdateSnapshot(DesktopGamepadSnapshot next, bool forceNotify)
    {
        lock (_lock)
        {
            _current = next;
        }
        long nowMs = Environment.TickCount64;
        if (forceNotify || nowMs - _lastUiEventMs >= 33)
        {
            _lastUiEventMs = nowMs;
            SnapshotUpdated?.Invoke(next);
        }
    }

    private static bool TryPollAnyXInput(out DesktopGamepadSnapshot snap)
    {
        snap = DesktopGamepadSnapshot.Disconnected;
        for (uint slot = 0; slot < 4; slot++)
        {
            if (XInputGetState(slot, out var state) != 0) continue;
            var gp = state.Gamepad;
            uint mask = 0u;
            if ((gp.wButtons & 0x1000) != 0) mask |= NexusProtocol.BtnA;
            if ((gp.wButtons & 0x2000) != 0) mask |= NexusProtocol.BtnB;
            if ((gp.wButtons & 0x4000) != 0) mask |= NexusProtocol.BtnX;
            if ((gp.wButtons & 0x8000) != 0) mask |= NexusProtocol.BtnY;
            if ((gp.wButtons & 0x0001) != 0) mask |= NexusProtocol.BtnDpadUp;
            if ((gp.wButtons & 0x0002) != 0) mask |= NexusProtocol.BtnDpadDown;
            if ((gp.wButtons & 0x0004) != 0) mask |= NexusProtocol.BtnDpadLeft;
            if ((gp.wButtons & 0x0008) != 0) mask |= NexusProtocol.BtnDpadRight;
            if ((gp.wButtons & 0x0010) != 0 || (gp.wButtons & 0x0020) != 0) mask |= NexusProtocol.BtnMenu;
            if ((gp.wButtons & 0x0040) != 0) mask |= NexusProtocol.BtnThumbL;
            if ((gp.wButtons & 0x0080) != 0) mask |= NexusProtocol.BtnThumbR;
            if ((gp.wButtons & 0x0100) != 0 || gp.bLeftTrigger > 90) mask |= NexusProtocol.BtnGrip;
            if ((gp.wButtons & 0x0200) != 0 || gp.bRightTrigger > 90) mask |= NexusProtocol.BtnTrigger;

            snap = new DesktopGamepadSnapshot(
                Connected: true,
                DeviceName: $"PC XInput Gamepad (Slot #{slot + 1})",
                TransportMode: "XInput (2.4 GHz Dongle / USB — No Gyro in XInput)",
                GyroSupported: false,
                GyroActive: false,
                GyroRateHz: 0,
                ButtonMask: mask,
                LeftStickX: NormXInputStick(gp.sThumbLX),
                LeftStickY: NormXInputStick(gp.sThumbLY),
                RightStickX: NormXInputStick(gp.sThumbRX),
                RightStickY: NormXInputStick(gp.sThumbRY),
                QuatX: 0f, QuatY: 0f, QuatZ: 0f, QuatW: 1f,
                YawDeg: 0f, PitchDeg: 0f, RollDeg: 0f);
            return true;
        }
        return false;
    }

    private static float NormXInputStick(short raw)
    {
        float v = raw / 32767f;
        return MathF.Abs(v) < 0.10f ? 0f : Math.Clamp(v, -1f, 1f);
    }

    private static void SendUsbHandshake(IntPtr handle, int bufLen, byte cmd)
    {
        byte[] buf = new byte[Math.Max(64, bufLen)];
        buf[0] = 0x80;
        buf[1] = cmd;
        WriteFile(handle, buf, (uint)buf.Length, out _, IntPtr.Zero);
    }

    private static void SendSubcommand(IntPtr handle, int bufLen, ref byte pktCounter, byte subcmd, byte arg)
    {
        byte[] buf = new byte[bufLen];
        buf[0] = 0x01;
        buf[1] = (byte)(pktCounter++ & 0x0F);
        // Neutral rumble bytes
        buf[2] = 0x00; buf[3] = 0x01; buf[4] = 0x40; buf[5] = 0x40;
        buf[6] = 0x00; buf[7] = 0x01; buf[8] = 0x40; buf[9] = 0x40;
        buf[10] = subcmd;
        buf[11] = arg;
        WriteFile(handle, buf, (uint)buf.Length, out _, IntPtr.Zero);
    }

    private static string? FindSwitchProHidPath(out ushort inLen, out ushort outLen, out bool isBluetooth)
    {
        inLen = 49;
        outLen = 49;
        isBluetooth = true;

        HidD_GetHidGuid(out var hidGuid);
        IntPtr devInfo = SetupDiGetClassDevs(ref hidGuid, IntPtr.Zero, IntPtr.Zero, DigcfPresent | DigcfDeviceInterface);
        if (devInfo == InvalidHandle) return null;

        try
        {
            var did = new SP_DEVICE_INTERFACE_DATA { cbSize = Marshal.SizeOf<SP_DEVICE_INTERFACE_DATA>() };
            for (uint i = 0; SetupDiEnumDeviceInterfaces(devInfo, IntPtr.Zero, ref hidGuid, i, ref did); i++)
            {
                SetupDiGetDeviceInterfaceDetail(devInfo, ref did, IntPtr.Zero, 0, out int reqSize, IntPtr.Zero);
                if (reqSize <= 8) continue;

                IntPtr detailBuf = Marshal.AllocHGlobal(reqSize);
                try
                {
                    Marshal.WriteInt32(detailBuf, IntPtr.Size == 8 ? 8 : 6);
                    if (!SetupDiGetDeviceInterfaceDetail(devInfo, ref did, detailBuf, reqSize, out _, IntPtr.Zero)) continue;

                    string? path = Marshal.PtrToStringUni(IntPtr.Add(detailBuf, 4));
                    if (string.IsNullOrEmpty(path) ||
                        !path.Contains("057e", StringComparison.OrdinalIgnoreCase) ||
                        !path.Contains("2009", StringComparison.OrdinalIgnoreCase))
                    {
                        continue;
                    }

                    IntPtr h = CreateFileW(path, 0, FileShareRead | FileShareWrite, IntPtr.Zero, OpenExisting, 0, IntPtr.Zero);
                    if (h != InvalidHandle)
                    {
                        try
                        {
                            var attr = new HIDD_ATTRIBUTES { Size = Marshal.SizeOf<HIDD_ATTRIBUTES>() };
                            if (HidD_GetAttributes(h, ref attr) &&
                                attr.VendorID == SwitchProReportParser.NintendoVendorId &&
                                attr.ProductID == SwitchProReportParser.SwitchProProductId &&
                                HidD_GetPreparsedData(h, out IntPtr pp))
                            {
                                try
                                {
                                    HidP_GetCaps(pp, out var caps);
                                    inLen = caps.InputReportByteLength;
                                    outLen = caps.OutputReportByteLength;
                                    isBluetooth = path.Contains("00001124", StringComparison.OrdinalIgnoreCase) ||
                                                  path.Contains("bth", StringComparison.OrdinalIgnoreCase);
                                    return path;
                                }
                                finally
                                {
                                    HidD_FreePreparsedData(pp);
                                }
                            }
                        }
                        finally
                        {
                            CloseHandle(h);
                        }
                    }
                }
                finally
                {
                    Marshal.FreeHGlobal(detailBuf);
                }
            }
        }
        finally
        {
            SetupDiDestroyDeviceInfoList(devInfo);
        }
        return null;
    }

    public void Dispose() => Stop();

    // ── Win32 P/Invoke Definitions ───────────────────────────────────────
    private static readonly IntPtr InvalidHandle = new(-1);
    private const uint GenericRead = 0x80000000u;
    private const uint GenericWrite = 0x40000000u;
    private const uint FileShareRead = 0x00000001u;
    private const uint FileShareWrite = 0x00000002u;
    private const uint OpenExisting = 3u;
    private const uint DigcfPresent = 0x00000002u;
    private const uint DigcfDeviceInterface = 0x00000010u;

    [StructLayout(LayoutKind.Sequential)]
    private struct XINPUT_GAMEPAD
    {
        public ushort wButtons;
        public byte bLeftTrigger;
        public byte bRightTrigger;
        public short sThumbLX;
        public short sThumbLY;
        public short sThumbRX;
        public short sThumbRY;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct XINPUT_STATE
    {
        public uint dwPacketNumber;
        public XINPUT_GAMEPAD Gamepad;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct SP_DEVICE_INTERFACE_DATA
    {
        public int cbSize;
        public Guid InterfaceClassGuid;
        public int Flags;
        public IntPtr Reserved;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct HIDD_ATTRIBUTES
    {
        public int Size;
        public ushort VendorID;
        public ushort ProductID;
        public ushort VersionNumber;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct HIDP_CAPS
    {
        public ushort Usage;
        public ushort UsagePage;
        public ushort InputReportByteLength;
        public ushort OutputReportByteLength;
        public ushort FeatureReportByteLength;
        [MarshalAs(UnmanagedType.ByValArray, SizeConst = 17)]
        public ushort[] Reserved;
        public ushort NumberLinkCollectionNodes;
        public ushort NumberInputButtonCaps;
        public ushort NumberInputValueCaps;
        public ushort NumberInputDataIndices;
        public ushort NumberOutputButtonCaps;
        public ushort NumberOutputValueCaps;
        public ushort NumberOutputDataIndices;
        public ushort NumberFeatureButtonCaps;
        public ushort NumberFeatureValueCaps;
        public ushort NumberFeatureDataIndices;
    }

    [DllImport("xinput1_4.dll", EntryPoint = "XInputGetState")]
    private static extern uint XInputGetState(uint dwUserIndex, out XINPUT_STATE pState);

    [DllImport("hid.dll")]
    private static extern void HidD_GetHidGuid(out Guid hidGuid);

    [DllImport("hid.dll")]
    private static extern bool HidD_GetAttributes(IntPtr hidDeviceObject, ref HIDD_ATTRIBUTES attributes);

    [DllImport("hid.dll")]
    private static extern bool HidD_GetPreparsedData(IntPtr hidDeviceObject, out IntPtr preparsedData);

    [DllImport("hid.dll")]
    private static extern bool HidD_FreePreparsedData(IntPtr preparsedData);

    [DllImport("hid.dll")]
    private static extern int HidP_GetCaps(IntPtr preparsedData, out HIDP_CAPS capabilities);

    [DllImport("setupapi.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr SetupDiGetClassDevs(ref Guid classGuid, IntPtr enumerator, IntPtr hwndParent, uint flags);

    [DllImport("setupapi.dll", CharSet = CharSet.Unicode)]
    private static extern bool SetupDiEnumDeviceInterfaces(IntPtr deviceInfoSet, IntPtr deviceInfoData, ref Guid interfaceClassGuid, uint memberIndex, ref SP_DEVICE_INTERFACE_DATA deviceInterfaceData);

    [DllImport("setupapi.dll", CharSet = CharSet.Unicode)]
    private static extern bool SetupDiGetDeviceInterfaceDetail(IntPtr deviceInfoSet, ref SP_DEVICE_INTERFACE_DATA deviceInterfaceData, IntPtr deviceInterfaceDetailData, int deviceInterfaceDetailDataSize, out int requiredSize, IntPtr deviceInfoData);

    [DllImport("setupapi.dll")]
    private static extern bool SetupDiDestroyDeviceInfoList(IntPtr deviceInfoSet);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr CreateFileW(string lpFileName, uint dwDesiredAccess, uint dwShareMode, IntPtr lpSecurityAttributes, uint dwCreationDisposition, uint dwFlagsAndAttributes, IntPtr hTemplateFile);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool ReadFile(IntPtr hFile, [Out] byte[] lpBuffer, uint nNumberOfBytesToRead, out uint lpNumberOfBytesRead, IntPtr lpOverlapped);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool WriteFile(IntPtr hFile, byte[] lpBuffer, uint nNumberOfBytesToWrite, out uint lpNumberOfBytesWritten, IntPtr lpOverlapped);

    [DllImport("kernel32.dll")]
    private static extern bool CancelIoEx(IntPtr hFile, IntPtr lpOverlapped);

    [DllImport("kernel32.dll")]
    private static extern bool CloseHandle(IntPtr hObject);
}
