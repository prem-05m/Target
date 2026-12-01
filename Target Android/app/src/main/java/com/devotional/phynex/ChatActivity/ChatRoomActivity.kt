package com.devotional.phynex.ChatActivity

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.devotional.phynex.InsetsHelper
import com.devotional.phynex.R
import java.io.File
import java.util.Locale

class ChatRoomActivity : AppCompatActivity(), ChatNetworkManager.Listener {

    companion object {
        const val EXTRA_PEER_ID = "extra_peer_id"
        const val EXTRA_PEER_NAME = "extra_peer_name"
        const val EXTRA_PEER_TYPE = "extra_peer_type"
        private const val REQ_AUDIO_PERM = 502
        private val QUICK_REACTIONS = listOf("👍", "❤️", "😂")
    }

    private lateinit var peerId: String
    private lateinit var peerName: String
    private var peerType: DeviceType = DeviceType.MOBILE

    private lateinit var tvPeerName: TextView
    private lateinit var tvPeerStatus: TextView
    private lateinit var ivPeerAvatar: ImageView
    private lateinit var rvChatMessages: RecyclerView
    private lateinit var etChatMessage: EditText
    private lateinit var btnSendOrMic: ImageButton
    private lateinit var btnEmojiPicker: ImageButton
    private lateinit var emojiPickerPanel: LinearLayout
    private lateinit var emojiCategoryScroll: HorizontalScrollView
    private lateinit var emojiCategoryTabs: LinearLayout
    private lateinit var rvEmojiGrid: RecyclerView
    private lateinit var rvMediaGrid: RecyclerView
    private lateinit var btnModeEmojis: Button
    private lateinit var btnModeStickers: Button
    private lateinit var btnModeGifs: Button
    private lateinit var btnPickDeviceGif: Button
    private lateinit var recordingPanel: LinearLayout
    private lateinit var tvRecordingTimer: TextView
    private lateinit var replyPreviewBar: LinearLayout
    private lateinit var tvReplyPreviewSender: TextView
    private lateinit var tvReplyPreviewText: TextView
    private lateinit var btnCancelReply: TextView

    private lateinit var messagesAdapter: ChatMessagesAdapter
    private lateinit var emojiAdapter: EmojiAdapter
    private lateinit var mediaAssetAdapter: MediaAssetAdapter

    private lateinit var chatNormalHeader: View
    private lateinit var chatContextActionBar: View
    private lateinit var tvCtxCount: TextView
    private lateinit var btnCtxCopy: ImageButton
    private lateinit var floatingReactionBar: LinearLayout

    private var reactionTargetMessageId: String? = null
    private var selectedContextMessage: ChatMessage? = null
    private val pinnedMessageIds = linkedSetOf<String>()
    private var activeReplyMessage: ChatMessage? = null
    private var stickerAssets: List<BundledMediaItem> = emptyList()
    private var gifAssets: List<BundledMediaItem> = emptyList()

