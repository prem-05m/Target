package com.devotional.phynex.ChatActivity

import com.devotional.phynex.engine.ProtocolConstants
import com.devotional.phynex.engine.RouteAdvertiseEntry
import java.io.Serializable

enum class DeviceType {
    MOBILE,
    PC,
    WAIT_CHANNEL
}

enum class MessageContentType {
    TEXT,
    AUDIO,
    STICKER,
    GIF
}

enum class MessageStatus {
    PENDING,    // Timer icon: receiver not connected yet
    SENT,       // Single tick: delivered to peer device when connected
    DELIVERED,  // Legacy alias treated as single tick
    READ        // Double tick: receiver opened and read the message
}

data class PeerDevice(
    val deviceId: String,
    val deviceName: String,
    val deviceType: DeviceType,
    val ipAddress: String = "",
    val tailscaleIp: String = "",
    val isOnline: Boolean = false,
    val isWifiDirect: Boolean = false,
    val receivingFiles: Boolean = false,
    val lastSeenMs: Long = 0L
) : Serializable

data class ChatMessage(
    val messageId: String,
    val conversationId: String,
    val senderId: String,
    val senderName: String,
    val senderType: DeviceType,
    val targetId: String,
    val contentType: MessageContentType,
    val text: String = "",
    val audioFilePath: String? = null,
    val audioExt: String = "m4a",
    val audioDurationMs: Long = 0L,
    val mediaFilePath: String? = null,
    val mediaExt: String = "png",
    val timestamp: Long = System.currentTimeMillis(),
    val isFromMe: Boolean = true,
    val status: MessageStatus = MessageStatus.PENDING,
    val deliveredPeerIds: MutableList<String> = mutableListOf(),
    val isEdited: Boolean = false,
    val isDeletedForAll: Boolean = false,
    val reactions: MutableMap<String, String> = mutableMapOf(),
    val replyToMessageId: String? = null,
    val replyToSenderName: String? = null,
    val replyToPreview: String? = null
) : Serializable

data class WirePacket(
    val packetType: String = "", // HELLO, CHAT_MSG, CHAT_ACK, CHAT_READ, CHAT_EDIT, CHAT_DELETE_ALL, CHAT_REACT
    val deviceId: String = "",
    val deviceName: String = "",
    val deviceType: String = "MOBILE",
    val ipAddress: String = "",
    val filePort: Int = 8778,
    val chatPort: Int = 8779,
    val receivingFiles: Boolean = false,
    val messageId: String = "",
    val senderId: String = "",
    val senderName: String = "",
    val senderType: String = "MOBILE",
    val targetId: String = "",
    val contentType: String = "TEXT",
    val text: String = "",
    val audioFileName: String = "",
    val audioExt: String = "m4a",
    val audioBase64: String = "",
    val audioDurationMs: Long = 0L,
    val timestamp: Long = 0L,
    val reactionEmoji: String = "",
    val targetMessageIds: List<String> = emptyList(),
    val replyToMessageId: String? = null,
    val replyToSenderName: String? = null,
    val replyToPreview: String? = null,
    val protocolVersion: Int = ProtocolConstants.PROTOCOL_VERSION,
    val tlsSupported: Boolean = true,
    val fingerprint: String = "",
    val tailscaleIp: String = "",
    val routes: List<RouteAdvertiseEntry> = emptyList()
)

data class DiscoveryBeacon(
    val app: String = "TARGET_SHARE",
    val protocolVersion: Int = ProtocolConstants.PROTOCOL_VERSION,
    val deviceId: String = "",
    val deviceName: String = "",
    val deviceType: String = "MOBILE",
    val ipAddress: String = "",
    val filePort: Int = 8778,
    val chatPort: Int = 8779,
    val receivingFiles: Boolean = false,
    val tlsSupported: Boolean = true,
    val fingerprint: String = "",
    val routes: List<RouteAdvertiseEntry> = emptyList()
)
