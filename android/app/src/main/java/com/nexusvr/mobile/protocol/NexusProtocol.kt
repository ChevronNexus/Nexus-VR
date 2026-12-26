package com.nexusvr.mobile.protocol

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Shared NexusVR Protocol v1 constants, control frame codecs, and binary packet serializers.
 * Keeps Android Phase 1 strictly aligned with the upcoming Windows Phase 2 host.
 */
object NexusProtocol {
    const val PROTOCOL_VERSION = 1
    const val MAGIC_STRING = "NVR1"
    const val MAGIC_LE = 0x3152564E // "NVR1" in Little-Endian

    const val DEFAULT_DISCOVERY_PORT = 50499
    const val DEFAULT_CONTROL_PORT = 50500
    const val DEFAULT_TRACKING_PORT = 50501
    const val DEFAULT_VIDEO_PORT = 50502
    const val DEFAULT_AUDIO_PORT = 50503

    const val MAX_CONTROL_FRAME_BYTES = 65536

    const val PACKET_TYPE_HEAD_POSE: Byte = 0x01
    const val PACKET_TYPE_HEAD_AND_CTRL_POSE: Byte = 0x02
    const val PACKET_TYPE_VIDEO_FRAGMENT: Byte = 0x10
    const val PACKET_TYPE_AUDIO_PCM: Byte = 0x20
    const val TRACKING_PACKET_SIZE_BYTES = 64
    const val EXTENDED_TRACKING_PACKET_SIZE_BYTES = 88
    const val VIDEO_FRAGMENT_HEADER_BYTES = 24
    const val AUDIO_PACKET_HEADER_BYTES = 20

    const val VIDEO_CODEC_H264: Int = 1
    const val VIDEO_CODEC_HEVC: Int = 2
    const val VIDEO_CODEC_AV1: Int = 3

    const val VIDEO_FLAG_KEYFRAME = 1 shl 0
    const val VIDEO_FLAG_CONFIG = 1 shl 1

    const val FLAG_3DOF_VALID = 1 shl 0
    const val FLAG_6DOF_VALID = 1 shl 1
    const val FLAG_RECENTER_PULSE = 1 shl 2
    const val FLAG_CTRL_GYRO_VALID = 1 shl 3

    // Controller Button Bitmasks (32-bit packed buttonMask)
    const val BTN_TRIGGER = 1 shl 0
    const val BTN_GRIP = 1 shl 1
    const val BTN_A = 1 shl 2
    const val BTN_B = 1 shl 3
    const val BTN_X = 1 shl 4
    const val BTN_Y = 1 shl 5
    const val BTN_MENU = 1 shl 6
    const val BTN_THUMB_L = 1 shl 7
    const val BTN_THUMB_R = 1 shl 8
    const val BTN_DPAD_UP = 1 shl 9
    const val BTN_DPAD_DOWN = 1 shl 10
    const val BTN_DPAD_LEFT = 1 shl 11
    const val BTN_DPAD_RIGHT = 1 shl 12
}

enum class ConnectionMode(val label: String, val isAllowedForVr: Boolean) {
    USB_TETHER("Wired USB-C (IP Tethering)", true),
    WIFI_5GHZ("5 GHz Local Wi-Fi", true),
    REJECTED_24GHZ("2.4 GHz Wi-Fi (Blocked)", false),
    WIFI_BAND_UNKNOWN("Wi-Fi Band Unverified", false),
    DISCONNECTED("Disconnected", false)
}

data class DiscoveredHost(
    val hostName: String,
    val ipAddress: String,
    val controlPort: Int = NexusProtocol.DEFAULT_CONTROL_PORT,
    val trackingPort: Int = NexusProtocol.DEFAULT_TRACKING_PORT,
    val videoPort: Int = NexusProtocol.DEFAULT_VIDEO_PORT,
    val steamVrReady: Boolean = false
)

/**
 * Little-Endian TCP control frame & UDP discovery packet encoder/decoder.
 * Frame layout: [uint32 magic "NVR1" LE][uint32 length LE][UTF-8 JSON payload]
 */
object NexusControlCodec {