    private val pickGifLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes != null && bytes.isNotEmpty()) {
                if (bytes.size > 4 * 1024 * 1024) {
                    Toast.makeText(this, "GIF too large (max 4 MB for quick chat)", Toast.LENGTH_SHORT).show()
                    return@registerForActivityResult
                }
                ChatNetworkManager.sendMediaMessage(
                    peerId,
                    bytes,
                    "gif",
                    isGif = true,
                    label = "GIF",
                    replyTo = activeReplyMessage
                )
                clearReply()
                emojiPickerPanel.visibility = View.GONE
                loadMessages(scrollToBottom = true)
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Could not load GIF: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private var mediaRecorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var recordingStartMs = 0L
    private var isRecording = false
    private val timerHandler = Handler(Looper.getMainLooper())
    private val timerRunnable = object : Runnable {
        override fun run() {
            if (!isRecording) return
            val elapsedSec = ((System.currentTimeMillis() - recordingStartMs) / 1000L).coerceAtLeast(0L)
            tvRecordingTimer.text = String.format(
                Locale.getDefault(),
                "Recording voice... %02d:%02d",
                elapsedSec / 60,
                elapsedSec % 60
            )
            timerHandler.postDelayed(this, 300)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_chat_room)
        supportActionBar?.hide()

        val root = findViewById<View>(R.id.chatRoomRoot)
        InsetsHelper.applySystemBarsPadding(
            view = root,
            applyTop = true,
            applyBottom = true,
            includeIme = true
        ) { imeVisible ->
            if (imeVisible) {
                emojiPickerPanel.visibility = View.GONE
                reactionTargetMessageId = null
                val count = messagesAdapter.itemCount
                if (count > 0) {
                    rvChatMessages.post { rvChatMessages.scrollToPosition(count - 1) }
                }
            }
        }

        peerId = intent.getStringExtra(EXTRA_PEER_ID).orEmpty()
        peerName = intent.getStringExtra(EXTRA_PEER_NAME).orEmpty().ifBlank { "Device Chat" }
        peerType = try {
            DeviceType.valueOf(intent.getStringExtra(EXTRA_PEER_TYPE) ?: "MOBILE")
        } catch (_: Exception) {
            DeviceType.MOBILE
        }

        ChatNetworkManager.start(this)

        tvPeerName = findViewById(R.id.tvPeerName)
        tvPeerStatus = findViewById(R.id.tvPeerStatus)
        ivPeerAvatar = findViewById(R.id.ivPeerAvatar)
        rvChatMessages = findViewById(R.id.rvChatMessages)
        etChatMessage = findViewById(R.id.etChatMessage)
        btnSendOrMic = findViewById(R.id.btnSendOrMic)
        btnEmojiPicker = findViewById(R.id.btnEmojiPicker)
        emojiPickerPanel = findViewById(R.id.emojiPickerPanel)
        emojiCategoryScroll = findViewById(R.id.emojiCategoryScroll)
        emojiCategoryTabs = findViewById(R.id.emojiCategoryTabs)
        rvEmojiGrid = findViewById(R.id.rvEmojiGrid)
        rvMediaGrid = findViewById(R.id.rvMediaGrid)
        btnModeEmojis = findViewById(R.id.btnModeEmojis)
        btnModeStickers = findViewById(R.id.btnModeStickers)
        btnModeGifs = findViewById(R.id.btnModeGifs)
        btnPickDeviceGif = findViewById(R.id.btnPickDeviceGif)
        recordingPanel = findViewById(R.id.recordingPanel)
        tvRecordingTimer = findViewById(R.id.tvRecordingTimer)
        replyPreviewBar = findViewById(R.id.replyPreviewBar)
        tvReplyPreviewSender = findViewById(R.id.tvReplyPreviewSender)
        tvReplyPreviewText = findViewById(R.id.tvReplyPreviewText)
        btnCancelReply = findViewById(R.id.btnCancelReply)

        chatNormalHeader = findViewById(R.id.chatNormalHeader)
        chatContextActionBar = findViewById(R.id.chatContextActionBar)
        tvCtxCount = findViewById(R.id.tvCtxCount)
        btnCtxCopy = findViewById(R.id.btnCtxCopy)
        floatingReactionBar = findViewById(R.id.floatingReactionBar)

        findViewById<com.devotional.phynex.views.FloatingParticlesView>(R.id.chatRoomParticles)?.apply {
            configure(
                com.devotional.phynex.views.FloatingParticlesView.MotionMode.HOME,
                showWatermark = true,
                theme = com.devotional.phynex.views.FloatingParticlesView.ThemeType.CHATS
            )
            setWatermarkDrawable(R.mipmap.ic_launcher_foreground)
        }

        btnCancelReply.setOnClickListener { clearReply() }
        findViewById<ImageButton>(R.id.btnChatBack).setOnClickListener { finish() }
        setupContextActionBar()

        messagesAdapter = ChatMessagesAdapter(
            onMessageLongClick = { clickedMsg, anchor, _, rawY -> enterSelectionMode(clickedMsg, anchor, rawY) },
            onMessageTap = { tappedMsg ->
                if (selectedContextMessage != null) {
                    exitSelectionMode()
                }
            },
            onMessageDoubleTap = { tappedMsg ->
                if (selectedContextMessage != null) {
                    exitSelectionMode()
                } else if (!tappedMsg.isDeletedForAll) {
                    ChatNetworkManager.toggleReactionAndSync(peerId, tappedMsg.messageId, "👍")
                    loadMessages(scrollToBottom = false)
                }
            }
        )
        rvChatMessages.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        rvChatMessages.adapter = messagesAdapter
        rvChatMessages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING && selectedContextMessage != null) {
                    exitSelectionMode()
                }
            }
        })
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    selectedContextMessage != null -> exitSelectionMode()
                    emojiPickerPanel.visibility == View.VISIBLE -> {
                        emojiPickerPanel.visibility = View.GONE
                        reactionTargetMessageId = null
                    }
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })
        attachSwipeToReply()

        loadBundledMediaAssets()
        setupEmojiAndMediaPicker()
        setupInputControls()
        updateHeaderStatus()
        loadMessages(scrollToBottom = true)
    }

    override fun onStart() {
        super.onStart()
        ChatNetworkManager.addListener(this)
        ChatNetworkManager.setActiveConversation(peerId)
        ChatNetworkManager.triggerImmediateDiscovery()
    }

    override fun onStop() {
        ChatNetworkManager.setActiveConversation(null)
        ChatNetworkManager.removeListener(this)
        if (isRecording) {
            cancelRecording()
        }
        messagesAdapter.releasePlayer()
        super.onStop()
    }

    private fun loadBundledMediaAssets() {
        stickerAssets = try {
            assets.list("stickers")
                ?.filter { it.endsWith(".png", true) || it.endsWith(".webp", true) }
                ?.sorted()
                ?.map { BundledMediaItem("stickers/$it", isGif = false) }
                ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }

        gifAssets = try {
            assets.list("gifs")
                ?.filter { it.endsWith(".gif", true) }
                ?.sorted()
                ?.map { BundledMediaItem("gifs/$it", isGif = true) }
                ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun setupEmojiAndMediaPicker() {
        val firstCategory = EmojiCatalog.categories.keys.first()
        emojiAdapter = EmojiAdapter(EmojiCatalog.categories[firstCategory].orEmpty()) { emoji ->
            val reactMsgId = reactionTargetMessageId
            if (reactMsgId != null) {
                ChatNetworkManager.toggleReactionAndSync(peerId, reactMsgId, emoji)
                reactionTargetMessageId = null
                emojiPickerPanel.visibility = View.GONE
                loadMessages(scrollToBottom = false)
            } else {
                val start = etChatMessage.selectionStart.coerceAtLeast(0)
                val end = etChatMessage.selectionEnd.coerceAtLeast(0)
                etChatMessage.text.replace(minOf(start, end), maxOf(start, end), emoji)
            }
        }
        rvEmojiGrid.layoutManager = GridLayoutManager(this, 8)
        rvEmojiGrid.adapter = emojiAdapter

        for ((title, list) in EmojiCatalog.categories) {
            val tabBtn = Button(this, null, 0, com.google.android.material.R.style.Widget_Material3_Button_TextButton).apply {
                text = title
                textSize = 12f
                isAllCaps = false
                setOnClickListener { emojiAdapter.submitEmojis(list) }
            }
            emojiCategoryTabs.addView(tabBtn)
        }

        mediaAssetAdapter = MediaAssetAdapter(this, stickerAssets) { item ->
            try {
                val bytes = assets.open(item.assetPath).use { it.readBytes() }
                val ext = item.assetPath.substringAfterLast('.', if (item.isGif) "gif" else "png")
                ChatNetworkManager.sendMediaMessage(
                    targetId = peerId,
                    bytes = bytes,
                    ext = ext,
                    isGif = item.isGif,
                    label = if (item.isGif) "GIF" else "Sticker",
                    replyTo = activeReplyMessage
                )
                clearReply()
                emojiPickerPanel.visibility = View.GONE
                loadMessages(scrollToBottom = true)
            } catch (e: Exception) {
                Toast.makeText(this, "Failed to send media: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
        rvMediaGrid.layoutManager = GridLayoutManager(this, 4)
        rvMediaGrid.adapter = mediaAssetAdapter

        btnModeEmojis.setOnClickListener { switchPickerMode(0) }
        btnModeStickers.setOnClickListener {
            reactionTargetMessageId = null
            switchPickerMode(1)
        }
        btnModeGifs.setOnClickListener {
            reactionTargetMessageId = null
            switchPickerMode(2)
        }
        btnPickDeviceGif.setOnClickListener {
            pickGifLauncher.launch(arrayOf("image/gif"))
        }

        btnEmojiPicker.setOnClickListener {
            reactionTargetMessageId = null
            if (emojiPickerPanel.visibility == View.VISIBLE) {
                emojiPickerPanel.visibility = View.GONE
            } else {
                hideKeyboard()
                switchPickerMode(0)
                emojiPickerPanel.visibility = View.VISIBLE
            }
        }

        etChatMessage.setOnClickListener {
            reactionTargetMessageId = null
            emojiPickerPanel.visibility = View.GONE
        }
        switchPickerMode(0)
    }

    private fun switchPickerMode(mode: Int) {
        val activeColor = ContextCompat.getColor(this, R.color.glass_accent)
        val inactiveColor = ContextCompat.getColor(this, R.color.screen_secondary_text)
        btnModeEmojis.setTextColor(if (mode == 0) activeColor else inactiveColor)
        btnModeStickers.setTextColor(if (mode == 1) activeColor else inactiveColor)
        btnModeGifs.setTextColor(if (mode == 2) activeColor else inactiveColor)

        when (mode) {
            0 -> {
                emojiCategoryScroll.visibility = View.VISIBLE
                rvEmojiGrid.visibility = View.VISIBLE
                rvMediaGrid.visibility = View.GONE
                btnPickDeviceGif.visibility = View.GONE
            }
            1 -> {
                emojiCategoryScroll.visibility = View.GONE
                rvEmojiGrid.visibility = View.GONE
                rvMediaGrid.visibility = View.VISIBLE
                btnPickDeviceGif.visibility = View.GONE
                mediaAssetAdapter.submitItems(stickerAssets)
            }
            2 -> {
                emojiCategoryScroll.visibility = View.GONE
                rvEmojiGrid.visibility = View.GONE
                rvMediaGrid.visibility = View.VISIBLE
                btnPickDeviceGif.visibility = View.VISIBLE
                mediaAssetAdapter.submitItems(gifAssets)
            }
        }
    }

    private fun setupContextActionBar() {
        findViewById<ImageButton>(R.id.btnCtxClose).setOnClickListener { exitSelectionMode() }

        findViewById<ImageButton>(R.id.btnCtxReply).setOnClickListener {
            val msg = selectedContextMessage ?: return@setOnClickListener
            exitSelectionMode()
            activateReply(msg)
        }

        findViewById<ImageButton>(R.id.btnCtxDelete).setOnClickListener {
            val msg = selectedContextMessage ?: return@setOnClickListener
            showGlassDeleteDialog(msg)
        }

        btnCtxCopy.setOnClickListener {
            val msg = selectedContextMessage ?: return@setOnClickListener
            if (msg.text.isNotBlank()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Message", msg.text))
                Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            }
            exitSelectionMode()
        }

        findViewById<ImageButton>(R.id.btnCtxForward).setOnClickListener {
            val msg = selectedContextMessage ?: return@setOnClickListener
            showGlassForwardDialog(msg)
        }

        findViewById<ImageButton>(R.id.btnCtxPin).setOnClickListener {
            val msg = selectedContextMessage ?: return@setOnClickListener
            if (pinnedMessageIds.contains(msg.messageId)) {
                pinnedMessageIds.remove(msg.messageId)
                Toast.makeText(this, "Unpinned message", Toast.LENGTH_SHORT).show()
            } else {
                pinnedMessageIds.add(msg.messageId)
                Toast.makeText(this, "📌 Message pinned", Toast.LENGTH_SHORT).show()
            }
            messagesAdapter.setPinnedMessageIds(pinnedMessageIds)
            exitSelectionMode()
        }

        findViewById<ImageButton>(R.id.btnCtxInfo).setOnClickListener {
            val msg = selectedContextMessage ?: return@setOnClickListener
            showGlassMessageInfoDialog(msg)
        }

        val reactButtons = listOf(
            R.id.btnReactThumb to "👍",
            R.id.btnReactHeart to "❤️",
            R.id.btnReactLaugh to "😂",
            R.id.btnReactWow to "😮",
            R.id.btnReactSad to "😢",
            R.id.btnReactPray to "🙏"
        )
        for ((viewId, emoji) in reactButtons) {
            findViewById<TextView>(viewId).setOnClickListener {
                val msg = selectedContextMessage ?: return@setOnClickListener
                if (!msg.isDeletedForAll) {
                    ChatNetworkManager.toggleReactionAndSync(peerId, msg.messageId, emoji)
                    loadMessages(scrollToBottom = false)
                }
                exitSelectionMode()
            }
        }

        findViewById<ImageButton>(R.id.btnReactMore).setOnClickListener {
            val msg = selectedContextMessage ?: return@setOnClickListener
            exitSelectionMode()
            hideKeyboard()
            reactionTargetMessageId = msg.messageId
            switchPickerMode(0)
            emojiPickerPanel.visibility = View.VISIBLE
        }
    }

    private fun enterSelectionMode(msg: ChatMessage, anchorView: View, touchRawY: Float) {
        anchorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        selectedContextMessage = msg
        messagesAdapter.setSelectedMessageId(msg.messageId)
        chatNormalHeader.visibility = View.GONE
        chatContextActionBar.visibility = View.VISIBLE
        tvCtxCount.text = "1"
        btnCtxCopy.visibility = if (!msg.isDeletedForAll && msg.contentType == MessageContentType.TEXT && msg.text.isNotBlank()) {
            View.VISIBLE
        } else {
            View.GONE
        }

        if (!msg.isDeletedForAll) {
            floatingReactionBar.visibility = View.VISIBLE
            floatingReactionBar.post {
                val parentView = floatingReactionBar.parent as? View ?: return@post
                val parentLoc = IntArray(2)
                parentView.getLocationInWindow(parentLoc)
                val touchRelY = touchRawY - parentLoc[1]
                val barH = floatingReactionBar.height.coerceAtLeast(1).toFloat()
                val dp = resources.displayMetrics.density
                val headerClearance = 68f * dp
                val desiredAboveFinger = touchRelY - barH - 18f * dp
                val desiredY = if (desiredAboveFinger >= headerClearance) {
                    desiredAboveFinger
                } else {
                    (touchRelY + 24f * dp).coerceAtMost((parentView.height - barH - 8f * dp).coerceAtLeast(headerClearance))
                }
                floatingReactionBar.translationY = desiredY
            }
            floatingReactionBar.scaleX = 0.88f
            floatingReactionBar.scaleY = 0.88f
            floatingReactionBar.alpha = 0f
            floatingReactionBar.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(140L).start()
        } else {
            floatingReactionBar.visibility = View.GONE
        }
    }

    private fun exitSelectionMode() {
        selectedContextMessage = null
        messagesAdapter.setSelectedMessageId(null)
        chatContextActionBar.visibility = View.GONE
        chatNormalHeader.visibility = View.VISIBLE
        floatingReactionBar.visibility = View.GONE
    }

    private fun createFrostedDialog(title: String, buildBody: (LinearLayout, AlertDialog) -> Unit): AlertDialog {
        val isDark = com.devotional.phynex.ThemeLogoHelper.isDarkModeEnabled(this)
        val textPrimary = ContextCompat.getColor(this, R.color.screen_text)
        val dp = resources.displayMetrics.density
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_drawer_liquid_glass)
            setPadding((20 * dp).toInt(), (18 * dp).toInt(), (20 * dp).toInt(), (16 * dp).toInt())
        }
        val titleView = TextView(this).apply {
            text = title
            textSize = 17f
            setTextColor(textPrimary)
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, (12 * dp).toInt())
        }
        card.addView(titleView)

        val dlg = AlertDialog.Builder(this).setView(card).create()
        dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        buildBody(card, dlg)
        dlg.show()
        if (isDark) {
            dlg.window?.setDimAmount(0.45f)
        }
        return dlg
    }

    private fun showGlassDeleteDialog(msg: ChatMessage) {
        val textPrimary = ContextCompat.getColor(this, R.color.screen_text)
        val textSecondary = ContextCompat.getColor(this, R.color.screen_secondary_text)
        val dp = resources.displayMetrics.density
        createFrostedDialog("Delete message?") { card, dlg ->
            fun addOption(label: String, color: Int, onClick: () -> Unit) {
                val btn = TextView(this).apply {
                    text = label
                    textSize = 14.5f
                    setTextColor(color)
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
                    setBackgroundResource(R.drawable.bg_drawer_button_glass)
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (8 * dp).toInt() }
                    layoutParams = lp
                    setOnClickListener {
                        dlg.dismiss()
                        onClick()
                    }
                }
                card.addView(btn)
            }

            if (msg.isFromMe && !msg.isDeletedForAll) {
                addOption("Delete for everyone", 0xFFEF4444.toInt()) {
                    ChatNetworkManager.deleteMessageForEveryoneAndSync(peerId, msg.messageId)
                    loadMessages(scrollToBottom = false)
                    exitSelectionMode()
                }
            }
            addOption("Delete for me", textPrimary) {
                ChatRepository.deleteMessageForMe(this, msg.messageId)
                loadMessages(scrollToBottom = false)
                exitSelectionMode()
            }
            if (msg.isFromMe && !msg.isDeletedForAll && msg.contentType == MessageContentType.TEXT) {
                addOption("Edit message", ContextCompat.getColor(this, R.color.glass_accent)) {
                    exitSelectionMode()
                    showEditMessageDialog(msg)
                }
            }
            addOption("Cancel", textSecondary) {
                exitSelectionMode()
            }
        }
    }

    private fun showGlassForwardDialog(msg: ChatMessage) {
        val textPrimary = ContextCompat.getColor(this, R.color.screen_text)
        val textSecondary = ContextCompat.getColor(this, R.color.screen_secondary_text)
        val dp = resources.displayMetrics.density
        val peers = ChatRepository.getAllPeers(this).filter { it.deviceId != ChatRepository.WAIT_CHANNEL_ID }
        createFrostedDialog("Forward to") { card, dlg ->
            if (peers.isEmpty()) {
                val empty = TextView(this).apply {
                    text = "No nearby devices found yet."
                    setTextColor(textSecondary)
                    textSize = 13.5f
                }
                card.addView(empty)
            } else {
                for (peer in peers) {
                    val row = TextView(this).apply {
                        text = "${if (peer.deviceType == DeviceType.PC) "💻" else "📱"}  ${peer.deviceName}"
                        textSize = 14.5f
                        setTextColor(textPrimary)
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
                        setBackgroundResource(R.drawable.bg_drawer_button_glass)
                        val lp = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = (7 * dp).toInt() }
                        layoutParams = lp
                        setOnClickListener {
                            dlg.dismiss()
                            when (msg.contentType) {
                                MessageContentType.TEXT -> {
                                    ChatNetworkManager.sendTextMessage(peer.deviceId, msg.text)
                                }
                                MessageContentType.AUDIO -> {
                                    val audioFile = msg.audioFilePath?.let { p -> File(p).takeIf { f -> f.exists() } }
                                    if (audioFile != null) {
                                        ChatNetworkManager.sendAudioMessage(peer.deviceId, audioFile, msg.audioDurationMs)
                                    }
                                }
                                MessageContentType.STICKER, MessageContentType.GIF -> {
                                    val bytes = msg.mediaFilePath?.let { p -> File(p).takeIf { f -> f.exists() }?.readBytes() }
                                    if (bytes != null) {
                                        ChatNetworkManager.sendMediaMessage(
                                            peer.deviceId,
                                            bytes,
                                            msg.mediaExt,
                                            isGif = msg.contentType == MessageContentType.GIF
                                        )
                                    }
                                }
                            }
                            Toast.makeText(this@ChatRoomActivity, "Forwarded to ${peer.deviceName}", Toast.LENGTH_SHORT).show()
                            exitSelectionMode()
                        }
                    }
                    card.addView(row)
                }
            }
        }
    }

    private fun showGlassMessageInfoDialog(msg: ChatMessage) {
        val textPrimary = ContextCompat.getColor(this, R.color.screen_text)
        val textSecondary = ContextCompat.getColor(this, R.color.screen_secondary_text)
        val fmt = java.text.SimpleDateFormat("dd MMM yyyy, hh:mm:ss a", Locale.getDefault())
        val statusLabel = when (msg.status) {
            MessageStatus.PENDING -> "⏳ Queued (Offline)"
            MessageStatus.SENT -> "✓ Sent"
            MessageStatus.DELIVERED -> "✓ Delivered"
            MessageStatus.READ -> "✓✓ Read"
        }
        createFrostedDialog("Message Info") { card, dlg ->
            val infoText = TextView(this).apply {
                textSize = 13.5f
                setTextColor(textSecondary)
                setLineSpacing(6f, 1.05f)
                text = "From: ${if (msg.isFromMe) "You" else msg.senderName}\n" +
                    "Type: ${msg.contentType.name}\n" +
                    "Time: ${fmt.format(java.util.Date(msg.timestamp))}\n" +
                    "Status: $statusLabel" +
                    if (msg.isEdited) "\nEdited: Yes" else ""
            }
            card.addView(infoText)

            val okBtn = TextView(this).apply {
                val dp = resources.displayMetrics.density
                text = "Close"
                gravity = Gravity.CENTER
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(textPrimary)
                setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
                setBackgroundResource(R.drawable.bg_drawer_button_glass)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (14 * dp).toInt() }
                layoutParams = lp
                setOnClickListener { dlg.dismiss() }
            }
            card.addView(okBtn)
        }
    }

    private fun showEditMessageDialog(msg: ChatMessage) {
        val input = EditText(this).apply {
            setText(msg.text)
            setSelection(msg.text.length)
            setPadding(40, 32, 40, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("Edit Message")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val updated = input.text.toString().trim()
                if (updated.isNotEmpty() && updated != msg.text) {
                    ChatNetworkManager.editAndSyncMessage(peerId, msg.messageId, updated)
                    loadMessages(scrollToBottom = false)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setupInputControls() {
        etChatMessage.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val hasText = !s.isNullOrBlank()
                btnSendOrMic.setImageResource(if (hasText) R.drawable.ic_m3_send else R.drawable.ic_m3_mic)
            }

            override fun afterTextChanged(s: Editable?) {}
        })

        btnSendOrMic.setOnClickListener {
            val text = etChatMessage.text?.toString().orEmpty()
            if (text.isNotBlank()) {
                ChatNetworkManager.sendTextMessage(peerId, text, replyTo = activeReplyMessage)
                etChatMessage.setText("")
                clearReply()
                loadMessages(scrollToBottom = true)
            } else {
                if (isRecording) {
                    stopAndSendRecording()
                } else {
                    startAudioRecordingWithPermission()
                }
            }
        }

        findViewById<Button>(R.id.btnCancelRecording).setOnClickListener { cancelRecording() }
        findViewById<Button>(R.id.btnSendRecording).setOnClickListener { stopAndSendRecording() }
    }

    private fun activateReply(msg: ChatMessage) {
        if (msg.isDeletedForAll) return
        activeReplyMessage = msg
        tvReplyPreviewSender.text = if (msg.isFromMe) "Replying to yourself" else "Replying to ${msg.senderName}"
        tvReplyPreviewText.text = ChatNetworkManager.formatReplyPreview(msg)
        replyPreviewBar.visibility = View.VISIBLE
        etChatMessage.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(etChatMessage, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun clearReply() {
        activeReplyMessage = null
        replyPreviewBar.visibility = View.GONE
    }

    private fun attachSwipeToReply() {
        val density = resources.displayMetrics.density
        val maxDragPx = 76f * density
        val triggerPx = 46f * density
        var triggeredHolder: RecyclerView.ViewHolder? = null

        val callback = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.RIGHT) {
            override fun getSwipeDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
                val pos = viewHolder.bindingAdapterPosition
                val msg = messagesAdapter.getMessageAt(pos) ?: return 0
                if (msg.isDeletedForAll) return 0
                return ItemTouchHelper.RIGHT
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                // Never remove rows; swipe triggers reply via threshold below.
            }

            override fun getSwipeThreshold(viewHolder: RecyclerView.ViewHolder): Float = 2.0f

            override fun getSwipeEscapeVelocity(defaultValue: Float): Float = Float.MAX_VALUE

            override fun getSwipeVelocityThreshold(defaultValue: Float): Float = Float.MAX_VALUE

            override fun onChildDraw(
                c: Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE) {
                    val clamped = dX.coerceIn(0f, maxDragPx)
                    viewHolder.itemView.translationX = clamped
                    if (isCurrentlyActive && clamped >= triggerPx && triggeredHolder != viewHolder) {
                        triggeredHolder = viewHolder
                        viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    }
                    if (!isCurrentlyActive && triggeredHolder == viewHolder) {
                        val pos = viewHolder.bindingAdapterPosition
                        val msg = messagesAdapter.getMessageAt(pos)
                        triggeredHolder = null
                        if (msg != null) {
                            viewHolder.itemView.post { activateReply(msg) }
                        }
                    }
                } else {
                    super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.translationX = 0f
                if (triggeredHolder == viewHolder) {
                    val pos = viewHolder.bindingAdapterPosition
                    val msg = messagesAdapter.getMessageAt(pos)
                    triggeredHolder = null
                    if (msg != null) {
                        viewHolder.itemView.post { activateReply(msg) }
                    }
                }
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(rvChatMessages)
    }

    private fun startAudioRecordingWithPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO_PERM)
            return
        }
        startAudioRecording()
    }

    private fun startAudioRecording() {
        try {
            emojiPickerPanel.visibility = View.GONE
            val outFile = File(cacheDir, "rec_${System.currentTimeMillis()}.m4a")
            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(64000)
                setAudioSamplingRate(22050)
                setOutputFile(outFile.absolutePath)
                prepare()
                start()
            }
            mediaRecorder = recorder
            recordingFile = outFile
            recordingStartMs = System.currentTimeMillis()
            isRecording = true
            recordingPanel.visibility = View.VISIBLE
            timerHandler.post(timerRunnable)
        } catch (e: Exception) {
            Toast.makeText(this, "Mic error: ${e.message}", Toast.LENGTH_SHORT).show()
            cancelRecording()
        }
    }

    private fun stopAndSendRecording() {
        if (!isRecording) return
        val durationMs = (System.currentTimeMillis() - recordingStartMs).coerceAtLeast(1000L)
        isRecording = false
        timerHandler.removeCallbacks(timerRunnable)
        recordingPanel.visibility = View.GONE

        try {
            mediaRecorder?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaRecorder?.release()
        } catch (_: Exception) {
        }
        mediaRecorder = null

        val file = recordingFile
        recordingFile = null
        if (file != null && file.exists() && file.length() > 0L) {
            ChatNetworkManager.sendAudioMessage(peerId, file, durationMs, replyTo = activeReplyMessage)
            clearReply()
            file.delete()
            loadMessages(scrollToBottom = true)
        }
    }

    private fun cancelRecording() {
        isRecording = false
        timerHandler.removeCallbacks(timerRunnable)
        recordingPanel.visibility = View.GONE
        try {
            mediaRecorder?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaRecorder?.release()
        } catch (_: Exception) {
        }
        mediaRecorder = null
        recordingFile?.delete()
        recordingFile = null
    }

    private fun updateHeaderStatus() {
        val peer = ChatRepository.getPeer(this, peerId)
        val displayName = peer?.deviceName ?: peerName
        val resolvedType = peer?.deviceType ?: peerType

        tvPeerName.text = displayName
        ivPeerAvatar.setImageResource(
            when (resolvedType) {
                DeviceType.PC -> R.drawable.ic_m3_pc
                else -> R.drawable.ic_m3_phone
            }
        )

        tvPeerStatus.text = when {
            peer?.isOnline == true -> {
                val transport = if (peer.isWifiDirect) "Wi-Fi Direct" else if (peer.deviceType == DeviceType.PC) "PC Wi-Fi" else "Local Wi-Fi"
                "Online • $transport"
            }
            else -> "Offline • Queued until connected"
        }
    }

    private fun loadMessages(scrollToBottom: Boolean) {
        val list = ChatRepository.getMessages(this, peerId)
        messagesAdapter.submitList(list)
        if (scrollToBottom && messagesAdapter.itemCount > 0) {
            rvChatMessages.scrollToPosition(messagesAdapter.itemCount - 1)
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(etChatMessage.windowToken, 0)
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        val active = ev.actionMasked == android.view.MotionEvent.ACTION_DOWN || ev.actionMasked == android.view.MotionEvent.ACTION_MOVE
        findViewById<com.devotional.phynex.views.FloatingParticlesView>(R.id.chatRoomParticles)?.updateTouchPoint(ev.rawX, ev.rawY, active)
        return super.dispatchTouchEvent(ev)
    }

    override fun onPeersUpdated() {
        updateHeaderStatus()
    }

    override fun onMessageReceived(message: ChatMessage) {
        if (message.conversationId == peerId) {
            val readIds = ChatRepository.markIncomingMessagesReadLocal(this, peerId)
            if (readIds.isNotEmpty()) {
                ChatNetworkManager.sendReadReceipt(peerId, readIds)
            }
            loadMessages(scrollToBottom = true)
        }
    }

    override fun onMessageStatusChanged(conversationId: String) {
        if (conversationId == peerId) {
            loadMessages(scrollToBottom = false)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_AUDIO_PERM) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startAudioRecording()
            } else {
                Toast.makeText(this, "Microphone permission is required for audio messages.", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
