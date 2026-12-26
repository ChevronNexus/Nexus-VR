package com.nexusvr.mobile.network

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.nexusvr.mobile.protocol.ConnectionMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

data class NetworkInterfaceEntry(
    val name: String,
    val ipv4Address: String,
    val isUp: Boolean,
    val isUsbLike: Boolean
)

data class NetworkPolicyState(
    val activeMode: ConnectionMode = ConnectionMode.DISCONNECTED,
    val usbTetherDetected: Boolean = false,
    val usbInterfaceName: String? = null,
    val usbIpAddress: String? = null,
    val wifiConnected: Boolean = false,
    val wifiFrequencyMhz: Int = -1,
    val wifiIpAddress: String? = null,
    val policyMessage: String = "Connect via USB-C Tethering or 5 GHz Wi-Fi.",
    val interfaces: List<NetworkInterfaceEntry> = emptyList()
)

/**
 * Enforces the Nexus VR Connection Policy:
 * - Allowed: Wired USB Tethering (IP) & Local 5 GHz Wi-Fi (>= 4900 MHz)
 * - Rejected: 2.4 GHz Wi-Fi, Bluetooth Networking, Cellular Data, Cloud Relays
 */
class NetworkPolicyManager(private val context: Context) {

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private val _state = MutableStateFlow(NetworkPolicyState())
    val state: StateFlow<NetworkPolicyState> = _state.asStateFlow()

    private var monitoringStarted = false

