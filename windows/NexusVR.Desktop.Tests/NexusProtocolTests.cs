using System.Buffers.Binary;
using NexusVR.Desktop.Protocol;
using Xunit;

namespace NexusVR.Desktop.Tests;

public class NexusProtocolTests
{
    [Fact]
    public void TrackingPacket_TryParse_ParsesExact64ByteAndroidLayout()
    {
        byte[] buf = new byte[64];
        BinaryPrimitives.WriteUInt32LittleEndian(buf.AsSpan(0, 4), NexusProtocol.MagicLe);
        buf[4] = NexusProtocol.PacketTypeHeadPose;
        buf[5] = NexusProtocol.Flag3DofValid;
        BinaryPrimitives.WriteUInt16LittleEndian(buf.AsSpan(6, 2), 99);
        BinaryPrimitives.WriteInt64LittleEndian(buf.AsSpan(8, 8), 9876543210L);
        BinaryPrimitives.WriteSingleLittleEndian(buf.AsSpan(16, 4), 0.1f);
        BinaryPrimitives.WriteSingleLittleEndian(buf.AsSpan(20, 4), 0.2f);
        BinaryPrimitives.WriteSingleLittleEndian(buf.AsSpan(24, 4), 0.3f);
        BinaryPrimitives.WriteSingleLittleEndian(buf.AsSpan(28, 4), 0.9f);
        BinaryPrimitives.WriteUInt32LittleEndian(buf.AsSpan(56, 4), NexusProtocol.BtnTrigger | NexusProtocol.BtnGrip);
        BinaryPrimitives.WriteInt16LittleEndian(buf.AsSpan(60, 2), 16384);
        BinaryPrimitives.WriteInt16LittleEndian(buf.AsSpan(62, 2), -16384);

        bool ok = TrackingTelemetryPacket.TryParse(buf, out var pkt);
        Assert.True(ok);
        Assert.Equal((ushort)99, pkt.Sequence);
        Assert.Equal(9876543210L, pkt.TimestampNs);
        Assert.Equal(0.1f, pkt.QuatX, 5);
        Assert.Equal(0.9f, pkt.QuatW, 5);
        Assert.Equal("Trigger, Grip", NexusProtocol.FormatButtons(pkt.ButtonMask));
        Assert.Equal(16384, pkt.LeftStickX);
        Assert.Equal(-16384, pkt.LeftStickY);
    }

    [Fact]
    public void ExtendedTrackingPacket_TryParse_Parses88ByteControllerGyroPacket()
    {
        byte[] buf = new byte[88];
        BinaryPrimitives.WriteUInt32LittleEndian(buf.AsSpan(0, 4), NexusProtocol.MagicLe);
        buf[4] = NexusProtocol.PacketTypeHeadAndCtrlPose;
        buf[5] = (byte)(NexusProtocol.Flag3DofValid | NexusProtocol.FlagCtrlGyroValid);
        BinaryPrimitives.WriteSingleLittleEndian(buf.AsSpan(28, 4), 1f);
        BinaryPrimitives.WriteSingleLittleEndian(buf.AsSpan(64, 4), 0.25f);
        BinaryPrimitives.WriteSingleLittleEndian(buf.AsSpan(68, 4), 0.35f);
        BinaryPrimitives.WriteSingleLittleEndian(buf.AsSpan(72, 4), 0.45f);
        BinaryPrimitives.WriteSingleLittleEndian(buf.AsSpan(76, 4), 0.78f);
        BinaryPrimitives.WriteSingleLittleEndian(buf.AsSpan(80, 4), 0.5f);
        BinaryPrimitives.WriteSingleLittleEndian(buf.AsSpan(84, 4), -0.5f);

        bool ok = TrackingTelemetryPacket.TryParse(buf, out var pkt);
        Assert.True(ok);
        Assert.True(pkt.CtrlGyroValid);
        Assert.Equal(0.25f, pkt.CtrlQuatX, 5);
        Assert.Equal(0.78f, pkt.CtrlQuatW, 5);
        Assert.Equal(0.5f, pkt.RightStickX, 5);
        Assert.Equal(-0.5f, pkt.RightStickY, 5);
    }

    [Fact]
    public async Task ControlCodec_RoundTripsJsonFrame()
    {
        string json = """{"type":"HELLO_ACK","accepted":true}""";
        using var ms = new MemoryStream();
        await NexusControlCodec.WriteFrameAsync(ms, json, CancellationToken.None);
        ms.Position = 0;

        string decoded = await NexusControlCodec.ReadFrameAsync(ms, CancellationToken.None);
        Assert.Equal(json, decoded);
    }
}
