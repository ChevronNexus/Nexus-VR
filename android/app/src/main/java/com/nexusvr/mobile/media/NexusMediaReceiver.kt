package com.nexusvr.mobile.media

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.view.Surface
import com.nexusvr.mobile.protocol.NexusProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

data class MediaRxStats(
    val receivingVideo: Boolean = false,
    val videoFps: Int = 0,
    val codecLabel: String = "HEVC",
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val decodedFrames: Long = 0L,
    val droppedFrames: Long = 0L,
    val audioPackets: Long = 0L
)

/**
 * Milestone 6 Android Low-Latency Video & Audio Receiver.
 * - Listens on UDP :50502, reassembles fragmented Annex-B frames, and decodes via MediaCodec zero-copy to Surface.
 * - Listens on UDP :50503 and plays 48 kHz 16-bit Stereo PCM via low-latency AudioTrack.
 */
class NexusMediaReceiver {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _stats = MutableStateFlow(MediaRxStats())
    val stats: StateFlow<MediaRxStats> = _stats.asStateFlow()

    private val decoderLock = Any()
    private var videoSocket: DatagramSocket? = null
    private var audioSocket: DatagramSocket? = null
    private var videoJob: Job? = null
    private var audioJob: Job? = null

    @Volatile
    private var outputSurface: Surface? = null
    private var onRequestIdr: (() -> Unit)? = null

    @Volatile var lowLatencyDecoderEnabled: Boolean = true
    @Volatile var dropLateFramesEnabled: Boolean = true
    @Volatile var receivingFpsCap: Int = 0

    private var codec: MediaCodec? = null
    private var activeCodecId: Int = 0
    private var activeWidth: Int = 0
    private var activeHeight: Int = 0
    private var waitingForKeyFrame = true
    private var outputDrainThread: Thread? = null
    private val decoderRunning = AtomicBoolean(false)

    private var lastIdrRequestMs = 0L

    fun attachOutputSurface(surface: Surface, requestIdrCallback: () -> Unit) {
        synchronized(decoderLock) {
            releaseDecoderLocked()
            outputSurface = surface
            onRequestIdr = requestIdrCallback
            waitingForKeyFrame = true
        }
        requestIdrCallback()
    }

    fun detachOutputSurface() {
        synchronized(decoderLock) {
            outputSurface = null
            onRequestIdr = null
            releaseDecoderLocked()
        }
        _stats.value = _stats.value.copy(receivingVideo = false, videoFps = 0)
    }

    fun start(videoPort: Int = NexusProtocol.DEFAULT_VIDEO_PORT, audioPort: Int = NexusProtocol.DEFAULT_AUDIO_PORT) {
        stop()

        videoJob = scope.launch {
            runVideoRxLoop(videoPort)
        }
        audioJob = scope.launch {
            runAudioRxLoop(audioPort)
        }
    }

    fun stop() {
        videoJob?.cancel()
        audioJob?.cancel()
        videoJob = null
        audioJob = null

        runCatching { videoSocket?.close() }
        videoSocket = null
        runCatching { audioSocket?.close() }
        audioSocket = null

        synchronized(decoderLock) {
            releaseDecoderLocked()
        }
        _stats.value = MediaRxStats()
    }

