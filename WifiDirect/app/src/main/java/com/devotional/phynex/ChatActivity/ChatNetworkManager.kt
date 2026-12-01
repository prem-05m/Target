package com.devotional.phynex.ChatActivity

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.p2p.WifiP2pManager
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import com.devotional.phynex.FileActivity.PeerTransferHelper
import com.devotional.phynex.TransferNotificationHelper
import com.devotional.phynex.engine.ConnectionManager
import com.devotional.phynex.engine.NetworkInterfaceDetector
import com.devotional.phynex.engine.ProtocolConstants
import com.devotional.phynex.engine.RouteAdvertiseEntry
import com.devotional.phynex.engine.TransportType
import com.google.gson.Gson
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

object ChatNetworkManager {

    const val FILE_PORT = 8778
    const val CHAT_PORT = 8779
    const val DISCOVERY_PORT = 8780
    private const val TAG = "ChatNetworkManager"

    interface Listener {
        fun onPeersUpdated() {}
        fun onMessageReceived(message: ChatMessage) {}
        fun onMessageStatusChanged(conversationId: String) {}
    }

    private val gson = Gson()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val sendExecutor = Executors.newCachedThreadPool()
    private val syncInFlight = java.util.Collections.synchronizedSet(HashSet<String>())
    private val localNetworks = CopyOnWriteArraySet<Network>()

    @Volatile
    private var isStarted = false

    @Volatile
    private var isReceivingFilesFlag = false

    @Volatile
    private var activeConversationId: String? = null

    @Volatile
    private var wasWifiDirectGroupFormed = false

    @Volatile
    private var initialNetworkCheckDone = false

    private var appContext: Context? = null
    private var chatServerSocket: ServerSocket? = null
    private var udpSocket: DatagramSocket? = null
    private var p2pReceiver: BroadcastReceiver? = null
    private var wifiP2pManager: WifiP2pManager? = null
    private var wifiP2pChannel: WifiP2pManager.Channel? = null

    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun setActiveConversation(conversationId: String?) {
        activeConversationId = conversationId
        val ctx = appContext ?: return
        if (conversationId != null) {
            val readIds = ChatRepository.markIncomingMessagesReadLocal(ctx, conversationId)
            notifyPeersUpdated()
            notifyMessageStatusChanged(conversationId)
            if (readIds.isNotEmpty()) {
                sendReadReceipt(conversationId, readIds)
            }
        }
    }

    fun setReceivingFiles(active: Boolean) {
        isReceivingFilesFlag = active
        appContext?.let { ctx ->
            sendExecutor.execute {
                broadcastBeaconOnce(ctx)
                val peers = ChatRepository.getAllPeers(ctx)
                for (peer in peers) {
                    val ip = peer.ipAddress.trim()
                    if (ip.isBlank()) continue
                    try {
                        openConnectedTcpSocket(ip, CHAT_PORT, 1500).use { sock ->
                            sock.soTimeout = 1500
                            val out = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), "UTF-8"))
                            val hello = WirePacket(
                                packetType = "HELLO",
                                deviceId = ChatRepository.getLocalDeviceId(ctx),
                                deviceName = ChatRepository.getLocalDeviceName(ctx),
                                deviceType = "MOBILE",
                                ipAddress = getBestLocalIp() ?: "",
                                filePort = FILE_PORT,
                                chatPort = CHAT_PORT,
                                receivingFiles = active
                            )
                            out.write(gson.toJson(hello))
                            out.write("\n")
                            out.flush()
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    fun getConnectionManager(context: Context? = appContext): ConnectionManager? {
        val ctx = context ?: appContext ?: return null
        return ConnectionManager.getInstance(ctx)
    }

    fun start(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        ChatRepository.init(ctx)
        ConnectionManager.getInstance(ctx)

        if (isStarted) return
        synchronized(this) {
            if (isStarted) return
            isStarted = true
            startChatTcpServer(ctx)
            startUdpDiscoveryListener(ctx)
            startBeaconAndWatchdogLoop(ctx)
            registerWifiDirectMonitor(ctx)
            registerHotspotApMonitor(ctx)
            registerConnectivityMonitor(ctx)
            triggerImmediateDiscovery()
        }
    }

    private fun registerConnectivityMonitor(ctx: Context) {
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return

            @Suppress("DEPRECATION")
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net)
                if (caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
                ) {
                    localNetworks.add(net)
                }
            }

            val activeCaps = cm.getNetworkCapabilities(cm.activeNetwork)
            if (activeCaps != null) {
                val hasInternet = activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                val isWifi = activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                if (hasInternet || isWifi) {
                    TransferNotificationHelper.showNetworkConnectedNotification(
                        ctx,
                        if (isWifi) "Wi-Fi Connected" else "Network Connected",
                        "Target is ready to discover PCs, share files & chat offline"
                    )
                }
            }
            initialNetworkCheckDone = true

            // Monitor ALL Wi-Fi & Ethernet networks EVEN WITHOUT internet capability
            val localWifiRequest = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(localWifiRequest, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    localNetworks.add(network)
                    if (!initialNetworkCheckDone) return
                    TransferNotificationHelper.showNetworkConnectedNotification(
                        ctx,
                        "Wi-Fi Connected (Offline Ready)",
                        "Target ready to share files & messages without internet"
                    )
                    triggerImmediateDiscovery()
                }

                override fun onLost(network: Network) {
                    localNetworks.remove(network)
                }
            })