    fun startMonitoring() {
        if (monitoringStarted) return
        monitoringStarted = true
        refresh()

        runCatching {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .build()
            connectivityManager.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = refresh()
                override fun onLost(network: Network) = refresh()
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refresh()
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = refresh()
            })
        }

        // Also react immediately when Android toggles USB Tethering (RNDIS / NCM)
        runCatching {
            val filter = IntentFilter().apply {
                addAction("android.net.conn.TETHER_STATE_CHANGED")
                addAction("android.hardware.usb.action.USB_STATE")
                addAction(ConnectivityManager.CONNECTIVITY_ACTION)
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    refresh()
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
        }
    }

    fun refresh() {
        val allInterfaces = enumerateIpv4Interfaces()
        val usbInterface = allInterfaces.firstOrNull { it.isUsbLike && it.isUp }

        val activeNetwork = connectivityManager.activeNetwork
        val activeCaps = activeNetwork?.let { connectivityManager.getNetworkCapabilities(it) }

        @Suppress("DEPRECATION")
        val allCaps = connectivityManager.allNetworks
            .mapNotNull { runCatching { connectivityManager.getNetworkCapabilities(it) }.getOrNull() }

        val hasEthernet = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true ||
            allCaps.any { it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) }
        val wifiCaps = if (activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
            activeCaps
        } else {
            allCaps.firstOrNull { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
        }
        val hasWifi = wifiCaps != null

        val wifiInterface = allInterfaces.firstOrNull {
            it.isUp && (it.name.startsWith("wlan") || it.name.startsWith("wifi"))
        }
        val wifiFreq = if (hasWifi) resolveWifiFrequencyMhz(wifiCaps) else -1

        val hasCellularOnly = (activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) &&
            !hasWifi && !hasEthernet && usbInterface == null

        val effectiveWiredIf = usbInterface ?: allInterfaces.firstOrNull {
            it.isUp && (it.name.startsWith("eth") || it.name.startsWith("enx"))
        }
        val wiredReady = usbInterface != null || hasEthernet

        val (mode, message) = when {
            wiredReady -> {
                ConnectionMode.USB_TETHER to
                    "Wired USB Tethering ready (${effectiveWiredIf?.name ?: "usb"}: ${effectiveWiredIf?.ipv4Address ?: "active"})."
            }
            hasWifi && wifiFreq >= 4900 -> {
                ConnectionMode.WIFI_5GHZ to
                    "5 GHz Local Wi-Fi verified ($wifiFreq MHz). Ready for low-latency LAN streaming."
            }
            hasWifi && wifiFreq in 2000..2800 -> {
                ConnectionMode.REJECTED_24GHZ to
                    "2.4 GHz Wi-Fi detected ($wifiFreq MHz). Blocked by Nexus VR Policy — switch to 5 GHz Wi-Fi or USB-C."
            }
            hasWifi && wifiFreq <= 0 -> {
                ConnectionMode.WIFI_BAND_UNKNOWN to
                    "Wi-Fi connected, but band could not be read. Grant Location permission to verify 5 GHz."
            }
            hasCellularOnly -> {
                ConnectionMode.DISCONNECTED to
                    "Mobile data detected. Cellular/cloud streaming is disabled by Nexus VR Policy."
            }
            else -> {
                ConnectionMode.DISCONNECTED to
                    "No eligible local link. Enable Android USB Tethering or join a 5 GHz Wi-Fi network."
            }
        }

        _state.value = NetworkPolicyState(
            activeMode = mode,
            usbTetherDetected = wiredReady,
            usbInterfaceName = effectiveWiredIf?.name,
            usbIpAddress = effectiveWiredIf?.ipv4Address,
            wifiConnected = hasWifi,
            wifiFrequencyMhz = wifiFreq,
            wifiIpAddress = wifiInterface?.ipv4Address,
            policyMessage = message,
            interfaces = allInterfaces
        )
    }

    @Suppress("DEPRECATION")
    private fun resolveWifiFrequencyMhz(caps: NetworkCapabilities?): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val info = caps?.transportInfo as? WifiInfo
            if (info != null && info.frequency > 0) {
                return info.frequency
            }
        }
        return try {
            wifiManager.connectionInfo?.frequency ?: -1
        } catch (_: SecurityException) {
            -1
        }
    }

    private fun enumerateIpv4Interfaces(): List<NetworkInterfaceEntry> {
        val byName = linkedMapOf<String, NetworkInterfaceEntry>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                for (iface in interfaces) {
                    if (iface.isLoopback) continue
                    val lower = iface.name.lowercase()
                    if (lower.startsWith("rmnet") || lower.startsWith("ccmni") || lower.startsWith("tun") || lower.startsWith("dummy")) {
                        continue
                    }

                    val ipv4 = iface.inetAddresses.toList()
                        .filterIsInstance<Inet4Address>()
                        .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                        ?.hostAddress ?: continue

                    byName[iface.name] = NetworkInterfaceEntry(
                        name = iface.name,
                        ipv4Address = ipv4,
                        isUp = iface.isUp,
                        isUsbLike = isUsbInterfaceName(lower)
                    )
                }
            }
        } catch (_: Exception) {
            // Ignored gracefully on restricted interfaces
        }

        // Also query ConnectivityManager LinkProperties (bypasses Android 11+ netlink restrictions)
        try {
            @Suppress("DEPRECATION")
            for (net in connectivityManager.allNetworks) {
                val lp = connectivityManager.getLinkProperties(net) ?: continue
                val ifName = lp.interfaceName ?: continue
                val lower = ifName.lowercase()
                if (lower.startsWith("rmnet") || lower.startsWith("ccmni") || lower.startsWith("tun")) continue
                val caps = connectivityManager.getNetworkCapabilities(net)
                val isEth = caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
                val ipv4 = lp.linkAddresses
                    .mapNotNull { it.address as? Inet4Address }
                    .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    ?.hostAddress ?: continue
                if (!byName.containsKey(ifName)) {
                    byName[ifName] = NetworkInterfaceEntry(
                        name = ifName,
                        ipv4Address = ipv4,
                        isUp = true,
                        isUsbLike = isEth || isUsbInterfaceName(lower)
                    )
                }
            }
        } catch (_: Exception) {
            // Optional on restricted / JVM environments
        }

        return byName.values.sortedByDescending { it.isUsbLike }
    }

    private fun isUsbInterfaceName(lower: String): Boolean =
        lower.startsWith("rndis") ||
            lower.startsWith("usb") ||
            lower.startsWith("ncm") ||
            lower.startsWith("ecm") ||
            lower.startsWith("tether") ||
            lower.startsWith("enx") ||
            lower.startsWith("eth")

    /**
     * Collects subnet broadcast targets and USB host gateway candidates for UDP discovery.
     */
    fun getEligibleDiscoveryTargets(): List<String> {
        val targets = linkedSetOf<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return listOf("255.255.255.255")
            for (iface in interfaces) {
                if (iface.isLoopback || !iface.isUp) continue
                for (ifAddr in iface.interfaceAddresses) {
                    val addr = ifAddr.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        ifAddr.broadcast?.hostAddress?.let { targets.add(it) }
                        val host = addr.hostAddress ?: continue
                        if (host.startsWith("10.0.2.")) {
                            targets.add("10.0.2.2")
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore
        }
        targets.addAll(getUsbUnicastScanTargets())
        targets.add("255.255.255.255")
        return targets.toList()
    }

    /**
     * Enumerates ARP peers + full /24 unicast addresses on active USB tethering interfaces so Windows PCs
     * are discovered even when Android's USB DHCP server assigns dynamic leases or blocks UDP broadcast.
     */
    fun getUsbUnicastScanTargets(): List<String> {
        val targets = linkedSetOf<String>()
        val st = _state.value
        val usbIp = st.usbIpAddress

        // 1. Check /proc/net/arp if permitted on device OS
        runCatching {
            val arp = File("/proc/net/arp")
            if (arp.canRead()) {
                arp.readLines().drop(1).forEach { line ->
                    val cols = line.trim().split(Regex("\\s+"))
                    if (cols.size >= 6) {
                        val ip = cols[0]
                        val flags = cols[2]
                        val dev = cols[5].lowercase()
                        if (flags != "0x0" && (dev.startsWith("rndis") || dev.startsWith("usb") || dev.startsWith("ncm") || dev.startsWith("eth"))) {
                            targets.add(ip)
                        }
                    }
                }
            }
        }

        // 2. Enumerate every /24 host on the active USB tethering interface
        val usbIps = st.interfaces.filter { it.isUsbLike && it.isUp }.map { it.ipv4Address }.toMutableList()
        if (!usbIp.isNullOrBlank() && usbIp !in usbIps) {
            usbIps.add(0, usbIp)
        }
        for (localIp in usbIps) {
            if (localIp.startsWith("10.0.2.")) {
                targets.add("10.0.2.2")
                continue
            }
            val parts = localIp.split(".")
            if (parts.size == 4) {
                val prefix = "${parts[0]}.${parts[1]}.${parts[2]}"
                val selfHost = parts[3].toIntOrNull()
                targets.add("$prefix.255")
                for (h in 1..254) {
                    if (h != selfHost) {
                        targets.add("$prefix.$h")
                    }
                }
            }
        }
        return targets.toList()
    }

    /**
     * Returns the local USB interface IPv4 address if targetIp lies in the same /24 USB subnet.
     */
    fun findUsbLocalIpForHost(targetIp: String): String? {
        val targetParts = targetIp.split(".")
        if (targetParts.size != 4) return null
        val targetPrefix = "${targetParts[0]}.${targetParts[1]}.${targetParts[2]}."
        return _state.value.interfaces
            .firstOrNull { it.isUsbLike && it.isUp && it.ipv4Address.startsWith(targetPrefix) }
            ?.ipv4Address
    }
}
