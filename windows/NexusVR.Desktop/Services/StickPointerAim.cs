namespace NexusVR.Desktop.Services;

/// <summary>
/// Integrates right analog stick deflection into a clamped 3DoF pointer quaternion
/// so gamepads without a hardware gyroscope can smoothly aim the SteamVR laser pointer.
/// </summary>
public sealed class StickPointerAimIntegrator
{
    private const float DegToRad = MathF.PI / 180f;
    private const float DefaultPitchRad = -10f * DegToRad;
    private const float MaxYawRad = 75f * DegToRad;
    private const float MaxPitchRad = 60f * DegToRad;

    private readonly object _lock = new();
    private float _yawRad;
    private float _pitchRad = DefaultPitchRad;

    public float Deadzone { get; set; } = 0.10f;
    public float SensitivityDegPerSec { get; set; } = 135f;

    public (float yawDeg, float pitchDeg) CurrentAnglesDeg
    {
        get
        {
            lock (_lock)
            {
                return (_yawRad / DegToRad, _pitchRad / DegToRad);
            }
        }
    }

    public void Recenter()
    {
        lock (_lock)
        {
            _yawRad = 0f;
            _pitchRad = DefaultPitchRad;
        }
    }

    public (float x, float y, float z, float w) Update(float stickX, float stickY, float dtSeconds)
    {
        float ax = MathF.Abs(stickX) < Deadzone ? 0f : Math.Clamp(stickX, -1f, 1f);
        float ay = MathF.Abs(stickY) < Deadzone ? 0f : Math.Clamp(stickY, -1f, 1f);
        float dt = Math.Clamp(dtSeconds, 0f, 0.05f);
        float speedRad = Math.Clamp(SensitivityDegPerSec, 45f, 260f) * DegToRad;

        lock (_lock)
        {
            if (dt > 0f && (ax != 0f || ay != 0f))
            {
                // Pushing stick right turns controller beam right (-yaw around +Y); stick up pitches up (+X).
                _yawRad = Math.Clamp(_yawRad - ax * speedRad * dt, -MaxYawRad, MaxYawRad);
                _pitchRad = Math.Clamp(_pitchRad + ay * speedRad * dt, -MaxPitchRad, MaxPitchRad);
            }

            float hy = _yawRad * 0.5f;
            float hp = _pitchRad * 0.5f;
            float cy = MathF.Cos(hy);
            float sy = MathF.Sin(hy);
            float cp = MathF.Cos(hp);
            float sp = MathF.Sin(hp);

            // q = qYaw * qPitch (intrinsic Y then X, zero roll)
            float qw = cy * cp;
            float qx = cy * sp;
            float qy = sy * cp;
            float qz = -sy * sp;
            return (qx, qy, qz, qw);
        }
    }
}
