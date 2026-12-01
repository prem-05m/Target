package com.devotional.phynex

import android.net.wifi.p2p.WifiP2pDevice
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.devotional.phynex.ChatActivity.DeviceType
import com.devotional.phynex.ChatActivity.PeerDevice

sealed class HomeNearbyEntry {
    data class WifiDirectEntry(val device: WifiP2pDevice) : HomeNearbyEntry()
    data class LanEntry(val peer: PeerDevice) : HomeNearbyEntry()
}

class HomeNearbyDevicesAdapter(
    private var items: List<HomeNearbyEntry>,
    private val onItemClick: (HomeNearbyEntry) -> Unit
) : RecyclerView.Adapter<HomeNearbyDevicesAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val ivIcon: ImageView = view.findViewById(R.id.ivNearbyDeviceIcon)
        val tvName: TextView = view.findViewById(R.id.tvNearbyDeviceName)
        val tvStatus: TextView = view.findViewById(R.id.tvNearbyDeviceStatus)
        val tvAction: TextView = view.findViewById(R.id.tvNearbyActionChip)
        val ivChevron: ImageView = view.findViewById(R.id.ivNearbyChevron)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_home_nearby_device, parent, false)
        return ViewHolder(v)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val entry = items[position]

        when (entry) {
            is HomeNearbyEntry.WifiDirectEntry -> {
                val dev = entry.device
                holder.ivIcon.setImageResource(R.drawable.ic_m3_phone)
                holder.tvName.text = dev.deviceName?.ifBlank { dev.deviceAddress } ?: "Nearby Phone"
                when (dev.status) {
                    WifiP2pDevice.CONNECTED -> {
                        holder.tvStatus.text = "Wi-Fi Direct • Connected"
                        holder.tvAction.text = "Connected ✓"
                        holder.tvAction.visibility = View.VISIBLE
                        holder.ivChevron.visibility = View.GONE
                    }
                    WifiP2pDevice.INVITED -> {
                        holder.tvStatus.text = "Invitation sent..."
                        holder.tvAction.text = "Invited"
                        holder.tvAction.visibility = View.VISIBLE
                        holder.ivChevron.visibility = View.GONE
                    }
                    WifiP2pDevice.FAILED -> {
                        holder.tvStatus.text = "Connection failed • Tap to retry"
                        holder.tvAction.visibility = View.GONE
                        holder.ivChevron.visibility = View.VISIBLE
                    }
                    else -> {
                        holder.tvStatus.text = "Tap to connect"
                        holder.tvAction.visibility = View.GONE
                        holder.ivChevron.visibility = View.VISIBLE
                    }
                }
            }

            is HomeNearbyEntry.LanEntry -> {
                val p = entry.peer
                holder.ivIcon.setImageResource(
                    if (p.deviceType == DeviceType.PC) R.drawable.ic_m3_pc else R.drawable.ic_m3_phone
                )
                holder.tvName.text = p.deviceName
                holder.tvStatus.text = "Nearby Phone • Tap to connect"
                holder.tvAction.visibility = View.GONE
                holder.ivChevron.visibility = View.VISIBLE
            }
        }

        holder.itemView.setOnClickListener {
            onItemClick(entry)
        }
    }

    override fun getItemCount(): Int = items.size

    fun submitList(newList: List<HomeNearbyEntry>) {
        items = newList
        notifyDataSetChanged()
    }
}
