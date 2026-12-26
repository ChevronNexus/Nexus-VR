using System.Buffers.Binary;
using System.IO;
using System.Text;

namespace NexusVR.Desktop.Protocol;

/// <summary>
/// Shared NexusVR Protocol v1 constants, frame codecs, and 64-byte binary telemetry parser.
/// Matches Android Phase 1 (NexusProtocol.kt) and protocol/PROTOCOL_SPEC.md byte-for-byte.
/// </summary>
public static class NexusProtocol
{
    public const int ProtocolVersion = 1;
    public const string MagicString = "NVR1";
    public const uint MagicLe = 0x3152564E; // "NVR1" Little-Endian

    public const int DefaultDiscoveryPort = 50499;
    public const int DefaultControlPort = 50500;
    public const int DefaultTrackingPort = 50501;
    public const int DefaultVideoPort = 50502;
    public const int DefaultAudioPort = 50503;

    public const int MaxControlFrameBytes = 65536;
    public const byte PacketTypeHeadPose = 0x01;
    public const byte PacketTypeHeadAndCtrlPose = 0x02;
    public const byte PacketTypeVideoFragment = 0x10;
    public const byte PacketTypeAudioPcm = 0x20;
    public const int TrackingPacketSizeBytes = 64;
    public const int ExtendedTrackingPacketSizeBytes = 88;
    public const int VideoFragmentHeaderBytes = 24;
    public const int MaxVideoFragmentPayloadBytes = 1380;
    public const int AudioPacketHeaderBytes = 20;

    public const byte VideoCodecH264 = 0x01;
    public const byte VideoCodecHevc = 0x02;
    public const byte VideoCodecAv1 = 0x03;

    public const byte VideoFlagKeyFrame = 1 << 0;
    public const byte VideoFlagConfig = 1 << 1;

    public const int Flag3DofValid = 1 << 0;
    public const int Flag6DofValid = 1 << 1;
    public const int FlagRecenterPulse = 1 << 2;
    public const int FlagCtrlGyroValid = 1 << 3;

    public const uint BtnTrigger = 1u << 0;
    public const uint BtnGrip = 1u << 1;
    public const uint BtnA = 1u << 2;
    public const uint BtnB = 1u << 3;
    public const uint BtnX = 1u << 4;
    public const uint BtnY = 1u << 5;
    public const uint BtnMenu = 1u << 6;
    public const uint BtnThumbL = 1u << 7;
    public const uint BtnThumbR = 1u << 8;
    public const uint BtnDpadUp = 1u << 9;
    public const uint BtnDpadDown = 1u << 10;
    public const uint BtnDpadLeft = 1u << 11;
    public const uint BtnDpadRight = 1u << 12;

    public static string FormatButtons(uint mask)
    {
        if (mask == 0) return "Idle";
        var list = new List<string>();
        if ((mask & BtnTrigger) != 0) list.Add("Trigger");
        if ((mask & BtnGrip) != 0) list.Add("Grip");
        if ((mask & BtnA) != 0) list.Add("A");
        if ((mask & BtnB) != 0) list.Add("B");
        if ((mask & BtnX) != 0) list.Add("X");
        if ((mask & BtnY) != 0) list.Add("Y");
        if ((mask & BtnMenu) != 0) list.Add("Menu");
        if ((mask & BtnThumbL) != 0) list.Add("L3");
        if ((mask & BtnThumbR) != 0) list.Add("R3");
        if ((mask & BtnDpadUp) != 0) list.Add("Up");
        if ((mask & BtnDpadDown) != 0) list.Add("Down");
        if ((mask & BtnDpadLeft) != 0) list.Add("Left");
        if ((mask & BtnDpadRight) != 0) list.Add("Right");
        return string.Join(", ", list);
    }
}

