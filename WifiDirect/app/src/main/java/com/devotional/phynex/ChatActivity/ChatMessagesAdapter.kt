package com.devotional.phynex.ChatActivity

import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.ReplacementSpan
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.devotional.phynex.R
import com.devotional.phynex.views.AudioWaveformView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class ChatMessagesAdapter(
    private val onMessageLongClick: (ChatMessage, View, Float, Float) -> Unit = { _, _, _, _ -> },
    private val onMessageTap: (ChatMessage) -> Unit = {},
    private val onMessageDoubleTap: (ChatMessage) -> Unit = {}
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class ChatRow {
        data class DateDivider(val label: String) : ChatRow()
        data class MessageRow(val msg: ChatMessage) : ChatRow()
    }

    private var rows: List<ChatRow> = emptyList()
    private val timeFormat = SimpleDateFormat("hh:mm a", Locale.getDefault())
    private val dateFormat = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())

    private var mediaPlayer: MediaPlayer? = null
    private var playingMessageId: String? = null
    private var selectedMessageId: String? = null
    private var pinnedMessageIds: Set<String> = emptySet()
    private var playbackSpeed: Float = 1.0f
    private val expandedMessageIds = mutableSetOf<String>()
    private val progressHandler = Handler(Looper.getMainLooper())
    private var progressRunnable: Runnable? = null

    fun setSelectedMessageId(id: String?) {
        if (selectedMessageId != id) {
            selectedMessageId = id
            notifyDataSetChanged()
        }
    }

    fun setPinnedMessageIds(ids: Set<String>) {
        pinnedMessageIds = ids.toSet()
        notifyDataSetChanged()
    }

    companion object {
        private const val TYPE_DATE_HEADER = 0
        private const val TYPE_SENT = 1
        private const val TYPE_RECEIVED = 2
    }

    fun submitList(newMessages: List<ChatMessage>) {
        val built = mutableListOf<ChatRow>()
        var lastDayKey: String? = null
        val dayKeyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        for (msg in newMessages) {
            val d = Date(msg.timestamp)
            val dayKey = dayKeyFormat.format(d)
            if (dayKey != lastDayKey) {
                built.add(ChatRow.DateDivider(formatDayHeader(msg.timestamp)))
                lastDayKey = dayKey
            }
            built.add(ChatRow.MessageRow(msg))
        }
        rows = built
        notifyDataSetChanged()
    }

    private fun formatDayHeader(timestampMs: Long): String {
        val targetCal = Calendar.getInstance().apply { timeInMillis = timestampMs }
        val todayCal = Calendar.getInstance()
        if (isSameDay(targetCal, todayCal)) return "Today"
        val yesterdayCal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        if (isSameDay(targetCal, yesterdayCal)) return "Yesterday"
        return dateFormat.format(Date(timestampMs))
    }

    private fun isSameDay(a: Calendar, b: Calendar): Boolean {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
            a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    }

    fun releasePlayer() {
        progressRunnable?.let { progressHandler.removeCallbacks(it) }
        progressRunnable = null
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        playingMessageId = null
    }

    override fun getItemViewType(position: Int): Int {
        return when (val r = rows[position]) {
            is ChatRow.DateDivider -> TYPE_DATE_HEADER
            is ChatRow.MessageRow -> if (r.msg.isFromMe) TYPE_SENT else TYPE_RECEIVED
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_DATE_HEADER -> DateHeaderViewHolder(inflater.inflate(R.layout.item_chat_date_header, parent, false))
            TYPE_SENT -> MessageViewHolder(inflater.inflate(R.layout.item_chat_message_sent, parent, false))
            else -> MessageViewHolder(inflater.inflate(R.layout.item_chat_message_received, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val r = rows[position]) {
            is ChatRow.DateDivider -> (holder as DateHeaderViewHolder).bind(r.label)
            is ChatRow.MessageRow -> (holder as MessageViewHolder).bind(r.msg)
        }
    }

    override fun getItemCount(): Int = rows.size

    fun getMessageAt(position: Int): ChatMessage? {
        if (position < 0 || position >= rows.size) return null
        return (rows[position] as? ChatRow.MessageRow)?.msg
    }

    inner class DateHeaderViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvDateDivider: TextView = itemView.findViewById(R.id.tvDateDivider)
        fun bind(label: String) {
            tvDateDivider.text = label
        }
    }

    inner class MessageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val bubbleRoot: LinearLayout = itemView.findViewById(R.id.bubbleRoot)
        private val tvSenderLabel: TextView? = itemView.findViewById(R.id.tvSenderLabel)
        private val replyQuoteContainer: View = itemView.findViewById(R.id.replyQuoteContainer)
        private val tvQuoteSender: TextView = itemView.findViewById(R.id.tvQuoteSender)
        private val tvQuotePreview: TextView = itemView.findViewById(R.id.tvQuotePreview)
        private val mediaContainer: View = itemView.findViewById(R.id.mediaContainer)
        private val ivMediaMessage: ImageView = itemView.findViewById(R.id.ivMediaMessage)
        private val tvMediaMeta: TextView = itemView.findViewById(R.id.tvMediaMeta)
        private val textWrapper: View = itemView.findViewById(R.id.textWrapper)
        private val tvMessageText: TextView = itemView.findViewById(R.id.tvMessageText)
        private val tvTextMeta: TextView = itemView.findViewById(R.id.tvTextMeta)
        private val tvReadMore: TextView? = itemView.findViewById(R.id.tvReadMore)
        private val linkPreviewCard: View? = itemView.findViewById(R.id.linkPreviewCard)
        private val linkBadgeBg: View? = itemView.findViewById(R.id.linkBadgeBg)
        private val tvLinkBadgeGlyph: TextView? = itemView.findViewById(R.id.tvLinkBadgeGlyph)
        private val ivLinkFavicon: ImageView? = itemView.findViewById(R.id.ivLinkFavicon)
        private val tvLinkTitle: TextView? = itemView.findViewById(R.id.tvLinkTitle)
        private val tvLinkDesc: TextView? = itemView.findViewById(R.id.tvLinkDesc)
        private val tvLinkHost: TextView? = itemView.findViewById(R.id.tvLinkHost)
        private val audioContainer: LinearLayout = itemView.findViewById(R.id.audioContainer)
        private val tvAudioFileName: TextView? = itemView.findViewById(R.id.tvAudioFileName)
        private val btnPlayAudio: ImageButton = itemView.findViewById(R.id.btnPlayAudio)
        private val audioWaveformView: AudioWaveformView? = itemView.findViewById(R.id.audioWaveformView)
        private val audioAvatarGroup: View? = itemView.findViewById(R.id.audioAvatarGroup)
        private val ivAudioSenderAvatar: ImageView? = itemView.findViewById(R.id.ivAudioSenderAvatar)
        private val btnAudioSpeed: TextView? = itemView.findViewById(R.id.btnAudioSpeed)
        private val tvAudioDuration: TextView = itemView.findViewById(R.id.tvAudioDuration)
        private val tvAudioMeta: TextView = itemView.findViewById(R.id.tvAudioMeta)
        private val tvReactions: TextView = itemView.findViewById(R.id.tvReactions)

        fun bind(msg: ChatMessage) {
            val isSelected = selectedMessageId == msg.messageId
            itemView.setBackgroundColor(if (isSelected) 0x331A84FF else android.graphics.Color.TRANSPARENT)

            tvSenderLabel?.text = if (msg.senderType == DeviceType.PC) {
                "💻 ${msg.senderName}"
            } else {
                msg.senderName
            }

            if (!msg.isDeletedForAll && !msg.replyToPreview.isNullOrBlank()) {
                replyQuoteContainer.visibility = View.VISIBLE
                tvQuoteSender.text = msg.replyToSenderName?.ifBlank { "Message" } ?: "Message"
                tvQuotePreview.text = msg.replyToPreview
            } else {
                replyQuoteContainer.visibility = View.GONE
            }

            val metaCharSeq = buildMetaText(msg)

            when {
                msg.isDeletedForAll -> {
                    mediaContainer.visibility = View.GONE
                    audioContainer.visibility = View.GONE
                    linkPreviewCard?.visibility = View.GONE
                    tvReadMore?.visibility = View.GONE
                    textWrapper.visibility = View.VISIBLE
                    tvMessageText.setTypeface(tvMessageText.typeface, Typeface.ITALIC)
                    tvMessageText.textSize = 14f
                    tvMessageText.alpha = 0.78f
                    tvTextMeta.text = metaCharSeq
                    applyInlineMetaSpacing(tvMessageText, "🚫 This message was deleted", tvTextMeta)
                }

                msg.contentType == MessageContentType.AUDIO -> {
                    mediaContainer.visibility = View.GONE
                    textWrapper.visibility = View.GONE
                    tvReadMore?.visibility = View.GONE
                    linkPreviewCard?.visibility = View.GONE
                    audioContainer.visibility = View.VISIBLE
                    val fileName = msg.audioFilePath?.let { File(it).name } ?: "Voice Message"
                    tvAudioFileName?.text = fileName
                    tvAudioMeta.text = metaCharSeq
                    btnAudioSpeed?.text = formatSpeedLabel(playbackSpeed)
                    btnAudioSpeed?.setOnClickListener {
                        playbackSpeed = when {
                            playbackSpeed < 0.8f -> 1.0f
                            playbackSpeed < 1.3f -> 1.5f
                            playbackSpeed < 1.8f -> 2.0f
                            else -> 0.5f
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && mediaPlayer?.isPlaying == true) {
                            try {
                                mediaPlayer?.playbackParams = mediaPlayer!!.playbackParams.setSpeed(playbackSpeed)
                            } catch (_: Exception) {}
                        }
                        notifyDataSetChanged()
                    }

                    val isPlayingThis = playingMessageId == msg.messageId && mediaPlayer?.isPlaying == true
                    btnPlayAudio.setImageResource(if (isPlayingThis) R.drawable.ic_m3_pause else R.drawable.ic_m3_play)
                    ivAudioSenderAvatar?.setImageResource(if (msg.senderType == DeviceType.PC) R.drawable.ic_m3_pc else R.drawable.ic_m3_phone)
                    audioAvatarGroup?.visibility = if (isPlayingThis) View.GONE else View.VISIBLE
                    btnAudioSpeed?.visibility = if (isPlayingThis) View.VISIBLE else View.GONE

                    audioWaveformView?.setColors(0xFF38BDF8.toInt(), 0x5594A3B8, 0xFF38BDF8.toInt())
                    audioWaveformView?.onSeek = { ratio ->
                        val mp = mediaPlayer
                        if (playingMessageId == msg.messageId && mp != null) {
                            val dur = mp.duration
                            if (dur > 0) {
                                mp.seekTo((dur * ratio).toInt().coerceIn(0, dur))
                            }
                        }
                    }
                    if (isPlayingThis && mediaPlayer != null) {
                        val dur = mediaPlayer!!.duration.coerceAtLeast(1)
                        val cur = mediaPlayer!!.currentPosition
                        val ratio = (cur.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                        audioWaveformView?.setPlaybackState(true, ratio)
                        tvAudioDuration.text = "${formatDuration(cur.toLong())} / ${formatDuration(dur.toLong())}"
                    } else {
                        audioWaveformView?.setPlaybackState(false, 0f)
                        tvAudioDuration.text = formatDuration(msg.audioDurationMs)
                    }
                    btnPlayAudio.setOnClickListener { toggleAudioPlayback(msg) }
                }

                msg.contentType == MessageContentType.STICKER || msg.contentType == MessageContentType.GIF -> {
                    audioContainer.visibility = View.GONE
                    textWrapper.visibility = View.GONE
                    tvReadMore?.visibility = View.GONE
                    linkPreviewCard?.visibility = View.GONE
                    mediaContainer.visibility = View.VISIBLE
                    tvMediaMeta.text = metaCharSeq
                    loadMediaIntoImageView(msg, ivMediaMessage)
                }

                else -> {
                    mediaContainer.visibility = View.GONE
                    audioContainer.visibility = View.GONE
                    textWrapper.visibility = View.VISIBLE
                    tvMessageText.setTypeface(null, Typeface.NORMAL)
                    tvMessageText.alpha = 1.0f
                    tvMessageText.textSize = if (EmojiCatalog.isEmojiOnly(msg.text)) 32f else 15f
                    tvTextMeta.text = metaCharSeq

                    val lines = msg.text.split("\n")
                    val isLong = lines.size >= 20 || msg.text.length > 880
                    val isExpanded = expandedMessageIds.contains(msg.messageId)
                    val shownText = if (isLong && !isExpanded) {
                        if (lines.size >= 20) lines.take(19).joinToString("\n") + "\n..." else msg.text.take(820) + "..."
                    } else {
                        msg.text
                    }
                    applyInlineMetaSpacing(tvMessageText, shownText, tvTextMeta)
                    if (isLong && tvReadMore != null) {
                        tvReadMore.visibility = View.VISIBLE
                        tvReadMore.text = if (isExpanded) "⌃ Show less" else "⌄ Read more"
                        tvReadMore.setOnClickListener {
                            if (expandedMessageIds.contains(msg.messageId)) {
                                expandedMessageIds.remove(msg.messageId)
                            } else {
                                expandedMessageIds.add(msg.messageId)
                            }
                            val pos = bindingAdapterPosition
                            if (pos != RecyclerView.NO_POSITION) notifyItemChanged(pos) else notifyDataSetChanged()
                        }
                    } else {
                        tvReadMore?.visibility = View.GONE
                    }
                    bindLinkPreview(msg.text)
                }
            }

            if (msg.reactions.isNotEmpty() && !msg.isDeletedForAll) {
                val counts = LinkedHashMap<String, Int>()
                for (emoji in msg.reactions.values) {
                    counts[emoji] = (counts[emoji] ?: 0) + 1
                }
                val summary = counts.entries.joinToString("  ") { (emoji, cnt) ->
                    if (cnt > 1) "$emoji $cnt" else emoji
                }
                tvReactions.text = summary
                tvReactions.visibility = View.VISIBLE
            } else {
                tvReactions.visibility = View.GONE
            }

            val holdHandler = Handler(Looper.getMainLooper())
            val touchSlop = android.view.ViewConfiguration.get(itemView.context).scaledTouchSlop
            var downRawX = 0f
            var downRawY = 0f
            var downX = 0f
            var downY = 0f
            var longHoldFired = false
            val holdRunnable = Runnable {
                longHoldFired = true
                onMessageLongClick(msg, bubbleRoot, downRawX, downRawY)
            }

            val gd = GestureDetector(itemView.context, object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (!longHoldFired) onMessageTap(msg)
                    return false
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    onMessageDoubleTap(msg)
                    return true
                }
            })
            val touchDelegate = View.OnTouchListener { v, event ->
                gd.onTouchEvent(event)
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        downX = event.x
                        downY = event.y
                        longHoldFired = false
                        holdHandler.removeCallbacks(holdRunnable)
                        holdHandler.postDelayed(holdRunnable, 2000L)
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (kotlin.math.abs(event.x - downX) > touchSlop || kotlin.math.abs(event.y - downY) > touchSlop) {
                            holdHandler.removeCallbacks(holdRunnable)
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        holdHandler.removeCallbacks(holdRunnable)
                    }
                }
                longHoldFired && event.actionMasked == MotionEvent.ACTION_UP
            }
            bubbleRoot.setOnTouchListener(touchDelegate)
            tvMessageText.setOnTouchListener(touchDelegate)
            itemView.setOnTouchListener(touchDelegate)
            itemView.setOnLongClickListener(null)
        }

        private fun formatSpeedLabel(s: Float): String {
            return if (s == 1.0f || s == 2.0f) "${s.toInt()}x" else "${s}x"
        }

        private fun bindLinkPreview(text: String) {
            val card = linkPreviewCard ?: return
            val meta = LinkPreviewHelper.resolveLinkMeta(text)
            if (meta == null) {
                card.visibility = View.GONE
                return
            }
            card.visibility = View.VISIBLE
            tvLinkTitle?.text = meta.appTitle
            tvLinkDesc?.text = meta.description
            tvLinkHost?.text = meta.host
            tvLinkBadgeGlyph?.text = meta.glyph
            val bg = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(meta.badgeColor)
            }
            linkBadgeBg?.background = bg

            ivLinkFavicon?.visibility = View.GONE
            ivLinkFavicon?.tag = meta.url
            LinkPreviewHelper.loadRichPreviewAsync(meta.url, meta.host) { fetched ->
                if (fetched != null && ivLinkFavicon?.tag == meta.url) {
                    if (!fetched.title.isNullOrBlank()) tvLinkTitle?.text = fetched.title
                    if (!fetched.description.isNullOrBlank()) tvLinkDesc?.text = fetched.description
                    if (fetched.thumbnail != null) {
                        ivLinkFavicon.setImageBitmap(fetched.thumbnail)
                        ivLinkFavicon.visibility = View.VISIBLE
                    }
                }
            }
            card.setOnClickListener {
                try {
                    val intent = android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(meta.url)
                    )
                    it.context.startActivity(intent)
                } catch (_: Exception) {
                }
            }
        }

        private fun applyInlineMetaSpacing(textView: TextView, body: String, metaView: TextView) {
            val metaWidth = metaView.paint.measureText(metaView.text.toString())
            val padPx = (14f * textView.resources.displayMetrics.density).toInt()
            val spacerWidth = (metaWidth + padPx).toInt().coerceAtLeast(padPx)
            val ssb = SpannableStringBuilder(body)
            val start = ssb.length
            ssb.append(" ")
            ssb.setSpan(SpacerSpan(spacerWidth), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            textView.text = ssb
            androidx.core.text.util.LinkifyCompat.addLinks(textView, android.text.util.Linkify.WEB_URLS)
            textView.movementMethod = android.text.method.LinkMovementMethod.getInstance()
            textView.linksClickable = true
        }

        private fun buildMetaText(msg: ChatMessage): CharSequence {
            val timeText = timeFormat.format(Date(msg.timestamp))
            val pinPrefix = if (pinnedMessageIds.contains(msg.messageId)) "📌 " else ""
            val editedPrefix = if (msg.isEdited && !msg.isDeletedForAll) "edited • " else ""
            if (!msg.isFromMe) {
                return "$pinPrefix$editedPrefix$timeText"
            }
            val statusIcon = when (msg.status) {
                MessageStatus.PENDING -> "⏳"
                MessageStatus.SENT, MessageStatus.DELIVERED -> "✓"
                MessageStatus.READ -> "✓✓"
            }
            val full = "$pinPrefix$editedPrefix$timeText  $statusIcon"
            if (msg.status == MessageStatus.READ) {
                val ssb = SpannableStringBuilder(full)
                val start = full.lastIndexOf(statusIcon)
                if (start >= 0) {
                    ssb.setSpan(
                        ForegroundColorSpan(0xFF7DD3FC.toInt()),
                        start,
                        start + statusIcon.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                return ssb
            }
            return full
        }

        private fun loadMediaIntoImageView(msg: ChatMessage, iv: ImageView) {
            val path = msg.mediaFilePath
            if (path.isNullOrBlank()) {
                iv.setImageResource(R.drawable.ic_m3_image)
                return
            }
            val file = File(path)
            if (!file.exists()) {
                iv.setImageResource(R.drawable.ic_m3_image)
                return
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val source = ImageDecoder.createSource(file)
                    val drawable = ImageDecoder.decodeDrawable(source)
                    iv.setImageDrawable(drawable)
                    if (drawable is AnimatedImageDrawable) {
                        drawable.start()
                    }
                } else {
                    iv.setImageBitmap(BitmapFactory.decodeFile(file.absolutePath))
                }
            } catch (_: Exception) {
                iv.setImageResource(R.drawable.ic_m3_image)
            }
        }
    }

    private class SpacerSpan(private val widthPx: Int) : ReplacementSpan() {
        override fun getSize(
            paint: Paint,
            text: CharSequence?,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?
        ): Int = widthPx

        override fun draw(
            canvas: Canvas,
            text: CharSequence?,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint
        ) {
            // Invisible horizontal spacer to reserve space for the inline timestamp
        }
    }

    private fun toggleAudioPlayback(msg: ChatMessage) {
        val path = msg.audioFilePath ?: return
        val file = File(path)
        if (!file.exists()) return

        if (playingMessageId == msg.messageId && mediaPlayer?.isPlaying == true) {
            releasePlayer()
            notifyDataSetChanged()
            return
        }

        releasePlayer()
        try {
            val mp = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                prepare()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && playbackSpeed != 1.0f) {
                    try {
                        playbackParams = playbackParams.setSpeed(playbackSpeed)
                    } catch (_: Exception) {}
                }
                setOnCompletionListener {
                    releasePlayer()
                    notifyDataSetChanged()
                }
                start()
            }
            mediaPlayer = mp
            playingMessageId = msg.messageId
            notifyDataSetChanged()

            val runnable = object : Runnable {
                override fun run() {
                    if (mediaPlayer?.isPlaying == true && playingMessageId == msg.messageId) {
                        notifyDataSetChanged()
                        progressHandler.postDelayed(this, 200)
                    }
                }
            }
            progressRunnable = runnable
            progressHandler.postDelayed(runnable, 200)
        } catch (_: Exception) {
            releasePlayer()
            notifyDataSetChanged()
        }
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(1L)
        val min = totalSec / 60
        val sec = totalSec % 60
        return String.format(Locale.getDefault(), "%02d:%02d", min, sec)
    }
}