    private fun runVideoRxLoop(videoPort: Int) {
        val reassembler = VideoFrameReassembler()
        var sock: DatagramSocket? = null
        try {
            sock = DatagramSocket(videoPort).apply {
                reuseAddress = true
                receiveBufferSize = 4 * 1024 * 1024
                soTimeout = 1000
            }
            videoSocket = sock

            val buf = ByteArray(2048)
            val pkt = DatagramPacket(buf, buf.size)
            var totalDecoded = 0L
            var windowFrames = 0
            var windowStartMs = SystemClock.elapsedRealtime()
            var lastFrameMs = 0L

            while (scope.isActive && !Thread.currentThread().isInterrupted && !sock.isClosed) {
                try {
                    sock.receive(pkt)
                } catch (_: java.net.SocketTimeoutException) {
                    val now = SystemClock.elapsedRealtime()
                    if (lastFrameMs > 0L && now - lastFrameMs > 1200L) {
                        _stats.value = _stats.value.copy(receivingVideo = false, videoFps = 0)
                    }
                    continue
                }

                val prevDrops = reassembler.droppedIncompleteFrames
                val frame = reassembler.pushPacket(pkt.data, pkt.length)
                if (reassembler.droppedIncompleteFrames > prevDrops) {
                    // A UDP video frame lost packets over Wi-Fi; pause P-frame decode & request clean IDR
                    synchronized(decoderLock) {
                        waitingForKeyFrame = true
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastIdrRequestMs > 250L) {
                        lastIdrRequestMs = now
                        onRequestIdr?.invoke()
                    }
                }
                if (frame == null) continue
                lastFrameMs = SystemClock.elapsedRealtime()

                if (feedFrameToDecoder(frame)) {
                    totalDecoded++
                    windowFrames++
                } else if (waitingForKeyFrame) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastIdrRequestMs > 250L) {
                        lastIdrRequestMs = now
                        onRequestIdr?.invoke()
                    }
                }

                val nowMs = SystemClock.elapsedRealtime()
                val elapsed = nowMs - windowStartMs
                if (elapsed >= 500L) {
                    val fps = ((windowFrames * 1000f) / elapsed).toInt()
                    windowFrames = 0
                    windowStartMs = nowMs
                    _stats.value = _stats.value.copy(
                        receivingVideo = true,
                        videoFps = fps,
                        codecLabel = codecLabelForId(frame.codecId),
                        videoWidth = frame.width,
                        videoHeight = frame.height,
                        decodedFrames = totalDecoded,
                        droppedFrames = reassembler.droppedIncompleteFrames
                    )
                }
            }
        } catch (_: Exception) {
            // Closed cleanly on stop()
        } finally {
            runCatching { sock?.close() }
        }
    }

    private fun feedFrameToDecoder(frame: CompletedVideoFrame): Boolean {
        val surface = outputSurface ?: return false
        if (frame.payload.isEmpty() || frame.width < 320 || frame.height < 240) return false

        synchronized(decoderLock) {
            if (codec == null || activeCodecId != frame.codecId || activeWidth != frame.width || activeHeight != frame.height) {
                if (!frame.isKeyFrame && !looksLikeKeyFrame(frame.codecId, frame.payload)) {
                    waitingForKeyFrame = true
                    return false
                }
                if (!createDecoderLocked(frame.codecId, frame.width, frame.height, surface)) {
                    return false
                }
                waitingForKeyFrame = false
            }

            if (waitingForKeyFrame) {
                if (!frame.isKeyFrame && !looksLikeKeyFrame(frame.codecId, frame.payload)) {
                    return false
                }
                waitingForKeyFrame = false
            }

            val mc = codec ?: return false
            val inIdx = try {
                mc.dequeueInputBuffer(8_000L)
            } catch (_: Exception) {
                releaseDecoderLocked()
                waitingForKeyFrame = true
                return false
            }

            if (inIdx < 0) return false
            val inBuf = mc.getInputBuffer(inIdx) ?: return false
            inBuf.clear()
            if (frame.payload.size > inBuf.capacity()) {
                mc.queueInputBuffer(inIdx, 0, 0, 0L, 0)
                return false
            }
            inBuf.put(frame.payload)
            val ptsUs = SystemClock.elapsedRealtimeNanos() / 1000L
            val flags = if (frame.isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            try {
                mc.queueInputBuffer(inIdx, 0, frame.payload.size, ptsUs, flags)
                return true
            } catch (_: Exception) {
                releaseDecoderLocked()
                waitingForKeyFrame = true
                return false
            }
        }
    }

    private fun createDecoderLocked(codecId: Int, width: Int, height: Int, surface: Surface): Boolean {
        releaseDecoderLocked()

        val mime = when (codecId) {
            NexusProtocol.VIDEO_CODEC_HEVC -> MediaFormat.MIMETYPE_VIDEO_HEVC
            NexusProtocol.VIDEO_CODEC_AV1 -> "video/av01"
            else -> MediaFormat.MIMETYPE_VIDEO_AVC
        }

        return try {
            val mc = MediaCodec.createDecoderByType(mime)
            val format = MediaFormat.createVideoFormat(mime, width, height).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && lowLatencyDecoderEnabled) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                val opRate = if (receivingFpsCap in 30..240) receivingFpsCap else Short.MAX_VALUE.toInt()
                setInteger(MediaFormat.KEY_OPERATING_RATE, opRate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
            }
            mc.configure(format, surface, null, 0)
            mc.start()

            codec = mc
            activeCodecId = codecId
            activeWidth = width
            activeHeight = height
            decoderRunning.set(true)

            outputDrainThread = Thread({
                val info = MediaCodec.BufferInfo()
                val peekInfo = MediaCodec.BufferInfo()
                while (decoderRunning.get()) {
                    var outIdx = try {
                        mc.dequeueOutputBuffer(info, 15_000L)
                    } catch (_: Exception) {
                        break
                    }
                    if (outIdx >= 0) {
                        if (dropLateFramesEnabled) {
                            var skipped = 0
                            while (skipped < 4) {
                                val newerIdx = runCatching { mc.dequeueOutputBuffer(peekInfo, 0L) }.getOrDefault(-1)
                                if (newerIdx >= 0) {
                                    runCatching { mc.releaseOutputBuffer(outIdx, false) }
                                    outIdx = newerIdx
                                    skipped++
                                } else {
                                    break
                                }
                            }
                        }
                        try {
                            mc.releaseOutputBuffer(outIdx, true)
                        } catch (_: Exception) {
                            break
                        }
                    }
                }
            }, "NexusMediaCodecDrain").apply {
                isDaemon = true
                priority = Thread.MAX_PRIORITY
                start()
            }
            true
        } catch (_: Exception) {
            releaseDecoderLocked()
            false
        }
    }

    private fun releaseDecoderLocked() {
        decoderRunning.set(false)
        outputDrainThread?.let { t ->
            runCatching { t.join(120L) }
        }
        outputDrainThread = null

        codec?.let { mc ->
            runCatching { mc.stop() }
            runCatching { mc.release() }
        }
        codec = null
        activeCodecId = 0
        activeWidth = 0
        activeHeight = 0
        waitingForKeyFrame = true
    }

    private fun runAudioRxLoop(audioPort: Int) {
        var sock: DatagramSocket? = null
        var track: AudioTrack? = null
        try {
            sock = DatagramSocket(audioPort).apply {
                reuseAddress = true
                soTimeout = 1000
            }
            audioSocket = sock

            val buf = ByteArray(4096 + NexusProtocol.AUDIO_PACKET_HEADER_BYTES)
            val pkt = DatagramPacket(buf, buf.size)
            var totalAudioPkts = 0L

            while (scope.isActive && !Thread.currentThread().isInterrupted && !sock.isClosed) {
                try {
                    sock.receive(pkt)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                }

                if (pkt.length < NexusProtocol.AUDIO_PACKET_HEADER_BYTES) continue
                val bb = ByteBuffer.wrap(pkt.data, 0, pkt.length).order(ByteOrder.LITTLE_ENDIAN)
                if (bb.getInt() != NexusProtocol.MAGIC_LE) continue
                if (bb.get() != NexusProtocol.PACKET_TYPE_AUDIO_PCM) continue

                val channels = bb.get().toInt() and 0xFF
                val bits = bb.getShort().toInt() and 0xFFFF
                val sampleRate = bb.getInt()
                bb.getInt() // seq
                val payloadBytes = bb.getInt()

                if (bits != 16 || sampleRate <= 0 || payloadBytes <= 0 ||
                    NexusProtocol.AUDIO_PACKET_HEADER_BYTES + payloadBytes > pkt.length
                ) {
                    continue
                }

                if (track == null) {
                    val chMask = if (channels <= 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
                    val minBuf = AudioTrack.getMinBufferSize(sampleRate, chMask, AudioFormat.ENCODING_PCM_16BIT)
                    val builder = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_GAME)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sampleRate)
                                .setChannelMask(chMask)
                                .build()
                        )
                        .setBufferSizeInBytes((minBuf * 2).coerceAtLeast(4096))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    }
                    track = builder.build().apply { play() }
                }

                track?.write(pkt.data, NexusProtocol.AUDIO_PACKET_HEADER_BYTES, payloadBytes)
                totalAudioPkts++
                if ((totalAudioPkts and 0x1FL) == 0L) {
                    _stats.value = _stats.value.copy(audioPackets = totalAudioPkts)
                }
            }
        } catch (_: Exception) {
            // Closed cleanly on stop()
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
            runCatching { sock?.close() }
        }
    }

    private fun looksLikeKeyFrame(codecId: Int, data: ByteArray): Boolean {
        if (data.size < 6) return false
        var i = 0
        while (i + 4 < data.size && i < 64) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                val startLen = when {
                    data[i + 2].toInt() == 1 -> 3
                    data[i + 2].toInt() == 0 && i + 3 < data.size && data[i + 3].toInt() == 1 -> 4
                    else -> 0
                }
                if (startLen > 0 && i + startLen < data.size) {
                    val hdr = data[i + startLen].toInt() and 0xFF
                    if (codecId == NexusProtocol.VIDEO_CODEC_HEVC) {
                        val nalType = (hdr shr 1) and 0x3F
                        if (nalType in 16..21 || nalType in 32..34) return true
                    } else if (codecId == NexusProtocol.VIDEO_CODEC_H264) {
                        val nalType = hdr and 0x1F
                        if (nalType == 5 || nalType == 7 || nalType == 8) return true
                    }
                }
            }
            i++
        }
        return false
    }

    private fun codecLabelForId(codecId: Int): String = when (codecId) {
        NexusProtocol.VIDEO_CODEC_HEVC -> "HEVC"
        NexusProtocol.VIDEO_CODEC_AV1 -> "AV1"
        else -> "H.264"
    }
}
