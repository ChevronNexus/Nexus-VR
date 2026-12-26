package com.nexusvr.mobile

import com.nexusvr.mobile.protocol.NexusControlCodec
import com.nexusvr.mobile.protocol.NexusProtocol
import com.nexusvr.mobile.protocol.TrackingTelemetryPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NexusProtocolTest {

    @Test
    fun trackingPacket_serializesFixed64BytesLittleEndian() {
        val pkt = TrackingTelemetryPacket(
            sequence = 42,
            timestampNs = 1234567890L,
            trackingFlags = NexusProtocol.FLAG_3DOF_VALID,
            quatX = 0.1f,
            quatY = 0.2f,
            quatZ = 0.3f,
            quatW = 0.9f,
            gyroX = 0.01f,
            gyroY = -0.02f,
            gyroZ = 0.03f,
            buttonMask = 0x05,
            leftStickX = 16000,
            leftStickY = -16000
        )

        val bytes = pkt.toByteArray()
        assertEquals(NexusProtocol.TRACKING_PACKET_SIZE_BYTES, bytes.size)

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(NexusProtocol.MAGIC_LE, buf.getInt())
        assertEquals(NexusProtocol.PACKET_TYPE_HEAD_POSE, buf.get())
        assertEquals(NexusProtocol.FLAG_3DOF_VALID.toByte(), buf.get())
        assertEquals(42.toShort(), buf.getShort())
        assertEquals(1234567890L, buf.getLong())
        assertEquals(0.1f, buf.getFloat(), 1e-6f)
        assertEquals(0.2f, buf.getFloat(), 1e-6f)
        assertEquals(0.3f, buf.getFloat(), 1e-6f)
        assertEquals(0.9f, buf.getFloat(), 1e-6f)
    }

    @Test
    fun extendedTrackingPacket_serializes88BytesWithControllerGyro() {
        val pkt = TrackingTelemetryPacket(
            sequence = 77,
            timestampNs = 987654321L,
            trackingFlags = NexusProtocol.FLAG_3DOF_VALID or NexusProtocol.FLAG_CTRL_GYRO_VALID,
            quatX = 0f, quatY = 0f, quatZ = 0f, quatW = 1f,
            gyroX = 0f, gyroY = 0f, gyroZ = 0f,
            ctrlQuatX = 0.1f, ctrlQuatY = 0.2f, ctrlQuatZ = 0.3f, ctrlQuatW = 0.9f,
            rightStickX = 16384,
            rightStickY = -16384,
            includeExtendedCtrlPose = true
        )
        val bytes = pkt.toByteArray()
        assertEquals(NexusProtocol.EXTENDED_TRACKING_PACKET_SIZE_BYTES, bytes.size)

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(4)
        assertEquals(NexusProtocol.PACKET_TYPE_HEAD_AND_CTRL_POSE, buf.get())
        buf.position(64)
        assertEquals(0.1f, buf.getFloat(), 1e-6f)
        assertEquals(0.2f, buf.getFloat(), 1e-6f)
        assertEquals(0.3f, buf.getFloat(), 1e-6f)
        assertEquals(0.9f, buf.getFloat(), 1e-6f)
        assertEquals(16384f / 32767f, buf.getFloat(), 1e-4f)
        assertEquals(-16384f / 32767f, buf.getFloat(), 1e-4f)
    }

    @Test
    fun controlCodec_encodesAndDecodesFramedJsonPayload() {
        val sampleJson = """{"type":"HELLO_CLIENT","protocolVersion":1}"""
        val out = ByteArrayOutputStream()
        NexusControlCodec.writeFrame(out, sampleJson)

        val decoded = NexusControlCodec.readFrame(ByteArrayInputStream(out.toByteArray()))
        assertEquals(sampleJson, decoded)
    }

    @Test
    fun discoveryDatagram_validatesMagicPrefix() {
        val json = """{"type":"HOST_ANNOUNCE","hostName":"TestPC"}"""
        val dgram = NexusControlCodec.encodeDiscoveryDatagram(json)
        val decoded = NexusControlCodec.decodeDiscoveryDatagram(dgram, dgram.size)
        assertNotNull(decoded)
        assertEquals(json, decoded)

        val invalid = "BAD1{}".toByteArray()
        assertNull(NexusControlCodec.decodeDiscoveryDatagram(invalid, invalid.size))
    }
}
