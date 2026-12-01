package com.devotional.phynex.engine

import com.google.gson.Gson
import com.google.gson.GsonBuilder

enum class TransportType(val priority: Int, val wireName: String) {
    ETHERNET(1, "Ethernet"),
    WIFI_DIRECT(2, "WifiDirect"),
    SAME_WIFI_LAN(3, "SameWifiLan"),
    PHONE_HOTSPOT(4, "PhoneHotspot"),
    USB_RNDIS(5, "UsbRndis"),
    ADB_USB(6, "AdbUsb"),
    UNKNOWN(99, "Unknown");

    companion object {
        fun fromWire(raw: String?): TransportType {
            if (raw.isNullOrBlank()) return SAME_WIFI_LAN
            return values().firstOrNull {
                it.wireName.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true)
            } ?: SAME_WIFI_LAN
        }
    }
}

enum class TransferPolicyMode(val code: Int) {
    MAXIMUM_SPEED(0),
    BALANCED(1),
    INTERNET_SAFE(2)
}

enum class TransferJobState {
    QUEUED,
    IN_PROGRESS,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED
}

object ProtocolConstants {
    const val PROTOCOL_VERSION = 2
    const val FILE_PORT = 8778
    const val CHAT_PORT = 8779
    const val DISCOVERY_PORT = 8780
    const val APP_TAG = "TARGET_SHARE"

    const val BUFFER_256_KB = 256 * 1024
    const val BUFFER_512_KB = 512 * 1024
    const val BUFFER_1_MB = 1024 * 1024
    const val BUFFER_2_MB = 2 * 1024 * 1024

    val gson: Gson = GsonBuilder().create()
}

data class LocalInterfaceInfo(
    val interfaceName: String,
    val ipAddress: String,
    val prefixLength: Int,
    val broadcastAddress: String,
    val gatewayAddress: String = "",
    val transport: TransportType = TransportType.SAME_WIFI_LAN,
    val hasInternet: Boolean = false
) {
    val priority: Int get() = transport.priority
}

data class RouteAdvertiseEntry(
    val ipAddress: String = "",
    val transport: String = "SameWifiLan",
    val priority: Int = 3,
    val linkSpeedMbps: Long = 0L
)

data class PeerRoute(
    val deviceId: String,
    val ipAddress: String,
    val localInterfaceIp: String = "",
    val transport: TransportType = TransportType.SAME_WIFI_LAN,
    val port: Int = ProtocolConstants.FILE_PORT,
    val latencyMs: Double = Double.MAX_VALUE,
    val estimatedThroughputMbps: Double = 0.0,
    val isReachable: Boolean = false,
    val securityVerified: Boolean = false,
    val failureCount: Int = 0,
    val consecutiveSuccesses: Int = 0,
    val lastSeenMs: Long = 0L,
    val lastProbedMs: Long = 0L
) {
    val priority: Int get() = transport.priority
}

data class DiscoveryBeaconV2(
    val app: String = ProtocolConstants.APP_TAG,
    val protocolVersion: Int = ProtocolConstants.PROTOCOL_VERSION,
    val deviceId: String = "",
    val deviceName: String = "",
    val deviceType: String = "MOBILE",
    val ipAddress: String = "",
    val filePort: Int = ProtocolConstants.FILE_PORT,
    val chatPort: Int = ProtocolConstants.CHAT_PORT,
    val receivingFiles: Boolean = false,
    val tlsSupported: Boolean = true,
    val fingerprint: String = "",
    val capabilities: List<String> = listOf("TLS_V2", "SHA256", "RESUME_V2", "FOLDER_V2"),
    val routes: List<RouteAdvertiseEntry> = emptyList()
)

data class FileTransferHeaderV2(
    val protocolVersion: Int = ProtocolConstants.PROTOCOL_VERSION,
    val transferId: String = "",
    val fileId: String = "",
    val fileName: String = "",
    val relativePath: String = "",
    val totalSize: Long = 0L,
    val chunkSize: Int = ProtocolConstants.BUFFER_512_KB,
    val sha256: String = "",
    val senderDeviceId: String = "",
    val senderDeviceName: String = "",
    val connectionType: String = "SameWifiLan",
    val batchIndex: Int = 0,
    val batchTotal: Int = 1,
    val batchTotalBytes: Long = 0L
)

data class FileOffsetResponseV2(
    val protocolVersion: Int = ProtocolConstants.PROTOCOL_VERSION,
    val transferId: String = "",
    val fileId: String = "",
    val resumeOffset: Long = 0L,
    val partialSha256: String = "",
    val deviceName: String = "",
    val accepted: Boolean = true,
    val error: String = ""
)

data class FileDoneAckV2(
    val protocolVersion: Int = ProtocolConstants.PROTOCOL_VERSION,
    val transferId: String = "",
    val fileId: String = "",
    val verified: Boolean = false,
    val receivedSha256: String = "",
    val bytesReceived: Long = 0L,
    val error: String = ""
)

data class TransferResumeRecord(
    val transferId: String = "",
    val fileId: String = "",
    val peerDeviceId: String = "",
    val fileName: String = "",
    val relativePath: String = "",
    val sourcePath: String = "",
    val partialFilePath: String = "",
    val totalSize: Long = 0L,
    val transferredBytes: Long = 0L,
    val chunkOffset: Long = 0L,
    val chunkSize: Int = ProtocolConstants.BUFFER_512_KB,
    val fileHash: String = "",
    val state: TransferJobState = TransferJobState.QUEUED,
    val updatedAtUtcMs: Long = 0L
)

data class TrustedPeerRecord(
    val deviceId: String = "",
    val deviceName: String = "",
    val deviceType: String = "PC",
    val fingerprintSha256: String = "",
    val sharedSecretHex: String = "",
    val requireTls: Boolean = true,
    val pairedAtUtcMs: Long = 0L,
    val lastAuthenticatedUtcMs: Long = 0L
)

data class BufferBenchmarkResult(
    val bufferSizeBytes: Int,
    val throughputMBps: Double,
    val elapsedMs: Long
)