            val internetRequest = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(internetRequest, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val caps = cm.getNetworkCapabilities(network)
                    if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
                        caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
                    ) {
                        localNetworks.add(network)
                    }
                    if (!initialNetworkCheckDone) return
                    triggerImmediateDiscovery()
                }

                override fun onLost(network: Network) {
                    localNetworks.remove(network)
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Connectivity monitor error: ${e.message}")
        }
    }

    private var apReceiver: BroadcastReceiver? = null

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerHotspotApMonitor(ctx: Context) {
        try {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action == "android.net.wifi.WIFI_AP_STATE_CHANGED") {
                        triggerImmediateDiscovery()
                    }
                }
            }
            apReceiver = receiver
            val filter = IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                ctx.registerReceiver(receiver, filter)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Hotspot AP monitor registration failed: ${e.message}")
        }
    }

    private fun registerWifiDirectMonitor(ctx: Context) {
        try {
            wifiP2pManager = ctx.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
            wifiP2pChannel = wifiP2pManager?.initialize(ctx, Looper.getMainLooper(), null)

            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action == WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION) {
                        checkWifiDirectConnectionAndSync(ctx)
                    }
                }
            }
            p2pReceiver = receiver
            ctx.registerReceiver(receiver, IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION))
            checkWifiDirectConnectionAndSync(ctx)
        } catch (e: Exception) {
            Log.w(TAG, "P2P monitor registration failed: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun checkWifiDirectConnectionAndSync(context: Context? = appContext) {
        val ctx = context ?: return
        val mgr = wifiP2pManager ?: return
        val ch = wifiP2pChannel ?: return
        try {
            mgr.requestConnectionInfo(ch) { info ->
                val formed = info != null && info.groupFormed
                if (formed && !wasWifiDirectGroupFormed) {
                    wasWifiDirectGroupFormed = true
                    TransferNotificationHelper.showNetworkConnectedNotification(
                        ctx,
                        "Wi-Fi Direct Connected",
                        "Direct link active — queued messages & files ready"
                    )
                } else if (!formed) {
                    wasWifiDirectGroupFormed = false
                }

                if (info != null && info.groupFormed) {
                    val goIp = info.groupOwnerAddress?.hostAddress
                    if (!info.isGroupOwner && !goIp.isNullOrBlank()) {
                        sendExecutor.execute {
                            sendHelloAndSync(ctx, goIp, isWifiDirect = true)
                        }
                    } else {
                        sendExecutor.execute {
                            broadcastBeaconOnce(ctx)
                        }
                    }
                }
            }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    private fun startChatTcpServer(ctx: Context) {
        Thread {
            try {
                val server = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(CHAT_PORT))
                }
                chatServerSocket = server
                Log.d(TAG, "Chat TCP server listening on $CHAT_PORT")
                while (isStarted && !server.isClosed) {
                    val client = server.accept()
                    sendExecutor.execute { handleIncomingTcpClient(ctx, client) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Chat TCP server error: ${e.message}")
            }
        }.apply {
            isDaemon = true
            name = "TargetChatTcpServer"
            start()
        }
    }

    private fun handleIncomingTcpClient(ctx: Context, socket: Socket) {
        try {
            socket.soTimeout = 15_000
            val remoteIp = socket.inetAddress?.hostAddress.orEmpty()
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
            val localId = ChatRepository.getLocalDeviceId(ctx)

            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                val packet = try {
                    gson.fromJson(line, WirePacket::class.java)
                } catch (_: Exception) {
                    null
                } ?: continue

                when (packet.packetType) {
                    "HELLO" -> {
                        val peerId = packet.deviceId
                        if (peerId.isBlank() || peerId == localId) continue
                        val prev = ChatRepository.getPeer(ctx, peerId)
                        val wasOffline = prev == null || !prev.isOnline

                        val peerType = parseDeviceType(packet.deviceType)
                        val peerIp = remoteIp.ifBlank { packet.ipAddress }
                        val isTailscale = NetworkInterfaceDetector.isTailscaleIp(peerIp)
                        val cm = ConnectionManager.getInstance(ctx)
                        if (peerType == DeviceType.PC && !isTailscale && !cm.interfaces.isHotspotIpAllowedForPc(ctx, peerIp)) {
                            val reject = buildHelloPacket(ctx).copy(packetType = "AUTH_REJECT", text = "HOTSPOT_HOST_ONLY")
                            writer.write(gson.toJson(reject))
                            writer.newLine()
                            writer.flush()
                            continue
                        }
                        val localIp = if (isTailscale) {
                            prev?.ipAddress.orEmpty()
                        } else {
                            peerIp
                        }
                        val advertisedTs = if (isTailscale) {
                            peerIp
                        } else {
                            packet.tailscaleIp.ifBlank { prev?.tailscaleIp.orEmpty() }
                        }

                        val peer = if (isTailscale) {
                            val localOk = localIp.isNotBlank() && (peerType != DeviceType.PC || cm.interfaces.isHotspotIpAllowedForPc(ctx, localIp))
                            val canRecv = localOk && (if (peerType == DeviceType.PC) true else (localIp.startsWith("192.168.49.") && (prev?.receivingFiles == true || packet.receivingFiles)))
                            PeerDevice(
                                deviceId = peerId,
                                deviceName = packet.deviceName.ifBlank { prev?.deviceName.orEmpty().ifBlank { peerIp } },
                                deviceType = peerType,
                                ipAddress = if (localOk) localIp else "",
                                tailscaleIp = advertisedTs,
                                isOnline = true,
                                isWifiDirect = prev?.isWifiDirect == true || localIp.startsWith("192.168.49."),
                                receivingFiles = canRecv,
                                lastSeenMs = System.currentTimeMillis()
                            )
                        } else {
                            val isPc = peerType == DeviceType.PC
                            val isWfdIp = peerIp.startsWith("192.168.49.")
                            val localIf = if (isPc) {
                                cm.interfaces.findHotspotInterfaceForPc(ctx, peerIp)
                            } else {
                                cm.interfaces.findBestInterfaceForTarget(ctx, peerIp)
                            }
                            val canRecv = if (isPc) true else (isWfdIp && (packet.receivingFiles || prev?.receivingFiles == true))
                            val regPeer = cm.registry.upsertPeerAndRoute(
                                deviceId = peerId,
                                deviceName = packet.deviceName.ifBlank { peerIp },
                                deviceType = peerType,
                                remoteIp = peerIp,
                                localInterfaceIp = localIf?.ipAddress.orEmpty(),
                                transport = if (isPc) TransportType.PHONE_HOTSPOT
                                else if (isWfdIp) TransportType.WIFI_DIRECT
                                else (localIf?.transport ?: TransportType.SAME_WIFI_LAN),
                                receivingFiles = canRecv,
                                filePort = if (packet.filePort > 0) packet.filePort else FILE_PORT,
                                advertisedRoutes = if (isPc || !isWfdIp) emptyList() else packet.routes
                            )
                            regPeer.copy(
                                tailscaleIp = advertisedTs,
                                isWifiDirect = regPeer.isWifiDirect || isWfdIp,
                                receivingFiles = canRecv
                            )
                        }
                        ChatRepository.upsertPeer(ctx, peer)
                        if (wasOffline && peer.isWifiDirect) {
                            TransferNotificationHelper.showPeerConnectedNotification(ctx, peer)
                        }
                        notifyPeersUpdated()

                        val myHello = buildHelloPacket(ctx, targetIp = peerIp)
                        writer.write(gson.toJson(myHello))
                        writer.newLine()
                        writer.flush()

                        sendExecutor.execute {
                            flushPendingMessagesToPeer(ctx, peer)
                        }
                    }

                    "CHAT_MSG" -> {
                        val senderId = packet.senderId
                        if (senderId.isBlank() || senderId == localId) continue
                        val senderType = parseDeviceType(packet.senderType)
                        val peerIp = remoteIp.ifBlank { packet.ipAddress }
                        val isTailscale = NetworkInterfaceDetector.isTailscaleIp(peerIp)
                        val cm = ConnectionManager.getInstance(ctx)
                        val allowLocal = !isTailscale && (senderType != DeviceType.PC || cm.interfaces.isHotspotIpAllowedForPc(ctx, peerIp))

                        val prev = ChatRepository.getPeer(ctx, senderId)
                        val localIp = if (allowLocal) {
                            peerIp
                        } else if (prev != null && prev.ipAddress.isNotBlank() &&
                            (senderType != DeviceType.PC || cm.interfaces.isHotspotIpAllowedForPc(ctx, prev.ipAddress))
                        ) {
                            prev.ipAddress
                        } else {
                            ""
                        }
                        val tsIp = if (isTailscale) {
                            peerIp
                        } else {
                            packet.tailscaleIp.ifBlank { prev?.tailscaleIp.orEmpty() }
                        }
                        val peerObj = PeerDevice(
                            deviceId = senderId,
                            deviceName = packet.senderName.ifBlank { prev?.deviceName.orEmpty().ifBlank { peerIp } },
                            deviceType = senderType,
                            ipAddress = localIp,
                            tailscaleIp = tsIp,
                            isOnline = isTailscale || allowLocal,
                            isWifiDirect = localIp.startsWith("192.168.49."),
                            receivingFiles = localIp.isNotBlank() && (if (senderType == DeviceType.PC) true else (localIp.startsWith("192.168.49.") && prev?.receivingFiles == true)),
                            lastSeenMs = System.currentTimeMillis()
                        )
                        ChatRepository.upsertPeer(ctx, peerObj)
                        if (prev == null || !prev.isOnline) {
                            TransferNotificationHelper.showPeerConnectedNotification(ctx, peerObj)
                        }

                        val contentType = parseContentType(packet.contentType)
                        var savedAudioPath: String? = null
                        var savedMediaPath: String? = null

                        if (contentType == MessageContentType.AUDIO && packet.audioBase64.isNotBlank()) {
                            try {
                                val bytes = Base64.decode(packet.audioBase64, Base64.DEFAULT)
                                val outFile = ChatRepository.getAudioOutputFile(ctx, packet.messageId, packet.audioExt)
                                outFile.writeBytes(bytes)
                                savedAudioPath = outFile.absolutePath
                            } catch (e: Exception) {
                                Log.e(TAG, "Failed saving incoming audio: ${e.message}")
                            }
                        } else if ((contentType == MessageContentType.STICKER || contentType == MessageContentType.GIF) &&
                            packet.audioBase64.isNotBlank()
                        ) {
                            try {
                                val bytes = Base64.decode(packet.audioBase64, Base64.DEFAULT)
                                val defaultExt = if (contentType == MessageContentType.GIF) "gif" else "png"
                                val ext = packet.audioExt.ifBlank { defaultExt }
                                val outFile = ChatRepository.getMediaOutputFile(ctx, packet.messageId, ext)
                                outFile.writeBytes(bytes)
                                savedMediaPath = outFile.absolutePath
                            } catch (e: Exception) {
                                Log.e(TAG, "Failed saving incoming media: ${e.message}")
                            }
                        }

                        val isUnread = activeConversationId != senderId
                        val incomingMsg = ChatMessage(
                            messageId = packet.messageId.ifBlank { UUID.randomUUID().toString() },
                            conversationId = senderId,
                            senderId = senderId,
                            senderName = packet.senderName.ifBlank { "Peer" },
                            senderType = senderType,
                            targetId = localId,
                            contentType = contentType,
                            text = packet.text,
                            audioFilePath = savedAudioPath,
                            audioExt = packet.audioExt.ifBlank { "m4a" },
                            audioDurationMs = packet.audioDurationMs,
                            mediaFilePath = savedMediaPath,
                            mediaExt = packet.audioExt.ifBlank { if (contentType == MessageContentType.GIF) "gif" else "png" },
                            timestamp = if (packet.timestamp > 0) packet.timestamp else System.currentTimeMillis(),
                            isFromMe = false,
                            status = if (isUnread) MessageStatus.SENT else MessageStatus.READ,
                            replyToMessageId = packet.replyToMessageId?.takeIf { it.isNotBlank() },
                            replyToSenderName = packet.replyToSenderName?.takeIf { it.isNotBlank() },
                            replyToPreview = packet.replyToPreview?.takeIf { it.isNotBlank() }
                        )

                        val inserted = ChatRepository.addMessage(ctx, incomingMsg, incrementUnreadIfIncoming = isUnread)

                        val ack = WirePacket(
                            packetType = "CHAT_ACK",
                            messageId = incomingMsg.messageId,
                            deviceId = localId,
                            deviceName = ChatRepository.getLocalDeviceName(ctx)
                        )
                        writer.write(gson.toJson(ack))
                        writer.newLine()
                        writer.flush()

                        // If user currently has this chat open, notify sender immediately that it is READ (double tick)
                        if (!isUnread) {
                            sendReadReceipt(senderId, listOf(incomingMsg.messageId))
                        }

                        notifyPeersUpdated()
                        if (inserted) {
                            notifyMessageReceived(incomingMsg)
                            if (isUnread) {
                                TransferNotificationHelper.showChatMessageNotification(ctx, incomingMsg)
                            }
                        }
                    }

                    "CHAT_ACK" -> {
                        val msgId = packet.messageId
                        val ackPeerId = packet.deviceId
                        if (msgId.isNotBlank()) {
                            ChatRepository.markMessageStatus(ctx, msgId, MessageStatus.SENT, ackPeerId)
                            notifyMessageStatusChanged(ackPeerId)
                            notifyPeersUpdated()
                        }
                    }

                    "CHAT_READ" -> {
                        val readerId = packet.senderId.ifBlank { packet.deviceId }
                        if (readerId.isNotBlank() && readerId != localId) {
                            val ids = if (packet.targetMessageIds.isNotEmpty()) {
                                packet.targetMessageIds
                            } else if (packet.messageId.isNotBlank()) {
                                listOf(packet.messageId)
                            } else {
                                emptyList()
                            }
                            ChatRepository.markMessagesReadByPeer(ctx, readerId, ids)
                            notifyMessageStatusChanged(readerId)
                            notifyPeersUpdated()
                        }
                    }

                    "CHAT_EDIT" -> {
                        if (packet.messageId.isNotBlank()) {
                            val updated = ChatRepository.editMessage(ctx, packet.messageId, packet.text)
                            if (updated != null) {
                                notifyMessageStatusChanged(updated.conversationId)
                                notifyPeersUpdated()
                            }
                        }
                    }

                    "CHAT_DELETE_ALL" -> {
                        if (packet.messageId.isNotBlank()) {
                            val updated = ChatRepository.deleteMessageForEveryone(ctx, packet.messageId)
                            if (updated != null) {
                                notifyMessageStatusChanged(updated.conversationId)
                                notifyPeersUpdated()
                            }
                        }
                    }

                    "CHAT_REACT" -> {
                        val reactorId = packet.senderId.ifBlank { packet.deviceId }
                        if (packet.messageId.isNotBlank() && reactorId.isNotBlank()) {
                            val updated = ChatRepository.setReaction(ctx, packet.messageId, reactorId, packet.reactionEmoji)
                            if (updated != null) {
                                notifyMessageStatusChanged(updated.conversationId)
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun startUdpDiscoveryListener(ctx: Context) {
        Thread {
            try {
                val socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(DISCOVERY_PORT))
                }
                udpSocket = socket
                val buf = ByteArray(2048)
                val localId = ChatRepository.getLocalDeviceId(ctx)
                while (isStarted && !socket.isClosed) {
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    val raw = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                    val beacon = try {
                        gson.fromJson(raw, DiscoveryBeacon::class.java)
                    } catch (_: Exception) {
                        null
                    } ?: continue

                    if (beacon.app != "TARGET_SHARE") continue
                    if (beacon.deviceId.isBlank() || beacon.deviceId == localId) continue

                    val remoteIp = packet.address?.hostAddress?.takeIf { !it.isNullOrBlank() } ?: beacon.ipAddress
                    if (remoteIp.isBlank() || remoteIp in getAllLocalIpv4Addresses()) continue

                    val previous = ChatRepository.getPeer(ctx, beacon.deviceId)
                    val wasOffline = previous == null || !previous.isOnline
                    val peer = ConnectionManager.getInstance(ctx).handleIncomingBeacon(raw, remoteIp) ?: continue
                    ChatRepository.upsertPeer(ctx, peer)
                    if (wasOffline && peer.isWifiDirect) {
                        TransferNotificationHelper.showPeerConnectedNotification(ctx, peer)
                    }
                    notifyPeersUpdated()

                    if (wasOffline ||
                        ChatRepository.getPendingMessagesForPeer(ctx, peer.deviceId).isNotEmpty() ||
                        ChatRepository.getPendingSyncPacketsForPeer(ctx, peer.deviceId).isNotEmpty()
                    ) {
                        sendExecutor.execute {
                            if (wasOffline) {
                                sendHelloAndSync(ctx, remoteIp, isWifiDirect = peer.isWifiDirect)
                            } else {
                                flushPendingMessagesToPeer(ctx, peer)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "UDP discovery listener stopped: ${e.message}")
            }
        }.apply {
            isDaemon = true
            name = "TargetUdpDiscoveryListener"
            start()
        }
    }

    private fun startBeaconAndWatchdogLoop(ctx: Context) {
        Thread {
            var tick = 0
            while (isStarted) {
                try {
                    broadcastBeaconOnce(ctx)
                    ChatRepository.markStalePeersOffline(ctx, 10_000L)
                    val cm = ConnectionManager.getInstance(ctx)
                    cm.registry.markStaleOffline(10_000L, 20_000L)

                    // Strictly revoke local file-transfer availability if a PC is no longer in Phone Hotspot subnet
                    for (peer in ChatRepository.getAllPeers(ctx)) {
                        if (peer.deviceType == DeviceType.PC && peer.ipAddress.isNotBlank() &&
                            !cm.interfaces.isHotspotIpAllowedForPc(ctx, peer.ipAddress)
                        ) {
                            if (peer.receivingFiles || (peer.isOnline && peer.tailscaleIp.isBlank())) {
                                ChatRepository.upsertPeer(
                                    ctx,
                                    peer.copy(
                                        receivingFiles = false,
                                        isOnline = peer.isOnline && peer.tailscaleIp.isNotBlank()
                                    )
                                )
                            }
                        }
                    }

                    // Probe ARP clients on Phone Hotspot every tick (fixes M21/One UI delayed UDP broadcasts)
                    for (arpIp in cm.interfaces.readHotspotArpClientIps(ctx)) {
                        sendHelloAndSync(ctx, arpIp, isWifiDirect = false)
                    }

                    if (tick % 2 == 0) {
                        checkWifiDirectConnectionAndSync(ctx)
                    }
                    if (tick % 4 == 0) {
                        for (peer in ChatRepository.getAllPeers(ctx)) {
                            if (peer.deviceId != ChatRepository.WAIT_CHANNEL_ID && peer.tailscaleIp.isNotBlank()) {
                                sendHelloAndSync(ctx, peer.tailscaleIp, isWifiDirect = false)
                            }
                        }
                    }
                    // Retry pending messages/sync packets for any online peers
                    for (peer in ChatRepository.getOnlinePeers(ctx)) {
                        if (getCandidateChatIps(peer).isNotEmpty() &&
                            (ChatRepository.getPendingMessagesForPeer(ctx, peer.deviceId).isNotEmpty() ||
                                ChatRepository.getPendingSyncPacketsForPeer(ctx, peer.deviceId).isNotEmpty())
                        ) {
                            sendExecutor.execute { flushPendingMessagesToPeer(ctx, peer) }
                        }
                    }
                    notifyPeersUpdated()
                    tick++
                } catch (_: Exception) {
                }
                try {
                    Thread.sleep(2500)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }.apply {
            isDaemon = true
            name = "TargetBeaconLoop"
            start()
        }
    }

    fun triggerImmediateDiscovery() {
        val ctx = appContext ?: return
        sendExecutor.execute {
            broadcastBeaconOnce(ctx)
            checkWifiDirectConnectionAndSync(ctx)
            val cm = ConnectionManager.getInstance(ctx)
            val probed = HashSet<String>()
            for (peer in ChatRepository.getAllPeers(ctx)) {
                if (peer.deviceId == ChatRepository.WAIT_CHANNEL_ID) continue
                val allowLocal = peer.ipAddress.isNotBlank() &&
                    (peer.deviceType != DeviceType.PC || cm.interfaces.isHotspotIpAllowedForPc(ctx, peer.ipAddress))
                if (allowLocal && probed.add(peer.ipAddress)) {
                    sendHelloAndSync(ctx, peer.ipAddress, peer.isWifiDirect)
                }
                if (peer.tailscaleIp.isNotBlank() && probed.add(peer.tailscaleIp)) {
                    sendHelloAndSync(ctx, peer.tailscaleIp, isWifiDirect = false)
                }
            }
            for (arpIp in cm.interfaces.readHotspotArpClientIps(ctx)) {
                if (probed.add(arpIp)) {
                    sendHelloAndSync(ctx, arpIp, isWifiDirect = false)
                }
            }
            scanLocalSubnetsOnTap(ctx, probed)
        }
    }

    @Volatile
    private var subnetScanInFlight = false

    private fun scanLocalSubnetsOnTap(ctx: Context, alreadyProbed: Set<String>) {
        if (subnetScanInFlight) return
        subnetScanInFlight = true
        try {
            val ifDetector = ConnectionManager.getInstance(ctx).interfaces
            val hotspotIfs = ifDetector.getActiveHotspotInterfaces(ctx)
            val wfdIfs = ifDetector.getActiveInterfaces(ctx).filter { it.transport == TransportType.WIFI_DIRECT }
            val scanIfs = hotspotIfs + wfdIfs
            val localIps = scanIfs.map { it.ipAddress }.toSet()
            val prefixes = scanIfs.mapNotNull { iface ->
                val parts = iface.ipAddress.split('.')
                if (parts.size == 4) "${parts[0]}.${parts[1]}.${parts[2]}." to (iface.transport == TransportType.WIFI_DIRECT) else null
            }.distinctBy { it.first }
            if (prefixes.isEmpty()) return

            val pool = Executors.newFixedThreadPool(32)
            try {
                for ((prefix, isWfd) in prefixes) {
                    val futures = (1..254).mapNotNull { host ->
                        val ip = "$prefix$host"
                        if (ip in localIps || ip in alreadyProbed) return@mapNotNull null
                        pool.submit {
                            try {
                                openConnectedTcpSocket(ip, CHAT_PORT, 240).use { s ->
                                    s.close()
                                }
                                sendHelloAndSync(ctx, ip, isWifiDirect = isWfd)
                            } catch (_: Exception) {
                            }
                        }
                    }
                    for (f in futures) {
                        try {
                            f.get()
                        } catch (_: Exception) {
                        }
                    }
                }
            } finally {
                pool.shutdownNow()
            }
        } catch (_: Exception) {
        } finally {
            subnetScanInFlight = false
        }
    }

    private fun getGatewayIpv4Addresses(ctx: Context): List<String> {
        val result = linkedSetOf<String>()
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return emptyList()
            for (net in getCandidateWifiNetworks(cm)) {
                val lp = cm.getLinkProperties(net) ?: continue
                for (route in lp.routes) {
                    val gw = route.gateway
                    if (gw is Inet4Address && !gw.isLoopbackAddress && !gw.isAnyLocalAddress) {
                        gw.hostAddress?.let { result.add(it) }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return result.toList()
    }

    private fun getCandidateWifiNetworks(cm: ConnectivityManager): List<Network> {
        val nets = linkedSetOf<Network>()
        nets.addAll(localNetworks)
        try {
            @Suppress("DEPRECATION")
            for (n in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(n)
                if (caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
                ) {
                    nets.add(n)
                }
            }
        } catch (_: Exception) {
        }
        return nets.toList()
    }

    private fun findMatchingLocalIpForTarget(targetIp: String): String? {
        val localIps = getAllLocalIpv4Addresses()
        val targetParts = targetIp.split('.')
        if (targetParts.size == 4) {
            val prefix3 = "${targetParts[0]}.${targetParts[1]}.${targetParts[2]}."
            localIps.firstOrNull { it.startsWith(prefix3) }?.let { return it }
            val prefix2 = "${targetParts[0]}.${targetParts[1]}."
            localIps.firstOrNull { it.startsWith(prefix2) }?.let { return it }
        }
        return if (targetIp.startsWith("192.168.49.")) {
            localIps.firstOrNull { it.startsWith("192.168.49.") }
        } else {
            localIps.firstOrNull { !it.startsWith("192.168.49.") } ?: localIps.firstOrNull()
        }
    }

    fun openConnectedTcpSocket(targetIp: String, port: Int, timeoutMs: Int): Socket {
        val ctx = appContext
        if (ctx != null) {
            return ConnectionManager.getInstance(ctx).routes.openBoundTcpSocket(ctx, targetIp, port, timeoutMs)
        }
        val matchingLocalIp = findMatchingLocalIpForTarget(targetIp)
        if (!matchingLocalIp.isNullOrBlank()) {
            try {
                val boundSocket = Socket()
                boundSocket.bind(InetSocketAddress(InetAddress.getByName(matchingLocalIp), 0))
                boundSocket.connect(InetSocketAddress(targetIp, port), timeoutMs)
                return boundSocket
            } catch (_: Exception) {
            }
        }
        val fallback = Socket()
        fallback.connect(InetSocketAddress(targetIp, port), timeoutMs)
        return fallback
    }

    private fun broadcastBeaconOnce(ctx: Context) {
        val beacon = ConnectionManager.getInstance(ctx).buildDiscoveryBeacon(isReceivingFilesFlag)
        val data = gson.toJson(beacon).toByteArray(Charsets.UTF_8)

        // 1. Send bound to every Wi-Fi/Ethernet Network (bypasses Cellular override when Wi-Fi has no internet)
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                for (net in getCandidateWifiNetworks(cm)) {
                    val hosts = linkedSetOf("255.255.255.255")
                    cm.getLinkProperties(net)?.linkAddresses?.forEach { la ->
                        val addr = la.address
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            computeBroadcast(addr, la.prefixLength)?.let { hosts.add(it) }
                        }
                    }
                    try {
                        DatagramSocket().use { sock ->
                            sock.broadcast = true
                            net.bindSocket(sock)
                            for (h in hosts) {
                                try {
                                    sock.send(DatagramPacket(data, data.size, InetAddress.getByName(h), DISCOVERY_PORT))
                                } catch (_: Exception) {
                                }
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }

        // 2. Send from EVERY local IPv4 NetworkInterface (covers Hotspot AP ap0/swlan0 and Wi-Fi Direct p2p0)
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (ifa in intf.interfaceAddresses) {
                    val addr = ifa.address
                    if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                    val targets = linkedSetOf("255.255.255.255")
                    (ifa.broadcast as? Inet4Address)?.hostAddress?.let { targets.add(it) }
                    if (addr.hostAddress?.startsWith("192.168.49.") == true) {
                        targets.add("192.168.49.255")
                    }
                    try {
                        DatagramSocket(InetSocketAddress(addr, 0)).use { sock ->
                            sock.broadcast = true
                            for (host in targets) {
                                try {
                                    sock.send(DatagramPacket(data, data.size, InetAddress.getByName(host), DISCOVERY_PORT))
                                } catch (_: Exception) {
                                }
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun computeBroadcast(addr: Inet4Address, prefixLen: Int): String? {
        if (prefixLen !in 1..30) return null
        val ipBytes = addr.address
        val mask = -1 shl (32 - prefixLen)
        val bcast = ByteArray(4)
        for (i in 0 until 4) {
            val shift = 24 - (i * 8)
            val m = (mask ushr shift) and 0xFF
            bcast[i] = ((ipBytes[i].toInt() and 0xFF) or (m.inv() and 0xFF)).toByte()
        }
        return try {
            InetAddress.getByAddress(bcast).hostAddress
        } catch (_: Exception) {
            null
        }
    }

    fun probeAndSyncPeer(ipAddress: String, callback: (Boolean, String) -> Unit) {
        val ctx = appContext ?: return
        val cleanIp = ipAddress.trim()
        if (cleanIp.isBlank()) {
            mainHandler.post { callback(false, "Please enter a valid IP address.") }
            return
        }
        sendExecutor.execute {
            val isWfd = cleanIp.startsWith("192.168.49.")
            var peer = sendHelloAndSync(ctx, cleanIp, isWifiDirect = isWfd)
            if (peer == null) {
                val cm = ConnectionManager.getInstance(ctx)
                if ((isWfd || cm.interfaces.isHotspotIpAllowedForPc(ctx, cleanIp)) &&
                    cm.routes.probePort(ctx, cleanIp, FILE_PORT, 1500)
                ) {
                    val localIf = if (isWfd) {
                        cm.interfaces.findBestInterfaceForTarget(ctx, cleanIp)
                    } else {
                        cm.interfaces.findHotspotInterfaceForPc(ctx, cleanIp)
                    }
                    peer = cm.registry.upsertPeerAndRoute(
                        deviceId = "IP-$cleanIp",
                        deviceName = cleanIp,
                        deviceType = if (isWfd) DeviceType.MOBILE else DeviceType.PC,
                        remoteIp = cleanIp,
                        localInterfaceIp = localIf?.ipAddress.orEmpty(),
                        transport = if (isWfd) TransportType.WIFI_DIRECT else TransportType.PHONE_HOTSPOT,
                        receivingFiles = true,
                        filePort = FILE_PORT
                    )
                    ChatRepository.upsertPeer(ctx, peer)
                    notifyPeersUpdated()
                }
            }
            mainHandler.post {
                if (peer != null) {
                    callback(true, "Connected to ${peer.deviceName}")
                } else {
                    callback(false, "Could not reach Target app on $cleanIp:$CHAT_PORT or $FILE_PORT")
                }
            }
        }
    }

    private fun sendHelloAndSync(ctx: Context, targetIp: String, isWifiDirect: Boolean): PeerDevice? {
        if (targetIp.isBlank() || targetIp in getAllLocalIpv4Addresses()) return null
        val cmCheck = ConnectionManager.getInstance(ctx)
        if (targetIp == cmCheck.interfaces.getTailscaleIpv4Address()) return null
        var resolvedPeer: PeerDevice? = null
        try {
            openConnectedTcpSocket(targetIp, CHAT_PORT, 3000).use { socket ->
                socket.soTimeout = 5000
                val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))

                writer.write(gson.toJson(buildHelloPacket(ctx, targetIp = targetIp)))
                writer.newLine()
                writer.flush()

                val responseLine = reader.readLine()
                if (!responseLine.isNullOrBlank()) {
                    val resp = gson.fromJson(responseLine, WirePacket::class.java)
                    if (resp != null && resp.packetType == "HELLO" &&
                        resp.deviceId.isNotBlank() &&
                        resp.deviceId != ChatRepository.getLocalDeviceId(ctx)
                    ) {
                        val prev = ChatRepository.getPeer(ctx, resp.deviceId)
                        val peerType = parseDeviceType(resp.deviceType)
                        val isTailscale = NetworkInterfaceDetector.isTailscaleIp(targetIp)
                        val cm = ConnectionManager.getInstance(ctx)
                        if (peerType == DeviceType.PC && !isTailscale && !cm.interfaces.isHotspotIpAllowedForPc(ctx, targetIp)) {
                            return null
                        }
                        val localIp = if (isTailscale) {
                            prev?.ipAddress.orEmpty()
                        } else {
                            targetIp
                        }
                        val tsIp = if (isTailscale) {
                            targetIp
                        } else {
                            resp.tailscaleIp.ifBlank { prev?.tailscaleIp.orEmpty() }
                        }

                        val peer = if (isTailscale) {
                            val localOk = localIp.isNotBlank() && (peerType != DeviceType.PC || cm.interfaces.isHotspotIpAllowedForPc(ctx, localIp))
                            val canRecv = localOk && (if (peerType == DeviceType.PC) true else (localIp.startsWith("192.168.49.") && prev?.receivingFiles == true))
                            PeerDevice(
                                deviceId = resp.deviceId,
                                deviceName = resp.deviceName.ifBlank { prev?.deviceName.orEmpty().ifBlank { targetIp } },
                                deviceType = peerType,
                                ipAddress = if (localOk) localIp else "",
                                tailscaleIp = tsIp,
                                isOnline = true,
                                isWifiDirect = prev?.isWifiDirect == true || localIp.startsWith("192.168.49."),
                                receivingFiles = canRecv,
                                lastSeenMs = System.currentTimeMillis()
                            )
                        } else {
                            val isPc = peerType == DeviceType.PC
                            val isWfdRoute = isWifiDirect || targetIp.startsWith("192.168.49.")
                            val localIf = if (isPc) {
                                cm.interfaces.findHotspotInterfaceForPc(ctx, targetIp)
                            } else {
                                cm.interfaces.findBestInterfaceForTarget(ctx, targetIp)
                            }
                            val canRecv = if (isPc) true else (isWfdRoute && (resp.receivingFiles || prev?.receivingFiles == true))
                            val regPeer = cm.registry.upsertPeerAndRoute(
                                deviceId = resp.deviceId,
                                deviceName = resp.deviceName.ifBlank { targetIp },
                                deviceType = peerType,
                                remoteIp = targetIp,
                                localInterfaceIp = localIf?.ipAddress.orEmpty(),
                                transport = if (isPc) TransportType.PHONE_HOTSPOT
                                else if (isWfdRoute) TransportType.WIFI_DIRECT
                                else (localIf?.transport ?: TransportType.SAME_WIFI_LAN),
                                receivingFiles = canRecv,
                                filePort = if (resp.filePort > 0) resp.filePort else FILE_PORT,
                                advertisedRoutes = if (isPc || !isWfdRoute) emptyList() else resp.routes
                            )
                            regPeer.copy(
                                tailscaleIp = tsIp,
                                isWifiDirect = regPeer.isWifiDirect || isWfdRoute,
                                receivingFiles = canRecv
                            )
                        }
                        ChatRepository.upsertPeer(ctx, peer)
                        if ((prev == null || !prev.isOnline) && peer.isWifiDirect) {
                            TransferNotificationHelper.showPeerConnectedNotification(ctx, peer)
                        }
                        resolvedPeer = peer
                        notifyPeersUpdated()
                    }
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "HELLO to $targetIp failed: ${e.message}")
        }

        resolvedPeer?.let { peer ->
            flushPendingMessagesToPeer(ctx, peer)
        }
        return resolvedPeer
    }

    fun formatReplyPreview(msg: ChatMessage): String {
        return when {
            msg.isDeletedForAll -> "Deleted message"
            msg.contentType == MessageContentType.AUDIO -> "🎤 Voice message"
            msg.contentType == MessageContentType.GIF -> "🎞️ GIF"
            msg.contentType == MessageContentType.STICKER -> "✨ Sticker"
            else -> msg.text.replace('\n', ' ').trim().take(80)
        }
    }

    fun sendTextMessage(targetId: String, text: String, replyTo: ChatMessage? = null): ChatMessage? {
        val ctx = appContext ?: return null
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty()) return null

        val msg = ChatMessage(
            messageId = UUID.randomUUID().toString(),
            conversationId = targetId,
            senderId = ChatRepository.getLocalDeviceId(ctx),
            senderName = ChatRepository.getLocalDeviceName(ctx),
            senderType = DeviceType.MOBILE,
            targetId = targetId,
            contentType = MessageContentType.TEXT,
            text = trimmed,
            timestamp = System.currentTimeMillis(),
            isFromMe = true,
            status = MessageStatus.PENDING,
            replyToMessageId = replyTo?.messageId,
            replyToSenderName = replyTo?.let { if (it.isFromMe) "You" else it.senderName },
            replyToPreview = replyTo?.let { formatReplyPreview(it) }
        )
        ChatRepository.addMessage(ctx, msg, incrementUnreadIfIncoming = false)
        notifyMessageReceived(msg)
        notifyPeersUpdated()

        sendExecutor.execute {
            dispatchMessageOrQueue(ctx, msg)
        }
        return msg
    }

    fun sendAudioMessage(targetId: String, audioFile: File, durationMs: Long, replyTo: ChatMessage? = null): ChatMessage? {
        val ctx = appContext ?: return null
        if (!audioFile.exists() || audioFile.length() <= 0L) return null

        val messageId = UUID.randomUUID().toString()
        val ext = audioFile.extension.ifBlank { "m4a" }
        val permanentFile = ChatRepository.getAudioOutputFile(ctx, messageId, ext)
        audioFile.copyTo(permanentFile, overwrite = true)

        val msg = ChatMessage(
            messageId = messageId,
            conversationId = targetId,
            senderId = ChatRepository.getLocalDeviceId(ctx),
            senderName = ChatRepository.getLocalDeviceName(ctx),
            senderType = DeviceType.MOBILE,
            targetId = targetId,
            contentType = MessageContentType.AUDIO,
            text = "",
            audioFilePath = permanentFile.absolutePath,
            audioExt = ext,
            audioDurationMs = durationMs,
            timestamp = System.currentTimeMillis(),
            isFromMe = true,
            status = MessageStatus.PENDING,
            replyToMessageId = replyTo?.messageId,
            replyToSenderName = replyTo?.let { if (it.isFromMe) "You" else it.senderName },
            replyToPreview = replyTo?.let { formatReplyPreview(it) }
        )
        ChatRepository.addMessage(ctx, msg, incrementUnreadIfIncoming = false)
        notifyMessageReceived(msg)
        notifyPeersUpdated()

        sendExecutor.execute {
            dispatchMessageOrQueue(ctx, msg)
        }
        return msg
    }

    fun sendMediaMessage(
        targetId: String,
        bytes: ByteArray,
        ext: String,
        isGif: Boolean,
        label: String = "",
        replyTo: ChatMessage? = null
    ): ChatMessage? {
        val ctx = appContext ?: return null
        if (bytes.isEmpty()) return null

        val messageId = UUID.randomUUID().toString()
        val safeExt = ext.trim('.').ifBlank { if (isGif) "gif" else "png" }
        val permanentFile = ChatRepository.getMediaOutputFile(ctx, messageId, safeExt)
        permanentFile.writeBytes(bytes)

        val type = if (isGif) MessageContentType.GIF else MessageContentType.STICKER
        val msg = ChatMessage(
            messageId = messageId,
            conversationId = targetId,
            senderId = ChatRepository.getLocalDeviceId(ctx),
            senderName = ChatRepository.getLocalDeviceName(ctx),
            senderType = DeviceType.MOBILE,
            targetId = targetId,
            contentType = type,
            text = label,
            mediaFilePath = permanentFile.absolutePath,
            mediaExt = safeExt,
            timestamp = System.currentTimeMillis(),
            isFromMe = true,
            status = MessageStatus.PENDING,
            replyToMessageId = replyTo?.messageId,
            replyToSenderName = replyTo?.let { if (it.isFromMe) "You" else it.senderName },
            replyToPreview = replyTo?.let { formatReplyPreview(it) }
        )
        ChatRepository.addMessage(ctx, msg, incrementUnreadIfIncoming = false)
        notifyMessageReceived(msg)
        notifyPeersUpdated()

        sendExecutor.execute {
            dispatchMessageOrQueue(ctx, msg)
        }
        return msg
    }

    fun sendReadReceipt(peerId: String, messageIds: List<String>) {
        val ctx = appContext ?: return
        if (peerId.isBlank() || messageIds.isEmpty()) return
        val pkt = WirePacket(
            packetType = "CHAT_READ",
            senderId = ChatRepository.getLocalDeviceId(ctx),
            targetId = peerId,
            targetMessageIds = messageIds,
            timestamp = System.currentTimeMillis()
        )
        sendSyncPacketOrQueue(ctx, peerId, pkt)
    }

    fun editAndSyncMessage(peerId: String, messageId: String, newText: String) {
        val ctx = appContext ?: return
        val updated = ChatRepository.editMessage(ctx, messageId, newText) ?: return
        notifyMessageStatusChanged(updated.conversationId)
        notifyPeersUpdated()

        val pkt = WirePacket(
            packetType = "CHAT_EDIT",
            messageId = messageId,
            senderId = ChatRepository.getLocalDeviceId(ctx),
            targetId = peerId,
            text = newText,
            timestamp = System.currentTimeMillis()
        )
        sendSyncPacketOrQueue(ctx, peerId, pkt)
    }

    fun deleteMessageForEveryoneAndSync(peerId: String, messageId: String) {
        val ctx = appContext ?: return
        val updated = ChatRepository.deleteMessageForEveryone(ctx, messageId) ?: return
        notifyMessageStatusChanged(updated.conversationId)
        notifyPeersUpdated()

        val pkt = WirePacket(
            packetType = "CHAT_DELETE_ALL",
            messageId = messageId,
            senderId = ChatRepository.getLocalDeviceId(ctx),
            targetId = peerId,
            timestamp = System.currentTimeMillis()
        )
        sendSyncPacketOrQueue(ctx, peerId, pkt)
    }

    fun toggleReactionAndSync(peerId: String, messageId: String, emoji: String) {
        val ctx = appContext ?: return
        val localId = ChatRepository.getLocalDeviceId(ctx)
        val updated = ChatRepository.setReaction(ctx, messageId, localId, emoji) ?: return
        notifyMessageStatusChanged(updated.conversationId)

        val pkt = WirePacket(
            packetType = "CHAT_REACT",
            messageId = messageId,
            senderId = localId,
            targetId = peerId,
            reactionEmoji = emoji,
            timestamp = System.currentTimeMillis()
        )
        sendSyncPacketOrQueue(ctx, peerId, pkt)
    }

    private fun getCandidateChatIps(peer: PeerDevice?): List<String> {
        if (peer == null) return emptyList()
        val ips = linkedSetOf<String>()
        if (peer.ipAddress.isNotBlank()) ips.add(peer.ipAddress.trim())
        if (peer.tailscaleIp.isNotBlank()) ips.add(peer.tailscaleIp.trim())
        return ips.toList()
    }

    private fun sendSyncPacketOrQueue(ctx: Context, peerId: String, pkt: WirePacket) {
        sendExecutor.execute {
            val peer = ChatRepository.getPeer(ctx, peerId)
            val sent = getCandidateChatIps(peer).any { targetIp -> sendRawPacket(targetIp, pkt) }
            if (!sent) {
                ChatRepository.enqueueSyncPacket(ctx, pkt)
            }
        }
    }

    private fun dispatchMessageOrQueue(ctx: Context, msg: ChatMessage) {
        val peer = ChatRepository.getPeer(ctx, msg.targetId)
        if (peer != null && getCandidateChatIps(peer).isNotEmpty()) {
            sendSingleMessageToPeer(ctx, msg, peer)
        }
    }

    private fun flushPendingMessagesToPeer(ctx: Context, peer: PeerDevice) {
        val candidates = getCandidateChatIps(peer)
        if (candidates.isEmpty()) return
        if (!syncInFlight.add(peer.deviceId)) return
        try {
            val pending = ChatRepository.getPendingMessagesForPeer(ctx, peer.deviceId)
            for (msg in pending) {
                sendSingleMessageToPeer(ctx, msg, peer)
            }

            val pendingSyncs = ChatRepository.getPendingSyncPacketsForPeer(ctx, peer.deviceId)
            for (pkt in pendingSyncs) {
                if (candidates.any { targetIp -> sendRawPacket(targetIp, pkt) }) {
                    ChatRepository.removePendingSyncPacket(ctx, pkt)
                }
            }
        } finally {
            syncInFlight.remove(peer.deviceId)
        }
    }

    private fun sendRawPacket(targetIp: String, pkt: WirePacket): Boolean {
        return try {
            openConnectedTcpSocket(targetIp, CHAT_PORT, 3000).use { socket ->
                socket.soTimeout = 4000
                val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
                writer.write(gson.toJson(pkt))
                writer.newLine()
                writer.flush()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun sendSingleMessageToPeer(ctx: Context, msg: ChatMessage, peer: PeerDevice): Boolean {
        val candidates = getCandidateChatIps(peer)
        if (candidates.isEmpty() || msg.isDeletedForAll) return false
        val wirePacket = buildWirePacketFromMessage(ctx, msg)
        for (targetIp in candidates) {
            try {
                openConnectedTcpSocket(targetIp, CHAT_PORT, 3500).use { socket ->
                    socket.soTimeout = 6000
                    val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))

                    writer.write(gson.toJson(wirePacket))
                    writer.newLine()
                    writer.flush()

                    ChatRepository.markMessageStatus(ctx, msg.messageId, MessageStatus.SENT, peer.deviceId)
                    val ackLine = reader.readLine()
                    if (!ackLine.isNullOrBlank()) {
                        val ack = gson.fromJson(ackLine, WirePacket::class.java)
                        if (ack?.packetType == "CHAT_ACK") {
                            ChatRepository.markMessageStatus(ctx, msg.messageId, MessageStatus.SENT, peer.deviceId)
                        }
                    }
                    notifyMessageStatusChanged(msg.conversationId)
                    notifyPeersUpdated()
                }
                return true
            } catch (e: Exception) {
                Log.d(TAG, "Failed delivering message ${msg.messageId} to $targetIp: ${e.message}")
            }
        }
        return false
    }

    private fun buildHelloPacket(ctx: Context, targetIp: String? = null): WirePacket {
        val cm = ConnectionManager.getInstance(ctx)
        val hotspotIf = if (!targetIp.isNullOrBlank()) {
            cm.interfaces.findHotspotInterfaceForPc(ctx, targetIp)
        } else {
            cm.interfaces.getActiveHotspotInterfaces(ctx).firstOrNull()
        }
        val advertisedIfs = if (hotspotIf != null) listOf(hotspotIf) else cm.interfaces.getActiveInterfaces(ctx)
        val routes = advertisedIfs.map {
            RouteAdvertiseEntry(
                ipAddress = it.ipAddress,
                transport = it.transport.wireName,
                priority = it.priority
            )
        }
        return WirePacket(
            packetType = "HELLO",
            deviceId = ChatRepository.getLocalDeviceId(ctx),
            deviceName = ChatRepository.getLocalDeviceName(ctx),
            deviceType = "MOBILE",
            ipAddress = hotspotIf?.ipAddress ?: getBestLocalIp().orEmpty(),
            tailscaleIp = cm.interfaces.getTailscaleIpv4Address().orEmpty(),
            filePort = FILE_PORT,
            chatPort = CHAT_PORT,
            receivingFiles = isReceivingFilesFlag,
            protocolVersion = ProtocolConstants.PROTOCOL_VERSION,
            tlsSupported = true,
            fingerprint = cm.security.localFingerprintSha256,
            routes = routes
        )
    }

    private fun buildWirePacketFromMessage(ctx: Context, msg: ChatMessage): WirePacket {
        var encodedBytes = ""
        var fileName = "msg"
        var fileExt = msg.audioExt
        when (msg.contentType) {
            MessageContentType.AUDIO -> {
                if (!msg.audioFilePath.isNullOrBlank()) {
                    val file = File(msg.audioFilePath)
                    if (file.exists()) {
                        encodedBytes = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                        fileName = file.name
                    }
                }
            }
            MessageContentType.STICKER, MessageContentType.GIF -> {
                fileExt = msg.mediaExt
                if (!msg.mediaFilePath.isNullOrBlank()) {
                    val file = File(msg.mediaFilePath)
                    if (file.exists()) {
                        encodedBytes = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                        fileName = file.name
                    }
                }
            }
            MessageContentType.TEXT -> {}
        }

        val tsIp = ConnectionManager.getInstance(ctx).interfaces.getTailscaleIpv4Address().orEmpty()
        return WirePacket(
            packetType = "CHAT_MSG",
            messageId = msg.messageId,
            senderId = ChatRepository.getLocalDeviceId(ctx),
            senderName = ChatRepository.getLocalDeviceName(ctx),
            senderType = "MOBILE",
            targetId = msg.targetId,
            tailscaleIp = tsIp,
            contentType = msg.contentType.name,
            text = msg.text,
            audioFileName = fileName,
            audioExt = fileExt,
            audioBase64 = encodedBytes,
            audioDurationMs = msg.audioDurationMs,
            timestamp = msg.timestamp,
            replyToMessageId = msg.replyToMessageId,
            replyToSenderName = msg.replyToSenderName,
            replyToPreview = msg.replyToPreview
        )
    }

    private fun parseDeviceType(raw: String?): DeviceType {
        return when (raw?.uppercase()) {
            "PC" -> DeviceType.PC
            "WAIT_CHANNEL" -> DeviceType.WAIT_CHANNEL
            else -> DeviceType.MOBILE
        }
    }

    private fun parseContentType(raw: String?): MessageContentType {
        return when (raw?.uppercase()) {
            "AUDIO" -> MessageContentType.AUDIO
            "STICKER" -> MessageContentType.STICKER
            "GIF" -> MessageContentType.GIF
            else -> MessageContentType.TEXT
        }
    }

    fun getBestLocalIp(): String? {
        return PeerTransferHelper.getWifiDirectIpAddress() ?: getAllLocalIpv4Addresses().firstOrNull()
    }

    fun getAllLocalIpv4Addresses(): List<String> {
        val scored = mutableListOf<Pair<Int, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                val ifName = intf.name.lowercase()
                if (ifName.contains("rmnet") || ifName.contains("ccmni") || ifName.contains("pdp") ||
                    ifName.contains("wwan") || ifName.contains("tun") || ifName.contains("tap") ||
                    ifName.contains("ppp") || ifName.contains("dummy") || ifName.contains("clat") ||
                    ifName.startsWith("v4-")
                ) {
                    continue
                }
                for (addr in intf.inetAddresses.toList()) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val ip = addr.hostAddress ?: continue
                        val priority = when {
                            ip.startsWith("192.168.") -> 0
                            ip.startsWith("10.") -> 1
                            ip.startsWith("172.") -> 2
                            else -> 5
                        }
                        scored.add(priority to ip)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return scored.sortedBy { it.first }.map { it.second }.distinct()
    }

    private fun notifyPeersUpdated() {
        mainHandler.post {
            for (l in listeners) l.onPeersUpdated()
        }
    }

    private fun notifyMessageReceived(message: ChatMessage) {
        mainHandler.post {
            for (l in listeners) l.onMessageReceived(message)
        }
    }

    private fun notifyMessageStatusChanged(conversationId: String) {
        mainHandler.post {
            for (l in listeners) l.onMessageStatusChanged(conversationId)
        }
    }
}
