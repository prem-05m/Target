package com.devotional.phynex.FileActivity

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.webkit.MimeTypeMap
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import com.devotional.phynex.ChatActivity.ChatNetworkManager
import com.devotional.phynex.engine.ConnectionManager
import com.devotional.phynex.engine.SecurityManager
import com.devotional.phynex.engine.TcpTransferManager
import com.devotional.phynex.HistoryActivity.HistoryItem
import com.devotional.phynex.InsetsHelper
import com.devotional.phynex.PermissionHelper
import com.devotional.phynex.R
import com.devotional.phynex.ThemeLogoHelper
import com.devotional.phynex.TransferNotificationHelper
import com.google.gson.Gson
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class FileReceiverActivity : AppCompatActivity() {

    private var port = 8778
    private var serverSocket: ServerSocket? = null
    private var preferPcMode = false

    private var isReceiving = false
    private var receiveThread: Thread? = null
    private var serverExecutor: ExecutorService? = null

    private val controlPort = PeerTransferHelper.CONTROL_PORT
    private var controlServerSocket: ServerSocket? = null
    private var discoverySocket: DatagramSocket? = null

    private var manager: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null

    @Volatile
    private var isControlServerRunning = false

    @Volatile
    private var isClientDiscoveryRunning = false

    @Volatile
    private var isClientAnnounced = false

    @Volatile
    private var sessionPeerDeviceName: String? = null

    @Volatile
    private var knownGroupOwnerIp: String? = null

    private data class PendingAskFile(
        val fileName: String,
        val stageFile: File,
        val bytesCount: Long,
        val peerName: String
    )

    private var pendingAskFile: PendingAskFile? = null

    private val pickAskFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        val pending = pendingAskFile
        pendingAskFile = null
        if (pending == null) return@registerForActivityResult
        if (treeUri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: SecurityException) {
            }
            Thread {
                val savedPath = SaveLocationManager.copyFileToTreeUri(this, treeUri, pending.fileName, pending.stageFile)
                    ?: SaveLocationManager.saveFileToDefaultDownloadsTarget(this, pending.fileName, pending.stageFile)
                pending.stageFile.delete()
                recordReceivedHistory(pending.fileName, pending.bytesCount, savedPath, pending.peerName)
                runOnUiThread {
                    Toast.makeText(this, "Saved: ${pending.fileName}", Toast.LENGTH_SHORT).show()
                }
            }.start()
        } else {
            Thread {
                val savedPath = SaveLocationManager.saveFileToDefaultDownloadsTarget(this, pending.fileName, pending.stageFile)
                pending.stageFile.delete()
                recordReceivedHistory(pending.fileName, pending.bytesCount, savedPath, pending.peerName)
                runOnUiThread {
                    Toast.makeText(this, "Saved in Downloads/Target: ${pending.fileName}", Toast.LENGTH_SHORT).show()
                }
            }.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_file_receiver)
        supportActionBar?.hide()

        val isDark = ThemeLogoHelper.isDarkModeEnabled(this)
        InsetsHelper.enableEdgeToEdge(this, lightStatusBar = !isDark)
        InsetsHelper.applySystemBarsPadding(
            view = findViewById(R.id.receiverTopHeaderContainer),
            applyTop = true,
            applyBottom = false
        )
        findViewById<com.devotional.phynex.views.FloatingParticlesView>(R.id.receiverParticles)
            ?.configure(com.devotional.phynex.views.FloatingParticlesView.MotionMode.DOWN, showWatermark = false)

        preferPcMode = intent.getBooleanExtra("extra_prefer_pc", false)
        ChatNetworkManager.start(this)

        findViewById<ImageButton>(R.id.btnReceiverBack).setOnClickListener {
            finish()
        }
        findViewById<TextView>(R.id.tvReceiverSaveInfo).text =
            "Saving to ${SaveLocationManager.getDisplaySummary(this)}"

        val localIps = ChatNetworkManager.getAllLocalIpv4Addresses()
        findViewById<TextView>(R.id.tvReceiverIp)?.text = localIps.firstOrNull() ?: if (preferPcMode) "Local Wi-Fi Ready" else "Wi-Fi Direct Ready"

        val btnStartReceive = findViewById<View>(R.id.btnStartReceive)
        val btnStopReceive = findViewById<View>(R.id.btnStopReceive)
        val btnOpenDownloads = findViewById<View>(R.id.btnOpenDownloads)
        val tvStatusHeadline = findViewById<TextView>(R.id.tvReceiverStatusHeadline)

        manager = getSystemService(WIFI_P2P_SERVICE) as WifiP2pManager
        channel = manager?.initialize(this, mainLooper, null)

        fun beginReceivingSession() {
            knownGroupOwnerIp?.let { goIp ->
                isClientAnnounced = false
                Thread { sendIpAddressToGroupOwner(goIp) }.start()
            }
            startReceiving()
            btnStartReceive.visibility = View.GONE
            btnStopReceive.visibility = View.VISIBLE
            tvStatusHeadline?.text = if (preferPcMode) "🟢 Ready to receive from PC (Offline/LAN)" else "🟢 Listening for sender..."
            val ips = ChatNetworkManager.getAllLocalIpv4Addresses()
            val ipSummary = if (ips.isNotEmpty()) " (${ips.first()})" else ""
            Toast.makeText(this, "Listening for Mobile & PC$ipSummary", Toast.LENGTH_SHORT).show()
            Log.d("FileReceiver", "Start Receiving active (preferPcMode=$preferPcMode)")
        }

        if (preferPcMode) {
            beginReceivingSession()
        }

        btnStartReceive.setOnClickListener {
            if (isReceiving) {
                Toast.makeText(this, "Already listening for connections.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (preferPcMode) {
                beginReceivingSession()
                return@setOnClickListener
            }
            manager?.requestConnectionInfo(channel) { info ->
                val isWfdGroup = info != null && info.groupFormed
                val hasWfdIp = ChatNetworkManager.getAllLocalIpv4Addresses().any { it.startsWith("192.168.49.") }
                if (!isWfdGroup && !hasWfdIp) {
                    runOnUiThread {
                        com.devotional.phynex.GlassDialogHelper.showConfirm(
                            context = this,
                            title = "Wi-Fi Direct Required",
                            message = "Receiving files from another phone requires a direct Wi-Fi Direct connection.\n\nPlease connect under Nearby Devices on the Home screen first.",
                            positiveText = "Connect Device",
                            negativeText = "Cancel",
                            onPositive = {
                                val intent = Intent(this, com.devotional.phynex.WifiDirectActivity::class.java).apply {
                                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                                }
                                startActivity(intent)
                            }
                        )
                    }
                    return@requestConnectionInfo
                }
                runOnUiThread {
                    PermissionHelper.ensureWifiDirectReady(this, 201) {
                        beginReceivingSession()
                    }
                }
            }
        }

        btnStopReceive.setOnClickListener {
            stopReceiving()
            btnStartReceive.visibility = View.VISIBLE
            btnStopReceive.visibility = View.GONE
            tvStatusHeadline?.text = "⚪ Receiver stopped"
        }

        btnOpenDownloads.setOnClickListener {
            openDownloadsFolder()
        }
    }

    override fun onStart() {
        super.onStart()
        setupP2pSessionHandshake()
    }

    override fun onStop() {
        stopControlServer()
        stopClientDiscovery()
        super.onStop()
    }

    override fun onDestroy() {
        stopControlServer()
        stopClientDiscovery()
        if (isReceiving) {
            isReceiving = false
            try {
                serverSocket?.close()
            } catch (_: Exception) {
            }
            receiveThread?.interrupt()
        }
        try { serverExecutor?.shutdownNow() } catch (_: Exception) {}
        serverExecutor = null
        super.onDestroy()
    }

    @SuppressLint("MissingPermission")
    private fun setupP2pSessionHandshake() {
        PeerTransferHelper.getPeerDeviceNameFromGroup(manager, channel) { peerName ->
            if (!peerName.isNullOrBlank()) {
                sessionPeerDeviceName = peerName
                getSharedPreferences(PeerTransferHelper.PREFS_CLIENT_INFO, MODE_PRIVATE)
                    .edit()
                    .putString(PeerTransferHelper.KEY_PEER_DEVICE_NAME, peerName)
                    .apply()
            }
        }

        try {
            manager?.requestConnectionInfo(channel) { info ->
                val groupOwnerIp = info?.groupOwnerAddress?.hostAddress
                if (info != null && info.groupFormed) {
                    if (info.isGroupOwner) {
                        startControlServer()
                    } else if (groupOwnerIp != null) {
                        knownGroupOwnerIp = groupOwnerIp
                        startClientDiscoveryAndAnnounce(groupOwnerIp)
                    }
                }
            }
        } catch (e: SecurityException) {
            Log.w("FileReceiver", "Missing permission for requestConnectionInfo: ${e.message}")
        }
    }

    private fun startClientDiscoveryAndAnnounce(groupOwnerIp: String) {
        if (isClientDiscoveryRunning) return
        isClientDiscoveryRunning = true
        isClientAnnounced = false

        Thread {
            var lastAnnounceMs = 0L
            while (isClientDiscoveryRunning) {
                val now = System.currentTimeMillis()
                val shouldRefresh = !isClientAnnounced || (isReceiving && now - lastAnnounceMs >= 5000L)
                if (shouldRefresh) {
                    if (sendIpAddressToGroupOwner(groupOwnerIp)) {
                        isClientAnnounced = true
                        lastAnnounceMs = System.currentTimeMillis()
                    }
                }
                try {
                    Thread.sleep(1500)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }.start()

        Thread {
            try {
                val udpSocket = DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(PeerTransferHelper.DISCOVERY_UDP_PORT))
                }
                discoverySocket = udpSocket
                val buf = ByteArray(256)
                while (isClientDiscoveryRunning && !udpSocket.isClosed) {
                    val packet = DatagramPacket(buf, buf.size)
                    udpSocket.receive(packet)
                    val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                    if (msg == PeerTransferHelper.DISCOVERY_MESSAGE) {
                        val senderHost = packet.address?.hostAddress ?: groupOwnerIp
                        if (!sendIpAddressToGroupOwner(senderHost) && senderHost != groupOwnerIp) {
                            sendIpAddressToGroupOwner(groupOwnerIp)
                        }
                    }
                }
            } catch (e: Exception) {
                if (isClientDiscoveryRunning) {
                    Log.d("FileReceiver", "Discovery UDP listener stopped: ${e.message}")
                }
            }
        }.start()
    }

    private fun stopClientDiscovery() {
        isClientDiscoveryRunning = false
        try {
            discoverySocket?.close()
        } catch (_: Exception) {
        }
        discoverySocket = null
    }

    private fun sendIpAddressToGroupOwner(groupOwnerAddress: String): Boolean {
        return try {
            val socket = Socket()
            socket.connect(InetSocketAddress(groupOwnerAddress, controlPort), 2500)
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream()))
            val localIp = PeerTransferHelper.getWifiDirectIpAddress()
            val localName = PeerTransferHelper.getLocalDeviceName(this)
            writer.write(PeerTransferHelper.formatControlMessage(localIp, localName))
            writer.newLine()
            writer.flush()

            try {
                socket.soTimeout = 1500
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                val ack = reader.readLine()
                if (ack != null && ack.contains("|DEVICENAME:")) {
                    val peerName = ack.substringAfter("|DEVICENAME:").trim().ifBlank { null }
                    if (peerName != null) {
                        sessionPeerDeviceName = peerName
                        getSharedPreferences(PeerTransferHelper.PREFS_CLIENT_INFO, MODE_PRIVATE)
                            .edit()
                            .putString(PeerTransferHelper.KEY_PEER_DEVICE_NAME, peerName)
                            .apply()
                    }
                }
            } catch (_: Exception) {
            }

            socket.close()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun startReceiving() {
        isReceiving = true
        ChatNetworkManager.setReceivingFiles(true)
        serverExecutor?.shutdownNow()
        val exec = Executors.newCachedThreadPool()
        serverExecutor = exec
        receiveThread = Thread {
            try {
                if (serverSocket?.isBound == true) {
                    serverSocket?.close()
                }
                serverSocket = ServerSocket().apply {
                    reuseAddress = true
                    receiveBufferSize = 2 * 1024 * 1024
                    bind(InetSocketAddress(port))
                }

                while (isReceiving && serverSocket?.isClosed == false) {
                    val clientSocket = serverSocket!!.accept()
                    exec.execute {
                        handleAcceptedClient(clientSocket)
                    }
                }
            } catch (e: SocketException) {
                if (isReceiving) {
                    runOnUiThread { Toast.makeText(this, "SocketException: ${e.message}", Toast.LENGTH_SHORT).show() }
                }
            } catch (e: Exception) {
                if (isReceiving) {
                    runOnUiThread { Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_SHORT).show() }
                }
            } finally {
                isReceiving = false
                ChatNetworkManager.setReceivingFiles(false)
                try {
                    serverSocket?.close()
                } catch (_: Exception) {
                }
            }
        }
        receiveThread?.start()
    }

    private fun handleAcceptedClient(clientSocket: Socket) {
        val transferItemId = UUID.randomUUID().toString()
        try {
            val remoteIp = clientSocket.inetAddress?.hostAddress.orEmpty()
            val cm = ConnectionManager.getInstance(this)
            val isLocalOrWfd = remoteIp.startsWith("127.") || remoteIp.startsWith("192.168.49.")
            val isHotspotPc = cm.interfaces.isHotspotIpAllowedForPc(this, remoteIp)

            clientSocket.tcpNoDelay = true
            clientSocket.receiveBufferSize = 2 * 1024 * 1024
            clientSocket.sendBufferSize = 2 * 1024 * 1024
            val inputStream = clientSocket.getInputStream()
            val outputStream = clientSocket.getOutputStream()
            val metadataLine = readLineRaw(inputStream)

            val isKnownPc = com.devotional.phynex.ChatActivity.ChatRepository.getAllPeers(this).any {
                it.deviceType == com.devotional.phynex.ChatActivity.DeviceType.PC && it.ipAddress == remoteIp
            }
            val senderClaimedPc = metadataLine.contains("TYPE:PC") || isKnownPc ||
                (metadataLine.contains("|DEVICENAME:") && metadataLine.substringAfter("|DEVICENAME:").contains("PC", ignoreCase = true))
            val allowedConnection = isLocalOrWfd || (isHotspotPc && (senderClaimedPc || metadataLine == "PROBE"))

            if (!allowedConnection) {
                if (metadataLine.startsWith("TLS_HELLO|")) {
                    try {
                        val reason = if (senderClaimedPc) "HOTSPOT_HOST_ONLY" else "WIFI_DIRECT_REQUIRED"
                        outputStream.write("AUTH_REJECT|REASON:$reason\n".toByteArray(Charsets.UTF_8))
                        outputStream.flush()
                    } catch (_: Exception) {
                    }
                }
                try { clientSocket.close() } catch (_: Exception) {}
                return
            }

            if (metadataLine.startsWith("TLS_HELLO|")) {
                handleIncomingV2TlsClient(clientSocket, metadataLine, transferItemId)
                return
            }

            val metadataWriter = BufferedWriter(OutputStreamWriter(outputStream))
            if (metadataLine == "PROBE" || !metadataLine.contains("FILENAME:")) {
                if (metadataLine == "PROBE") {
                    try {
                        metadataWriter.write("READY\n")
                        metadataWriter.flush()
                    } catch (_: Exception) {
                    }
                }
                try {
                    clientSocket.close()
                } catch (_: Exception) {
                }
                return
            }
            val rawFileName = metadataLine.substringAfter("FILENAME:").substringBefore("|FILESIZE:")
            val safeFileName = File(rawFileName).name.ifBlank { "received_file" }
            val expectedSize = metadataLine.substringAfter("|FILESIZE:", "0").substringBefore("|BATCHINDEX:").substringBefore("|DEVICENAME:").toLongOrNull() ?: 0L
            val batchTotalBytes = if (metadataLine.contains("|BATCHTOTALBYTES:")) {
                metadataLine.substringAfter("|BATCHTOTALBYTES:").substringBefore("|DEVICENAME:").toLongOrNull() ?: 0L
            } else {
                0L
            }
            val batchTotalFiles = if (metadataLine.contains("|BATCHTOTAL:")) {
                metadataLine.substringAfter("|BATCHTOTAL:").substringBefore("|BATCHTOTALBYTES:").toIntOrNull() ?: 1
            } else {
                1
            }
            val senderNameFromSocket = if (metadataLine.contains("|DEVICENAME:")) {
                metadataLine.substringAfter("|DEVICENAME:").trim().ifBlank { null }
            } else {
                null
            }

            val cachedPeerName = getSharedPreferences(PeerTransferHelper.PREFS_CLIENT_INFO, MODE_PRIVATE)
                .getString(PeerTransferHelper.KEY_PEER_DEVICE_NAME, null)
            val resolvedPeerName = senderNameFromSocket
                ?: sessionPeerDeviceName
                ?: cachedPeerName
                ?: "Unknown device"

            val destination = openReceiveDestination(safeFileName)
            val alreadyReceivedBytes = destination.resumeOffset

            val localDeviceName = PeerTransferHelper.getLocalDeviceName(this)
                .replace("|", "_")
                .replace("\n", " ")

            metadataWriter.write("OFFSET:$alreadyReceivedBytes|DEVICENAME:$localDeviceName\n")
            metadataWriter.flush()

            val isPcPeer = preferPcMode ||
                resolvedPeerName.contains("PC", ignoreCase = true) ||
                metadataLine.contains("PC", ignoreCase = true)
            TransferSessionManager.registerActiveSocket(clientSocket)
            TransferSessionManager.beginOrAppendReceiveItem(
                senderName = resolvedPeerName,
                id = transferItemId,
                fileName = safeFileName,
                expectedSize = expectedSize,
                batchTotalBytes = batchTotalBytes,
                isPc = isPcPeer
            )
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    val progressIntent = Intent(this, TransferProgressActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    }
                    startActivity(progressIntent)
                }
            }

            TransferNotificationHelper.showTransferProgress(this, false, safeFileName, 0)

            val fileOutputStream = BufferedOutputStream(destination.outputStream, 1024 * 1024)
            val bufferedInputStream = BufferedInputStream(inputStream, 1024 * 1024)
            val buffer = ByteArray(1024 * 1024)
            var receivedBytes = alreadyReceivedBytes
            var lastUiMs = 0L
            var lastNotifMs = 0L
            val startMs = System.currentTimeMillis()
            while (true) {
                val bytesRead = bufferedInputStream.read(buffer)
                if (bytesRead == -1) break
                fileOutputStream.write(buffer, 0, bytesRead)
                receivedBytes += bytesRead
                val now = System.currentTimeMillis()
                if (now - lastUiMs >= 80L || (expectedSize > 0 && receivedBytes >= expectedSize)) {
                    lastUiMs = now
                    val elapsedSec = ((now - startMs) / 1000.0).coerceAtLeast(0.05)
                    val bytesPerSec = (receivedBytes - alreadyReceivedBytes) / elapsedSec
                    TransferSessionManager.updateItemProgress(
                        id = transferItemId,
                        transferredBytes = receivedBytes,
                        totalBytes = maxOf(expectedSize, receivedBytes),
                        instantBytesPerSec = bytesPerSec
                    )
                    if (expectedSize > 0 && (now - lastNotifMs >= 1000L || receivedBytes >= expectedSize)) {
                        lastNotifMs = now
                        val snap = TransferSessionManager.snapshot()
                        val mbps = bytesPerSec / (1024.0 * 1024.0)
                        val notifTitle = if (snap.items.size > 1 || batchTotalFiles > 1) {
                            "Receiving $batchTotalFiles files (${TransferSessionManager.formatSize(snap.transferredBytes)} / ${TransferSessionManager.formatSize(snap.totalBytes)})"
                        } else {
                            safeFileName
                        }
                        TransferNotificationHelper.showTransferProgress(
                            this,
                            false,
                            notifTitle,
                            snap.overallPercent,
                            String.format(Locale.getDefault(), "%.1f MB/s", mbps)
                        )
                    }
                }
            }

            fileOutputStream.flush()
            fileOutputStream.close()
            bufferedInputStream.close()
            clientSocket.close()

            TransferSessionManager.registerActiveSocket(null)
            TransferSessionManager.markItemDone(transferItemId, receivedBytes, destination.savedPath)
            TransferNotificationHelper.showTransferCompleted(this, false, safeFileName)

            if (destination.isAskStaging && destination.stageFile != null) {
                val stage = destination.stageFile
                runOnUiThread {
                    showAskSaveLocationDialog(safeFileName, stage, receivedBytes, resolvedPeerName)
                }
            } else {
                finalizeReceiveDestination(destination)
                recordReceivedHistory(safeFileName, receivedBytes, destination.savedPath, resolvedPeerName)
                runOnUiThread {
                    Toast.makeText(this, "File received: $safeFileName", Toast.LENGTH_SHORT).show()
                }
            }
        } catch (e: Exception) {
            TransferSessionManager.registerActiveSocket(null)
            TransferSessionManager.markItemFailed(transferItemId, e.message)
            TransferNotificationHelper.showTransferError(this, false, e.message ?: "Receive failed")
            Log.e("FileReceiver", "Client transfer error: ${e.message}")
            try {
                clientSocket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun readLineRaw(inputStream: java.io.InputStream): String {
        val buf = ArrayList<Byte>(256)
        while (buf.size < 65536) {
            val b = inputStream.read()
            if (b == -1 || b == '\n'.code) break
            if (b != '\r'.code) buf.add(b.toByte())
        }
        return String(buf.toByteArray(), Charsets.UTF_8)
    }

    private fun handleIncomingV2TlsClient(
        clientSocket: Socket,
        tlsHelloLine: String,
        transferItemId: String
    ) {
        val cm = ConnectionManager.getInstance(this)
        val saveMode = SaveLocationManager.getMode(this)
        val stageDir = File(cacheDir, "incoming_v2").apply { mkdirs() }
        var uiOpened = false

        try {
            cm.transfer.handleIncomingV2TlsSession(
                rawSocket = clientSocket,
                tlsHelloLine = tlsHelloLine,
                resolveDestination = { safeName, _, expectedSize, _ ->
                    val partFile = File(stageDir, "${safeName}.part")
                    val offset = if (partFile.exists() && expectedSize > 0 && partFile.length() < expectedSize) {
                        partFile.length()
                    } else {
                        if (partFile.exists()) partFile.delete()
                        0L
                    }
                    val partialHash = if (offset > 0L) SecurityManager.computePartialSha256(partFile, offset) else ""
                    TcpTransferManager.IncomingDestinationV2(
                        outputStream = FileOutputStream(partFile, offset > 0L),
                        resumeOffset = offset,
                        partialSha256 = partialHash,
                        savedPath = partFile.absolutePath,
                        verifyFile = partFile,
                        isAskStaging = saveMode == SaveLocationMode.ASK
                    )
                },
                onProgress = { safeName, receivedBytes, totalBytes, bytesPerSec ->
                    if (!uiOpened) {
                        uiOpened = true
                        TransferSessionManager.registerActiveSocket(clientSocket)
                        TransferSessionManager.beginOrAppendReceiveItem(
                            senderName = sessionPeerDeviceName ?: "Peer",
                            id = transferItemId,
                            fileName = safeName,
                            expectedSize = totalBytes,
                            isPc = preferPcMode
                        )
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                val progressIntent = Intent(this, TransferProgressActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                                }
                                startActivity(progressIntent)
                            }
                        }
                    }
                    TransferSessionManager.updateItemProgress(
                        id = transferItemId,
                        transferredBytes = receivedBytes,
                        totalBytes = totalBytes,
                        instantBytesPerSec = bytesPerSec
                    )
                },
                onCompleted = { header, dest, bytesReceived, verified, error ->
                    TransferSessionManager.registerActiveSocket(null)
                    val safeName = SecurityManager.sanitizeFileName(header.fileName)
                    val peerLabel = header.senderDeviceName.ifBlank { sessionPeerDeviceName ?: "Peer" }
                    val stageFile = dest.verifyFile

                    if (!verified || stageFile == null) {
                        TransferSessionManager.markItemFailed(transferItemId, error.ifBlank { "Integrity check failed" })
                        TransferNotificationHelper.showTransferError(this, false, error.ifBlank { "Verification failed" })
                        return@handleIncomingV2TlsSession
                    }

                    if (saveMode == SaveLocationMode.ASK) {
                        TransferSessionManager.markItemDone(transferItemId, bytesReceived, stageFile.absolutePath)
                        TransferNotificationHelper.showTransferCompleted(this, false, safeName)
                        runOnUiThread {
                            showAskSaveLocationDialog(safeName, stageFile, bytesReceived, peerLabel)
                        }
                        return@handleIncomingV2TlsSession
                    }

                    val finalDest = openReceiveDestination(safeName)
                    BufferedInputStream(stageFile.inputStream(), 1024 * 1024).use { inp ->
                        BufferedOutputStream(finalDest.outputStream, 1024 * 1024).use { out ->
                            inp.copyTo(out, 1024 * 1024)
                            out.flush()
                        }
                    }
                    finalizeReceiveDestination(finalDest)
                    stageFile.delete()

                    TransferSessionManager.markItemDone(transferItemId, bytesReceived, finalDest.savedPath)
                    TransferNotificationHelper.showTransferCompleted(this, false, safeName)
                    recordReceivedHistory(safeName, bytesReceived, finalDest.savedPath, peerLabel)
                    runOnUiThread {
                        Toast.makeText(this, "File received & verified: $safeName", Toast.LENGTH_SHORT).show()
                    }
                }
            )
        } catch (e: Exception) {
            TransferSessionManager.registerActiveSocket(null)
            TransferSessionManager.markItemFailed(transferItemId, e.message)
            Log.e("FileReceiver", "V2 TLS receive error: ${e.message}")
        }
    }

    private fun showAskSaveLocationDialog(fileName: String, stageFile: File, bytesCount: Long, peerName: String) {
        if (isFinishing || isDestroyed) {
            Thread {
                val savedPath = SaveLocationManager.saveFileToDefaultDownloadsTarget(this, fileName, stageFile)
                stageFile.delete()
                recordReceivedHistory(fileName, bytesCount, savedPath, peerName)
            }.start()
            return
        }

        com.devotional.phynex.GlassDialogHelper.showConfirm(
            context = this,
            title = "Where to save file?",
            message = "Received '$fileName' from $peerName.\nChoose save location:",
            positiveText = "Downloads / Target",
            negativeText = "Discard",
            neutralText = "Locate Folder...",
            cancelable = false,
            onPositive = {
                Thread {
                    val savedPath = SaveLocationManager.saveFileToDefaultDownloadsTarget(this, fileName, stageFile)
                    stageFile.delete()
                    recordReceivedHistory(fileName, bytesCount, savedPath, peerName)
                    runOnUiThread { Toast.makeText(this, "Saved to Downloads/Target", Toast.LENGTH_SHORT).show() }
                }.start()
            },
            onNeutral = {
                pendingAskFile = PendingAskFile(fileName, stageFile, bytesCount, peerName)
                pickAskFolderLauncher.launch(null)
            },
            onNegative = {
                stageFile.delete()
                Toast.makeText(this, "File discarded", Toast.LENGTH_SHORT).show()
            }
        )
    }

    private fun recordReceivedHistory(fileName: String, bytesCount: Long, savedPath: String?, peerName: String) {
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val historyItem = HistoryItem(
            fileName = fileName,
            timestamp = timestamp,
            isSent = false,
            filePath = savedPath,
            deviceName = peerName,
            fileSizeBytes = bytesCount,
            timestampMs = System.currentTimeMillis()
        )
        saveHistoryItem(historyItem)
    }

    private data class ReceiveDestination(
        val outputStream: OutputStream,
        val resumeOffset: Long,
        val savedPath: String,
        val mediaStoreUri: Uri?,
        val isAskStaging: Boolean = false,
        val stageFile: File? = null
    )

    private fun openReceiveDestination(fileName: String): ReceiveDestination {
        val mode = SaveLocationManager.getMode(this)
        if (mode == SaveLocationMode.ASK) {
            val stageDir = File(cacheDir, "incoming_stage").apply { mkdirs() }
            val stageFile = File(stageDir, "${System.currentTimeMillis()}_$fileName")
            return ReceiveDestination(
                outputStream = FileOutputStream(stageFile, false),
                resumeOffset = 0L,
                savedPath = stageFile.absolutePath,
                mediaStoreUri = null,
                isAskStaging = true,
                stageFile = stageFile
            )
        }

        if (mode == SaveLocationMode.CUSTOM) {
            val customUri = SaveLocationManager.getCustomTreeUri(this)
            if (customUri != null) {
                val created = SaveLocationManager.createDocumentInTree(this, customUri, fileName)
                if (created != null) {
                    val (docUri, out) = created
                    return ReceiveDestination(
                        outputStream = out,
                        resumeOffset = 0L,
                        savedPath = docUri.toString(),
                        mediaStoreUri = null
                    )
                }
            }
        }

        val targetFolder = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            SaveLocationManager.DEFAULT_SUBFOLDER
        )
        val directFile = File(targetFolder, fileName)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            targetFolder.mkdirs()
            val offset = if (directFile.exists()) directFile.length() else 0L
            return ReceiveDestination(
                outputStream = FileOutputStream(directFile, true),
                resumeOffset = offset,
                savedPath = directFile.absolutePath,
                mediaStoreUri = null
            )
        }

        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/${SaveLocationManager.DEFAULT_SUBFOLDER}")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val insertedUri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        if (insertedUri != null) {
            val out = contentResolver.openOutputStream(insertedUri)
            if (out != null) {
                return ReceiveDestination(
                    outputStream = out,
                    resumeOffset = 0L,
                    savedPath = insertedUri.toString(),
                    mediaStoreUri = insertedUri
                )
            }
        }

        targetFolder.mkdirs()
        val offset = if (directFile.exists()) directFile.length() else 0L
        return ReceiveDestination(
            outputStream = FileOutputStream(directFile, true),
            resumeOffset = offset,
            savedPath = directFile.absolutePath,
            mediaStoreUri = null
        )
    }

    private fun finalizeReceiveDestination(destination: ReceiveDestination) {
        val uri = destination.mediaStoreUri ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                contentResolver.update(uri, values, null, null)
            } catch (e: Exception) {
                Log.w("FileReceiver", "Failed to clear IS_PENDING: ${e.message}")
            }
        }
    }

    private fun stopReceiving() {
        if (isReceiving) {
            try {
                isReceiving = false
                ChatNetworkManager.setReceivingFiles(false)
                serverSocket?.close()
                receiveThread?.interrupt()
                serverExecutor?.shutdownNow()
                serverExecutor = null
                Toast.makeText(this, "Stopped listening for connections.", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Error stopping connection: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(this, "Not currently listening.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openDownloadsFolder() {
        val subfolder = SaveLocationManager.DEFAULT_SUBFOLDER
        val targetDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            subfolder
        )
        if (!targetDir.exists()) targetDir.mkdirs()

        try {
            val docUri = android.provider.DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:Download/$subfolder"
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(docUri, android.provider.DocumentsContract.Document.MIME_TYPE_DIR)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
            startActivity(intent)
            return
        } catch (_: Exception) {
        }

        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                targetDir
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "resource/folder")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
            startActivity(intent)
            return
        } catch (_: Exception) {
        }

        try {
            val downloadsIntent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(downloadsIntent)
        } catch (e: Exception) {
            Toast.makeText(this, "Files saved in Downloads/$subfolder", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startControlServer() {
        if (isControlServerRunning) return
        isControlServerRunning = true
        Thread {
            try {
                val server = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(controlPort))
                }
                controlServerSocket = server
                while (isControlServerRunning && !server.isClosed) {
                    val clientSocket = server.accept()
                    try {
                        val reader = BufferedReader(InputStreamReader(clientSocket.getInputStream()))
                        val rawLine = reader.readLine()
                        val remoteIp = clientSocket.inetAddress?.hostAddress
                        val (clientIp, peerName) = PeerTransferHelper.parseControlMessage(rawLine, remoteIp)

                        val editor = getSharedPreferences(PeerTransferHelper.PREFS_CLIENT_INFO, MODE_PRIVATE).edit()
                        if (!clientIp.isNullOrBlank()) editor.putString(PeerTransferHelper.KEY_CLIENT_IP, clientIp)
                        if (!peerName.isNullOrBlank()) {
                            sessionPeerDeviceName = peerName
                            editor.putString(PeerTransferHelper.KEY_PEER_DEVICE_NAME, peerName)
                        }
                        editor.apply()

                        val writer = BufferedWriter(OutputStreamWriter(clientSocket.getOutputStream()))
                        val localName = PeerTransferHelper.getLocalDeviceName(this@FileReceiverActivity)
                            .replace("|", "_")
                            .replace("\n", " ")
                        writer.write("ACK|DEVICENAME:$localName\n")
                        writer.flush()
                    } finally {
                        try {
                            clientSocket.close()
                        } catch (_: Exception) {
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                isControlServerRunning = false
            }
        }.start()
    }

    private fun stopControlServer() {
        isControlServerRunning = false
        try {
            controlServerSocket?.close()
        } catch (_: Exception) {
        }
        controlServerSocket = null
    }

    private fun saveHistoryItem(historyItem: HistoryItem) {
        val sharedPreferences = getSharedPreferences("file_history", MODE_PRIVATE)
        val editor = sharedPreferences.edit()
        val historyListJson = sharedPreferences.getString("history_list", "[]")
        val gson = Gson()
        val historyList =
            gson.fromJson(historyListJson, Array<HistoryItem>::class.java)?.toMutableList() ?: mutableListOf()
        historyList.add(historyItem)
        val updatedHistoryJson = gson.toJson(historyList)
        editor.putString("history_list", updatedHistoryJson)
        editor.apply()
    }

    fun setPort(newPort: Int) {
        this.port = newPort
    }
}
