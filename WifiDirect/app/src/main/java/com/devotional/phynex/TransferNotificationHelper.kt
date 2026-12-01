package com.devotional.phynex

import android.Manifest
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.devotional.phynex.ChatActivity.ChatMessage
import com.devotional.phynex.ChatActivity.ChatRoomActivity
import com.devotional.phynex.ChatActivity.DeviceType
import com.devotional.phynex.ChatActivity.MessageContentType
import com.devotional.phynex.ChatActivity.PeerDevice
import java.util.concurrent.ConcurrentHashMap

object TransferNotificationHelper {

    private const val CHANNEL_TRANSFER = "target_transfer_progress"
    private const val CHANNEL_ALERTS = "target_alerts"
    private const val CHANNEL_CONNECTION = "target_connections"
    private const val NOTIF_ID_SEND = 4001
    private const val NOTIF_ID_RECEIVE = 4002
    private const val NOTIF_ID_WFD_CONNECTED = 4100

    private val lastPeerNotifMs = ConcurrentHashMap<String, Long>()
    private var cachedAppIcon: Bitmap? = null

    private fun getAppLargeIcon(context: Context): Bitmap? {
        cachedAppIcon?.let { return it }
        return try {
            BitmapFactory.decodeResource(context.resources, R.drawable.target_logo)?.also {
                cachedAppIcon = it
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val progressChannel = NotificationChannel(
                CHANNEL_TRANSFER,
                "File Transfer Progress",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows live file sharing percentage and speed"
                setShowBadge(false)
            }

            val alertsChannel = NotificationChannel(
                CHANNEL_ALERTS,
                "Chats & Completed Transfers",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts for completed file transfers and incoming chat messages"
            }

            val connectionChannel = NotificationChannel(
                CHANNEL_CONNECTION,
                "Device & Network Connections",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifies when Wi-Fi Direct or Wi-Fi / Internet peer connects"
            }

            manager.createNotificationChannel(progressChannel)
            manager.createNotificationChannel(alertsChannel)
            manager.createNotificationChannel(connectionChannel)
        }
    }

    private fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    private fun mainPendingIntent(context: Context, requestCode: Int): PendingIntent {
        val intent = Intent(context, WifiDirectActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openFolderPendingIntent(context: Context, requestCode: Int): PendingIntent {
        val intent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun showTransferProgress(
        context: Context,
        isSending: Boolean,
        fileName: String,
        percent: Int,
        speedText: String = ""
    ) {
        if (!canNotify(context)) return
        ensureChannels(context)

        val clamped = percent.coerceIn(0, 100)
        val title = if (isSending) "Sending $fileName" else "Receiving $fileName"
        val content = if (speedText.isNotBlank()) "$clamped% • $speedText" else "$clamped% complete"

        val notif = NotificationCompat.Builder(context, CHANNEL_TRANSFER)
            .setSmallIcon(R.drawable.ic_target_notif)
            .setColor(NotificationCompat.COLOR_DEFAULT)
            .setContentTitle(title)
            .setContentText(content)
            .setContentIntent(mainPendingIntent(context, if (isSending) 11 else 12))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, clamped, false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        try {
            NotificationManagerCompat.from(context)
                .notify(if (isSending) NOTIF_ID_SEND else NOTIF_ID_RECEIVE, notif)
        } catch (_: SecurityException) {
        }
    }

    fun showTransferCompleted(
        context: Context,
        isSending: Boolean,
        fileName: String
    ) {
        if (!canNotify(context)) return
        ensureChannels(context)

        val title = if (isSending) "File Sent (100%)" else "File Received (100%)"
        val contentIntent = if (!isSending) {
            openFolderPendingIntent(context, 13)
        } else {
            mainPendingIntent(context, 13)
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_target_notif)
            .setColor(NotificationCompat.COLOR_DEFAULT)
            .setContentTitle(title)
            .setContentText(fileName)
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        try {
            NotificationManagerCompat.from(context)
                .notify(if (isSending) NOTIF_ID_SEND else NOTIF_ID_RECEIVE, notif)
        } catch (_: SecurityException) {
        }
    }

    fun showTransferError(context: Context, isSending: Boolean, message: String) {
        if (!canNotify(context)) return
        ensureChannels(context)

        val notif = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_target_notif)
            .setColor(NotificationCompat.COLOR_DEFAULT)
            .setContentTitle(if (isSending) "Send Failed" else "Receive Failed")
            .setContentText(message)
            .setContentIntent(mainPendingIntent(context, 14))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        try {
            NotificationManagerCompat.from(context)
                .notify(if (isSending) NOTIF_ID_SEND else NOTIF_ID_RECEIVE, notif)
        } catch (_: SecurityException) {
        }
    }

    fun showChatMessageNotification(context: Context, msg: ChatMessage) {
        if (!canNotify(context)) return
        ensureChannels(context)

        val intent = Intent(context, ChatRoomActivity::class.java).apply {
            putExtra(ChatRoomActivity.EXTRA_PEER_ID, msg.conversationId)
            putExtra(ChatRoomActivity.EXTRA_PEER_NAME, msg.senderName)
            putExtra(ChatRoomActivity.EXTRA_PEER_TYPE, msg.senderType.name)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            msg.conversationId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val preview = when (msg.contentType) {
            MessageContentType.AUDIO -> "🎤 Voice message"
            MessageContentType.STICKER -> "✨ Sticker"
            MessageContentType.GIF -> "🎞️ GIF"
            MessageContentType.TEXT -> msg.text
        }

        val notif = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_target_notif)
            .setColor(NotificationCompat.COLOR_DEFAULT)
            .setContentTitle(msg.senderName)
            .setContentText(preview)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        try {
            NotificationManagerCompat.from(context)
                .notify(5000 + (msg.conversationId.hashCode() and 0x0FFF), notif)
        } catch (_: SecurityException) {
        }
    }

    fun showPeerConnectedNotification(context: Context, peer: PeerDevice) {
        if (!canNotify(context)) return
        val now = System.currentTimeMillis()
        val last = lastPeerNotifMs[peer.deviceId] ?: 0L
        if (now - last < 20_000L) return
        lastPeerNotifMs[peer.deviceId] = now

        ensureChannels(context)
        val via = when {
            peer.isWifiDirect -> "Wi-Fi Direct"
            peer.deviceType == DeviceType.PC -> "PC Wi-Fi"
            else -> "Wi-Fi / Internet"
        }

        val intent = Intent(context, ChatRoomActivity::class.java).apply {
            putExtra(ChatRoomActivity.EXTRA_PEER_ID, peer.deviceId)
            putExtra(ChatRoomActivity.EXTRA_PEER_NAME, peer.deviceName)
            putExtra(ChatRoomActivity.EXTRA_PEER_TYPE, peer.deviceType.name)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            ("conn_" + peer.deviceId).hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, CHANNEL_CONNECTION)
            .setSmallIcon(R.drawable.ic_target_notif)
            .setColor(NotificationCompat.COLOR_DEFAULT)
            .setContentTitle("Connected • ${peer.deviceName}")
            .setContentText("Connected via $via — ready to share & chat")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        try {
            NotificationManagerCompat.from(context)
                .notify(6000 + (peer.deviceId.hashCode() and 0x0FFF), notif)
        } catch (_: SecurityException) {
        }
    }

    fun showNetworkConnectedNotification(context: Context, title: String, subtitle: String) {
        if (!canNotify(context)) return
        val key = "NET_$title"
        val now = System.currentTimeMillis()
        val last = lastPeerNotifMs[key] ?: 0L
        if (now - last < 15_000L) return
        lastPeerNotifMs[key] = now

        ensureChannels(context)
        val notif = NotificationCompat.Builder(context, CHANNEL_CONNECTION)
            .setSmallIcon(R.drawable.ic_target_notif)
            .setColor(NotificationCompat.COLOR_DEFAULT)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(mainPendingIntent(context, NOTIF_ID_WFD_CONNECTED))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        try {
            NotificationManagerCompat.from(context)
                .notify(NOTIF_ID_WFD_CONNECTED, notif)
        } catch (_: SecurityException) {
        }
    }
}
