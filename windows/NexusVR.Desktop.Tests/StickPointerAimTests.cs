using NexusVR.Desktop.Services;
using Xunit;

namespace NexusVR.Desktop.Tests;

public class StickPointerAimTests
{
    [Fact]
    public void Update_InsideDeadzone_MaintainsDefaultForwardTilt()
    {
        var aim = new StickPointerAimIntegrator();
        var (x, y, z, w) = aim.Update(0.05f, -0.05f, 0.016f);

        Assert.Equal(0f, y, 4);
        Assert.Equal(0f, z, 4);
        Assert.True(w > 0.99f);
        Assert.True(x < 0f); // Default -10 deg slight downward tilt
    }

    [Fact]
    public void Update_RightAndUpStick_TiltsYawAndPitchWithinClamp()
    {
        var aim = new StickPointerAimIntegrator { SensitivityDegPerSec = 150f };
        for (int i = 0; i < 20; i++)
        {
            aim.Update(1f, 1f, 0.05f);
        }

        var (yawDeg, pitchDeg) = aim.CurrentAnglesDeg;
        Assert.Equal(-75f, yawDeg, 1);
        Assert.Equal(60f, pitchDeg, 1);

        aim.Recenter();
        var (resetYaw, resetPitch) = aim.CurrentAnglesDeg;
        Assert.Equal(0f, resetYaw, 2);
        Assert.Equal(-10f, resetPitch, 1);
    }
}