    fun encodeFrame(jsonPayload: String): ByteArray {
        val body = jsonPayload.toByteArray(StandardCharsets.UTF_8)
        require(body.size <= NexusProtocol.MAX_CONTROL_FRAME_BYTES) {
            "Control frame exceeds max size (${body.size})"
        }
        return ByteBuffer.allocate(8 + body.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(NexusProtocol.MAGIC_LE)
            .putInt(body.size)
            .put(body)
            .array()
    }

    fun writeFrame(output: OutputStream, jsonPayload: String) {
        output.write(encodeFrame(jsonPayload))
        output.flush()
    }

    fun readFrame(input: InputStream): String {
        val header = ByteArray(8)
        readFully(input, header)
        val hb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val magic = hb.getInt()
        if (magic != NexusProtocol.MAGIC_LE) {
            throw IllegalStateException("Invalid control frame magic: 0x${magic.toString(16)}")
        }
        val length = hb.getInt()
        if (length <= 0 || length > NexusProtocol.MAX_CONTROL_FRAME_BYTES) {
            throw IllegalStateException("Invalid control frame length: $length")
        }
        val body = ByteArray(length)
        readFully(input, body)
        return String(body, StandardCharsets.UTF_8)
    }

    fun encodeDiscoveryDatagram(jsonPayload: String): ByteArray {
        val prefix = NexusProtocol.MAGIC_STRING.toByteArray(StandardCharsets.US_ASCII)
        val body = jsonPayload.toByteArray(StandardCharsets.UTF_8)
        return prefix + body
    }

    fun decodeDiscoveryDatagram(data: ByteArray, length: Int): String? {
        if (length < 5) return null
        val prefix = String(data, 0, 4, StandardCharsets.US_ASCII)
        if (prefix != NexusProtocol.MAGIC_STRING) return null
        return String(data, 4, length - 4, StandardCharsets.UTF_8)
    }

    private fun readFully(input: InputStream, dest: ByteArray) {
        var offset = 0
        while (offset < dest.size) {
            val read = input.read(dest, offset, dest.size - offset)
            if (read == -1) throw EOFException("Stream closed while reading frame")
            offset += read
        }
    }
}

/**
 * 64-byte fixed telemetry packet transmitted over UDP :50501 to Windows DeviceManager.
 */
data class TrackingTelemetryPacket(
    val sequence: Int,
    val timestampNs: Long,
    val trackingFlags: Int,
    val quatX: Float,
    val quatY: Float,
    val quatZ: Float,
    val quatW: Float,
    val gyroX: Float,
    val gyroY: Float,
    val gyroZ: Float,
    val posX: Float = 0f,
    val posY: Float = 0f,
    val posZ: Float = 0f,
    val buttonMask: Int = 0,
    val leftStickX: Short = 0,
    val leftStickY: Short = 0,
    val ctrlQuatX: Float = 0f,
    val ctrlQuatY: Float = 0f,
    val ctrlQuatZ: Float = 0f,
    val ctrlQuatW: Float = 1f,
    val rightStickX: Short = 0,
    val rightStickY: Short = 0,
    val includeExtendedCtrlPose: Boolean = false
) {
    fun toByteArray(): ByteArray {
        val useExt = includeExtendedCtrlPose || (trackingFlags and NexusProtocol.FLAG_CTRL_GYRO_VALID) != 0
        val size = if (useExt) {
            NexusProtocol.EXTENDED_TRACKING_PACKET_SIZE_BYTES
        } else {
            NexusProtocol.TRACKING_PACKET_SIZE_BYTES
        }
        val buffer = ByteBuffer.allocate(size)
            .order(ByteOrder.LITTLE_ENDIAN)

        buffer.putInt(NexusProtocol.MAGIC_LE)
        buffer.put(if (useExt) NexusProtocol.PACKET_TYPE_HEAD_AND_CTRL_POSE else NexusProtocol.PACKET_TYPE_HEAD_POSE)
        buffer.put(trackingFlags.toByte())
        buffer.putShort((sequence and 0xFFFF).toShort())
        buffer.putLong(timestampNs)
        buffer.putFloat(quatX)
        buffer.putFloat(quatY)
        buffer.putFloat(quatZ)
        buffer.putFloat(quatW)
        buffer.putFloat(gyroX)
        buffer.putFloat(gyroY)
        buffer.putFloat(gyroZ)
        buffer.putFloat(posX)
        buffer.putFloat(posY)
        buffer.putFloat(posZ)
        buffer.putInt(buttonMask)
        buffer.putShort(leftStickX)
        buffer.putShort(leftStickY)

        if (useExt) {
            buffer.putFloat(ctrlQuatX)
            buffer.putFloat(ctrlQuatY)
            buffer.putFloat(ctrlQuatZ)
            buffer.putFloat(ctrlQuatW)
            buffer.putFloat(rightStickX / 32767f)
            buffer.putFloat(rightStickY / 32767f)
        }

        return buffer.array()
    }
}
