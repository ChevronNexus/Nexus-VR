package com.nexusvr.mobile.network

import android.content.Context
import android.os.SystemClock
import com.nexusvr.mobile.controller.ControllerEngine
import com.nexusvr.mobile.device.DeviceProfileManager
import com.nexusvr.mobile.media.MediaCapabilityEngine
import com.nexusvr.mobile.media.NexusMediaReceiver
import com.nexusvr.mobile.protocol.ConnectionMode
import com.nexusvr.mobile.protocol.DiscoveredHost
import com.nexusvr.mobile.protocol.NexusControlCodec
import com.nexusvr.mobile.protocol.NexusProtocol
import com.nexusvr.mobile.tracking.TrackingEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.math.roundToInt

enum class ConnectionPhase(val label: String) {
    IDLE("Ready"),
    DISCOVERING("Scanning LAN..."),
    CONNECTING("Handshaking..."),
    CONNECTED("Connected"),
    BLOCKED("Blocked by Policy"),
    ERROR("Connection Failed")
}

data class ConnectionUiState(
    val phase: ConnectionPhase = ConnectionPhase.IDLE,
    val statusDetail: String = "Idle — ready to discover or connect to Windows host.",
    val connectedHostName: String? = null,
    val connectedIp: String? = null,
    val steamVrReady: Boolean = false,
    val rttMs: Int = 0,
    val packetsSent: Long = 0L,
    val trackingTxHz: Int = 0,
    val discoveredHosts: List<DiscoveredHost> = emptyList(),
    val isDiscovering: Boolean = false
)

/**
 * Milestone 3 Android Connection Engine.
 * Enforces USB Tethering / 5 GHz Wi-Fi policy, runs UDP :50499 host discovery,
 * maintains TCP :50500 control handshake + heartbeat RTT, and streams 200 Hz UDP :50501 telemetry.
 */
