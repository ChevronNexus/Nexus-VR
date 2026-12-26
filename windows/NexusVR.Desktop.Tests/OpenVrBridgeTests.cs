using System.IO;
using System.IO.MemoryMappedFiles;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text.Json;
using NexusVR.Desktop.Protocol;
using NexusVR.Desktop.Services;
using Xunit;

namespace NexusVR.Desktop.Tests;

public class OpenVrBridgeTests
{
    [Fact]
    public void DesktopToDriverStruct_HasExact160ByteCxxCompatibleLayout()
    {
        Assert.Equal(160, Marshal.SizeOf<NexusDesktopToDriverBlock>());
        Assert.Equal(0, (int)Marshal.OffsetOf<NexusDesktopToDriverBlock>(nameof(NexusDesktopToDriverBlock.Magic)));
        Assert.Equal(8, (int)Marshal.OffsetOf<NexusDesktopToDriverBlock>(nameof(NexusDesktopToDriverBlock.WriteSeq)));
        Assert.Equal(16, (int)Marshal.OffsetOf<NexusDesktopToDriverBlock>(nameof(NexusDesktopToDriverBlock.LastTelemetryTimestampNs)));
        Assert.Equal(68, (int)Marshal.OffsetOf<NexusDesktopToDriverBlock>(nameof(NexusDesktopToDriverBlock.QuatX)));
        Assert.Equal(108, (int)Marshal.OffsetOf<NexusDesktopToDriverBlock>(nameof(NexusDesktopToDriverBlock.ButtonMask)));
        Assert.Equal(128, (int)Marshal.OffsetOf<NexusDesktopToDriverBlock>(nameof(NexusDesktopToDriverBlock.CtrlGyroValid)));
    }

