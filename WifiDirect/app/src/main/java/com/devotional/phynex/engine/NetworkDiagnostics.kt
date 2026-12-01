package com.devotional.phynex.engine

import android.content.Context
import com.devotional.phynex.ChatActivity.ChatRepository

data class AndroidDiagnosticsSnapshot(
    val localDeviceId: String,
    val localDeviceName: String,
    val tlsFingerprint: String,
    val transferMode: TransferPolicyMode,
    val interfaces: List<LocalInterfaceInfo>,
    val wifiDirect: WifiDirectState,
    val discoveredPeerCount: Int,
    val routesByDevice: Map<String, List<PeerRoute>>,
    val resumableTransfers: List<TransferResumeRecord>
)

class NetworkDiagnostics(
    private val context: Context,
    private val ifDetector: NetworkInterfaceDetector,
    private val wfdManager: WifiDirectManager,
    private val registry: DeviceRegistry,
    private val security: SecurityManager,
    private val bandwidth: BandwidthController,
    private val resumeManager: TransferResumeManager
) {
    fun capture(): AndroidDiagnosticsSnapshot {
        val peers = registry.getAllPeersSnapshot()
        val routeMap = LinkedHashMap<String, List<PeerRoute>>()
        for (p in peers) {
            routeMap[p.deviceId] = registry.getRoutesForDevice(p.deviceId)
        }
        return AndroidDiagnosticsSnapshot(
            localDeviceId = ChatRepository.getLocalDeviceId(context),
            localDeviceName = ChatRepository.getLocalDeviceName(context),
            tlsFingerprint = security.localFingerprintSha256,
            transferMode = bandwidth.mode,
            interfaces = ifDetector.getActiveInterfaces(context),
            wifiDirect = wfdManager.currentState,
            discoveredPeerCount = peers.size,
            routesByDevice = routeMap,
            resumableTransfers = resumeManager.getActiveOrPaused()
        )
    }
}
