package com.devotional.phynex.FileActivity

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.devotional.phynex.R

class SelectedFilesPreviewAdapter(
    private val context: Context,
    private val items: List<SendableFileItem>,
    private val onItemClick: ((SendableFileItem) -> Unit)? = null
) : RecyclerView.Adapter<SelectedFilesPreviewAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val ivFileThumb: ImageView = view.findViewById(R.id.ivFileThumb)
        val tvFileName: TextView = view.findViewById(R.id.tvFileName)
        val tvFileSize: TextView = view.findViewById(R.id.tvFileSize)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_selected_file_preview, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        holder.tvFileName.text = item.displayName
        holder.tvFileSize.text = TransferSessionManager.formatSize(item.sizeBytes)

        var thumbLoaded = false
        holder.ivFileThumb.colorFilter = null
        holder.ivFileThumb.imageTintList = null

        if (item.category == SendCategory.PHOTOS) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val bmp = context.contentResolver.loadThumbnail(item.uri, Size(300, 300), null)
                    holder.ivFileThumb.scaleType = ImageView.ScaleType.CENTER_CROP
                    holder.ivFileThumb.setImageBitmap(bmp)
                    thumbLoaded = true
                } else {
                    context.contentResolver.openInputStream(item.uri)?.use { stream ->
                        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                        val bmp = BitmapFactory.decodeStream(stream, null, opts)
                        if (bmp != null) {
                            holder.ivFileThumb.scaleType = ImageView.ScaleType.CENTER_CROP
                            holder.ivFileThumb.setImageBitmap(bmp)
                            thumbLoaded = true
                        }
                    }
                }
            } catch (_: Exception) { }
        } else if (item.category == SendCategory.VIDEOS) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val bmp = context.contentResolver.loadThumbnail(item.uri, Size(300, 300), null)
                    holder.ivFileThumb.scaleType = ImageView.ScaleType.CENTER_CROP
                    holder.ivFileThumb.setImageBitmap(bmp)
                    thumbLoaded = true
                }
            } catch (_: Exception) { }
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
            val catTint = com.devotional.phynex.HistoryActivity.FileTypeHelper.getFileColor(item.displayName)
            holder.ivFileThumb.scaleType = ImageView.ScaleType.FIT_CENTER
            holder.ivFileThumb.setColorFilter(catTint)
            holder.ivFileThumb.setImageResource(iconRes)
        }

        holder.itemView.setOnClickListener {
            onItemClick?.invoke(item)
        }
    }

    override fun getItemCount(): Int = items.size
}