    [Fact]
    public void SharedMemoryBridge_WritesTelemetryAndReadsDriverFeedback()
    {
        string mapName = $"Local\\NexusVR_Test_{Guid.NewGuid():N}";
        using var bridge = new NexusOpenVrBridge(mapName);
        Assert.True(bridge.IsInitialized);

        bridge.Config = new OpenVrBridgeConfig(
            TrackingMode: 0u,
            ControllerEmulationMode: 0u,
            FovHorizontalDeg: 104f,
            IpdMm: 65.0f,
            ControllerSpacingMeters: 0.36f,
            RefreshRateHz: 90f,
            DisplayWidth: 2560u,
            DisplayHeight: 1440u,
            DefaultPointerTarget: 1u);

        bridge.PublishTelemetry(
            clientConnected: true,
            vrSessionActive: true,
            telemetryTimestampNs: 99887766L,
            clientDisplayWidth: 2560u,
            clientDisplayHeight: 1440u,
            clientRefreshHz: 90f,
            qx: 0.1f, qy: 0.2f, qz: 0.3f, qw: 0.9f,
            gx: 0.01f, gy: 0.02f, gz: 0.03f,
            px: 0f, py: 0f, pz: 0f,
            buttonMask: NexusProtocol.BtnTrigger | NexusProtocol.BtnA,
            stickX: 0.75f,
            stickY: -0.5f,
            ctrlGyroValid: true,
            cqx: 0.1f, cqy: 0.2f, cqz: 0.3f, cqw: 0.9f);

        using var mmf = MemoryMappedFile.OpenExisting(mapName, MemoryMappedFileRights.ReadWrite);
        using var acc = mmf.CreateViewAccessor(0, NexusOpenVrBridge.TotalShmBytes, MemoryMappedFileAccess.ReadWrite);

        acc.Read(0, out NexusDesktopToDriverBlock desktopBlock);
        Assert.Equal(NexusOpenVrBridge.DesktopMagic, desktopBlock.Magic);
        Assert.Equal(1u, desktopBlock.ClientConnected);
        Assert.Equal(2560u, desktopBlock.DisplayWidth);
        Assert.Equal(0.065f, desktopBlock.IpdMeters, 4);
        Assert.Equal(0.2f, desktopBlock.QuatY, 5);
        Assert.Equal(NexusProtocol.BtnTrigger | NexusProtocol.BtnA, desktopBlock.ButtonMask);
        Assert.Equal(0.75f, desktopBlock.LeftStickX, 4);
        Assert.Equal(1u, desktopBlock.CtrlGyroValid);
        Assert.Equal(0.2f, desktopBlock.CtrlQuatY, 5);
        Assert.Equal(1u, desktopBlock.ControllersEnabled);
        Assert.Equal(1u, desktopBlock.DefaultPointerTarget);

        bridge.Config = bridge.Config with { ControllersEnabled = false };
        bridge.PublishTelemetry(
            clientConnected: true, vrSessionActive: true, telemetryTimestampNs: 99887767L,
            clientDisplayWidth: 2560u, clientDisplayHeight: 1440u, clientRefreshHz: 90f,
            qx: 0f, qy: 0f, qz: 0f, qw: 1f, gx: 0f, gy: 0f, gz: 0f, px: 0f, py: 0f, pz: 0f,
            buttonMask: NexusProtocol.BtnTrigger, stickX: 0.5f, stickY: 0.5f, ctrlGyroValid: true);
        acc.Read(0, out NexusDesktopToDriverBlock offBlock);
        Assert.Equal(0u, offBlock.ControllersEnabled);
        Assert.Equal(0u, offBlock.CtrlGyroValid);

        // Simulate C++ driver status response in offset 128..255
        int bOff = NexusOpenVrBridge.DriverBlockOffset;
        acc.Write(bOff + 0, NexusOpenVrBridge.DriverMagic);
        acc.Write(bOff + 4, NexusOpenVrBridge.StructVersion);
        acc.Write(bOff + 8, 2u); // even committed seq
        acc.Write(bOff + 12, 1u); // driverLoaded
        acc.Write(bOff + 16, 1u); // hmdActivated
        acc.Write(bOff + 20, 2u); // controllersActivated
        acc.Write(bOff + 24, 0u); // hmdObjectId
        acc.Write(bOff + 28, 1u); // leftControllerId
        acc.Write(bOff + 32, 2u); // rightControllerId
        acc.Write(bOff + 36, 4321u); // steamVrProcessId
        acc.Write(bOff + 40, 120ul); // framesSubmitted
        acc.Write(bOff + 48, unchecked((ulong)Environment.TickCount64));
        acc.Write(bOff + 56, 45ul); // virtualDisplayPresents
        acc.Write(bOff + 64, 15000ul); // pendingHapticLeftUs
        acc.Write(bOff + 72, 0ul);
        acc.Write(bOff + 80, 0x12345678ul); // sharedTextureHandle
        acc.Write(bOff + 88, 2560u); // frameWidth
        acc.Write(bOff + 92, 1440u); // frameHeight
        acc.Write(bOff + 96, 28u);   // DXGI_FORMAT_R8G8B8A8_UNORM
        acc.Write(bOff + 100, 9u);   // presentFrameSeq
        acc.Write(bOff + 104, 42ul); // lastPresentFrameId

        var status = bridge.ReadDriverStatus();
        Assert.True(status.DriverLoaded);
        Assert.True(status.DriverAlive);
        Assert.True(status.HmdActivated);
        Assert.Equal(2, status.ControllersActivated);
        Assert.Equal(45ul, status.VirtualDisplayPresents);
        Assert.Equal(15000ul, status.PendingHapticLeftUs);
        Assert.Equal(0x12345678ul, status.SharedTextureHandle);
        Assert.Equal(2560u, status.FrameWidth);
        Assert.Equal(1440u, status.FrameHeight);
        Assert.Equal(9u, status.PresentFrameSeq);
        Assert.Equal(42ul, status.LastPresentFrameId);
    }

    [Fact]
    public void DriverRegistrar_RegistersAndUnregistersPreservingExistingEntries()
    {
        string tempRoot = Path.Combine(Path.GetTempPath(), $"nexusvr_reg_test_{Guid.NewGuid():N}");
        string driverDir = Path.Combine(tempRoot, "pkg", "nexusvr");
        Directory.CreateDirectory(Path.Combine(driverDir, "bin", "win64"));
        File.WriteAllText(Path.Combine(driverDir, "driver.vrdrivermanifest"), """{"name":"nexusvr"}""");
        File.WriteAllBytes(Path.Combine(driverDir, "bin", "win64", "driver_nexusvr.dll"), new byte[] { 0x4D, 0x5A });

        string vrPathFile = Path.Combine(tempRoot, "openvr", "openvrpaths.vrpath");
        Directory.CreateDirectory(Path.GetDirectoryName(vrPathFile)!);
        File.WriteAllText(vrPathFile, """
        {
          "external_drivers": ["C:\\OtherDriver\\custom"],
          "version": 1
        }
        """);

        try
        {
            var reg = SteamVrDriverRegistrar.RegisterDriver(driverDir, vrPathFile);
            Assert.True(reg.Success);
            Assert.Equal(Path.GetFullPath(driverDir), SteamVrDriverRegistrar.GetRegisteredDriverPath(vrPathFile));

            string jsonText = File.ReadAllText(vrPathFile);
            Assert.Contains("OtherDriver", jsonText);

            var unreg = SteamVrDriverRegistrar.UnregisterDriver(vrPathFile);
            Assert.True(unreg.Success);
            Assert.Null(SteamVrDriverRegistrar.GetRegisteredDriverPath(vrPathFile));
            Assert.Contains("OtherDriver", File.ReadAllText(vrPathFile));
        }
        finally
        {
            if (Directory.Exists(tempRoot)) Directory.Delete(tempRoot, true);
        }
    }

