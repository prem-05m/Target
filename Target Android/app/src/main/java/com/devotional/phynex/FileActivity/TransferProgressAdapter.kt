package com.devotional.phynex.FileActivity

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.devotional.phynex.HistoryActivity.FileTypeHelper
import com.devotional.phynex.R

class TransferProgressAdapter(
    private var items: List<TransferItemState>
) : RecyclerView.Adapter<TransferProgressAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val ivThumb: ImageView = view.findViewById(R.id.ivTransferFileThumb)
        val tvName: TextView = view.findViewById(R.id.tvTransferFileName)
        val tvSubtitle: TextView = view.findViewById(R.id.tvTransferFileSubtitle)
        val pbItem: ProgressBar = view.findViewById(R.id.pbTransferFileItem)
        val tvBadge: TextView = view.findViewById(R.id.tvTransferItemBadge)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_transfer_file_row, parent, false)
        return ViewHolder(v)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        holder.tvName.text = item.fileName

        val fallbackIcon = if (item.iconRes != 0) item.iconRes else FileTypeHelper.getFileIconRes(item.fileName)
        val cat = FileTypeHelper.getCategory(item.fileName)
        if (item.thumbnailUri != null && (cat == FileTypeHelper.Category.IMAGE || cat == FileTypeHelper.Category.VIDEO)) {
            holder.ivThumb.setPadding(0, 0, 0, 0)
            holder.ivThumb.load(item.thumbnailUri) {
                crossfade(true)
                placeholder(fallbackIcon)
                error(fallbackIcon)
            }
        } else {
            val pad = (8 * holder.itemView.resources.displayMetrics.density).toInt()
            holder.ivThumb.setPadding(pad, pad, pad, pad)
            holder.ivThumb.setImageResource(fallbackIcon)
        }

        val sizeStr = TransferSessionManager.formatSize(item.totalBytes)
        when (item.status) {
            TransferItemStatus.DONE -> {
                holder.tvSubtitle.text = sizeStr
                holder.pbItem.visibility = View.GONE
                holder.tvBadge.text = "✓"
                holder.tvBadge.setTextColor(Color.WHITE)
                holder.tvBadge.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFF10B981.toInt())
                }
            }
            TransferItemStatus.ACTIVE -> {
                holder.tvSubtitle.text = "$sizeStr (${item.percent}%)"
                holder.pbItem.visibility = View.VISIBLE
                holder.pbItem.progress = item.percent
                holder.tvBadge.text = "◉"
                holder.tvBadge.setTextColor(0xFF2563EB.toInt())
                holder.tvBadge.background = null
            }
            TransferItemStatus.QUEUED -> {
                holder.tvSubtitle.text = "$sizeStr (Queued)"
                holder.pbItem.visibility = View.GONE
                holder.tvBadge.text = "◎"
                holder.tvBadge.setTextColor(0xFF64748B.toInt())
                holder.tvBadge.background = null
            }
            TransferItemStatus.FAILED -> {
                holder.tvSubtitle.text = "$sizeStr (Failed)"
                holder.pbItem.visibility = View.GONE
                holder.tvBadge.text = "!"
                holder.tvBadge.setTextColor(0xFFEF4444.toInt())
                holder.tvBadge.background = null
            }
            TransferItemStatus.CANCELLED -> {
                holder.tvSubtitle.text = "$sizeStr (Cancelled)"
                holder.pbItem.visibility = View.GONE
                holder.tvBadge.text = "✕"
                holder.tvBadge.setTextColor(0xFF94A3B8.toInt())
                holder.tvBadge.background = null
            }
        }
    }

    override fun getItemCount(): Int = items.size

    fun submitList(newItems: List<TransferItemState>) {
        items = newItems
        notifyDataSetChanged()
    }
}