class NexusConnectionEngine(
    private val context: Context,
    private val deviceProfileManager: DeviceProfileManager,
    private val networkPolicyManager: NetworkPolicyManager,
    private val trackingEngine: TrackingEngine,
    private val controllerEngine: ControllerEngine,
    private val mediaCapabilityEngine: MediaCapabilityEngine,
    private val mediaReceiver: NexusMediaReceiver? = null
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(ConnectionUiState())
    val state: StateFlow<ConnectionUiState> = _state.asStateFlow()

    private var discoveryJob: Job? = null
    private var sessionJob: Job? = null
    private var trackingJob: Job? = null

    @Volatile
    private var activeTcpSocket: Socket? = null
    @Volatile
    private var activeTcpOut: OutputStream? = null
    @Volatile
    private var activeTrackingSocket: DatagramSocket? = null

    fun discoverHosts(autoConnectFirst: Boolean = false) {
        networkPolicyManager.refresh()
        val netState = networkPolicyManager.state.value
        if (!netState.activeMode.isAllowedForVr) {
            _state.value = _state.value.copy(
                phase = ConnectionPhase.BLOCKED,
                statusDetail = netState.policyMessage,
                isDiscovering = false
            )
            return
        }

        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            _state.value = _state.value.copy(
                phase = if (_state.value.phase == ConnectionPhase.CONNECTED) ConnectionPhase.CONNECTED else ConnectionPhase.DISCOVERING,
                statusDetail = "Scanning ${netState.activeMode.label} on UDP :${NexusProtocol.DEFAULT_DISCOVERY_PORT}...",
                isDiscovering = true
            )

            val found = linkedMapOf<String, DiscoveredHost>()
            val cfg = deviceProfileManager.config.value

            val discoverJson = JSONObject().apply {
                put("type", "DISCOVER_HOST")
                put("protocolVersion", NexusProtocol.PROTOCOL_VERSION)
                put("deviceName", cfg.deviceName)
            }.toString()
            val reqBytes = NexusControlCodec.encodeDiscoveryDatagram(discoverJson)

            // Build 1..2 UDP discovery sockets: one bound directly to the USB tether IP (if up) so Cellular/Wi-Fi default
            // routes never hijack packets, plus one standard wildcard socket for 5 GHz LAN broadcasts.
            val sockets = mutableListOf<DatagramSocket>()
            val usbIp = netState.usbIpAddress
            if (!usbIp.isNullOrBlank()) {
                runCatching {
                    val usbLocal = InetAddress.getByName(usbIp)
                    sockets.add(DatagramSocket(0, usbLocal).apply {
                        broadcast = true
                        soTimeout = 220
                    })
                }
            }
            runCatching {
                sockets.add(DatagramSocket().apply {
                    broadcast = true
                    soTimeout = 220
                })
            }

            try {
                val targets = networkPolicyManager.getEligibleDiscoveryTargets()
                for (sock in sockets) {
                    for (targetIp in targets) {
                        runCatching {
                            val addr = InetAddress.getByName(targetIp)
                            sock.send(DatagramPacket(reqBytes, reqBytes.size, addr, NexusProtocol.DEFAULT_DISCOVERY_PORT))
                        }
                    }
                }

                val deadlineMs = SystemClock.elapsedRealtime() + 1400L
                val rxBuf = ByteArray(2048)
                while (isActive && SystemClock.elapsedRealtime() < deadlineMs) {
                    for (sock in sockets) {
                        val pkt = DatagramPacket(rxBuf, rxBuf.size)
                        try {
                            sock.receive(pkt)
                            val jsonStr = NexusControlCodec.decodeDiscoveryDatagram(pkt.data, pkt.length) ?: continue
                            val obj = JSONObject(jsonStr)
                            if (obj.optString("type") == "HOST_ANNOUNCE") {
                                val senderIp = pkt.address.hostAddress ?: continue
                                val host = DiscoveredHost(
                                    hostName = obj.optString("hostName", senderIp),
                                    ipAddress = senderIp,
                                    controlPort = obj.optInt("controlPort", NexusProtocol.DEFAULT_CONTROL_PORT),
                                    trackingPort = obj.optInt("trackingPort", NexusProtocol.DEFAULT_TRACKING_PORT),
                                    videoPort = obj.optInt("videoPort", NexusProtocol.DEFAULT_VIDEO_PORT),
                                    steamVrReady = obj.optBoolean("steamVrReady", false)
                                )
                                found[senderIp] = host
                            }
                        } catch (_: SocketTimeoutException) {
                            // Continue waiting
                        } catch (_: Exception) {
                            // Ignore malformed packets
                        }
                    }
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    isDiscovering = false,
                    statusDetail = "Discovery error: ${e.message ?: "unknown"}"
                )
            } finally {
                sockets.forEach { runCatching { it.close() } }
            }

            val list = found.values.toList()
            val curPhase = if (_state.value.phase == ConnectionPhase.DISCOVERING) ConnectionPhase.IDLE else _state.value.phase
            _state.value = _state.value.copy(
                phase = curPhase,
                discoveredHosts = list,
                isDiscovering = false,
                statusDetail = if (list.isEmpty()) {
                    "No PC host found on :${NexusProtocol.DEFAULT_DISCOVERY_PORT}. Ensure Firewall allows TCP :50500 / UDP :50499 or enter PC IP."
                } else {
                    "Discovered ${list.size} PC host(s) on local link."
                }
            )

            if (autoConnectFirst && list.isNotEmpty()) {
                val first = list.first()
                deviceProfileManager.update {
                    it.copy(
                        pcHostIp = first.ipAddress,
                        controlPort = first.controlPort,
                        trackingPort = first.trackingPort,
                        videoPort = first.videoPort
                    )
                }
                connect(first.ipAddress)
            }
        }
    }

    fun connect(hostIpOverride: String? = null) {
        networkPolicyManager.refresh()
        val netState = networkPolicyManager.state.value
        if (!netState.activeMode.isAllowedForVr) {
            _state.value = _state.value.copy(
                phase = ConnectionPhase.BLOCKED,
                statusDetail = netState.policyMessage
            )
            return
        }

        val cfg = deviceProfileManager.config.value
        val targetIp = (hostIpOverride ?: cfg.pcHostIp).trim()
        if (targetIp.isEmpty()) {
            _state.value = _state.value.copy(
                phase = ConnectionPhase.ERROR,
                statusDetail = "PC Host IP address cannot be empty."
            )
            return
        }

        disconnectInternal()

        sessionJob = scope.launch {
            _state.value = _state.value.copy(
                phase = ConnectionPhase.CONNECTING,
                statusDetail = "Connecting to $targetIp:${cfg.controlPort} over ${netState.activeMode.label}...",
                connectedIp = targetIp,
                packetsSent = 0L,
                trackingTxHz = 0,
                rttMs = 0
            )

            try {
                val localUsbIp = networkPolicyManager.findUsbLocalIpForHost(targetIp)
                val socket = Socket()
                socket.tcpNoDelay = true
                socket.soTimeout = 4000
                if (!localUsbIp.isNullOrBlank()) {
                    // Bind TCP source onto the USB RNDIS/NCM interface IP so Cellular/Wi-Fi never routes around USB
                    runCatching { socket.bind(InetSocketAddress(InetAddress.getByName(localUsbIp), 0)) }
                }
                socket.connect(InetSocketAddress(targetIp, cfg.controlPort), 3000)
                activeTcpSocket = socket

                val outStream = socket.getOutputStream()
                val inStream = socket.getInputStream()
                activeTcpOut = outStream

                val helloJson = buildHelloClientJson(netState.activeMode, netState.wifiFrequencyMhz)
                NexusControlCodec.writeFrame(outStream, helloJson)

                val ackStr = NexusControlCodec.readFrame(inStream)
                val ack = JSONObject(ackStr)
                if (ack.optString("type") != "HELLO_ACK" || !ack.optBoolean("accepted", false)) {
                    throw IllegalStateException(ack.optString("message", "Host rejected handshake"))
                }

                val hostName = ack.optString("hostName", targetIp)
                val steamVrReady = ack.optBoolean("steamVrReady", false)
                val assignedTrackingPort = ack.optInt("assignedTrackingPort", cfg.trackingPort)

                _state.value = _state.value.copy(
                    phase = ConnectionPhase.CONNECTED,
                    connectedHostName = hostName,
                    connectedIp = targetIp,
                    steamVrReady = steamVrReady,
                    statusDetail = "Connected to $hostName • Streaming tracking UDP :$assignedTrackingPort"
                )

                // Launch media receiver on UDP :50502 / :50503 and high-rate UDP tracking telemetry loop
                mediaReceiver?.apply {
                    lowLatencyDecoderEnabled = cfg.lowLatencyDecoder
                    dropLateFramesEnabled = cfg.dropLateFrames
                    receivingFpsCap = cfg.receivingFpsCap.fps
                    start(cfg.videoPort, NexusProtocol.DEFAULT_AUDIO_PORT)
                }
                startTrackingTxLoop(targetIp, assignedTrackingPort)

                // Send START_VR_STREAM notification
                sendControlMessage(JSONObject().apply {
                    put("type", "START_VR_STREAM")
                    put("trackingPort", assignedTrackingPort)
                    put("videoPort", cfg.videoPort)
                    put("audioPort", NexusProtocol.DEFAULT_AUDIO_PORT)
                }.toString())

                // Switch socket timeout for responsive 1 Hz heartbeat loop
                socket.soTimeout = 3500
                while (isActive && !socket.isClosed) {
                    // Enforce strict connection policy mid-session
                    networkPolicyManager.refresh()
                    val liveMode = networkPolicyManager.state.value.activeMode
                    if (!liveMode.isAllowedForVr) {
                        _state.value = _state.value.copy(
                            phase = ConnectionPhase.BLOCKED,
                            statusDetail = "Session halted: ${liveMode.label}"
                        )
                        break
                    }

                    val t0 = SystemClock.elapsedRealtimeNanos()
                    val ping = JSONObject().apply {
                        put("type", "HEARTBEAT_PING")
                        put("clientTimeNs", t0)
                    }.toString()
                    NexusControlCodec.writeFrame(outStream, ping)

                    val replyStr = NexusControlCodec.readFrame(inStream)
                    val reply = JSONObject(replyStr)
                    if (reply.optString("type") == "HEARTBEAT_PONG") {
                        val t1 = SystemClock.elapsedRealtimeNanos()
                        val sentTs = reply.optLong("clientTimeNs", t0)
                        val rtt = ((t1 - sentTs) / 1_000_000.0).roundToInt().coerceAtLeast(1)
                        val steamReady = reply.optBoolean("steamVrReady", _state.value.steamVrReady)
                        _state.value = _state.value.copy(rttMs = rtt, steamVrReady = steamReady)
                    }

                    delay(1000L)
                }
            } catch (e: Exception) {
                if (_state.value.phase != ConnectionPhase.IDLE && _state.value.phase != ConnectionPhase.BLOCKED) {
                    _state.value = _state.value.copy(
                        phase = ConnectionPhase.ERROR,
                        statusDetail = "Link closed: ${e.message ?: "unreachable"}",
                        connectedHostName = null,
                        steamVrReady = false,
                        trackingTxHz = 0
                    )
                }
            } finally {
                mediaReceiver?.stop()
                stopTrackingTxLoop()
                closeSocketsOnly()
            }
        }
    }

    fun sendControlMessage(jsonPayload: String) {
        scope.launch {
            runCatching {
                activeTcpOut?.let { NexusControlCodec.writeFrame(it, jsonPayload) }
            }
        }
    }

    fun notifyRecenterToHost() {
        if (_state.value.phase != ConnectionPhase.CONNECTED) return
        sendControlMessage(JSONObject().apply {
            put("type", "RECENTER_REQUEST")
            put("timestampNs", SystemClock.elapsedRealtimeNanos())
        }.toString())
    }

    fun requestVideoKeyFrame() {
        if (_state.value.phase != ConnectionPhase.CONNECTED) return
        sendControlMessage(JSONObject().apply {
            put("type", "REQUEST_IDR")
            put("timestampNs", SystemClock.elapsedRealtimeNanos())
        }.toString())
    }

    fun setPcTestEnvironment(enabled: Boolean) {
        if (_state.value.phase != ConnectionPhase.CONNECTED) return
        sendControlMessage(JSONObject().apply {
            put("type", if (enabled) "START_ENV_FIRST_PERSON" else "STOP_ENV_FIRST_PERSON")
            put("timestampNs", SystemClock.elapsedRealtimeNanos())
        }.toString())
        if (enabled) {
            requestVideoKeyFrame()
        }
    }

    fun setDefaultPointerTarget(targetCode: Int) {
        if (_state.value.phase != ConnectionPhase.CONNECTED) return
        sendControlMessage(JSONObject().apply {
            put("type", "SET_POINTER_TARGET")
            put("target", targetCode.coerceIn(0, 2))
            put("timestampNs", SystemClock.elapsedRealtimeNanos())
        }.toString())
    }

    fun setStickPointerFallback(enabled: Boolean) {
        if (_state.value.phase != ConnectionPhase.CONNECTED) return
        sendControlMessage(JSONObject().apply {
            put("type", "SET_STICK_POINTER_AIM")
            put("enabled", if (enabled) 1 else 0)
            put("timestampNs", SystemClock.elapsedRealtimeNanos())
        }.toString())
    }

    fun recenterPointerAim() {
        if (_state.value.phase != ConnectionPhase.CONNECTED) return
        sendControlMessage(JSONObject().apply {
            put("type", "RECENTER_POINTER")
            put("timestampNs", SystemClock.elapsedRealtimeNanos())
        }.toString())
    }

    fun updateStreamProfile(receivingFpsCap: Int) {
        if (_state.value.phase != ConnectionPhase.CONNECTED) return
        val cfg = deviceProfileManager.config.value
        val effectiveFps = if (receivingFpsCap >= 30) receivingFpsCap else cfg.targetRefreshRateHz
        sendControlMessage(JSONObject().apply {
            put("type", "SET_STREAM_PROFILE")
            put("receivingFpsCap", effectiveFps)
            put("timestampNs", SystemClock.elapsedRealtimeNanos())
        }.toString())
    }

    fun disconnect() {
        disconnectInternal()
        _state.value = _state.value.copy(
            phase = ConnectionPhase.IDLE,
            statusDetail = "Disconnected cleanly.",
            connectedHostName = null,
            steamVrReady = false,
            rttMs = 0,
            trackingTxHz = 0
        )
    }

    private fun disconnectInternal() {
        sessionJob?.cancel()
        sessionJob = null
        mediaReceiver?.stop()
        stopTrackingTxLoop()
        closeSocketsOnly()
    }

    private fun closeSocketsOnly() {
        runCatching { activeTcpSocket?.close() }
        activeTcpSocket = null
        activeTcpOut = null
        runCatching { activeTrackingSocket?.close() }
        activeTrackingSocket = null
    }

    private fun startTrackingTxLoop(targetIp: String, trackingPort: Int) {
        stopTrackingTxLoop()
        trackingJob = scope.launch {
            var udpSock: DatagramSocket? = null
            try {
                val targetAddr = InetAddress.getByName(targetIp)
                val localUsbIp = networkPolicyManager.findUsbLocalIpForHost(targetIp)
                udpSock = if (!localUsbIp.isNullOrBlank()) {
                    DatagramSocket(0, InetAddress.getByName(localUsbIp)).apply { connect(targetAddr, trackingPort) }
                } else {
                    DatagramSocket().apply { connect(targetAddr, trackingPort) }
                }
                activeTrackingSocket = udpSock

                var seq = 0
                var totalSent = 0L
                var windowStartMs = SystemClock.elapsedRealtime()
                var windowPackets = 0

                while (isActive) {
                    val pkt = trackingEngine.buildTelemetryPacket(seq++, controllerEngine)
                    val bytes = pkt.toByteArray()
                    udpSock.send(DatagramPacket(bytes, bytes.size, targetAddr, trackingPort))

                    totalSent++
                    windowPackets++

                    val nowMs = SystemClock.elapsedRealtime()
                    val elapsed = nowMs - windowStartMs
                    if (elapsed >= 500L) {
                        val hz = ((windowPackets * 1000f) / elapsed).roundToInt()
                        _state.value = _state.value.copy(
                            packetsSent = totalSent,
                            trackingTxHz = hz
                        )
                        windowPackets = 0
                        windowStartMs = nowMs
                    }

                    // ~200 Hz telemetry cadence (5ms)
                    delay(5L)
                }
            } catch (_: Exception) {
                // Socket closed on disconnect
            } finally {
                runCatching { udpSock?.close() }
            }
        }
    }

    private fun stopTrackingTxLoop() {
        trackingJob?.cancel()
        trackingJob = null
        runCatching { activeTrackingSocket?.close() }
        activeTrackingSocket = null
    }

    private fun buildHelloClientJson(mode: ConnectionMode, wifiFreqMhz: Int): String {
        val cfg = deviceProfileManager.config.value
        val dm = context.resources.displayMetrics
        val hwCodecs = mediaCapabilityEngine.inspectHardwareDecoders()
            .filter { it.isHardwareAccelerated }
            .map { it.codecLabel }
            .distinct()

        return JSONObject().apply {
            put("type", "HELLO_CLIENT")
            put("protocolVersion", NexusProtocol.PROTOCOL_VERSION)
            put("deviceName", cfg.deviceName)
            put("connectionMode", mode.name)
            put("wifiFrequencyMhz", wifiFreqMhz)
            put("displayWidth", dm.widthPixels)
            put("displayHeight", dm.heightPixels)
            put("preferredRefreshHz", cfg.targetRefreshRateHz)
            put("receivingFpsCap", if (cfg.receivingFpsCap.fps >= 30) cfg.receivingFpsCap.fps else cfg.targetRefreshRateHz)
            put("defaultPointerTarget", cfg.defaultPointerHand.code)
            put("stickPointerAim", if (cfg.stickPointerFallbackEnabled) 1 else 0)
            put("supportedCodecs", JSONArray(hwCodecs))
            put("preferredCodec", cfg.codecPreference.name)
            put("targetBitrateMbps", cfg.targetBitrateMbps)
            put("ipdMm", cfg.ipdMm)
        }.toString()
    }
}
