package com.devotional.phynex.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.devotional.phynex.ChatActivity.ChatRepository
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

class TcpTransferManager(
    private val context: Context,
    private val ifDetector: NetworkInterfaceDetector,
    private val routeManager: RouteManager,
    private val security: SecurityManager,
    private val resumeManager: TransferResumeManager,
    private val bandwidth: BandwidthController,
    private val registry: DeviceRegistry
) {

    @Volatile
    var adaptiveBufferSize: Int = ProtocolConstants.BUFFER_1_MB
        private set

    @Volatile
    var isPaused: Boolean = false

    fun pause() {
        isPaused = true
    }

    fun resume() {
        isPaused = false
    }

    fun benchmarkDiskBuffers(): List<BufferBenchmarkResult> {
        val candidates = listOf(
            ProtocolConstants.BUFFER_256_KB,
            ProtocolConstants.BUFFER_512_KB,
            ProtocolConstants.BUFFER_1_MB
        )
        val payload = ByteArray(8 * 1024 * 1024).also { SecureRandom().nextBytes(it) }
        val results = mutableListOf<BufferBenchmarkResult>()

        for (bufSize in candidates) {
            val tmp = File(context.cacheDir, "target_bench_$bufSize.tmp")
            val t0 = System.nanoTime()
            try {
                FileOutputStream(tmp).use { fos ->
                    BufferedOutputStream(fos, bufSize).use { bos ->
                        var off = 0
                        while (off < payload.size) {
                            val len = minOf(bufSize, payload.size - off)
                            bos.write(payload, off, len)
                            off += len
                        }
                        bos.flush()
                    }
                }
                FileInputStream(tmp).use { fis ->
                    BufferedInputStream(fis, bufSize).use { bis ->
                        val readBuf = ByteArray(bufSize)
                        while (bis.read(readBuf) != -1) {
                        }
                    }
                }
            } finally {
                tmp.delete()
            }
            val elapsedNs = (System.nanoTime() - t0).coerceAtLeast(1_000_000L)
            val sec = elapsedNs / 1_000_000_000.0
            val mbps = (payload.size * 2.0) / (1024.0 * 1024.0) / sec
            results.add(BufferBenchmarkResult(bufSize, Math.round(mbps * 100.0) / 100.0, elapsedNs / 1_000_000L))
        }

        results.maxByOrNull { it.throughputMBps }?.let {
            adaptiveBufferSize = it.bufferSizeBytes
        }
        return results
    }

    fun sendUriWithFailover(
        peerDeviceId: String?,
        fallbackIp: String,
        uri: Uri,
        displayName: String,
        expectedSize: Long,
        batchIndex: Int,
        batchTotal: Int,
        batchTotalBytes: Long,
        transferId: String = UUID.randomUUID().toString().replace("-", ""),
        relativePath: String = displayName,
        isCancelled: () -> Boolean,
        onSocketOpened: (Socket?) -> Unit,
        onProgress: (transferredBytes: Long, totalBytes: Long, bytesPerSec: Double) -> Unit,
        onPeerNameResolved: (String?) -> Unit
    ) {
        val routes = if (!peerDeviceId.isNullOrBlank()) {
            routeManager.getOrderedFailoverRoutes(peerDeviceId, fallbackIp)
        } else {
            emptyList()
        }.ifEmpty {
            val localIf = ifDetector.findBestInterfaceForTarget(context, fallbackIp)
            listOf(
                PeerRoute(
                    deviceId = peerDeviceId ?: fallbackIp,
                    ipAddress = fallbackIp,
                    localInterfaceIp = localIf?.ipAddress.orEmpty(),
                    transport = localIf?.transport ?: TransportType.SAME_WIFI_LAN
                )
            )
        }

        val resolvedSize = queryUriSize(uri).takeIf { it > 0L } ?: expectedSize
        val sha256 = computeUriSha256(uri)
        val fileId = UUID.randomUUID().toString().replace("-", "")

        var lastError: Exception? = null
        for (route in routes) {
            for (attempt in 0 until 2) {
                if (isCancelled()) throw IOException("Transfer cancelled")
                try {
                    sendUriOverRoute(
                        route = route,
                        peerDeviceId = peerDeviceId.orEmpty(),
                        uri = uri,
                        displayName = displayName,
                        relativePath = relativePath,
                        fileSize = resolvedSize,
                        sha256 = sha256,
                        transferId = transferId,
                        fileId = fileId,
                        batchIndex = batchIndex,
                        batchTotal = batchTotal,
                        batchTotalBytes = batchTotalBytes,
                        isCancelled = isCancelled,
                        onSocketOpened = onSocketOpened,
                        onProgress = onProgress,
                        onPeerNameResolved = onPeerNameResolved
                    )
                    if (!peerDeviceId.isNullOrBlank()) {
                        registry.updateRouteProbeResult(peerDeviceId, route.ipAddress, true, 1.0)
                    }
                    return
                } catch (e: Exception) {
                    if (isCancelled()) throw IOException("Transfer cancelled")
                    lastError = e
                    if (!peerDeviceId.isNullOrBlank()) {
                        registry.updateRouteProbeResult(peerDeviceId, route.ipAddress, false, Double.MAX_VALUE)
                    }
                    try {
                        Thread.sleep(250L)
                    } catch (_: InterruptedException) {
                    }
                }
            }
        }
        throw lastError ?: IOException("All candidate routes failed")
    }

    private fun sendUriOverRoute(
        route: PeerRoute,
        peerDeviceId: String,
        uri: Uri,
        displayName: String,
        relativePath: String,
        fileSize: Long,
        sha256: String,
        transferId: String,
        fileId: String,
        batchIndex: Int,
        batchTotal: Int,
        batchTotalBytes: Long,
        isCancelled: () -> Boolean,
        onSocketOpened: (Socket?) -> Unit,
        onProgress: (Long, Long, Double) -> Unit,
        onPeerNameResolved: (String?) -> Unit
    ) {
        val localIf = ifDetector.findBestInterfaceForTarget(context, route.ipAddress)
        val localIp = route.localInterfaceIp.ifBlank { localIf?.ipAddress.orEmpty() }
        val transport = localIf?.transport ?: route.transport
        val strategy = bandwidth.getEffectiveStrategy(context, localIp, transport)
        val bufferSize = maxOf(ProtocolConstants.BUFFER_512_KB, minOf(strategy.recommendedBufferBytes, adaptiveBufferSize))

        val requireTls = peerDeviceId.isNotBlank() && security.isPeerPaired(peerDeviceId)
        val localId = ChatRepository.getLocalDeviceId(context)
        val localName = ChatRepository.getLocalDeviceName(context)

        val rawSocket = routeManager.openBoundTcpSocket(
            context = context,
            targetIp = route.ipAddress,
            port = ProtocolConstants.FILE_PORT,
            timeoutMs = 6000,
            preferredLocalIp = localIp
        ).apply {
            tcpNoDelay = true
            sendBufferSize = ProtocolConstants.BUFFER_2_MB
            receiveBufferSize = ProtocolConstants.BUFFER_2_MB
            soTimeout = 30_000
        }

        var activeSock: Socket = rawSocket
        try {
            onSocketOpened(rawSocket)
            val rawOut = rawSocket.getOutputStream()
            val rawIn = BufferedReader(InputStreamReader(rawSocket.getInputStream(), Charsets.UTF_8))
            val hello = "TLS_HELLO|VER:${ProtocolConstants.PROTOCOL_VERSION}|DEVID:$localId|TYPE:MOBILE|FP:${security.localFingerprintSha256}\n"
            rawOut.write(hello.toByteArray(Charsets.UTF_8))
            rawOut.flush()

            val resp = rawIn.readLine().orEmpty()
            if (resp.startsWith("TLS_READY")) {
                val remoteFp = extractField(resp, "FP:", "|")
                val trusted = if (peerDeviceId.isNotBlank()) security.getTrustedPeer(peerDeviceId) else null
                if (trusted != null && trusted.fingerprintSha256.isNotBlank() &&
                    !SecurityManager.constantTimeEquals(remoteFp, trusted.fingerprintSha256)
                ) {
                    throw SecurityException("Peer TLS fingerprint mismatch")
                }
                val pinnedFp = trusted?.fingerprintSha256?.ifBlank { null } ?: remoteFp.ifBlank { null }

                val sslSock = security.upgradeClientSocketToTls(
                    rawSocket = rawSocket,
                    host = route.ipAddress,
                    port = ProtocolConstants.FILE_PORT,
                    expectedPeerDeviceId = peerDeviceId.ifBlank { null },
                    expectedFingerprint = pinnedFp,
                    authTimeoutMs = 5000
                ).apply {
                    soTimeout = 30_000
                }
                activeSock = sslSock
                onSocketOpened(sslSock)
                sendV2Stream(
                    socket = sslSock,
                    uri = uri,
                    displayName = displayName,
                    relativePath = relativePath,
                    fileSize = fileSize,
                    sha256 = sha256,
                    transferId = transferId,
                    fileId = fileId,
                    bufferSize = bufferSize,
                    transport = transport,
                    localIp = localIp,
                    localId = localId,
                    localName = localName,
                    batchIndex = batchIndex,
                    batchTotal = batchTotal,
                    batchTotalBytes = batchTotalBytes,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                    onPeerNameResolved = onPeerNameResolved
                )
            } else if (resp.startsWith("AUTH_REJECT")) {
                throw SecurityException("Remote peer rejected authentication: $resp")
            } else if (requireTls) {
                throw SecurityException("Authenticated peer failed TLS upgrade; refusing insecure downgrade.")
            } else {
                try {
                    rawSocket.close()
                } catch (_: Exception) {
                }
                sendLegacyV1Stream(
                    route = route,
                    localIp = localIp,
                    transport = transport,
                    uri = uri,
                    displayName = displayName,
                    fileSize = fileSize,
                    localName = localName,
                    batchIndex = batchIndex,
                    batchTotal = batchTotal,
                    batchTotalBytes = batchTotalBytes,
                    isCancelled = isCancelled,
                    onSocketOpened = onSocketOpened,
                    onProgress = onProgress,
                    onPeerNameResolved = onPeerNameResolved
                )
            }
        } finally {
            onSocketOpened(null)
            try {
                activeSock.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun sendV2Stream(
        socket: Socket,
        uri: Uri,
        displayName: String,
        relativePath: String,
        fileSize: Long,
        sha256: String,
        transferId: String,
        fileId: String,
        bufferSize: Int,
        transport: TransportType,
        localIp: String,
        localId: String,
        localName: String,
        batchIndex: Int,
        batchTotal: Int,
        batchTotalBytes: Long,
        isCancelled: () -> Boolean,
        onProgress: (Long, Long, Double) -> Unit,
        onPeerNameResolved: (String?) -> Unit
    ) {
        val out = BufferedOutputStream(socket.getOutputStream(), bufferSize)
        val inp = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))

        val header = FileTransferHeaderV2(
            transferId = transferId,
            fileId = fileId,
            fileName = SecurityManager.sanitizeFileName(displayName),
            relativePath = relativePath,
            totalSize = fileSize,
            chunkSize = bufferSize,
            sha256 = sha256,
            senderDeviceId = localId,
            senderDeviceName = localName,
            connectionType = transport.wireName,
            batchIndex = batchIndex,
            batchTotal = batchTotal,
            batchTotalBytes = batchTotalBytes
        )
        out.write(("FILE_V2|${ProtocolConstants.gson.toJson(header)}\n").toByteArray(Charsets.UTF_8))
        out.flush()

        val offsetLine = inp.readLine().orEmpty()
        if (!offsetLine.startsWith("OFFSET_V2|")) {
            throw IOException("Unexpected OFFSET_V2 response: $offsetLine")
        }
        val offsetResp = ProtocolConstants.gson.fromJson(
            offsetLine.substringAfter("OFFSET_V2|"),
            FileOffsetResponseV2::class.java
        ) ?: throw IOException("Malformed OFFSET_V2")

        if (!offsetResp.accepted) {
            throw IOException("Remote rejected transfer: ${offsetResp.error}")
        }
        if (offsetResp.deviceName.isNotBlank()) onPeerNameResolved(offsetResp.deviceName)

        var offset = 0L
        if (offsetResp.resumeOffset in 1 until fileSize) {
            val localPartial = computeUriPartialSha256(uri, offsetResp.resumeOffset)
            if (offsetResp.partialSha256.isBlank() ||
                localPartial.equals(offsetResp.partialSha256, ignoreCase = true)
            ) {
                offset = offsetResp.resumeOffset
            }
        }
        if (offsetResp.resumeOffset > 0L) {
            out.write(("RESUME_CONFIRM|OFFSET:$offset\n").toByteArray(Charsets.UTF_8))
            out.flush()
        }

        val rawIn = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open $displayName")
        BufferedInputStream(rawIn, bufferSize).use { bis ->
            if (offset > 0L) skipFully(bis, offset)
            val buffer = ByteArray(bufferSize)
            var transferred = offset
            val startMs = System.currentTimeMillis()
            var lastReportMs = 0L

            var n: Int
            while (bis.read(buffer).also { n = it } != -1) {
                if (isCancelled()) throw IOException("Transfer cancelled")
                while (isPaused) {
                    if (isCancelled()) throw IOException("Transfer cancelled")
                    Thread.sleep(150L)
                }
                out.write(buffer, 0, n)
                transferred += n
                bandwidth.throttleIfNeeded(context, n, localIp, transport)

                val now = System.currentTimeMillis()
                if (now - lastReportMs >= 100L || (fileSize > 0 && transferred >= fileSize)) {
                    lastReportMs = now
                    val sec = ((now - startMs) / 1000.0).coerceAtLeast(0.05)
                    onProgress(transferred, maxOf(fileSize, transferred), (transferred - offset) / sec)
                }
            }
            out.flush()

            val doneLine = inp.readLine().orEmpty()
            if (doneLine.startsWith("FILE_DONE_V2|")) {
                val ack = ProtocolConstants.gson.fromJson(
                    doneLine.substringAfter("FILE_DONE_V2|"),
                    FileDoneAckV2::class.java
                )
                if (ack != null && !ack.verified) {
                    throw IOException("SHA-256 verification failed on receiver: ${ack.error}")
                }
            }

            val totalSec = ((System.currentTimeMillis() - startMs) / 1000.0).coerceAtLeast(0.01)
            val avgMBps = (transferred - offset) / (1024.0 * 1024.0) / totalSec
            adaptBufferFromThroughput(avgMBps)
        }
    }

    private fun sendLegacyV1Stream(
        route: PeerRoute,
        localIp: String,
        transport: TransportType,
        uri: Uri,
        displayName: String,
        fileSize: Long,
        localName: String,
        batchIndex: Int,
        batchTotal: Int,
        batchTotalBytes: Long,
        isCancelled: () -> Boolean,
        onSocketOpened: (Socket?) -> Unit,
        onProgress: (Long, Long, Double) -> Unit,
        onPeerNameResolved: (String?) -> Unit
    ) {
        val socket = routeManager.openBoundTcpSocket(
            context = context,
            targetIp = route.ipAddress,
            port = ProtocolConstants.FILE_PORT,
            timeoutMs = 5000,
            preferredLocalIp = localIp
        ).apply {
            tcpNoDelay = true
            sendBufferSize = 512 * 1024
            receiveBufferSize = 512 * 1024
        }
        onSocketOpened(socket)
        try {
            val out = BufferedOutputStream(socket.getOutputStream(), ProtocolConstants.BUFFER_256_KB)
            val writer = BufferedWriter(OutputStreamWriter(out, Charsets.UTF_8))
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val safeName = SecurityManager.sanitizeFileName(displayName).replace("|", "_")
            val safeLocal = localName.replace("|", "_").replace("\n", " ")

            writer.write("FILENAME:$safeName|FILESIZE:$fileSize|BATCHINDEX:$batchIndex|BATCHTOTAL:$batchTotal|BATCHTOTALBYTES:$batchTotalBytes|DEVICENAME:$safeLocal\n")
            writer.flush()

            val resp = reader.readLine().orEmpty()
            val offset = resp.substringAfter("OFFSET:", "0").substringBefore("|DEVICENAME:").toLongOrNull() ?: 0L
            if (resp.contains("|DEVICENAME:")) {
                onPeerNameResolved(resp.substringAfter("|DEVICENAME:").trim().ifBlank { null })
            }

            val rawIn = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Unable to open $displayName")
            BufferedInputStream(rawIn, ProtocolConstants.BUFFER_256_KB).use { bis ->
                if (offset > 0L) skipFully(bis, offset)
                val buffer = ByteArray(ProtocolConstants.BUFFER_256_KB)
                var transferred = offset
                val startMs = System.currentTimeMillis()
                var lastReportMs = 0L
                var n: Int
                while (bis.read(buffer).also { n = it } != -1) {
                    if (isCancelled()) throw IOException("Transfer cancelled")
                    while (isPaused) {
                        if (isCancelled()) throw IOException("Transfer cancelled")
                        Thread.sleep(150L)
                    }
                    out.write(buffer, 0, n)
                    transferred += n
                    bandwidth.throttleIfNeeded(context, n, localIp, transport)
                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 100L || (fileSize > 0 && transferred >= fileSize)) {
                        lastReportMs = now
                        val sec = ((now - startMs) / 1000.0).coerceAtLeast(0.05)
                        onProgress(transferred, maxOf(fileSize, transferred), (transferred - offset) / sec)
                    }
                }
                out.flush()
            }
        } finally {
            onSocketOpened(null)
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    fun handleIncomingV2TlsSession(
        rawSocket: Socket,
        tlsHelloLine: String,
        resolveDestination: (safeName: String, relativePath: String, expectedSize: Long, transferId: String) -> IncomingDestinationV2,
        onProgress: (safeName: String, receivedBytes: Long, totalBytes: Long, bytesPerSec: Double) -> Unit,
        onCompleted: (header: FileTransferHeaderV2, dest: IncomingDestinationV2, bytesReceived: Long, verified: Boolean, error: String) -> Unit
    ) {
        val claimedDevId = extractField(tlsHelloLine, "DEVID:", "|")
        val claimedFp = extractField(tlsHelloLine, "FP:", "|")
        val trusted = if (claimedDevId.isNotBlank()) security.getTrustedPeer(claimedDevId) else null
        if (trusted != null && trusted.fingerprintSha256.isNotBlank() &&
            claimedFp.isNotBlank() && !SecurityManager.constantTimeEquals(trusted.fingerprintSha256, claimedFp)
        ) {
            val out = rawSocket.getOutputStream()
            out.write("AUTH_REJECT|REASON:FINGERPRINT_MISMATCH\n".toByteArray(Charsets.UTF_8))
            out.flush()
            return
        }

        val ready = "TLS_READY|VER:${ProtocolConstants.PROTOCOL_VERSION}|FP:${security.localFingerprintSha256}|AUTH:OK\n"
        val rawOut = rawSocket.getOutputStream()
        rawOut.write(ready.toByteArray(Charsets.UTF_8))
        rawOut.flush()

        val sslSocket = security.upgradeServerSocketToTls(rawSocket, claimedDevId.ifBlank { null }, 5000).apply {
            soTimeout = 30_000
        }
        sslSocket.use { tls ->
            val inp = tls.getInputStream()
            val out = tls.getOutputStream()
            val headerLine = readLineFromStream(inp)
            if (!headerLine.startsWith("FILE_V2|")) return

            val header = ProtocolConstants.gson.fromJson(
                headerLine.substringAfter("FILE_V2|"),
                FileTransferHeaderV2::class.java
            ) ?: return

            val safeName = SecurityManager.sanitizeFileName(header.fileName)
            val dest = resolveDestination(safeName, header.relativePath, header.totalSize, header.transferId)
            val localName = ChatRepository.getLocalDeviceName(context)
            val offsetResp = FileOffsetResponseV2(
                transferId = header.transferId,
                fileId = header.fileId,
                resumeOffset = dest.resumeOffset,
                partialSha256 = dest.partialSha256,
                deviceName = localName,
                accepted = true
            )
            out.write(("OFFSET_V2|${ProtocolConstants.gson.toJson(offsetResp)}\n").toByteArray(Charsets.UTF_8))
            out.flush()

            var confirmedOffset = dest.resumeOffset
            var activeOut = dest.outputStream
            if (dest.resumeOffset > 0L) {
                val confirmLine = readLineFromStream(inp)
                val parsedOffset = if (confirmLine.startsWith("RESUME_CONFIRM|OFFSET:")) {
                    confirmLine.substringAfter("RESUME_CONFIRM|OFFSET:").trim().toLongOrNull() ?: 0L
                } else {
                    0L
                }
                confirmedOffset = parsedOffset.coerceIn(0L, dest.resumeOffset)
                if (confirmedOffset == 0L && dest.verifyFile != null) {
                    try { activeOut.close() } catch (_: Exception) {}
                    activeOut = FileOutputStream(dest.verifyFile, false)
                }
            }

            val bufSize = header.chunkSize.coerceIn(ProtocolConstants.BUFFER_256_KB, ProtocolConstants.BUFFER_2_MB)
            val bos = BufferedOutputStream(activeOut, bufSize)
            val buffer = ByteArray(bufSize)
            val inlineMd = if (confirmedOffset == 0L) MessageDigest.getInstance("SHA-256") else null
            var received = confirmedOffset
            var remaining = if (header.totalSize > 0L) (header.totalSize - confirmedOffset).coerceAtLeast(0L) else Long.MAX_VALUE
            val startMs = System.currentTimeMillis()
            var lastReportMs = 0L

            while (remaining > 0L) {
                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                val n = inp.read(buffer, 0, toRead)
                if (n <= 0) break
                inlineMd?.update(buffer, 0, n)
                bos.write(buffer, 0, n)
                received += n
                if (header.totalSize > 0L) remaining -= n

                val now = System.currentTimeMillis()
                if (now - lastReportMs >= 80L || (header.totalSize > 0L && received >= header.totalSize)) {
                    lastReportMs = now
                    val sec = ((now - startMs) / 1000.0).coerceAtLeast(0.05)
                    onProgress(safeName, received, maxOf(header.totalSize, received), (received - confirmedOffset) / sec)
                }
            }
            bos.flush()
            bos.close()

            val computedSha = inlineMd?.digest()?.joinToString("") { "%02x".format(it) }
                ?: dest.verifyFile?.let { SecurityManager.computeFileSha256(it) }.orEmpty()
            val hashOk = header.sha256.isBlank() || computedSha.isBlank() ||
                computedSha.equals(header.sha256, ignoreCase = true)
            val sizeOk = header.totalSize <= 0L || received == header.totalSize
            val verified = hashOk && sizeOk
            val err = when {
                !hashOk -> "SHA-256 mismatch"
                !sizeOk -> "Incomplete stream ($received/${header.totalSize})"
                else -> ""
            }

            if (!verified) {
                dest.verifyFile?.delete()
            }

            onCompleted(header, dest, received, verified, err)

            val ack = FileDoneAckV2(
                transferId = header.transferId,
                fileId = header.fileId,
                verified = verified,
                receivedSha256 = computedSha,
                bytesReceived = received,
                error = err
            )
            out.write(("FILE_DONE_V2|${ProtocolConstants.gson.toJson(ack)}\n").toByteArray(Charsets.UTF_8))
            out.flush()
        }
    }

    data class IncomingDestinationV2(
        val outputStream: OutputStream,
        val resumeOffset: Long,
        val partialSha256: String,
        val savedPath: String,
        val verifyFile: File? = null,
        val finalTargetFile: File? = null,
        val isAskStaging: Boolean = false,
        val mediaStoreUri: Uri? = null
    )

    private fun adaptBufferFromThroughput(mbps: Double) {
        adaptiveBufferSize = when {
            mbps >= 45.0 -> ProtocolConstants.BUFFER_2_MB
            mbps >= 15.0 -> ProtocolConstants.BUFFER_1_MB
            else -> ProtocolConstants.BUFFER_512_KB
        }
    }

    private fun queryUriSize(uri: Uri): Long {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (idx != -1) c.getLong(idx) else -1L
                } else -1L
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    private fun computeUriSha256(uri: Uri): String {
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(ProtocolConstants.BUFFER_256_KB)
            context.contentResolver.openInputStream(uri)?.use { inp ->
                var n: Int
                while (inp.read(buf).also { n = it } != -1) {
                    md.update(buf, 0, n)
                }
            } ?: return ""
            md.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            ""
        }
    }

    private fun computeUriPartialSha256(uri: Uri, maxBytes: Long): String {
        if (maxBytes <= 0L) return ""
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(ProtocolConstants.BUFFER_256_KB)
            var remaining = maxBytes
            context.contentResolver.openInputStream(uri)?.use { inp ->
                while (remaining > 0L) {
                    val n = inp.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (n <= 0) break
                    md.update(buf, 0, n)
                    remaining -= n
                }
            } ?: return ""
            md.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            ""
        }
    }

    private fun skipFully(inp: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val discard = ByteArray(8192)
        while (remaining > 0L) {
            val skipped = inp.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val r = inp.read(discard, 0, minOf(discard.size.toLong(), remaining).toInt())
                if (r <= 0) break
                remaining -= r
            }
        }
    }

    private fun readLineFromStream(inp: InputStream): String {
        val buf = ArrayList<Byte>(256)
        while (buf.size < 65536) {
            val b = inp.read()
            if (b == -1 || b == '\n'.code) break
            if (b != '\r'.code) buf.add(b.toByte())
        }
        return String(buf.toByteArray(), Charsets.UTF_8)
    }

    private fun extractField(line: String, startMarker: String, endMarker: String): String {
        val idx = line.indexOf(startMarker)
        if (idx < 0) return ""
        val start = idx + startMarker.length
        val end = line.indexOf(endMarker, start)
        return if (end < 0) line.substring(start) else line.substring(start, end)
    }
}