    [Fact]
    public async Task HostServer_ReportsLiveSteamVrReady_AndUpdatesOpenVrBridge()
    {
        string mapName = $"Local\\NexusVR_HostBridge_{Guid.NewGuid():N}";
        using var bridge = new NexusOpenVrBridge(mapName);
        using var server = new NexusHostServer(discoveryPort: 0, controlPort: 0, trackingPort: 0, openVrBridge: bridge)
        {
            SteamVrReadyProvider = () => true
        };
        server.Start();

        using var tcp = new TcpClient();
        await tcp.ConnectAsync(IPAddress.Loopback, server.ControlPort);
        await using var stream = tcp.GetStream();

        string helloJson = JsonSerializer.Serialize(new
        {
            type = "HELLO_CLIENT",
            deviceName = "NexusPhone VR",
            connectionMode = "WIFI_5GHZ",
            displayWidth = 2400,
            displayHeight = 1080
        });
        await NexusControlCodec.WriteFrameAsync(stream, helloJson, CancellationToken.None);
        string ackRaw = await NexusControlCodec.ReadFrameAsync(stream, CancellationToken.None).WaitAsync(TimeSpan.FromSeconds(2));

        using var doc = JsonDocument.Parse(ackRaw);
        Assert.True(doc.RootElement.GetProperty("steamVrReady").GetBoolean());

        using var mmf = MemoryMappedFile.OpenExisting(mapName, MemoryMappedFileRights.Read);
        using var acc = mmf.CreateViewAccessor(0, NexusOpenVrBridge.TotalShmBytes, MemoryMappedFileAccess.Read);
        acc.Read(0, out NexusDesktopToDriverBlock blk);
        Assert.Equal(1u, blk.ClientConnected);
        Assert.Equal(2400u, blk.DisplayWidth);
    }

    [Fact]
    public void MediaFraming_FragmentsVideoFrameAndAudioHeaderCorrectly()
    {
        byte[] sampleNal = new byte[3200];
        for (int i = 0; i < sampleNal.Length; i++) sampleNal[i] = (byte)(i & 0xFF);

        var frags = NexusMediaStreamer.FragmentVideoFrame(
            frameId: 77u,
            codec: NexusProtocol.VideoCodecHevc,
            flags: (byte)(NexusProtocol.VideoFlagKeyFrame | NexusProtocol.VideoFlagConfig),
            width: 2400,
            height: 1080,
            payload: sampleNal);

        // 3200 bytes with 1380 byte chunks -> 3 fragments (1380 + 1380 + 440)
        Assert.Equal(3, frags.Count);
        Assert.Equal(NexusProtocol.VideoFragmentHeaderBytes + 1380, frags[0].Length);
        Assert.Equal(NexusProtocol.VideoFragmentHeaderBytes + 440, frags[2].Length);
        Assert.Equal(NexusProtocol.PacketTypeVideoFragment, frags[0][4]);
        Assert.Equal(NexusProtocol.VideoCodecHevc, frags[0][5]);

        byte[] audioHdr = new byte[NexusProtocol.AudioPacketHeaderBytes];
        NexusMediaStreamer.BuildAudioHeader(audioHdr, channels: 2, bitsPerSample: 16, sampleRateHz: 48000, sequence: 12, payloadBytes: 1920);
        Assert.Equal(NexusProtocol.PacketTypeAudioPcm, audioHdr[4]);
        Assert.Equal((byte)2, audioHdr[5]);
        Assert.Equal(48000u, System.Buffers.Binary.BinaryPrimitives.ReadUInt32LittleEndian(audioHdr.AsSpan(8, 4)));
    }
}
