package com.devotional.phynex.FileActivity

import android.os.Build
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.devotional.phynex.HistoryActivity.FileTypeHelper
import com.devotional.phynex.R

class SelectedFilesAdapter(
    private var items: List<SendableFileItem>,
    private val onRemoveClick: (SendableFileItem) -> Unit,
    private val onItemClick: ((SendableFileItem) -> Unit)? = null,
    private var displayMode: Int = MODE_CHIP,
    private val onMarkChanged: ((Int) -> Unit)? = null
) : RecyclerView.Adapter<SelectedFilesAdapter.ViewHolder>() {

    companion object {
        const val MODE_CHIP = 0
        const val MODE_GRID = 1
        const val MODE_LIST = 2
    }

    private val markedIds = LinkedHashSet<String>()

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val ivThumb: ImageView = view.findViewById(R.id.ivSelectedThumb)
        val tvName: TextView = view.findViewById(R.id.tvSelectedChipName)
        val tvSize: TextView? = view.findViewById(R.id.tvSelectedChipSize)
        val btnRemove: View = view.findViewById(R.id.btnRemoveSelectedFile)
        val cardThumb: View? = view.findViewById(R.id.cardSelectedThumb)
    }

    fun setDisplayMode(mode: Int) {
        if (displayMode != mode) {
            displayMode = mode
            notifyDataSetChanged()
        }
    }

    fun getMarkedIds(): Set<String> = markedIds.toSet()

    fun isAllMarked(): Boolean = items.isNotEmpty() && markedIds.size == items.size

    fun toggleSelectAll() {
        if (isAllMarked()) {
            markedIds.clear()
        } else {
            markedIds.clear()
            items.forEach { markedIds.add(it.id) }
        }
        onMarkChanged?.invoke(markedIds.size)
        notifyDataSetChanged()
    }

    fun clearMarks() {
        markedIds.clear()
        onMarkChanged?.invoke(0)
        notifyDataSetChanged()
    }

    private fun toggleItemMark(id: String) {
        if (!markedIds.add(id)) {
            markedIds.remove(id)
        }
        onMarkChanged?.invoke(markedIds.size)
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int = displayMode

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val layoutRes = when (viewType) {
            MODE_GRID -> R.layout.item_selected_file_grid
            MODE_LIST -> R.layout.item_selected_file_list
            else -> R.layout.item_selected_file_chip
        }
        val v = LayoutInflater.from(parent.context).inflate(layoutRes, parent, false)
        return ViewHolder(v)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val ctx = holder.itemView.context
        holder.tvName.text = item.displayName
        holder.tvSize?.text = TransferSessionManager.formatSize(item.sizeBytes)

        val pkg = item.appPackageName
        val cat = FileTypeHelper.getCategory(item.displayName)
        var thumbLoaded = false

        holder.ivThumb.colorFilter = null
        holder.ivThumb.imageTintList = null

        if (!pkg.isNullOrBlank()) {
            try {
                val drawable = ctx.packageManager.getApplicationIcon(pkg)
                holder.ivThumb.scaleType = ImageView.ScaleType.FIT_CENTER
                holder.ivThumb.setImageDrawable(drawable)
                thumbLoaded = true
            } catch (_: Exception) {
                holder.ivThumb.setImageResource(R.drawable.ic_m3_apk)
            }
        } else if (cat == FileTypeHelper.Category.IMAGE || cat == FileTypeHelper.Category.VIDEO) {
            holder.ivThumb.scaleType = ImageView.ScaleType.CENTER_CROP
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    val bmp = ctx.contentResolver.loadThumbnail(item.uri, Size(300, 300), null)
                    holder.ivThumb.setImageBitmap(bmp)
                    thumbLoaded = true
                } catch (_: Exception) {
                }
            }
            if (!thumbLoaded) {
                holder.ivThumb.load(item.uri) {
                    crossfade(true)
                    placeholder(FileTypeHelper.getFileIconRes(item.displayName))
                    error(FileTypeHelper.getFileIconRes(item.displayName))
                }
                thumbLoaded = true
            }
        }

        if (!thumbLoaded) {
            val iconRes = when (item.category) {
                SendCategory.PHOTOS -> R.drawable.ic_m3_image
                SendCategory.VIDEOS -> R.drawable.ic_m3_video
                SendCategory.MUSIC -> R.drawable.ic_m3_audio
                SendCategory.DOCUMENTS -> R.drawable.ic_m3_doc
                SendCategory.APPS -> R.drawable.ic_m3_apk
                SendCategory.OTHERS -> R.drawable.ic_m3_folder_open
            }
            val catTint = FileTypeHelper.getFileColor(item.displayName)
            holder.ivThumb.scaleType = ImageView.ScaleType.FIT_CENTER
            holder.ivThumb.setColorFilter(catTint)
            holder.ivThumb.setImageResource(iconRes)
        }

        val isMarked = markedIds.contains(item.id)
        if (holder.btnRemove is ImageView) {
            if (isMarked) {
                holder.btnRemove.setBackgroundResource(R.drawable.bg_grid_check_selected)
                holder.btnRemove.setImageResource(R.drawable.ic_m3_check)
                holder.btnRemove.setColorFilter(android.graphics.Color.WHITE)
            } else {
                holder.btnRemove.setBackgroundResource(R.drawable.bg_grid_check_selected)
                holder.btnRemove.setImageResource(R.drawable.ic_m3_check)
                holder.btnRemove.setColorFilter(android.graphics.Color.WHITE)
            }
        }

        val targetView = holder.cardThumb ?: holder.ivThumb
        targetView.setOnClickListener {
            if (displayMode != MODE_CHIP && markedIds.isNotEmpty()) {
                toggleItemMark(item.id)
            } else {
                onItemClick?.invoke(item)
            }
        }
        targetView.setOnLongClickListener {
            if (displayMode != MODE_CHIP) {
                toggleItemMark(item.id)
                true
            } else {
                false
            }
        }

        holder.btnRemove.setOnClickListener {
            markedIds.remove(item.id)
            onRemoveClick(item)
        }
    }

    override fun getItemCount(): Int = items.size

    fun submitList(newItems: List<SendableFileItem>) {
        items = newItems
        val validIds = newItems.map { it.id }.toSet()
        markedIds.retainAll(validIds)
        onMarkChanged?.invoke(markedIds.size)
        notifyDataSetChanged()
    }
}
