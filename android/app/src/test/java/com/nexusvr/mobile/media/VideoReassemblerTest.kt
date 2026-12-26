package com.nexusvr.mobile.media

import com.nexusvr.mobile.protocol.NexusProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VideoReassemblerTest {

    private fun buildPacket(
        frameId: Int,
        fragIdx: Int,
        fragCount: Int,
        codec: Int,
        flags: Int,
        width: Int,
        height: Int,
        chunk: ByteArray
    ): ByteArray {
        val bb = ByteBuffer.allocate(NexusProtocol.VIDEO_FRAGMENT_HEADER_BYTES + chunk.size)
            .order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(NexusProtocol.MAGIC_LE)
        bb.put(NexusProtocol.PACKET_TYPE_VIDEO_FRAGMENT)
        bb.put(codec.toByte())
        bb.put(flags.toByte())
        bb.put(0)
        bb.putInt(frameId)
        bb.putShort(fragIdx.toShort())
        bb.putShort(fragCount.toShort())
        bb.putShort(width.toShort())
        bb.putShort(height.toShort())
        bb.putInt(chunk.size)
        bb.put(chunk)
        return bb.array()
    }

    @Test
    fun reassembler_combinesOutOfOrderFragmentsCleanly() {
        val reassembler = VideoFrameReassembler()
        val full = ByteArray(2500) { idx -> (idx and 0xFF).toByte() }
        val part0 = full.copyOfRange(0, 1000)
        val part1 = full.copyOfRange(1000, 2000)
        val part2 = full.copyOfRange(2000, 2500)

        val p2 = buildPacket(7, 2, 3, NexusProtocol.VIDEO_CODEC_HEVC, NexusProtocol.VIDEO_FLAG_KEYFRAME, 2400, 1080, part2)
        val p0 = buildPacket(7, 0, 3, NexusProtocol.VIDEO_CODEC_HEVC, NexusProtocol.VIDEO_FLAG_KEYFRAME, 2400, 1080, part0)
        val p1 = buildPacket(7, 1, 3, NexusProtocol.VIDEO_CODEC_HEVC, NexusProtocol.VIDEO_FLAG_KEYFRAME, 2400, 1080, part1)

        assertNull(reassembler.pushPacket(p2, p2.size))
        assertNull(reassembler.pushPacket(p0, p0.size))
        val completed = reassembler.pushPacket(p1, p1.size)

        assertNotNull(completed)
        assertEquals(7, completed!!.frameId)
        assertEquals(NexusProtocol.VIDEO_CODEC_HEVC, completed.codecId)
        assertEquals(true, completed.isKeyFrame)
        assertEquals(2400, completed.width)
        assertEquals(1080, completed.height)
        assertArrayEquals(full, completed.payload)
    }

    @Test
    fun reassembler_countsDroppedIncompleteFramesWhenWifiFragmentsLost() {
        val reassembler = VideoFrameReassembler()
        val chunk = ByteArray(100) { 1 }

        // Push 5 incomplete 2-fragment frames (missing fragment 1) -> oldest pruned after 4 in flight
        for (fid in 1..5) {
            val pkt = buildPacket(fid, 0, 2, NexusProtocol.VIDEO_CODEC_HEVC, 0, 1920, 1080, chunk)
            assertNull(reassembler.pushPacket(pkt, pkt.size))
        }
        assertEquals(1L, reassembler.droppedIncompleteFrames)
    }
}
