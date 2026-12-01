package com.devotional.phynex.FileActivity

import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.net.Socket
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

enum class TransferItemStatus {
    QUEUED,
    ACTIVE,
    DONE,
    FAILED,
    CANCELLED
}

data class TransferItemState(
    val id: String,
    val fileName: String,
    val totalBytes: Long,
    val transferredBytes: Long = 0L,
    val status: TransferItemStatus = TransferItemStatus.QUEUED,
    val thumbnailUri: Uri? = null,
    val iconRes: Int = 0,
    val savedPath: String? = null
) {
    val percent: Int
        get() = when {
            status == TransferItemStatus.DONE -> 100
            totalBytes <= 0L -> 0
            else -> ((transferredBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
        }
}

data class TransferSessionSnapshot(
    val isSending: Boolean,
    val isPcSession: Boolean,
    val peerName: String,
    val items: List<TransferItemState>,
    val overallPercent: Int,
    val transferredBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Double,
    val etaSeconds: Long,
    val isFinished: Boolean,
    val isCancelled: Boolean,
    val statusText: String
)

object TransferSessionManager {

    interface Listener {
        fun onSessionUpdated(snapshot: TransferSessionSnapshot)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val lock = Any()

    private var isSendingSession = true
    private var isPcSessionFlag = false
    private var peerName = "Device"
    private var sessionStartMs = 0L
    private var lastSessionCompletedMs = 0L
    private var isCancelledFlag = false
    private var isFinishedFlag = false
    private var statusMessage = ""
    private var explicitBatchTotalBytes: Long = 0L
    private val itemsList = mutableListOf<TransferItemState>()
    private var activeSocket: Socket? = null
    private var speedMBpsEma = 0.0

    fun addListener(listener: Listener) {
        listeners.addIfAbsent(listener)
        listener.onSessionUpdated(snapshot())
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun hasOngoingTransfer(): Boolean = synchronized(lock) {
        itemsList.isNotEmpty() && !isFinishedFlag && !isCancelledFlag
    }

    fun isCancelRequested(): Boolean = isCancelledFlag

    fun registerActiveSocket(socket: Socket?) {
        synchronized(lock) {
            activeSocket = socket
        }
    }

    fun startSendSession(targetPeerName: String, items: List<TransferItemState>, isPc: Boolean = false) {
        synchronized(lock) {
            isSendingSession = true
            isPcSessionFlag = isPc
            peerName = targetPeerName
            sessionStartMs = System.currentTimeMillis()
            lastSessionCompletedMs = 0L
            isCancelledFlag = false
            isFinishedFlag = false
            speedMBpsEma = 0.0
            statusMessage = "Connecting..."
            itemsList.clear()
            itemsList.addAll(items)
            explicitBatchTotalBytes = items.sumOf { maxOf(0L, it.totalBytes) }
        }
        notifyListeners()
    }

    fun beginOrAppendReceiveItem(
        senderName: String,
        id: String,
        fileName: String,
        expectedSize: Long,
        batchTotalBytes: Long = 0L,
        isPc: Boolean = false
    ) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            // Start a fresh batch if previous receive batch already completed > 12s ago or was a send session
            if (isSendingSession || (isFinishedFlag && now - lastSessionCompletedMs > 12_000L) || itemsList.isEmpty()) {
                isSendingSession = false
                sessionStartMs = now
                lastSessionCompletedMs = 0L
                isCancelledFlag = false
                isFinishedFlag = false
                speedMBpsEma = 0.0
                explicitBatchTotalBytes = 0L
                itemsList.clear()
            }
            isPcSessionFlag = isPc
            if (batchTotalBytes > 0L) {
                explicitBatchTotalBytes = maxOf(explicitBatchTotalBytes, batchTotalBytes)
            }
            peerName = senderName
            isFinishedFlag = false
            statusMessage = "Receiving from $senderName"
            val existingIdx = itemsList.indexOfFirst { it.id == id }
            val newItem = TransferItemState(
                id = id,
                fileName = fileName,
                totalBytes = maxOf(0L, expectedSize),
                transferredBytes = 0L,
                status = TransferItemStatus.ACTIVE
            )
            if (existingIdx >= 0) {
                itemsList[existingIdx] = newItem
            } else {
                itemsList.add(newItem)
            }
        }
        notifyListeners()
    }

    fun markItemActive(id: String) {
        synchronized(lock) {
            val idx = itemsList.indexOfFirst { it.id == id }
            if (idx >= 0) {
                val cur = itemsList[idx]
                itemsList[idx] = cur.copy(status = TransferItemStatus.ACTIVE)
                statusMessage = if (isSendingSession) "Transferring..." else "Receiving..."
            }
        }
        notifyListeners()
    }

    fun updateItemProgress(id: String, transferredBytes: Long, totalBytes: Long, instantBytesPerSec: Double) {
        synchronized(lock) {
            val idx = itemsList.indexOfFirst { it.id == id }
            if (idx >= 0) {
                val cur = itemsList[idx]
                val resolvedTotal = if (totalBytes > 0L) totalBytes else cur.totalBytes
                itemsList[idx] = cur.copy(
                    transferredBytes = transferredBytes.coerceAtLeast(0L),
                    totalBytes = resolvedTotal,
                    status = TransferItemStatus.ACTIVE
                )
            }
            if (instantBytesPerSec > 0.0) {
                speedMBpsEma = if (speedMBpsEma <= 0.0) {
                    instantBytesPerSec
                } else {
                    speedMBpsEma * 0.6 + instantBytesPerSec * 0.4
                }
            }
            statusMessage = if (isSendingSession) "Transferring..." else "Receiving..."
        }
        notifyListeners()
    }

    fun markItemDone(id: String, finalBytes: Long, savedPath: String? = null) {
        synchronized(lock) {
            val idx = itemsList.indexOfFirst { it.id == id }
            if (idx >= 0) {
                val cur = itemsList[idx]
                val total = maxOf(cur.totalBytes, finalBytes)
                itemsList[idx] = cur.copy(
                    transferredBytes = total,
                    totalBytes = total,
                    status = TransferItemStatus.DONE,
                    savedPath = savedPath ?: cur.savedPath
                )
            }
            val anyPending = itemsList.any {
                it.status == TransferItemStatus.QUEUED || it.status == TransferItemStatus.ACTIVE
            }
            if (!anyPending && !isSendingSession) {
                isFinishedFlag = true
                lastSessionCompletedMs = System.currentTimeMillis()
                statusMessage = "Transfer Complete"
            }
        }
        notifyListeners()
    }

    fun markItemFailed(id: String, reason: String? = null) {
        synchronized(lock) {
            val idx = itemsList.indexOfFirst { it.id == id }
            if (idx >= 0) {
                val cur = itemsList[idx]
                itemsList[idx] = cur.copy(
                    status = if (isCancelledFlag) TransferItemStatus.CANCELLED else TransferItemStatus.FAILED
                )
            }
            if (!reason.isNullOrBlank()) {
                statusMessage = reason
            }
        }
        notifyListeners()
    }

    fun finishSession(errorText: String? = null) {
        synchronized(lock) {
            isFinishedFlag = true
            lastSessionCompletedMs = System.currentTimeMillis()
            activeSocket = null
            statusMessage = when {
                isCancelledFlag -> "Transfer Cancelled"
                !errorText.isNullOrBlank() -> errorText
                else -> "Transfer Complete!"
            }
        }
        notifyListeners()
    }

    fun cancelSession() {
        val sockToClose: Socket?
        synchronized(lock) {
            isCancelledFlag = true
            isFinishedFlag = true
            lastSessionCompletedMs = System.currentTimeMillis()
            statusMessage = "Transfer Cancelled"
            for (i in itemsList.indices) {
                if (itemsList[i].status == TransferItemStatus.QUEUED || itemsList[i].status == TransferItemStatus.ACTIVE) {
                    itemsList[i] = itemsList[i].copy(status = TransferItemStatus.CANCELLED)
                }
            }
            sockToClose = activeSocket
            activeSocket = null
        }
        Thread {
            try {
                sockToClose?.close()
            } catch (_: Exception) {
            }
        }.start()
        notifyListeners()
    }

    fun snapshot(): TransferSessionSnapshot {
        synchronized(lock) {
            val copy = itemsList.toList()
            val totalFromItems = copy.sumOf { maxOf(0L, it.totalBytes) }
            val total = if (explicitBatchTotalBytes > 0L) maxOf(explicitBatchTotalBytes, totalFromItems) else totalFromItems
            val transferred = copy.sumOf {
                if (it.status == TransferItemStatus.DONE) maxOf(0L, it.totalBytes)
                else maxOf(0L, it.transferredBytes).coerceAtMost(maxOf(it.totalBytes, it.transferredBytes))
            }
            val pct = when {
                copy.isEmpty() -> 0
                copy.all { it.status == TransferItemStatus.DONE } && (explicitBatchTotalBytes <= 0L || transferred >= explicitBatchTotalBytes) -> 100
                total > 0L -> ((transferred * 100L) / total).toInt().coerceIn(0, 100)
                else -> 0
            }
            val remaining = (total - transferred).coerceAtLeast(0L)
            val eta = if (speedMBpsEma > 1024.0 && remaining > 0L && !isFinishedFlag) {
                (remaining / speedMBpsEma).toLong().coerceAtLeast(1L)
            } else {
                0L
            }
            return TransferSessionSnapshot(
                isSending = isSendingSession,
                isPcSession = isPcSessionFlag,
                peerName = peerName,
                items = copy,
                overallPercent = pct,
                transferredBytes = transferred,
                totalBytes = total,
                speedBytesPerSec = speedMBpsEma,
                etaSeconds = eta,
                isFinished = isFinishedFlag,
                isCancelled = isCancelledFlag,
                statusText = statusMessage
            )
        }
    }

    private fun notifyListeners() {
        val snap = snapshot()
        mainHandler.post {
            for (listener in listeners) {
                listener.onSessionUpdated(snap)
            }
        }
    }

    fun formatSize(bytes: Long): String {
        val b = maxOf(0L, bytes)
        return when {
            b < 1024L -> "$b B"
            b < 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f KB", b / 1024.0)
            b < 1024L * 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f MB", b / (1024.0 * 1024.0))
            else -> String.format(Locale.getDefault(), "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun formatEta(seconds: Long): String {
        if (seconds <= 0L) return "00:00 left"
        val mins = seconds / 60L
        val secs = seconds % 60L
        return String.format(Locale.getDefault(), "%02d:%02d left", mins, secs)
    }
}

