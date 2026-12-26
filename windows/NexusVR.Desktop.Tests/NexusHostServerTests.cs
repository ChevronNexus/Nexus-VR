using System.Buffers.Binary;
using System.Net;
using System.Net.Sockets;
using System.Text.Json;
using NexusVR.Desktop.Protocol;
using NexusVR.Desktop.Services;
using Xunit;

namespace NexusVR.Desktop.Tests;

public class NexusHostServerTests
{
    [Fact]
    public async Task HostServer_HandlesDiscoveryHandshakeHeartbeatTrackingAndRecenter()
    {
        using var server = new NexusHostServer(discoveryPort: 0, controlPort: 0, trackingPort: 0);
        server.Start();

        Assert.True(server.Latest.ServerRunning);
        Assert.True(server.DiscoveryPort > 0);
        Assert.True(server.ControlPort > 0);
        Assert.True(server.TrackingPort > 0);

        // 1. UDP Discovery
        using var discClient = new UdpClient();
        string discoverJson = """{"type":"DISCOVER_HOST","deviceName":"NexusPhone Test"}""";
        byte[] discoverBytes = NexusControlCodec.EncodeDiscoveryDatagram(discoverJson);
        await discClient.SendAsync(discoverBytes, new IPEndPoint(IPAddress.Loopback, server.DiscoveryPort));

        var discResp = await discClient.ReceiveAsync().WaitAsync(TimeSpan.FromSeconds(3));
        string? announceJson = NexusControlCodec.DecodeDiscoveryDatagram(discResp.Buffer);
        Assert.NotNull(announceJson);
        using (var doc = JsonDocument.Parse(announceJson!))
        {
            Assert.Equal("HOST_ANNOUNCE", doc.RootElement.GetProperty("type").GetString());
            Assert.Equal(server.ControlPort, doc.RootElement.GetProperty("controlPort").GetInt32());
            Assert.Equal(server.TrackingPort, doc.RootElement.GetProperty("trackingPort").GetInt32());
        }

        // 2. TCP Handshake (HELLO_CLIENT -> HELLO_ACK) + HEARTBEAT + START_VR_STREAM
        using var tcp = new TcpClient();
        await tcp.ConnectAsync(IPAddress.Loopback, server.ControlPort);
        await using var stream = tcp.GetStream();

        string helloJson = JsonSerializer.Serialize(new
        {
            type = "HELLO_CLIENT",
            deviceName = "NexusPhone Pixel",
            connectionMode = "USB_TETHER",
            wifiFrequencyMhz = 0,
            displayWidth = 2400,
            displayHeight = 1080,
            preferredRefreshHz = 90,
            preferredCodec = "HEVC",
            targetBitrateMbps = 80,
            ipdMm = 64.0f,
            supportedCodecs = new[] { "HEVC", "H.264" }
        });
        await NexusControlCodec.WriteFrameAsync(stream, helloJson, CancellationToken.None);

        string ackRaw = await NexusControlCodec.ReadFrameAsync(stream, CancellationToken.None)
            .WaitAsync(TimeSpan.FromSeconds(3));
        using (var ackDoc = JsonDocument.Parse(ackRaw))
        {
            Assert.Equal("HELLO_ACK", ackDoc.RootElement.GetProperty("type").GetString());
            Assert.True(ackDoc.RootElement.GetProperty("accepted").GetBoolean());
            Assert.Equal(server.TrackingPort, ackDoc.RootElement.GetProperty("assignedTrackingPort").GetInt32());
        }

        Assert.True(server.Latest.ClientConnected);
        Assert.Equal("NexusPhone Pixel", server.Latest.ClientName);
        Assert.Equal("USB_TETHER", server.Latest.ConnectionMode);

        // Heartbeat ping -> pong
        string pingJson = """{"type":"HEARTBEAT_PING","clientTimeNs":123456}""";
        await NexusControlCodec.WriteFrameAsync(stream, pingJson, CancellationToken.None);
        string pongRaw = await NexusControlCodec.ReadFrameAsync(stream, CancellationToken.None)
            .WaitAsync(TimeSpan.FromSeconds(3));
        using (var pongDoc = JsonDocument.Parse(pongRaw))
        {
            Assert.Equal("HEARTBEAT_PONG", pongDoc.RootElement.GetProperty("type").GetString());
            Assert.Equal(123456L, pongDoc.RootElement.GetProperty("clientTimeNs").GetInt64());
        }

        // Start VR stream control message
        await NexusControlCodec.WriteFrameAsync(stream, """{"type":"START_VR_STREAM"}""", CancellationToken.None);
        await WaitUntilAsync(() => server.Latest.VrSessionActive, TimeSpan.FromSeconds(2));
        Assert.True(server.Latest.VrSessionActive);

        // 3. UDP 64-byte Tracking packet (45 deg yaw quaternion: qy = sin(22.5 deg), qw = cos(22.5 deg))
        var trackingReceived = new TaskCompletionSource<HostTelemetrySnapshot>(TaskCreationOptions.RunContinuationsAsynchronously);
        server.SnapshotUpdated += snap =>
        {
            if (snap.PacketsReceived >= 1) trackingReceived.TrySetResult(snap);
        };

        float halfAngle = 45f * MathF.PI / 360f;
        byte[] pkt = new byte[64];
        BinaryPrimitives.WriteUInt32LittleEndian(pkt.AsSpan(0, 4), NexusProtocol.MagicLe);
        pkt[4] = NexusProtocol.PacketTypeHeadPose;
        pkt[5] = NexusProtocol.Flag3DofValid;
        BinaryPrimitives.WriteUInt16LittleEndian(pkt.AsSpan(6, 2), 1);
        BinaryPrimitives.WriteInt64LittleEndian(pkt.AsSpan(8, 8), 555555L);
        BinaryPrimitives.WriteSingleLittleEndian(pkt.AsSpan(16, 4), 0f);
        BinaryPrimitives.WriteSingleLittleEndian(pkt.AsSpan(20, 4), MathF.Sin(halfAngle));
        BinaryPrimitives.WriteSingleLittleEndian(pkt.AsSpan(24, 4), 0f);
        BinaryPrimitives.WriteSingleLittleEndian(pkt.AsSpan(28, 4), MathF.Cos(halfAngle));
        BinaryPrimitives.WriteUInt32LittleEndian(pkt.AsSpan(56, 4), NexusProtocol.BtnTrigger);

        using var trkClient = new UdpClient();
        await trkClient.SendAsync(pkt, new IPEndPoint(IPAddress.Loopback, server.TrackingPort));

        var snap1 = await trackingReceived.Task.WaitAsync(TimeSpan.FromSeconds(3));
        Assert.Equal(1, snap1.PacketsReceived);
        Assert.InRange(MathF.Abs(snap1.YawDeg), 40f, 50f);
        Assert.Equal(NexusProtocol.BtnTrigger, snap1.ButtonMask);

        // 4. Desktop recenter zeros out next identical orientation sample
        server.RecenterDesktopView();
        await Task.Delay(25);
        await trkClient.SendAsync(pkt, new IPEndPoint(IPAddress.Loopback, server.TrackingPort));
        await WaitUntilAsync(() => server.Latest.PacketsReceived >= 2 && MathF.Abs(server.Latest.YawDeg) < 1f, TimeSpan.FromSeconds(2));
        Assert.InRange(MathF.Abs(server.Latest.YawDeg), 0f, 1f);

        // 5. Verify SET_POINTER_TARGET, SET_STREAM_PROFILE, START_ENV_FIRST_PERSON & REQUEST_IDR
        uint? ptrObserved = null;
        bool? envObserved = null;
        server.PointerTargetChanged += p => ptrObserved = p;
        server.TestEnvironmentRequested += e => envObserved = e;

        await NexusControlCodec.WriteFrameAsync(stream, """{"type":"SET_POINTER_TARGET","target":1}""", CancellationToken.None);
        await NexusControlCodec.WriteFrameAsync(stream, """{"type":"SET_STREAM_PROFILE","receivingFpsCap":120}""", CancellationToken.None);
        await NexusControlCodec.WriteFrameAsync(stream, """{"type":"START_ENV_FIRST_PERSON"}""", CancellationToken.None);
        await NexusControlCodec.WriteFrameAsync(stream, """{"type":"REQUEST_IDR"}""", CancellationToken.None);

        await WaitUntilAsync(() => ptrObserved == 1u && envObserved == true, TimeSpan.FromSeconds(2));
        Assert.Equal(1u, ptrObserved);
        Assert.True(envObserved);
    }

    private static async Task WaitUntilAsync(Func<bool> predicate, TimeSpan timeout)
    {
        var deadline = DateTime.UtcNow + timeout;
        while (!predicate() && DateTime.UtcNow < deadline)
        {
            await Task.Delay(15);
        }
    }
}
