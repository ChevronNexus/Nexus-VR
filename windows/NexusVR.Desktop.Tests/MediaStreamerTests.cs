using NexusVR.Desktop.Protocol;
using NexusVR.Desktop.Services;
using Xunit;

namespace NexusVR.Desktop.Tests;

public class MediaStreamerTests
{
    [Fact]
    public void WifiSafeGuard_CapsEffectiveBitrateOverWifiWithoutChangingUsbSetting()
    {
        using var bridge = new NexusOpenVrBridge();
        using var streamer = new NexusMediaStreamer(bridge);

        streamer.UpdateEncodingSettings(1920, 1080, 90, 95, NexusProtocol.VideoCodecHevc, mirrorDesktopFallback: true, audioEnabled: true, wifiSafeGuard: true);
        Assert.Equal(95, streamer.CurrentStats.BitrateMbps);

        streamer.SetTransportIsWifi(true);
        Assert.Equal(35, streamer.CurrentStats.BitrateMbps);

        streamer.SetTransportIsWifi(false);
        Assert.Equal(95, streamer.CurrentStats.BitrateMbps);

        var chunks = NexusMediaStreamer.FragmentVideoFrame(
            frameId: 42u,
            codec: NexusProtocol.VideoCodecHevc,
            flags: NexusProtocol.VideoFlagKeyFrame,
            width: 1920,
            height: 1080,
            payload: new byte[6000]);

        Assert.True(chunks.Count >= 4);
    }
}
