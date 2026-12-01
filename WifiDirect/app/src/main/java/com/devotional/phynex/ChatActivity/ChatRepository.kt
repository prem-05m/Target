package com.devotional.phynex.ChatActivity

import android.content.Context
import com.devotional.phynex.FileActivity.PeerTransferHelper
import com.devotional.phynex.engine.NetworkInterfaceDetector
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.UUID

object ChatRepository {

    const val WAIT_CHANNEL_ID = "WIFI_DIRECT_WAIT_CHANNEL"
    const val WAIT_CHANNEL_NAME = "Wi-Fi Direct Waiting Queue"

    private const val PREFS_IDENTITY = "target_chat_identity"
    private const val KEY_DEVICE_ID = "local_device_id"

    private val gson = Gson()
    private val lock = Any()

    private val peersMap = LinkedHashMap<String, PeerDevice>()
    private val messagesList = mutableListOf<ChatMessage>()
    private val unreadCounts = HashMap<String, Int>()
    private val pendingSyncPackets = mutableListOf<WirePacket>()

    @Volatile
    private var initialized = false

    private lateinit var storeDir: File
    private lateinit var audioDir: File
    private lateinit var mediaDir: File
    private lateinit var peersFile: File
    private lateinit var messagesFile: File
    private lateinit var pendingSyncFile: File
    private lateinit var unreadFile: File

