using System.Buffers.Binary;
using NexusVR.Desktop.Protocol;
using NexusVR.Desktop.Services;
using Xunit;

namespace NexusVR.Desktop.Tests;

public class DesktopGamepadTests
{
    [Fact]
    public void SwitchProParser_DecodesReport0x30ButtonsSticksAndThreeImuSamples()
    {
        byte[] report = new byte[49];
        report[0] = 0x30;
        report[3] = 0x04 | 0x80; // Physical Bottom (A) + ZR (Trigger)
        report[4] = 0x02;        // Plus (Menu)
        report[5] = 0x02 | 0x80; // Dpad Up + ZL (Grip)

        // Centered 12-bit sticks (2048 = 0x800 -> byte0=0x00, byte1=0x08|0x00, byte2=0x80)
        report[6] = 0x00;
        report[7] = 0x08;
        report[8] = 0x80;
        report[9] = 0x00;
        report[10] = 0x08;
        report[11] = 0x80;

        // Sample 0 (bytes 13..24): +1g on Z (4096 LSB) and +500 raw on GyroZ
        BinaryPrimitives.WriteInt16LittleEndian(report.AsSpan(17, 2), 4096);
        BinaryPrimitives.WriteInt16LittleEndian(report.AsSpan(23, 2), 500);

        bool ok = SwitchProReportParser.TryParseReport(
            report, 2048, 2048, 2048, 2048,
            out var parsed, out int rLx, out int rLy, out _, out _);

        Assert.True(ok);
        Assert.Equal(0x30, parsed.ReportId);
        Assert.Equal(2048, rLx);
        Assert.Equal(2048, rLy);
        Assert.True((parsed.ButtonMask & NexusProtocol.BtnA) != 0);
        Assert.True((parsed.ButtonMask & NexusProtocol.BtnTrigger) != 0);
        Assert.True((parsed.ButtonMask & NexusProtocol.BtnGrip) != 0);
        Assert.True((parsed.ButtonMask & NexusProtocol.BtnMenu) != 0);
        Assert.True((parsed.ButtonMask & NexusProtocol.BtnDpadUp) != 0);
        Assert.Equal(3, parsed.ImuSamples.Length);
        Assert.InRange(parsed.ImuSamples[0].AccelZ, 9.75f, 9.86f);
        Assert.True(parsed.ImuSamples[0].GyroZ > 0.5f);
    }

    [Fact]
    public void DesktopImuIntegrator_CalibratesBiasIntegratesYawAndRecenters()
    {
        var imu = new DesktopImuIntegrator();

        // Feed 45 resting samples with constant bias (0.05 rad/s) to lock bias & auto-recenter
        for (int i = 0; i < 45; i++)
        {
            imu.UpdateSample(0.05f, 0f, 0f, 0f, 0f, 9.81f, 0.005f);
        }

        // Rotate at 2.0 rad/s around +Z (maps to +Y VR yaw) for 0.3s (60 samples @ 5ms)
        float qy = 0f;
        for (int i = 0; i < 60; i++)
        {
            (_, qy, _, _) = imu.UpdateSample(0.05f, 0f, 2.0f, 0f, 0f, 9.81f, 0.005f);
        }
        Assert.True(MathF.Abs(qy) > 0.25f);

        imu.Recenter();
        var (rx, ry, rz, rw) = imu.UpdateSample(0.05f, 0f, 0f, 0f, 0f, 9.81f, 0.005f);
        Assert.InRange(MathF.Abs(rx), 0f, 0.01f);
        Assert.InRange(MathF.Abs(ry), 0f, 0.01f);
        Assert.InRange(MathF.Abs(rz), 0f, 0.01f);
        Assert.InRange(rw, 0.99f, 1.0f);

        // Explicit recalibration with new resting bias (0.12 rad/s on Z)
        imu.StartCalibration(25);
        Assert.True(imu.IsCalibrating);
        for (int i = 0; i < 25; i++)
        {
            imu.UpdateSample(0f, 0f, 0.12f, 0f, 0f, 9.81f, 0.005f);
        }
        Assert.True(imu.BiasCalibrated);
    }

    [Fact]
    public void KeyMapper_SwapsTriggerGripAndTriggersRecenter()
    {
        var map = DesktopGamepadKeyMapper.CreatePreset("swap_trigger_grip");
        map[NexusProtocol.BtnY] = DesktopGamepadKeyMapper.RecenterSentinelBit;

        uint raw = NexusProtocol.BtnTrigger | NexusProtocol.BtnY | NexusProtocol.BtnA;
        uint mapped = DesktopGamepadKeyMapper.Apply(raw, map, out bool recenterPressed);

        Assert.True(recenterPressed);
        Assert.True((mapped & NexusProtocol.BtnGrip) != 0);
        Assert.True((mapped & NexusProtocol.BtnTrigger) == 0);
        Assert.True((mapped & NexusProtocol.BtnA) != 0);
    }
}
