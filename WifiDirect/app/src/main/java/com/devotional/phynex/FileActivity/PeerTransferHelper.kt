package com.devotional.phynex.FileActivity

import android.annotation.SuppressLint
import android.content.Context
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.provider.Settings
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

object PeerTransferHelper {

    const val CONTROL_PORT = 8888
    const val DISCOVERY_UDP_PORT = 8889
    const val DISCOVERY_MESSAGE = "TARGET_FIND_RECEIVER"
    const val PREFS_CLIENT_INFO = "client_info"
    const val KEY_CLIENT_IP = "client_ip"
    const val KEY_PEER_DEVICE_NAME = "peer_device_name"
    const val KEY_CACHED_WFD_NAME = "cached_wfd_device_name"

    fun saveWfdDeviceName(context: Context, name: String?) {
        val clean = name?.trim()?.ifEmpty { null } ?: return
        context.applicationContext
            .getSharedPreferences(PREFS_CLIENT_INFO, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CACHED_WFD_NAME, clean)
            .apply()
    }

    fun getWifiDirectIpAddress(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()

            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                if (intf.name.startsWith("p2p", ignoreCase = true)) {
                    for (addr in intf.inetAddresses.toList()) {
                        if (!addr.isLoopbackAddress && addr is Inet4Address) {
                            return addr.hostAddress
                        }
                    }
                }
            }

            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses.toList()) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val host = addr.hostAddress ?: continue
                        if (host.startsWith("192.168.49.")) {
                            return host
                        }
                    }
                }
            }

            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                if (intf.name.contains("wlan", ignoreCase = true)) {
                    for (addr in intf.inetAddresses.toList()) {
                        if (!addr.isLoopbackAddress && addr is Inet4Address) {
                            return addr.hostAddress
                        }
                    }
                }
            }

            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses.toList()) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return null
    }

    @Suppress("DEPRECATION")
    fun getLocalDeviceName(context: Context): String {
        try {
            val sticky = context.registerReceiver(
                null,
                IntentFilter(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
            )
            val p2pDevice: WifiP2pDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                sticky?.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE, WifiP2pDevice::class.java)
            } else {
                sticky?.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE)
            }
            val p2pName = p2pDevice?.deviceName?.trim()
            if (!p2pName.isNullOrEmpty()) {
                saveWfdDeviceName(context, p2pName)
                return p2pName
            }
        } catch (_: Exception) {
        }

        try {
            val cachedWfd = context.applicationContext
                .getSharedPreferences(PREFS_CLIENT_INFO, Context.MODE_PRIVATE)
                .getString(KEY_CACHED_WFD_NAME, null)
                ?.trim()
            if (!cachedWfd.isNullOrEmpty()) {
                return cachedWfd
            }
        } catch (_: Exception) {
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            try {
                val globalName = Settings.Global.getString(
                    context.contentResolver,
                    Settings.Global.DEVICE_NAME
                )?.trim()
                if (!globalName.isNullOrEmpty()) {
                    return globalName
                }
            } catch (_: Exception) {
            }
        }

        val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
        val model = Build.MODEL?.trim().orEmpty()
        return when {
            model.isNotEmpty() && manufacturer.isNotEmpty() &&
                !model.startsWith(manufacturer, ignoreCase = true) -> "$manufacturer $model"
            model.isNotEmpty() -> model
            else -> "Android Device"
        }
    }

    @SuppressLint("MissingPermission")
    fun getPeerDeviceNameFromGroup(
        manager: WifiP2pManager?,
        channel: WifiP2pManager.Channel?,
        onResult: (String?) -> Unit
    ) {
        if (manager == null || channel == null) {
            onResult(null)
            return
        }
        try {
            manager.requestGroupInfo(channel) { group ->
                val name = if (group == null) {
                    null
                } else if (group.isGroupOwner) {
                    group.clientList?.firstOrNull()?.deviceName?.trim()?.ifEmpty { null }
                } else {
                    group.owner?.deviceName?.trim()?.ifEmpty { null }
                }
                onResult(name)
            }
        } catch (_: SecurityException) {
            onResult(null)
        } catch (_: Exception) {
            onResult(null)
        }
    }

    fun formatControlMessage(ip: String?, deviceName: String): String {
        val safeIp = ip?.trim().orEmpty()
        val safeName = deviceName.replace("|", "_").replace("\n", " ").trim()
        return "IP:$safeIp|DEVICENAME:$safeName"
    }

    fun parseControlMessage(line: String?, remoteSocketIp: String?): Pair<String?, String?> {
        val trimmed = line?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return remoteSocketIp to null
        }

        if (trimmed.startsWith("IP:")) {
            val reportedIp = trimmed.substringAfter("IP:").substringBefore("|DEVICENAME:").trim().ifEmpty { null }
            val deviceName = if (trimmed.contains("|DEVICENAME:")) {
                trimmed.substringAfter("|DEVICENAME:").trim().ifEmpty { null }
            } else {
                null
            }
            val chosenIp = chooseBestPeerIp(reportedIp, remoteSocketIp)
            return chosenIp to deviceName
        }

        val chosenIp = chooseBestPeerIp(trimmed, remoteSocketIp)
        return chosenIp to null
    }

    private fun chooseBestPeerIp(reportedIp: String?, remoteSocketIp: String?): String? {
        if (!remoteSocketIp.isNullOrBlank() && remoteSocketIp.startsWith("192.168.49.")) {
            return remoteSocketIp
        }
        if (!reportedIp.isNullOrBlank() && reportedIp != "null") {
            return reportedIp
        }
        return remoteSocketIp?.takeIf { it.isNotBlank() }
    }

    fun sendDiscoveryPing(localP2pIp: String?) {
        val payload = DISCOVERY_MESSAGE.toByteArray(Charsets.UTF_8)
        val targets = linkedSetOf("192.168.49.255", "255.255.255.255")
        if (!localP2pIp.isNullOrBlank() && localP2pIp.count { it == '.' } == 3) {
            targets.add(localP2pIp.substringBeforeLast('.') + ".255")
        }

        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                for (host in targets) {
                    try {
                        val address = InetAddress.getByName(host)
                        val packet = DatagramPacket(payload, payload.size, address, DISCOVERY_UDP_PORT)
                        socket.send(packet)
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
    }
}

