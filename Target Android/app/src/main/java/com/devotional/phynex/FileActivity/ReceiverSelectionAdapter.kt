package com.devotional.phynex.FileActivity

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.devotional.phynex.ChatActivity.DeviceType
import com.devotional.phynex.ChatActivity.PeerDevice
import com.devotional.phynex.R

class ReceiverSelectionAdapter(
    private var peers: List<PeerDevice>,
    private val onDeviceSelected: (PeerDevice) -> Unit
) : RecyclerView.Adapter<ReceiverSelectionAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val ivPeerIcon: ImageView = view.findViewById(R.id.ivPeerIcon)
        val tvPeerName: TextView = view.findViewById(R.id.tvPeerName)
        val tvPeerIpSub: TextView = view.findViewById(R.id.tvPeerIpSub)
        val tvPeerReadyBadge: TextView = view.findViewById(R.id.tvPeerReadyBadge)
        val btnPeerSendAction: View = view.findViewById(R.id.btnPeerSendAction)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_receiver_peer, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val peer = peers[position]
        holder.tvPeerName.text = peer.deviceName.ifBlank { "Unknown Device" }

        val typeLabel = if (peer.deviceType == DeviceType.PC) "Windows PC" else "Android Phone"
        holder.tvPeerIpSub.text = typeLabel

        if (peer.deviceType == DeviceType.PC) {
            holder.ivPeerIcon.setImageResource(R.drawable.ic_m3_pc)
        } else {
            holder.ivPeerIcon.setImageResource(R.drawable.ic_m3_phone)
        }

        if (peer.receivingFiles || peer.deviceType == DeviceType.PC) {
            holder.tvPeerReadyBadge.visibility = View.VISIBLE
            holder.tvPeerReadyBadge.text = if (peer.deviceType == DeviceType.PC) "● Auto-Receive Ready" else "● Ready to Receive"
            holder.tvPeerReadyBadge.setTextColor(0xFF10B981.toInt())
        } else if (peer.isOnline) {
            holder.tvPeerReadyBadge.visibility = View.VISIBLE
            holder.tvPeerReadyBadge.text = if (peer.isWifiDirect) "● Connected (Wi-Fi Direct)" else "● Online (Local Network)"
            holder.tvPeerReadyBadge.setTextColor(0xFF38BDF8.toInt())
        } else {
            holder.tvPeerReadyBadge.visibility = View.GONE
        }

        val clickAction = View.OnClickListener {
            onDeviceSelected(peer)
        }
        holder.itemView.setOnClickListener(clickAction)
        holder.btnPeerSendAction.setOnClickListener(clickAction)
    }

    override fun getItemCount(): Int = peers.size

    fun submitList(newList: List<PeerDevice>) {
        peers = newList
        notifyDataSetChanged()
    }
}
