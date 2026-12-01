package com.devotional.phynex.ChatActivity

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import com.devotional.phynex.R

data class BundledMediaItem(
    val assetPath: String,
    val isGif: Boolean
)

class MediaAssetAdapter(
    private val context: Context,
    private var items: List<BundledMediaItem>,
    private val onClick: (BundledMediaItem) -> Unit
) : RecyclerView.Adapter<MediaAssetAdapter.ViewHolder>() {

    fun submitItems(newItems: List<BundledMediaItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_media_grid, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivThumb: ImageView = itemView.findViewById(R.id.ivMediaThumb)

        fun bind(item: BundledMediaItem) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val src = ImageDecoder.createSource(context.assets, item.assetPath)
                    val drawable = ImageDecoder.decodeDrawable(src)
                    ivThumb.setImageDrawable(drawable)
                    if (drawable is AnimatedImageDrawable) {
                        drawable.start()
                    }
                } else {
                    context.assets.open(item.assetPath).use { stream ->
                        ivThumb.setImageBitmap(BitmapFactory.decodeStream(stream))
                    }
                }
            } catch (_: Exception) {
                ivThumb.setImageResource(R.drawable.ic_m3_image)
            }
            itemView.setOnClickListener { onClick(item) }
        }
    }
}

