package com.devotional.phynex.HistoryActivity

import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.devotional.phynex.R
import java.util.concurrent.Executors

class TransferHistoryAdapter(
    private var rows: List<HistoryRow>,
    private val onFileClick: (HistoryItem) -> Unit,
    private val onFolderClick: (String) -> Unit = {}
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        const val TYPE_DATE_HEADER = 0
        const val TYPE_FOLDER = 1
        const val TYPE_FILE = 2
        private val thumbExecutor = Executors.newFixedThreadPool(2)
        private val mainHandler = Handler(Looper.getMainLooper())
        private val thumbCache = object : LruCache<String, Bitmap>(40) {}
    }

    var isGridMode: Boolean = false

    constructor(
        historyList: List<HistoryItem>,
        onItemClick: (HistoryItem) -> Unit
    ) : this(historyList.map { HistoryRow.FileRow(it) }, onItemClick, {})

    fun submitRows(newRows: List<HistoryRow>) {
        rows = newRows
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int {
        return when (rows[position]) {
            is HistoryRow.DateHeaderRow -> TYPE_DATE_HEADER
            is HistoryRow.DeviceFolderRow -> TYPE_FOLDER
            is HistoryRow.FileRow -> TYPE_FILE
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_DATE_HEADER -> DateHeaderViewHolder(
                inflater.inflate(R.layout.item_history_date_header, parent, false)
            )
            TYPE_FOLDER -> FolderViewHolder(
                inflater.inflate(R.layout.item_device_folder, parent, false)
            )
            else -> HistoryViewHolder(
                inflater.inflate(
                    if (isGridMode) R.layout.item_history_grid else R.layout.history_item_layout,
                    parent,
                    false
                )
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is HistoryRow.DateHeaderRow -> (holder as DateHeaderViewHolder).bind(row.label)
            is HistoryRow.DeviceFolderRow -> (holder as FolderViewHolder).bind(row)
            is HistoryRow.FileRow -> (holder as HistoryViewHolder).bind(row.item)
        }
    }

    override fun getItemCount(): Int = rows.size

    class DateHeaderViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvHeader: TextView = itemView.findViewById(R.id.tvHistoryDateHeader)
        fun bind(label: String) {
            tvHeader.text = label
        }
    }

    inner class FolderViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvFolderDeviceName: TextView = itemView.findViewById(R.id.tvFolderDeviceName)
        private val tvFolderSummary: TextView = itemView.findViewById(R.id.tvFolderSummary)

        fun bind(row: HistoryRow.DeviceFolderRow) {
            tvFolderDeviceName.text = row.deviceName
            val sizeText = HistorySortHelper.formatBytes(row.totalSizeBytes)
            val fileWord = if (row.fileCount == 1) "file" else "files"
            tvFolderSummary.text = if (sizeText.isNotEmpty()) {
                "${row.fileCount} $fileWord • $sizeText"
            } else {
                "${row.fileCount} $fileWord"
            }
            itemView.setOnClickListener { onFolderClick(row.deviceName) }
        }
    }

    inner class HistoryViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val iconContainer: View? = itemView.findViewById(R.id.iconContainer)
        private val ivFileIcon: ImageView = itemView.findViewById(R.id.tvFileIcon)
        private val ivFileThumbnail: ImageView = itemView.findViewById(R.id.ivFileThumbnail)
        private val ivDirectionArrow: ImageView = itemView.findViewById(R.id.ivDirectionArrow)
        private val tvFileName: TextView = itemView.findViewById(R.id.tvFileName)
        private val tvTimestamp: TextView = itemView.findViewById(R.id.tvTimestamp)
        private val btnMore: ImageButton = itemView.findViewById(R.id.btnHistoryItemMore)

        fun bind(historyItem: HistoryItem) {
            val ctx = itemView.context
            tvFileName.text = historyItem.fileName

            val sizeLabel = HistorySortHelper.formatBytes(historyItem.fileSizeBytes)
            val directionText = if (historyItem.isSent) "Sent" else "Received"
            tvTimestamp.text = buildString {
                if (sizeLabel.isNotEmpty()) {
                    append(sizeLabel)
                    append(" • ")
                }
                append(directionText)
            }

            ivDirectionArrow.setImageResource(
                if (historyItem.isSent) R.drawable.ic_m3_arrow_up else R.drawable.ic_m3_arrow_down
            )

            val category = FileTypeHelper.getCategory(historyItem.fileName)
            val (badgeBg, iconTint) = when (category) {
                FileTypeHelper.Category.PDF -> R.drawable.bg_cat_squircle_red to 0xFFEF4444.toInt()
                FileTypeHelper.Category.VIDEO -> R.drawable.bg_cat_squircle_purple to 0xFF8B5CF6.toInt()
                FileTypeHelper.Category.AUDIO -> R.drawable.bg_cat_squircle_blue to 0xFF1A84FF.toInt()
                FileTypeHelper.Category.APK -> R.drawable.bg_cat_squircle_green to 0xFF10B981.toInt()
                FileTypeHelper.Category.DOCUMENT -> R.drawable.bg_cat_squircle_amber to 0xFFF59E0B.toInt()
                FileTypeHelper.Category.IMAGE -> R.drawable.bg_cat_squircle_blue to 0xFF1A84FF.toInt()
                FileTypeHelper.Category.ARCHIVE -> R.drawable.bg_cat_squircle_purple to 0xFF8B5CF6.toInt()
                FileTypeHelper.Category.OTHER -> R.drawable.bg_cat_squircle_slate to 0xFF64748B.toInt()
            }
            iconContainer?.setBackgroundResource(badgeBg)
            ivFileIcon.setColorFilter(iconTint)
            ivFileIcon.setImageResource(FileTypeHelper.getFileIconRes(historyItem.fileName))
            ivFileIcon.visibility = View.VISIBLE
            ivFileThumbnail.visibility = View.GONE
            ivFileThumbnail.tag = historyItem.fileName + "_" + historyItem.timestamp

            if (category == FileTypeHelper.Category.IMAGE || category == FileTypeHelper.Category.VIDEO) {
                val bindKey = ivFileThumbnail.tag as String
                val cached = thumbCache.get(bindKey)
                if (cached != null) {
                    ivFileThumbnail.setImageBitmap(cached)
                    ivFileThumbnail.visibility = View.VISIBLE
                    ivFileIcon.visibility = View.GONE
                } else {
                    thumbExecutor.execute {
                        val uri = FileTypeHelper.resolveReadableUri(ctx, historyItem) ?: return@execute
                        if (category == FileTypeHelper.Category.IMAGE) {
                            mainHandler.post {
                                if (ivFileThumbnail.tag == bindKey) {
                                    ivFileThumbnail.visibility = View.VISIBLE
                                    ivFileIcon.visibility = View.GONE
                                    ivFileThumbnail.load(uri) {
                                        crossfade(true)
                                        error(FileTypeHelper.getFileIconRes(historyItem.fileName))
                                    }
                                }
                            }
                        } else {
                            var bmp: Bitmap? = null
                            val itemPath = historyItem.filePath
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                try {
                                    bmp = ctx.contentResolver.loadThumbnail(uri, Size(320, 320), null)
                                } catch (_: Exception) {
                                }
                            }
                            if (bmp == null && !itemPath.isNullOrBlank()) {
                                val file = java.io.File(itemPath)
                                if (file.exists()) {
                                    bmp = try {
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                            ThumbnailUtils.createVideoThumbnail(file, Size(320, 320), null)
                                        } else {
                                            @Suppress("DEPRECATION")
                                            ThumbnailUtils.createVideoThumbnail(
                                                file.absolutePath,
                                                MediaStore.Images.Thumbnails.MINI_KIND
                                            )
                                        }
                                    } catch (_: Exception) {
                                        null
                                    }
                                }
                            }
                            if (bmp == null) {
                                bmp = try {
                                    val retriever = MediaMetadataRetriever()
                                    if (!itemPath.isNullOrBlank() && java.io.File(itemPath).exists()) {
                                        retriever.setDataSource(itemPath)
                                    } else {
                                        retriever.setDataSource(ctx, uri)
                                    }
                                    val frame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                        ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                        ?: retriever.frameAtTime
                                    retriever.release()
                                    frame
                                } catch (_: Exception) {
                                    null
                                }
                            }
                            if (bmp != null) {
                                thumbCache.put(bindKey, bmp)
                                mainHandler.post {
                                    if (ivFileThumbnail.tag == bindKey) {
                                        ivFileThumbnail.setImageBitmap(bmp)
                                        ivFileThumbnail.visibility = View.VISIBLE
                                        ivFileIcon.visibility = View.GONE
                                    }
                                }
                            }
                        }
                    }
                }
            }

            itemView.setOnClickListener {
                onFileClick(historyItem)
            }

            btnMore.setOnClickListener { anchor ->
                val dp = ctx.resources.displayMetrics.density
                val bg = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = 18f * dp
                    setColor(0xDC0E1525.toInt())
                    setStroke((1f * dp).toInt().coerceAtLeast(1), 0x3CFFFFFF)
                }
                val menuBox = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    background = bg
                    setPadding((6 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt())
                    elevation = 12f * dp
                }
                val popupWindow = PopupWindow(
                    menuBox,
                    (172 * dp).toInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    true
                ).apply {
                    isOutsideTouchable = true
                    setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
                    elevation = 12f * dp
                }

                fun addMenuOption(label: String, onClick: () -> Unit) {
                    val tv = TextView(ctx).apply {
                        text = label
                        textSize = 14f
                        setTextColor(0xFFF8FAFC.toInt())
                        setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
                        setOnClickListener {
                            popupWindow.dismiss()
                            onClick()
                        }
                    }
                    menuBox.addView(tv)
                }

                addMenuOption("Open file") { onFileClick(historyItem) }
                addMenuOption("Share") {
                    val uri = FileTypeHelper.resolveReadableUri(ctx, historyItem)
                    if (uri != null) {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = ctx.contentResolver.getType(uri) ?: "*/*"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData = ClipData.newRawUri(historyItem.fileName, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        ctx.startActivity(Intent.createChooser(shareIntent, "Share ${historyItem.fileName}"))
                    } else {
                        Toast.makeText(ctx, "File not available to share", Toast.LENGTH_SHORT).show()
                    }
                }
                addMenuOption("File details") {
                    val peer = historyItem.deviceName?.takeIf { it.isNotBlank() } ?: "Unknown device"
                    val action = if (historyItem.isSent) "Sent to" else "Received from"
                    val sizeStr = HistorySortHelper.formatBytes(historyItem.fileSizeBytes).ifEmpty { "Unknown size" }
                    val pathStr = historyItem.filePath?.ifBlank { "Downloads/Target" } ?: "Downloads/Target"
                    AlertDialog.Builder(ctx)
                        .setTitle(historyItem.fileName)
                        .setMessage("$action: $peer\nSize: $sizeStr\nDate: ${historyItem.timestamp}\nLocation: $pathStr")
                        .setPositiveButton("OK", null)
                        .show()
                }
                popupWindow.showAsDropDown(anchor, (-132 * dp).toInt(), (4 * dp).toInt())
            }
        }
    }
}
