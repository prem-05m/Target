package com.devotional.phynex.ChatActivity

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.devotional.phynex.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ChatDevicesAdapter(
    private var items: List<PeerDevice>,
    private val onClick: (PeerDevice) -> Unit
) : RecyclerView.Adapter<ChatDevicesAdapter.ViewHolder>() {

    private val timeFmt = SimpleDateFormat("hh:mm a", Locale.getDefault())

    fun submitList(newItems: List<PeerDevice>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_chat_device, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivDeviceType: ImageView = itemView.findViewById(R.id.ivDeviceType)
        private val viewOnlineDot: View = itemView.findViewById(R.id.viewOnlineDot)
        private val tvDeviceName: TextView = itemView.findViewById(R.id.tvDeviceName)
        private val tvLastMessage: TextView = itemView.findViewById(R.id.tvLastMessage)
        private val tvLastMsgTime: TextView = itemView.findViewById(R.id.tvLastMsgTime)
        private val tvUnreadBadge: TextView = itemView.findViewById(R.id.tvUnreadBadge)

        fun bind(peer: PeerDevice) {
            val ctx = itemView.context
            tvDeviceName.text = peer.deviceName

            when (peer.deviceType) {
                DeviceType.PC -> ivDeviceType.setImageResource(R.drawable.ic_m3_pc)
                else -> ivDeviceType.setImageResource(R.drawable.ic_m3_phone)
            }

            // Show online state purely via green dot on avatar
            viewOnlineDot.visibility = if (peer.isOnline) View.VISIBLE else View.GONE

            val lastMsg = ChatRepository.getLastMessage(ctx, peer.deviceId)
            tvLastMessage.text = when {
                lastMsg == null -> "Tap to message"
                lastMsg.isDeletedForAll -> "🚫 This message was deleted"
                lastMsg.contentType == MessageContentType.AUDIO -> "🎤 Voice message"
                lastMsg.contentType == MessageContentType.STICKER -> "✨ Sticker"
                lastMsg.contentType == MessageContentType.GIF -> "🎞️ GIF"
                else -> lastMsg.text
            }

            if (lastMsg != null) {
                tvLastMsgTime.text = timeFmt.format(Date(lastMsg.timestamp))
            } else {
                tvLastMsgTime.text = ""
            }

            val unread = ChatRepository.getUnreadCount(peer.deviceId)
            if (unread > 0) {
                tvUnreadBadge.visibility = View.VISIBLE
                tvUnreadBadge.text = if (unread > 99) "99+" else unread.toString()
            } else {
                tvUnreadBadge.visibility = View.GONE
            }

            itemView.setOnClickListener { onClick(peer) }
        }
    }
}
