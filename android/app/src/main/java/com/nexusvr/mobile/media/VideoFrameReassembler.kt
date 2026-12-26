package com.nexusvr.mobile.media

import com.nexusvr.mobile.protocol.NexusProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class CompletedVideoFrame(
    val frameId: Int,
    val codecId: Int,
    val isKeyFrame: Boolean,
    val hasConfig: Boolean,
    val width: Int,
    val height: Int,
    val payload: ByteArray
)

/**
 * Pure Kotlin reassembler for fragmented UDP :50502 video packets.
 * Keeps up to 4 concurrent frames in flight and drops older incomplete frames cleanly
 * to ensure minimum latency without blocking on lost UDP packets.
 */
class VideoFrameReassembler {

    private class PendingFrame(
        val frameId: Int,
        val codecId: Int,
        val isKeyFrame: Boolean,
        val hasConfig: Boolean,
        val width: Int,
        val height: Int,
        val totalFragments: Int
    ) {
        val chunks = arrayOfNulls<ByteArray>(totalFragments)
        var receivedCount = 0
        var totalPayloadBytes = 0
    }

    private val pending = LinkedHashMap<Int, PendingFrame>()
    var droppedIncompleteFrames: Long = 0L
        private set

    fun pushPacket(data: ByteArray, length: Int): CompletedVideoFrame? {
        if (length < NexusProtocol.VIDEO_FRAGMENT_HEADER_BYTES) return null
        val bb = ByteBuffer.wrap(data, 0, length).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.getInt()
        if (magic != NexusProtocol.MAGIC_LE) return null

        val packetType = bb.get()
        if (packetType != NexusProtocol.PACKET_TYPE_VIDEO_FRAGMENT) return null

        val codecId = bb.get().toInt() and 0xFF
        val flags = bb.get().toInt() and 0xFF
        bb.get() // reserved
        val frameId = bb.getInt()
        val fragIdx = bb.getShort().toInt() and 0xFFFF
        val fragCount = bb.getShort().toInt() and 0xFFFF
        val width = bb.getShort().toInt() and 0xFFFF
        val height = bb.getShort().toInt() and 0xFFFF
        val payloadBytes = bb.getInt()

        if (fragCount <= 0 || fragCount > 512 || fragIdx >= fragCount) return null
        if (payloadBytes < 0 || NexusProtocol.VIDEO_FRAGMENT_HEADER_BYTES + payloadBytes > length) return null

        val chunk = ByteArray(payloadBytes)
        if (payloadBytes > 0) {
            System.arraycopy(data, NexusProtocol.VIDEO_FRAGMENT_HEADER_BYTES, chunk, 0, payloadBytes)
        }

        val entry = pending.getOrPut(frameId) {
            // Prune oldest frames if > 4 in flight
            while (pending.size >= 4) {
                val oldestKey = pending.keys.first()
                pending.remove(oldestKey)
                droppedIncompleteFrames++
            }
            PendingFrame(
                frameId = frameId,
                codecId = codecId,
                isKeyFrame = (flags and NexusProtocol.VIDEO_FLAG_KEYFRAME) != 0,
                hasConfig = (flags and NexusProtocol.VIDEO_FLAG_CONFIG) != 0,
                width = width,
                height = height,
                totalFragments = fragCount
            )
        }

        if (entry.chunks[fragIdx] == null) {
            entry.chunks[fragIdx] = chunk
            entry.receivedCount++
            entry.totalPayloadBytes += payloadBytes
        }

        if (entry.receivedCount < entry.totalFragments) {
            return null
        }

        pending.remove(frameId)
        val assembled = ByteArray(entry.totalPayloadBytes)
        var offset = 0
        for (c in entry.chunks) {
            if (c == null) return null
            System.arraycopy(c, 0, assembled, offset, c.size)
            offset += c.size
        }

        return CompletedVideoFrame(
            frameId = entry.frameId,
            codecId = entry.codecId,
            isKeyFrame = entry.isKeyFrame,
            hasConfig = entry.hasConfig,
            width = entry.width,
            height = entry.height,
            payload = assembled
        )
    }

    fun reset() {
        pending.clear()
    }
}