    fun init(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val appCtx = context.applicationContext
            storeDir = File(appCtx.filesDir, "chat_store").apply { mkdirs() }
            audioDir = File(appCtx.filesDir, "chat_audio").apply { mkdirs() }
            mediaDir = File(appCtx.filesDir, "chat_media").apply { mkdirs() }
            peersFile = File(storeDir, "peers.json")
            messagesFile = File(storeDir, "messages.json")
            pendingSyncFile = File(storeDir, "pending_sync.json")
            unreadFile = File(storeDir, "unread.json")
            loadFromDisk(appCtx)
            initialized = true
        }
    }

    fun getLocalDeviceId(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_IDENTITY, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val created = "MOB-" + UUID.randomUUID().toString().take(12).uppercase()
        prefs.edit().putString(KEY_DEVICE_ID, created).apply()
        return created
    }

    fun getLocalDeviceName(context: Context): String {
        return PeerTransferHelper.getLocalDeviceName(context.applicationContext)
    }

    fun getAudioOutputFile(context: Context, messageId: String, ext: String = "m4a"): File {
        init(context)
        val safeExt = ext.trim('.').ifBlank { "m4a" }
        return File(audioDir, "voice_${messageId}.$safeExt")
    }

    fun getMediaOutputFile(context: Context, messageId: String, ext: String = "png"): File {
        init(context)
        val safeExt = ext.trim('.').ifBlank { "png" }
        return File(mediaDir, "media_${messageId}.$safeExt")
    }

    private fun isSelfPeer(context: Context, deviceId: String, deviceName: String, ip: String): Boolean {
        val localId = getLocalDeviceId(context)
        if (deviceId == localId || deviceId == WAIT_CHANNEL_ID) return true
        val localIps = ChatNetworkManager.getAllLocalIpv4Addresses()
        val localName = getLocalDeviceName(context)
        if (ip.isNotBlank() && ip in localIps && (deviceName.isBlank() || deviceName == localName)) {
            return true
        }
        return false
    }

    private fun loadFromDisk(context: Context) {
        try {
            if (peersFile.exists()) {
                val json = peersFile.readText(Charsets.UTF_8)
                val type = object : TypeToken<List<PeerDevice>>() {}.type
                val loaded: List<PeerDevice> = gson.fromJson(json, type) ?: emptyList()
                peersMap.clear()
                for (p in loaded) {
                    if (!isSelfPeer(context, p.deviceId, p.deviceName, p.ipAddress)) {
                        peersMap[p.deviceId] = p.copy(isOnline = false)
                    }
                }
            }
        } catch (_: Exception) {
        }

        try {
            if (messagesFile.exists()) {
                val json = messagesFile.readText(Charsets.UTF_8)
                val type = object : TypeToken<List<ChatMessage>>() {}.type
                val loaded: List<ChatMessage> = gson.fromJson(json, type) ?: emptyList()
                messagesList.clear()
                for (m in loaded) {
                    // Older serialized records might lack reactions map
                    messagesList.add(
                        m.copy(
                            deliveredPeerIds = m.deliveredPeerIds ?: mutableListOf(),
                            reactions = m.reactions ?: mutableMapOf()
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }

        try {
            if (pendingSyncFile.exists()) {
                val json = pendingSyncFile.readText(Charsets.UTF_8)
                val type = object : TypeToken<List<WirePacket>>() {}.type
                val loaded: List<WirePacket> = gson.fromJson(json, type) ?: emptyList()
                pendingSyncPackets.clear()
                pendingSyncPackets.addAll(loaded)
            }
        } catch (_: Exception) {
        }

        try {
            if (unreadFile.exists()) {
                val json = unreadFile.readText(Charsets.UTF_8)
                val type = object : TypeToken<Map<String, Int>>() {}.type
                val loaded: Map<String, Int> = gson.fromJson(json, type) ?: emptyMap()
                unreadCounts.clear()
                unreadCounts.putAll(loaded)
            }
        } catch (_: Exception) {
        }
    }

    private fun atomicWrite(target: File, content: String) {
        try {
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
            try {
                target.writeText(content, Charsets.UTF_8)
            } catch (_: Exception) {
            }
        }
    }

    private fun savePeersToDisk() {
        atomicWrite(peersFile, gson.toJson(peersMap.values.toList()))
    }

    private fun saveMessagesToDisk() {
        atomicWrite(messagesFile, gson.toJson(messagesList))
    }

    private fun savePendingSyncToDisk() {
        atomicWrite(pendingSyncFile, gson.toJson(pendingSyncPackets))
    }

    private fun saveUnreadToDisk() {
        atomicWrite(unreadFile, gson.toJson(unreadCounts))
    }

    fun upsertPeer(context: Context, peer: PeerDevice) {
        init(context)
        if (isSelfPeer(context, peer.deviceId, peer.deviceName, peer.ipAddress)) return
        synchronized(lock) {
            val existing = peersMap[peer.deviceId]
            val incomingLocalIp = if (NetworkInterfaceDetector.isTailscaleIp(peer.ipAddress)) "" else peer.ipAddress
            val incomingTsIp = peer.tailscaleIp.ifBlank {
                if (NetworkInterfaceDetector.isTailscaleIp(peer.ipAddress)) peer.ipAddress else ""
            }
            val merged = if (existing != null) {
                val bestLocalIp = incomingLocalIp.ifBlank {
                    if (NetworkInterfaceDetector.isTailscaleIp(existing.ipAddress)) "" else existing.ipAddress
                }
                val bestTsIp = incomingTsIp.ifBlank { existing.tailscaleIp.orEmpty() }
                val hasLocal = bestLocalIp.isNotBlank()
                existing.copy(
                    deviceName = peer.deviceName.ifBlank { existing.deviceName },
                    deviceType = peer.deviceType,
                    ipAddress = bestLocalIp,
                    tailscaleIp = bestTsIp,
                    isOnline = peer.isOnline,
                    isWifiDirect = peer.isWifiDirect || existing.isWifiDirect,
                    receivingFiles = hasLocal && (if (peer.deviceType == DeviceType.PC) peer.isOnline else peer.receivingFiles),
                    lastSeenMs = maxOf(peer.lastSeenMs, existing.lastSeenMs)
                )
            } else {
                val hasLocal = incomingLocalIp.isNotBlank()
                peer.copy(
                    ipAddress = incomingLocalIp,
                    tailscaleIp = incomingTsIp,
                    receivingFiles = hasLocal && (if (peer.deviceType == DeviceType.PC) peer.isOnline else peer.receivingFiles)
                )
            }
            peersMap[peer.deviceId] = merged
            savePeersToDisk()
        }
    }

    fun markStalePeersOffline(context: Context, timeoutMs: Long = 10_000L) {
        init(context)
        val now = System.currentTimeMillis()
        synchronized(lock) {
            var changed = false
            for ((id, peer) in peersMap.entries.toList()) {
                if (peer.isOnline && now - peer.lastSeenMs > timeoutMs) {
                    peersMap[id] = peer.copy(isOnline = false, receivingFiles = false)
                    changed = true
                }
            }
            if (changed) savePeersToDisk()
        }
    }

    fun getAllPeers(context: Context): List<PeerDevice> {
        init(context)
        synchronized(lock) {
            return peersMap.values
                .filter { !isSelfPeer(context, it.deviceId, it.deviceName, it.ipAddress) }
                .sortedWith(
                    compareByDescending<PeerDevice> { it.isOnline }
                        .thenByDescending { getLastMessage(context, it.deviceId)?.timestamp ?: it.lastSeenMs }
                )
        }
    }

    fun getOnlinePeers(context: Context): List<PeerDevice> {
        return getAllPeers(context).filter { it.isOnline }
    }

    fun getPeer(context: Context, deviceId: String): PeerDevice? {
        init(context)
        synchronized(lock) {
            return peersMap[deviceId]
        }
    }

    fun addMessage(context: Context, message: ChatMessage, incrementUnreadIfIncoming: Boolean = true): Boolean {
        init(context)
        synchronized(lock) {
            if (messagesList.any { it.messageId == message.messageId }) {
                return false
            }
            messagesList.add(message)
            if (!message.isFromMe && incrementUnreadIfIncoming) {
                unreadCounts[message.conversationId] = (unreadCounts[message.conversationId] ?: 0) + 1
                saveUnreadToDisk()
            }
            saveMessagesToDisk()
            return true
        }
    }

    fun getMessages(context: Context, conversationId: String): List<ChatMessage> {
        init(context)
        synchronized(lock) {
            return messagesList
                .filter { it.conversationId == conversationId }
                .sortedBy { it.timestamp }
        }
    }

    fun getMessageById(context: Context, messageId: String): ChatMessage? {
        init(context)
        synchronized(lock) {
            return messagesList.firstOrNull { it.messageId == messageId }
        }
    }

    fun getLastMessage(context: Context, conversationId: String): ChatMessage? {
        init(context)
        synchronized(lock) {
            return messagesList
                .filter { it.conversationId == conversationId }
                .maxByOrNull { it.timestamp }
        }
    }

    fun getPendingMessagesForPeer(context: Context, peerId: String): List<ChatMessage> {
        init(context)
        synchronized(lock) {
            return messagesList.filter { msg ->
                msg.isFromMe && !msg.isDeletedForAll &&
                    msg.targetId == peerId &&
                    msg.status == MessageStatus.PENDING
            }.sortedBy { it.timestamp }
        }
    }

    fun getUnreadIncomingMessageIds(context: Context, conversationId: String): List<String> {
        init(context)
        synchronized(lock) {
            return messagesList
                .filter { !it.isFromMe && it.conversationId == conversationId && it.status != MessageStatus.READ }
                .map { it.messageId }
        }
    }

    fun markIncomingMessagesReadLocal(context: Context, conversationId: String): List<String> {
        init(context)
        val newlyReadIds = mutableListOf<String>()
        synchronized(lock) {
            var changed = false
            for (i in messagesList.indices) {
                val msg = messagesList[i]
                if (!msg.isFromMe && msg.conversationId == conversationId && msg.status != MessageStatus.READ) {
                    messagesList[i] = msg.copy(status = MessageStatus.READ)
                    newlyReadIds.add(msg.messageId)
                    changed = true
                }
            }
            val hadUnread = (unreadCounts[conversationId] ?: 0) > 0
            unreadCounts[conversationId] = 0
            if (changed) saveMessagesToDisk()
            if (hadUnread) saveUnreadToDisk()
        }
        return newlyReadIds
    }

    fun markMessageStatus(context: Context, messageId: String, status: MessageStatus, deliveredToPeerId: String? = null) {
        init(context)
        synchronized(lock) {
            val idx = messagesList.indexOfFirst { it.messageId == messageId }
            if (idx >= 0) {
                val msg = messagesList[idx]
                val updatedPeers = msg.deliveredPeerIds.toMutableList()
                if (!deliveredToPeerId.isNullOrBlank() && !updatedPeers.contains(deliveredToPeerId)) {
                    updatedPeers.add(deliveredToPeerId)
                }
                val currentRank = statusRank(msg.status)
                val targetRank = statusRank(status)
                val nextStatus = if (targetRank > currentRank) status else msg.status
                messagesList[idx] = msg.copy(status = nextStatus, deliveredPeerIds = updatedPeers)
                saveMessagesToDisk()
            }
        }
    }

    fun markMessagesReadByPeer(context: Context, peerId: String, messageIds: List<String>) {
        init(context)
        synchronized(lock) {
            var changed = false
            val targetSet = messageIds.toSet()
            for (i in messagesList.indices) {
                val msg = messagesList[i]
                val matches = msg.isFromMe && msg.conversationId == peerId &&
                    (targetSet.isEmpty() || msg.messageId in targetSet)
                if (matches && msg.status != MessageStatus.READ) {
                    messagesList[i] = msg.copy(status = MessageStatus.READ)
                    changed = true
                }
            }
            if (changed) saveMessagesToDisk()
        }
    }

    fun editMessage(context: Context, messageId: String, newText: String): ChatMessage? {
        init(context)
        synchronized(lock) {
            val idx = messagesList.indexOfFirst { it.messageId == messageId }
            if (idx < 0) return null
            val msg = messagesList[idx]
            if (msg.isDeletedForAll) return null
            val updated = msg.copy(text = newText, isEdited = true)
            messagesList[idx] = updated
            saveMessagesToDisk()
            return updated
        }
    }

    fun deleteMessageForMe(context: Context, messageId: String): String? {
        init(context)
        synchronized(lock) {
            val idx = messagesList.indexOfFirst { it.messageId == messageId }
            if (idx < 0) return null
            val convId = messagesList[idx].conversationId
            messagesList.removeAt(idx)
            saveMessagesToDisk()
            return convId
        }
    }

    fun deleteMessageForEveryone(context: Context, messageId: String): ChatMessage? {
        init(context)
        synchronized(lock) {
            val idx = messagesList.indexOfFirst { it.messageId == messageId }
            if (idx < 0) return null
            val msg = messagesList[idx]
            val updated = msg.copy(
                contentType = MessageContentType.TEXT,
                text = "This message was deleted",
                audioFilePath = null,
                mediaFilePath = null,
                isDeletedForAll = true,
                reactions = mutableMapOf()
            )
            messagesList[idx] = updated
            saveMessagesToDisk()
            return updated
        }
    }

    fun setReaction(context: Context, messageId: String, reactorId: String, emoji: String): ChatMessage? {
        init(context)
        synchronized(lock) {
            val idx = messagesList.indexOfFirst { it.messageId == messageId }
            if (idx < 0) return null
            val msg = messagesList[idx]
            val nextReactions = msg.reactions.toMutableMap()
            if (emoji.isBlank() || nextReactions[reactorId] == emoji) {
                nextReactions.remove(reactorId)
            } else {
                nextReactions[reactorId] = emoji
            }
            val updated = msg.copy(reactions = nextReactions)
            messagesList[idx] = updated
            saveMessagesToDisk()
            return updated
        }
    }

    fun enqueueSyncPacket(context: Context, packet: WirePacket) {
        init(context)
        synchronized(lock) {
            pendingSyncPackets.add(packet)
            savePendingSyncToDisk()
        }
    }

    fun getPendingSyncPacketsForPeer(context: Context, peerId: String): List<WirePacket> {
        init(context)
        synchronized(lock) {
            return pendingSyncPackets.filter { it.targetId == peerId }.toList()
        }
    }

    fun removePendingSyncPacket(context: Context, packet: WirePacket) {
        init(context)
        synchronized(lock) {
            pendingSyncPackets.remove(packet)
            savePendingSyncToDisk()
        }
    }

    private fun statusRank(status: MessageStatus): Int = when (status) {
        MessageStatus.PENDING -> 0
        MessageStatus.SENT -> 1
        MessageStatus.DELIVERED -> 1
        MessageStatus.READ -> 2
    }

    fun getUnreadCount(conversationId: String): Int {
        synchronized(lock) {
            return unreadCounts[conversationId] ?: 0
        }
    }

    fun getTotalUnreadCount(): Int {
        synchronized(lock) {
            return unreadCounts.values.sum()
        }
    }

    fun markConversationRead(conversationId: String) {
        synchronized(lock) {
            val hadUnread = (unreadCounts[conversationId] ?: 0) > 0
            unreadCounts[conversationId] = 0
            if (hadUnread && ::unreadFile.isInitialized) {
                saveUnreadToDisk()
            }
        }
    }
}