public readonly record struct TrackingTelemetryPacket(
    byte TrackingFlags,
    ushort Sequence,
    long TimestampNs,
    float QuatX,
    float QuatY,
    float QuatZ,
    float QuatW,
    float GyroX,
    float GyroY,
    float GyroZ,
    float PosX,
    float PosY,
    float PosZ,
    uint ButtonMask,
    short LeftStickX,
    short LeftStickY,
    bool CtrlGyroValid = false,
    float CtrlQuatX = 0f,
    float CtrlQuatY = 0f,
    float CtrlQuatZ = 0f,
    float CtrlQuatW = 1f,
    float RightStickX = 0f,
    float RightStickY = 0f)
{
    public static bool TryParse(ReadOnlySpan<byte> data, out TrackingTelemetryPacket packet)
    {
        packet = default;
        if (data.Length != NexusProtocol.TrackingPacketSizeBytes &&
            data.Length != NexusProtocol.ExtendedTrackingPacketSizeBytes)
        {
            return false;
        }

        uint magic = BinaryPrimitives.ReadUInt32LittleEndian(data.Slice(0, 4));
        if (magic != NexusProtocol.MagicLe) return false;

        byte packetType = data[4];
        if (packetType != NexusProtocol.PacketTypeHeadPose &&
            packetType != NexusProtocol.PacketTypeHeadAndCtrlPose)
        {
            return false;
        }
        if (packetType == NexusProtocol.PacketTypeHeadAndCtrlPose &&
            data.Length < NexusProtocol.ExtendedTrackingPacketSizeBytes)
        {
            return false;
        }

        byte flags = data[5];
        bool hasExt = packetType == NexusProtocol.PacketTypeHeadAndCtrlPose &&
            data.Length >= NexusProtocol.ExtendedTrackingPacketSizeBytes;

        packet = new TrackingTelemetryPacket(
            TrackingFlags: flags,
            Sequence: BinaryPrimitives.ReadUInt16LittleEndian(data.Slice(6, 2)),
            TimestampNs: BinaryPrimitives.ReadInt64LittleEndian(data.Slice(8, 8)),
            QuatX: BinaryPrimitives.ReadSingleLittleEndian(data.Slice(16, 4)),
            QuatY: BinaryPrimitives.ReadSingleLittleEndian(data.Slice(20, 4)),
            QuatZ: BinaryPrimitives.ReadSingleLittleEndian(data.Slice(24, 4)),
            QuatW: BinaryPrimitives.ReadSingleLittleEndian(data.Slice(28, 4)),
            GyroX: BinaryPrimitives.ReadSingleLittleEndian(data.Slice(32, 4)),
            GyroY: BinaryPrimitives.ReadSingleLittleEndian(data.Slice(36, 4)),
            GyroZ: BinaryPrimitives.ReadSingleLittleEndian(data.Slice(40, 4)),
            PosX: BinaryPrimitives.ReadSingleLittleEndian(data.Slice(44, 4)),
            PosY: BinaryPrimitives.ReadSingleLittleEndian(data.Slice(48, 4)),
            PosZ: BinaryPrimitives.ReadSingleLittleEndian(data.Slice(52, 4)),
            ButtonMask: BinaryPrimitives.ReadUInt32LittleEndian(data.Slice(56, 4)),
            LeftStickX: BinaryPrimitives.ReadInt16LittleEndian(data.Slice(60, 2)),
            LeftStickY: BinaryPrimitives.ReadInt16LittleEndian(data.Slice(62, 2)),
            CtrlGyroValid: hasExt && (flags & NexusProtocol.FlagCtrlGyroValid) != 0,
            CtrlQuatX: hasExt ? BinaryPrimitives.ReadSingleLittleEndian(data.Slice(64, 4)) : 0f,
            CtrlQuatY: hasExt ? BinaryPrimitives.ReadSingleLittleEndian(data.Slice(68, 4)) : 0f,
            CtrlQuatZ: hasExt ? BinaryPrimitives.ReadSingleLittleEndian(data.Slice(72, 4)) : 0f,
            CtrlQuatW: hasExt ? BinaryPrimitives.ReadSingleLittleEndian(data.Slice(76, 4)) : 1f,
            RightStickX: hasExt ? BinaryPrimitives.ReadSingleLittleEndian(data.Slice(80, 4)) : 0f,
            RightStickY: hasExt ? BinaryPrimitives.ReadSingleLittleEndian(data.Slice(84, 4)) : 0f
        );
        return true;
    }
}

public static class NexusControlCodec
{
    public static byte[] EncodeFrame(string jsonPayload)
    {
        byte[] body = Encoding.UTF8.GetBytes(jsonPayload);
        if (body.Length > NexusProtocol.MaxControlFrameBytes)
            throw new InvalidOperationException($"Frame too large: {body.Length}");

        byte[] frame = new byte[8 + body.Length];
        BinaryPrimitives.WriteUInt32LittleEndian(frame.AsSpan(0, 4), NexusProtocol.MagicLe);
        BinaryPrimitives.WriteInt32LittleEndian(frame.AsSpan(4, 4), body.Length);
        Buffer.BlockCopy(body, 0, frame, 8, body.Length);
        return frame;
    }

    public static async Task WriteFrameAsync(Stream stream, string jsonPayload, CancellationToken ct)
    {
        byte[] frame = EncodeFrame(jsonPayload);
        await stream.WriteAsync(frame, ct);
        await stream.FlushAsync(ct);
    }

    public static async Task<string> ReadFrameAsync(Stream stream, CancellationToken ct)
    {
        byte[] header = new byte[8];
        await ReadExactAsync(stream, header, ct);

        uint magic = BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(0, 4));
        if (magic != NexusProtocol.MagicLe)
            throw new InvalidDataException($"Invalid control magic 0x{magic:X8}");

        int length = BinaryPrimitives.ReadInt32LittleEndian(header.AsSpan(4, 4));
        if (length <= 0 || length > NexusProtocol.MaxControlFrameBytes)
            throw new InvalidDataException($"Invalid control frame length: {length}");

        byte[] body = new byte[length];
        await ReadExactAsync(stream, body, ct);
        return Encoding.UTF8.GetString(body);
    }

    public static byte[] EncodeDiscoveryDatagram(string jsonPayload)
    {
        byte[] prefix = Encoding.ASCII.GetBytes(NexusProtocol.MagicString);
        byte[] body = Encoding.UTF8.GetBytes(jsonPayload);
        byte[] outBuf = new byte[prefix.Length + body.Length];
        Buffer.BlockCopy(prefix, 0, outBuf, 0, prefix.Length);
        Buffer.BlockCopy(body, 0, outBuf, prefix.Length, body.Length);
        return outBuf;
    }

    public static string? DecodeDiscoveryDatagram(ReadOnlySpan<byte> data)
    {
        if (data.Length < 5) return null;
        if (Encoding.ASCII.GetString(data.Slice(0, 4)) != NexusProtocol.MagicString) return null;
        return Encoding.UTF8.GetString(data.Slice(4));
    }

    private static async Task ReadExactAsync(Stream stream, byte[] buffer, CancellationToken ct)
    {
        int offset = 0;
        while (offset < buffer.Length)
        {
            int read = await stream.ReadAsync(buffer.AsMemory(offset, buffer.Length - offset), ct);
            if (read == 0) throw new EndOfStreamException("Peer closed connection.");
            offset += read;
        }
    }
}
