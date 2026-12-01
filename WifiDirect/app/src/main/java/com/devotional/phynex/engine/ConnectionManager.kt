package com.devotional.phynex.engine

import android.content.Context
import com.devotional.phynex.ChatActivity.ChatRepository
import com.devotional.phynex.ChatActivity.DeviceType
import com.devotional.phynex.ChatActivity.PeerDevice

class ConnectionManager private constructor(context: Context) {

    private val appContext = context.applicationContext
    val interfaces = NetworkInterfaceDetector()
    val registry = DeviceRegistry()
    val routes = RouteManager(interfaces, registry)
    val bandwidth = BandwidthController(interfaces)
    val security: SecurityManager
    val resumeManager = TransferResumeManager(appContext)
    val wifiDirect = WifiDirectManager(appContext)
    val transfer: TcpTransferManager
    val diagnostics: NetworkDiagnostics

    init {
        ChatRepository.init(appContext)
        val localId = ChatRepository.getLocalDeviceId(appContext)
        security = SecurityManager(appContext, localId)
        transfer = TcpTransferManager(appContext, interfaces, routes, security, resumeManager, bandwidth, registry)
        diagnostics = NetworkDiagnostics(appContext, interfaces, wifiDirect, registry, security, bandwidth, resumeManager)
    }

    fun buildDiscoveryBeacon(receivingFiles: Boolean): DiscoveryBeaconV2 {
        val active = interfaces.getActiveInterfaces(appContext)
        val hotspotIf = interfaces.getActiveHotspotInterfaces(appContext).firstOrNull()
        val primaryIp = active.firstOrNull { it.transport == TransportType.WIFI_DIRECT }?.ipAddress
            ?: hotspotIf?.ipAddress
            ?: active.firstOrNull()?.ipAddress
            ?: ""
        return DiscoveryBeaconV2(
            app = ProtocolConstants.APP_TAG,
            protocolVersion = ProtocolConstants.PROTOCOL_VERSION,
            deviceId = ChatRepository.getLocalDeviceId(appContext),
            deviceName = ChatRepository.getLocalDeviceName(appContext),
            deviceType = "MOBILE",
            ipAddress = primaryIp,
            filePort = ProtocolConstants.FILE_PORT,
            chatPort = ProtocolConstants.CHAT_PORT,
            receivingFiles = receivingFiles,
            tlsSupported = true,
            fingerprint = security.localFingerprintSha256,
            routes = active.map {
                RouteAdvertiseEntry(
                    ipAddress = it.ipAddress,
                    transport = it.transport.wireName,
                    priority = it.priority
                )
            }
        )
    }

    fun handleIncomingBeacon(rawJson: String, remoteIp: String): PeerDevice? {
        val beacon = try {
            ProtocolConstants.gson.fromJson(rawJson, DiscoveryBeaconV2::class.java)
        } catch (_: Exception) {
            null
        } ?: return null

        if (beacon.app != ProtocolConstants.APP_TAG) return null
        val localId = ChatRepository.getLocalDeviceId(appContext)
        if (beacon.deviceId.isBlank() || beacon.deviceId == localId) return null

        val resolvedIp = remoteIp.ifBlank { beacon.ipAddress }
        val peerType = when (beacon.deviceType.uppercase()) {
            "PC" -> DeviceType.PC
            "WAIT_CHANNEL" -> DeviceType.WAIT_CHANNEL
            else -> DeviceType.MOBILE
        }
        // Strict PC <-> Phone isolation: accept PC beacons ONLY over active Phone Hotspot AP subnet
        if (peerType == DeviceType.PC && !interfaces.isHotspotIpAllowedForPc(appContext, resolvedIp)) {
            return null
        }
        // Strict Phone <-> Phone isolation: accept MOBILE beacons ONLY over Wi-Fi Direct (192.168.49.*)
        if (peerType == DeviceType.MOBILE && !resolvedIp.startsWith("192.168.49.")) {
            return null
        }
        val localIf = if (peerType == DeviceType.PC) {
            interfaces.findHotspotInterfaceForPc(appContext, resolvedIp)
        } else {
            interfaces.findBestInterfaceForTarget(appContext, resolvedIp)
        }
        val safeRoutes = if (peerType == DeviceType.PC) emptyList() else beacon.routes
        return registry.upsertPeerAndRoute(
            deviceId = beacon.deviceId,
            deviceName = beacon.deviceName.ifBlank { resolvedIp },
            deviceType = peerType,
            remoteIp = resolvedIp,
            localInterfaceIp = localIf?.ipAddress.orEmpty(),
            transport = if (peerType == DeviceType.PC) TransportType.PHONE_HOTSPOT else (localIf?.transport ?: TransportType.SAME_WIFI_LAN),
            receivingFiles = beacon.receivingFiles,
            filePort = if (beacon.filePort > 0) beacon.filePort else ProtocolConstants.FILE_PORT,
            advertisedRoutes = safeRoutes
        )
    }

    fun resolveBestRoute(deviceId: String): PeerRoute? {
        return routes.selectBestReachableRoute(appContext, deviceId, ProtocolConstants.FILE_PORT)
    }

    fun setTransferMode(mode: TransferPolicyMode) {
        bandwidth.mode = mode
    }

    fun getTransferMode(): TransferPolicyMode = bandwidth.mode

    companion object {
        @Volatile
        private var instance: ConnectionManager? = null

        fun getInstance(context: Context): ConnectionManager {
            return instance ?: synchronized(this) {
                instance ?: ConnectionManager(context).also { instance = it }
            }
        }
    }
}
