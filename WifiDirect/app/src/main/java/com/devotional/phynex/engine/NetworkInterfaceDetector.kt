package com.devotional.phynex.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

class NetworkInterfaceDetector {

    private val excludedKeywords = listOf(
        "rmnet", "ccmni", "pdp", "wwan", "tun", "tap", "ppp", "dummy", "clat", "v4-"
    )

    fun classifyInterface(ifName: String, ip: String): TransportType {
        val lower = ifName.lowercase()
        return when {
            lower.startsWith("p2p") || ip.startsWith("192.168.49.") -> TransportType.WIFI_DIRECT
            lower.startsWith("rndis") || lower.startsWith("usb") || lower.startsWith("ncm") ||
                lower.contains("tether") -> TransportType.USB_RNDIS
            lower.startsWith("eth") -> TransportType.ETHERNET
            lower.startsWith("ap") || lower.startsWith("swlan") ||
                ip.startsWith("192.168.43.") || ip.startsWith("192.168.137.") -> TransportType.PHONE_HOTSPOT
            lower.startsWith("wlan") -> TransportType.SAME_WIFI_LAN
            else -> TransportType.SAME_WIFI_LAN
        }
    }

    fun getActiveInterfaces(context: Context? = null): List<LocalInterfaceInfo> {
        val internetIps = resolveInternetBearingLocalIps(context)
        val results = mutableListOf<LocalInterfaceInfo>()

        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                val ifName = intf.name.orEmpty().lowercase()
                if (excludedKeywords.any { ifName.contains(it) }) continue

                for (ifa in intf.interfaceAddresses) {
                    val addr = ifa.address
                    if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                    val ip = addr.hostAddress ?: continue
                    val transport = classifyInterface(ifName, ip)
                    val prefix = ifa.networkPrefixLength.toInt().coerceIn(8, 30)
                    val bcast = ifa.broadcast?.hostAddress ?: computeBroadcast(addr, prefix)
                    results.add(
                        LocalInterfaceInfo(
                            interfaceName = intf.name.orEmpty(),
                            ipAddress = ip,
                            prefixLength = prefix,
                            broadcastAddress = bcast,
                            transport = transport,
                            hasInternet = ip in internetIps
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }

        return results.sortedBy { it.priority }
    }

    fun getActiveHotspotInterfaces(context: Context? = null): List<LocalInterfaceInfo> {
        val clientNonHotspotIfs = HashSet<String>()
        val clientNonHotspotIps = HashSet<String>()
        if (context != null) {
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                if (cm != null) {
                    @Suppress("DEPRECATION")
                    for (net in cm.allNetworks) {
                        val caps = cm.getNetworkCapabilities(net) ?: continue
                        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && caps.hasTransport(NetworkCapabilities.TRANSPORT_USB))
                        ) {
                            val lp = cm.getLinkProperties(net)
                            lp?.interfaceName?.lowercase()?.let { clientNonHotspotIfs.add(it) }
                            lp?.linkAddresses?.forEach { la ->
                                val addr = la.address
                                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                                    addr.hostAddress?.let { clientNonHotspotIps.add(it) }
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        val wifiApEnabled = if (context != null) {
            try {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val method = wm?.javaClass?.getMethod("isWifiApEnabled")
                method?.invoke(wm) as? Boolean ?: false
            } catch (_: Exception) {
                false
            }
        } else {
            false
        }

        val hotspots = mutableListOf<LocalInterfaceInfo>()
        for (iface in getActiveInterfaces(context)) {
            val lower = iface.interfaceName.lowercase()
            if (isTailscaleIp(iface.ipAddress)) continue
            if (lower.startsWith("p2p") || iface.ipAddress.startsWith("192.168.49.")) continue
            if (lower.startsWith("rndis") || lower.startsWith("usb") || lower.startsWith("ncm") || lower.contains("tether")) continue
            if (lower.startsWith("eth")) continue

            val isExplicitAp = lower.startsWith("ap") || lower.startsWith("swlan") || lower.startsWith("softap")
            val isUnregisteredWlanAp = (lower.startsWith("wlan") || wifiApEnabled) &&
                lower !in clientNonHotspotIfs &&
                iface.ipAddress !in clientNonHotspotIps
            val isClassicApIp = iface.ipAddress.startsWith("192.168.43.") && iface.ipAddress !in clientNonHotspotIps

            if (isExplicitAp || isUnregisteredWlanAp || isClassicApIp) {
                hotspots.add(iface.copy(transport = TransportType.PHONE_HOTSPOT))
            }
        }
        return hotspots
    }

    fun findHotspotInterfaceForPc(context: Context?, pcIp: String?): LocalInterfaceInfo? {
        if (pcIp.isNullOrBlank() || isTailscaleIp(pcIp)) return null
        val hotspots = getActiveHotspotInterfaces(context)
        if (hotspots.isEmpty()) return null
        return hotspots.firstOrNull { isInSameSubnet(it.ipAddress, pcIp, it.prefixLength) }
    }

    fun isHotspotIpAllowedForPc(context: Context?, pcIp: String?): Boolean {
        return findHotspotInterfaceForPc(context, pcIp) != null
    }

    fun readHotspotArpClientIps(context: Context): List<String> {
        val hotspots = getActiveHotspotInterfaces(context)
        if (hotspots.isEmpty()) return emptyList()
        val found = linkedSetOf<String>()
        try {
            val arpFile = File("/proc/net/arp")
            if (!arpFile.exists() || !arpFile.canRead()) return emptyList()
            arpFile.forEachLine { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 4) {
                    val ip = parts[0]
                    val mac = parts[3]
                    if (ip.count { it == '.' } == 3 &&
                        mac != "00:00:00:00:00:00" &&
                        hotspots.any { it.ipAddress != ip && isInSameSubnet(it.ipAddress, ip, it.prefixLength) }
                    ) {
                        found.add(ip)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return found.toList()
    }

    fun getCandidateLocalNetworks(context: Context): List<Network> {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return emptyList()
        val nets = linkedSetOf<Network>()
        try {
            @Suppress("DEPRECATION")
            for (n in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(n) ?: continue
                val hasLocal = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && caps.hasTransport(NetworkCapabilities.TRANSPORT_USB))
                if (hasLocal) nets.add(n)
            }
        } catch (_: Exception) {
        }
        return nets.toList()
    }

    fun findBestInterfaceForTarget(context: Context?, targetIp: String): LocalInterfaceInfo? {
        val hotspotMatch = findHotspotInterfaceForPc(context, targetIp)
        if (hotspotMatch != null) return hotspotMatch

        val active = getActiveInterfaces(context)
        if (active.isEmpty()) return null

        active.firstOrNull { isInSameSubnet(it.ipAddress, targetIp, it.prefixLength) }?.let { return it }

        val parts = targetIp.split('.')
        if (parts.size == 4) {
            val p3 = "${parts[0]}.${parts[1]}.${parts[2]}."
            active.firstOrNull { it.ipAddress.startsWith(p3) }?.let { return it }
            val p2 = "${parts[0]}.${parts[1]}."
            active.firstOrNull { it.ipAddress.startsWith(p2) }?.let { return it }
        }

        if (targetIp.startsWith("192.168.49.")) {
            active.firstOrNull { it.transport == TransportType.WIFI_DIRECT }?.let { return it }
        }
        return active.firstOrNull()
    }

    fun openBoundTcpSocket(
        context: Context?,
        targetIp: String,
        port: Int,
        timeoutMs: Int,
        preferredLocalIp: String? = null
    ): Socket {
        if (targetIp.startsWith("127.") || targetIp == "::1") {
            return Socket().apply {
                connect(InetSocketAddress(targetIp, port), timeoutMs)
            }
        }
        // Tailscale VPN IPs (100.64.0.0/10): route via VPN / OS default (do NOT bind to Wi-Fi/Hotspot)
        if (isTailscaleIp(targetIp)) {
            if (context != null) {
                try {
                    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    if (cm != null) {
                        @Suppress("DEPRECATION")
                        for (net in cm.allNetworks) {
                            val caps = cm.getNetworkCapabilities(net) ?: continue
                            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                                try {
                                    val s = Socket()
                                    net.bindSocket(s)
                                    s.connect(InetSocketAddress(targetIp, port), timeoutMs)
                                    return s
                                } catch (_: Exception) {
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
            return Socket().apply {
                connect(InetSocketAddress(targetIp, port), timeoutMs)
            }
        }

        // Priority for Phone Hotspot SoftAP (ap0/swlan0): bind straight to the hotspot AP IP (bypasses Cellular + VPN)
        val hotspotMatch = findHotspotInterfaceForPc(context, targetIp)
        if (hotspotMatch != null) {
            try {
                val s = Socket()
                s.bind(InetSocketAddress(InetAddress.getByName(hotspotMatch.ipAddress), 0))
                s.connect(InetSocketAddress(targetIp, port), timeoutMs)
                return s
            } catch (_: Exception) {
            }
            return Socket().apply {
                connect(InetSocketAddress(targetIp, port), timeoutMs)
            }
        }

        if (context != null && !targetIp.startsWith("192.168.49.")) {
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                if (cm != null) {
                    val sortedNets = getCandidateLocalNetworks(context).sortedBy { net ->
                        try {
                            val caps = cm.getNetworkCapabilities(net)
                            when {
                                caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> 1
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_USB) == true -> 2
                                else -> 3
                            }
                        } catch (_: Exception) {
                            3
                        }
                    }
                    for (net in sortedNets) {
                        val sameSubnet = try {
                            val lp = cm.getLinkProperties(net)
                            lp?.linkAddresses?.any { la ->
                                val ip = la.address?.hostAddress ?: ""
                                isInSameSubnet(ip, targetIp, la.prefixLength.coerceIn(8, 30))
                            } == true
                        } catch (_: Exception) {
                            false
                        }
                        if (sameSubnet) {
                            try {
                                val s = Socket()
                                net.bindSocket(s)
                                s.connect(InetSocketAddress(targetIp, port), timeoutMs)
                                return s
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        val bindIp = preferredLocalIp?.takeIf { it.isNotBlank() }
            ?: findBestInterfaceForTarget(context, targetIp)?.ipAddress
        if (!bindIp.isNullOrBlank()) {
            try {
                val s = Socket()
                s.bind(InetSocketAddress(InetAddress.getByName(bindIp), 0))
                s.connect(InetSocketAddress(targetIp, port), timeoutMs)
                return s
            } catch (_: Exception) {
            }
        }

        if (context != null && !targetIp.startsWith("192.168.49.")) {
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                if (cm != null) {
                    for (net in getCandidateLocalNetworks(context)) {
                        try {
                            val s = Socket()
                            net.bindSocket(s)
                            s.connect(InetSocketAddress(targetIp, port), timeoutMs)
                            return s
                        } catch (_: Exception) {
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        return Socket().apply {
            connect(InetSocketAddress(targetIp, port), timeoutMs)
        }
    }

    fun isTransferIsolatedFromInternet(context: Context?, localTransferIp: String?): Boolean {
        if (context == null || localTransferIp.isNullOrBlank()) return false
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val activeNet = cm.activeNetwork ?: return false
            val activeCaps = cm.getNetworkCapabilities(activeNet) ?: return false
            if (!activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return true

            val activeIps = cm.getLinkProperties(activeNet)?.linkAddresses
                ?.mapNotNull { it.address?.hostAddress }
                ?.toSet()
                .orEmpty()
            localTransferIp !in activeIps
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveInternetBearingLocalIps(context: Context?): Set<String> {
        if (context == null) return emptySet()
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return emptySet()
            val activeNet = cm.activeNetwork ?: return emptySet()
            val caps = cm.getNetworkCapabilities(activeNet) ?: return emptySet()
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return emptySet()
            cm.getLinkProperties(activeNet)?.linkAddresses
                ?.mapNotNull { it.address?.hostAddress }
                ?.toSet()
                .orEmpty()
        } catch (_: Exception) {
            emptySet()
        }
    }

    private fun computeBroadcast(addr: Inet4Address, prefixLength: Int): String {
        val raw = addr.address
        val mask = if (prefixLength <= 0) 0 else (-1 shl (32 - prefixLength))
        val ipInt = ((raw[0].toInt() and 0xFF) shl 24) or
            ((raw[1].toInt() and 0xFF) shl 16) or
            ((raw[2].toInt() and 0xFF) shl 8) or
            (raw[3].toInt() and 0xFF)
        val bcast = ipInt or mask.inv()
        return "${(bcast ushr 24) and 0xFF}.${(bcast ushr 16) and 0xFF}.${(bcast ushr 8) and 0xFF}.${bcast and 0xFF}"
    }

    fun getTailscaleIpv4Address(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                val ifName = intf.name.orEmpty().lowercase()
                if (!ifName.contains("tun") && !ifName.contains("tailscale")) continue
                for (ifa in intf.interfaceAddresses) {
                    val addr = ifa.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress
                        if (isTailscaleIp(ip)) return ip
                    }
                }
            }
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (ifa in intf.interfaceAddresses) {
                    val addr = ifa.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress
                        if (isTailscaleIp(ip)) return ip
                    }
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    companion object {
        fun isInSameSubnet(ipA: String?, ipB: String?, prefixLength: Int = 24): Boolean {
            val a = ipv4ToInt(ipA) ?: return false
            val b = ipv4ToInt(ipB) ?: return false
            val p = prefixLength.coerceIn(1, 32)
            val mask = if (p == 32) -1 else (-1 shl (32 - p))
            return (a and mask) == (b and mask)
        }

        private fun ipv4ToInt(ip: String?): Int? {
            if (ip.isNullOrBlank()) return null
            val parts = ip.trim().split('.')
            if (parts.size != 4) return null
            var res = 0
            for (part in parts) {
                val n = part.toIntOrNull() ?: return null
                if (n !in 0..255) return null
                res = (res shl 8) or n
            }
            return res
        }

        fun isTailscaleIp(ip: String?): Boolean {
            if (ip.isNullOrBlank()) return false
            val parts = ip.trim().split('.')
            if (parts.size != 4) return false
            val a = parts[0].toIntOrNull() ?: return false
            val b = parts[1].toIntOrNull() ?: return false
            val c = parts[2].toIntOrNull() ?: return false
            val d = parts[3].toIntOrNull() ?: return false
            if (c !in 0..255 || d !in 0..255) return false
            return a == 100 && b in 64..127
        }
    }
}
