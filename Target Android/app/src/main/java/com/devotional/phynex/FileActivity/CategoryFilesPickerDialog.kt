package com.devotional.phynex.FileActivity

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.devotional.phynex.HistoryActivity.FileTypeHelper
import com.devotional.phynex.R

class CategoryPickAdapter(
    private var visibleItems: List<SendableFileItem>,
    private val selectedIds: MutableSet<String>,
    private var isGridMode: Boolean,
    private val onToggle: (SendableFileItem) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val VIEW_LIST = 0
        private const val VIEW_GRID = 1
    }

    class ListViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val ivThumb: ImageView = view.findViewById(R.id.ivPickThumb)
        val tvTitle: TextView = view.findViewById(R.id.tvPickTitle)
        val tvSubtitle: TextView = view.findViewById(R.id.tvPickSubtitle)
        val cbSelected: CheckBox = view.findViewById(R.id.cbPickSelected)
    }

    class GridViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val ivThumb: ImageView = view.findViewById(R.id.ivGridThumb)
        val viewSelectedRing: View = view.findViewById(R.id.viewGridSelectedRing)
        val badgeVideoPlay: View = view.findViewById(R.id.badgeGridVideoPlay)
        val badgeCheck: View = view.findViewById(R.id.badgeGridCheck)
        val ivCheckMark: ImageView = view.findViewById(R.id.ivGridCheckMark)
    }

    fun setGridMode(grid: Boolean) {
        if (isGridMode != grid) {
            isGridMode = grid
            notifyDataSetChanged()
        }
    }

    override fun getItemViewType(position: Int): Int {
        return if (isGridMode) VIEW_GRID else VIEW_LIST
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_GRID) {
            GridViewHolder(inflater.inflate(R.layout.item_category_pick_grid, parent, false))
        } else {
            ListViewHolder(inflater.inflate(R.layout.item_category_pick_row, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = visibleItems[position]
        val ctx = holder.itemView.context
        val checked = selectedIds.contains(item.id)
        val pkg = item.appPackageName
        val cat = FileTypeHelper.getCategory(item.displayName)

        if (holder is GridViewHolder) {
            holder.viewSelectedRing.visibility = if (checked) View.VISIBLE else View.GONE
            holder.badgeCheck.setBackgroundResource(
                if (checked) R.drawable.bg_grid_check_selected else R.drawable.bg_grid_check_unselected
            )
            holder.ivCheckMark.visibility = if (checked) View.VISIBLE else View.GONE
            holder.badgeVideoPlay.visibility = if (cat == FileTypeHelper.Category.VIDEO) View.VISIBLE else View.GONE
            holder.ivThumb.colorFilter = null
            holder.ivThumb.imageTintList = null

            if (!pkg.isNullOrBlank()) {
                try {
                    holder.ivThumb.scaleType = ImageView.ScaleType.FIT_CENTER
                    holder.ivThumb.setPadding(22, 22, 22, 22)
                    holder.ivThumb.setImageDrawable(ctx.packageManager.getApplicationIcon(pkg))
                } catch (_: Exception) {
                    holder.ivThumb.setImageResource(R.drawable.ic_m3_apk)
                }
            } else if (cat == FileTypeHelper.Category.IMAGE || cat == FileTypeHelper.Category.VIDEO) {
                holder.ivThumb.setPadding(0, 0, 0, 0)
                holder.ivThumb.scaleType = ImageView.ScaleType.CENTER_CROP
                var thumbLoaded = false
                if (cat == FileTypeHelper.Category.VIDEO && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    try {
                        val bmp = ctx.contentResolver.loadThumbnail(item.uri, android.util.Size(300, 300), null)
                        holder.ivThumb.setImageBitmap(bmp)
                        thumbLoaded = true
                    } catch (_: Exception) {}
                }
                if (!thumbLoaded) {
                    holder.ivThumb.load(item.uri) {
                        crossfade(true)
                        placeholder(FileTypeHelper.getFileIconRes(item.displayName))
                        error(FileTypeHelper.getFileIconRes(item.displayName))
                    }
                }
            } else {
                holder.ivThumb.scaleType = ImageView.ScaleType.FIT_CENTER
                holder.ivThumb.setPadding(24, 24, 24, 24)
                holder.ivThumb.setColorFilter(FileTypeHelper.getCategoryColor(cat))
                holder.ivThumb.setImageResource(FileTypeHelper.getFileIconRes(item.displayName))
            }

            holder.itemView.setOnClickListener {
                onToggle(item)
                val idx = holder.bindingAdapterPosition
                if (idx != RecyclerView.NO_POSITION) {
                    notifyItemChanged(idx)
                }
            }
            return
        }

        val listHolder = holder as ListViewHolder
        listHolder.tvTitle.text = item.displayName
        listHolder.tvSubtitle.text = buildString {
            append(TransferSessionManager.formatSize(item.sizeBytes))
            if (item.albumName.isNotBlank()) {
                append(" • ")
                append(item.albumName)
            } else if (item.subtitle.isNotBlank()) {
                append(" • ")
                append(item.subtitle)
            }
        }
        listHolder.cbSelected.isChecked = checked
        listHolder.itemView.setBackgroundResource(
            if (checked) R.drawable.bg_glass_chip_selected else R.drawable.bg_glass_chip_unselected
        )
        listHolder.ivThumb.colorFilter = null
        listHolder.ivThumb.imageTintList = null

        if (!pkg.isNullOrBlank()) {
            try {
                listHolder.ivThumb.scaleType = ImageView.ScaleType.FIT_CENTER
                listHolder.ivThumb.setImageDrawable(ctx.packageManager.getApplicationIcon(pkg))
            } catch (_: Exception) {
                listHolder.ivThumb.setImageResource(R.drawable.ic_m3_apk)
            }
        } else if (cat == FileTypeHelper.Category.IMAGE || cat == FileTypeHelper.Category.VIDEO) {
            listHolder.ivThumb.scaleType = ImageView.ScaleType.CENTER_CROP
            var thumbLoaded = false
            if (cat == FileTypeHelper.Category.VIDEO && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    val bmp = ctx.contentResolver.loadThumbnail(item.uri, android.util.Size(300, 300), null)
                    listHolder.ivThumb.setImageBitmap(bmp)
                    thumbLoaded = true
                } catch (_: Exception) {}
            }
            if (!thumbLoaded) {
                listHolder.ivThumb.load(item.uri) {
                    crossfade(true)
                    placeholder(FileTypeHelper.getFileIconRes(item.displayName))
                    error(FileTypeHelper.getFileIconRes(item.displayName))
                }
            }
        } else {
            listHolder.ivThumb.scaleType = ImageView.ScaleType.FIT_CENTER
            listHolder.ivThumb.setColorFilter(FileTypeHelper.getCategoryColor(cat))
            listHolder.ivThumb.setImageResource(FileTypeHelper.getFileIconRes(item.displayName))
        }

        listHolder.itemView.setOnClickListener {
            onToggle(item)
            val idx = listHolder.bindingAdapterPosition
            if (idx != RecyclerView.NO_POSITION) {
                notifyItemChanged(idx)
            }
        }
    }

    override fun getItemCount(): Int = visibleItems.size

    fun submitList(newItems: List<SendableFileItem>) {
        visibleItems = newItems
        notifyDataSetChanged()
    }
}

object CategoryFilesPickerDialog {

    private const val ALBUM_ALL = "Recents (All)"

    fun show(
        context: Context,
        category: SendCategory,
        allItems: List<SendableFileItem>,
        alreadySelectedIds: Set<String>,
        onBrowseSystem: () -> Unit,
        onConfirm: (selectedInCategory: List<SendableFileItem>) -> Unit
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_category_picker, null)

        val tvTitle = view.findViewById<TextView>(R.id.tvPickerDialogTitle)
        val viewSpacer = view.findViewById<View>(R.id.viewPickerHeaderSpacer)
        val btnViewToggle = view.findViewById<ImageButton>(R.id.btnPickerViewToggle)
        val btnSearchToggle = view.findViewById<ImageButton>(R.id.btnPickerSearchToggle)
        val btnBrowse = view.findViewById<ImageButton>(R.id.btnPickerBrowseSystem)
        val btnAlbumSelector = view.findViewById<TextView>(R.id.btnPickerAlbumSelector)
        val tvAlbumCountHint = view.findViewById<TextView>(R.id.tvPickerAlbumCountHint)
        val etSearch = view.findViewById<EditText>(R.id.etPickerSearch)
        val tvEmpty = view.findViewById<TextView>(R.id.tvPickerEmpty)
        val rv = view.findViewById<RecyclerView>(R.id.rvCategoryPickItems)
        val btnCancel = view.findViewById<TextView>(R.id.btnPickerCancel)
        val btnDone = view.findViewById<TextView>(R.id.btnPickerAddSelected)

        tvTitle.text = "Select ${category.title}"
        if (category == SendCategory.APPS) {
            btnBrowse.visibility = View.GONE
        }

        var isGridMode = category == SendCategory.PHOTOS || category == SendCategory.VIDEOS
        var selectedAlbum: String? = null // null => All

        // Build synced gallery album buckets (Photos & Videos) like Instagram Story picker
        val isGalleryCategory = category == SendCategory.PHOTOS || category == SendCategory.VIDEOS
        val albumCounts = linkedMapOf<String, Int>()
        if (isGalleryCategory) {
            val grouped = allItems
                .filter { it.albumName.isNotBlank() }
                .groupBy { it.albumName }
                .entries
                .sortedByDescending { it.value.size }
            for ((album, itemsInAlbum) in grouped) {
                albumCounts[album] = itemsInAlbum.size
            }
            btnAlbumSelector.visibility = View.VISIBLE
            tvAlbumCountHint.visibility = View.VISIBLE
            tvTitle.visibility = View.GONE
            viewSpacer.visibility = View.VISIBLE
            btnAlbumSelector.text = "$ALBUM_ALL ▾"
            tvAlbumCountHint.text = "${allItems.size}"
        } else {
            btnAlbumSelector.visibility = View.GONE
            tvAlbumCountHint.visibility = View.GONE
            tvTitle.visibility = View.VISIBLE
            viewSpacer.visibility = View.GONE
        }

        val workingSelected = alreadySelectedIds.toMutableSet()

        fun updateDoneLabel() {
            val count = workingSelected.count { id -> allItems.any { it.id == id } }
            btnDone.text = if (count > 0) "Done ($count)" else "Done"
        }

        lateinit var adapter: CategoryPickAdapter

        fun applyFilters() {
            val q = etSearch.text?.toString()?.trim()?.lowercase().orEmpty()
            val albumFiltered = if (selectedAlbum == null) {
                allItems
            } else {
                allItems.filter { it.albumName == selectedAlbum }
            }
            val finalItems = if (q.isEmpty()) {
                albumFiltered
            } else {
                albumFiltered.filter {
                    it.displayName.lowercase().contains(q) ||
                        it.albumName.lowercase().contains(q) ||
                        it.subtitle.lowercase().contains(q)
                }
            }
            adapter.submitList(finalItems)
            tvEmpty.visibility = if (finalItems.isEmpty()) View.VISIBLE else View.GONE
            rv.visibility = if (finalItems.isEmpty()) View.GONE else View.VISIBLE
            if (isGalleryCategory) {
                val label = selectedAlbum ?: ALBUM_ALL
                btnAlbumSelector.text = "$label ▾"
                tvAlbumCountHint.text = "${albumFiltered.size} items"
            }
        }

        fun syncLayoutManagerAndToggleIcon() {
            rv.layoutManager = if (isGridMode) {
                GridLayoutManager(context, 3)
            } else {
                LinearLayoutManager(context)
            }
            adapter.setGridMode(isGridMode)
            // Recreate recycled views cleanly for Grid <-> List swap
            rv.adapter = adapter
            btnViewToggle.setImageResource(
                if (isGridMode) R.drawable.ic_m3_list else R.drawable.ic_m3_grid
            )
            btnViewToggle.contentDescription = if (isGridMode) "Switch to List view" else "Switch to Grid view"
        }

        adapter = CategoryPickAdapter(allItems, workingSelected, isGridMode) { toggled ->
            if (workingSelected.contains(toggled.id)) {
                workingSelected.remove(toggled.id)
            } else {
                workingSelected.add(toggled.id)
            }
            updateDoneLabel()
        }
        syncLayoutManagerAndToggleIcon()
        updateDoneLabel()
        applyFilters()

        btnSearchToggle.setOnClickListener {
            val opening = etSearch.visibility != View.VISIBLE
            etSearch.visibility = if (opening) View.VISIBLE else View.GONE
            if (opening) {
                etSearch.requestFocus()
            } else {
                etSearch.setText("")
                applyFilters()
            }
        }

        btnViewToggle.setOnClickListener {
            isGridMode = !isGridMode
            syncLayoutManagerAndToggleIcon()
        }

        btnAlbumSelector.setOnClickListener {
            val albumKeys = mutableListOf<String?>(null)
            val labels = mutableListOf("$ALBUM_ALL  (${allItems.size})")
            for ((album, cnt) in albumCounts) {
                albumKeys.add(album)
                labels.add("$album  ($cnt)")
            }

            val dp = context.resources.displayMetrics.density
            val textPrimary = ContextCompat.getColor(context, R.color.screen_text)
            val accentColor = ContextCompat.getColor(context, R.color.glass_accent)
            val popupContainer = android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_glass_dialog_surface)
                val p = (16 * dp).toInt()
                setPadding(p, p, p, p)
            }
            val headerTxt = TextView(context).apply {
                text = "Select Album"
                textSize = 16f
                setTextColor(textPrimary)
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding((4 * dp).toInt(), 0, 0, (10 * dp).toInt())
            }
            popupContainer.addView(headerTxt)

            val scroll = android.widget.ScrollView(context)
            val listCol = android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.VERTICAL
            }
            scroll.addView(listCol)
            popupContainer.addView(scroll, android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (300 * dp).toInt()
            ))

            val albumPopup = Dialog(context).apply {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
                setContentView(popupContainer)
                setCanceledOnTouchOutside(true)
            }

            labels.forEachIndexed { idx, label ->
                val isCurrent = albumKeys[idx] == selectedAlbum
                val rowBtn = TextView(context).apply {
                    text = label
                    textSize = 14f
                    setTextColor(if (isCurrent) accentColor else textPrimary)
                    if (isCurrent) setTypeface(null, android.graphics.Typeface.BOLD)
                    setBackgroundResource(if (isCurrent) R.drawable.bg_glass_chip_selected else R.drawable.bg_drawer_button_glass)
                    val hPad = (14 * dp).toInt()
                    val vPad = (11 * dp).toInt()
                    setPadding(hPad, vPad, hPad, vPad)
                    val lp = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    lp.bottomMargin = (6 * dp).toInt()
                    layoutParams = lp
                    setOnClickListener {
                        selectedAlbum = albumKeys[idx]
                        applyFilters()
                        albumPopup.dismiss()
                    }
                }
                listCol.addView(rowBtn)
            }

            albumPopup.window?.let { pWin ->
                pWin.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                pWin.setDimAmount(0.35f)
                pWin.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    try {
                        pWin.setBackgroundBlurRadius(30)
                    } catch (_: Exception) {
                    }
                }
                val dm = context.resources.displayMetrics
                val pW = (dm.widthPixels - (56 * dp).toInt()).coerceAtMost((360 * dp).toInt())
                pWin.setLayout(pW, ViewGroup.LayoutParams.WRAP_CONTENT)
                pWin.setGravity(Gravity.CENTER)
            }
            albumPopup.show()
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                applyFilters()
            }
        })

        val act = context as? android.app.Activity
        val confirmBtnView = act?.findViewById<View>(R.id.btnSendFile)
        val topHeaderView = act?.findViewById<View>(R.id.senderTopHeaderContainer)
        val bottomBarView = act?.findViewById<View>(R.id.bottomSendBar)

        confirmBtnView?.isEnabled = false
        confirmBtnView?.alpha = 0.42f

        val dialog = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(view)
            setCanceledOnTouchOutside(true)
            setOnDismissListener {
                confirmBtnView?.isEnabled = true
                confirmBtnView?.alpha = 1.0f
            }
        }

        dialog.window?.let { win ->
            val dp = context.resources.displayMetrics.density
            val dm = context.resources.displayMetrics
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            win.setDimAmount(0.28f)
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)

            val visibleFrame = android.graphics.Rect()
            act?.window?.decorView?.getWindowVisibleDisplayFrame(visibleFrame)
            val statusTop = visibleFrame.top

            val headerLoc = IntArray(2)
            val bottomLoc = IntArray(2)
            val headerBottomScreen = if (topHeaderView != null && topHeaderView.height > 0) {
                topHeaderView.getLocationOnScreen(headerLoc)
                headerLoc[1] + topHeaderView.height
            } else {
                statusTop + (60 * dp).toInt()
            }
            val bottomBarTopScreen = if (bottomBarView != null && bottomBarView.height > 0) {
                bottomBarView.getLocationOnScreen(bottomLoc)
                bottomLoc[1]
            } else {
                dm.heightPixels - (84 * dp).toInt()
            }

            val topOffset = (headerBottomScreen - statusTop + (6 * dp).toInt()).coerceAtLeast((54 * dp).toInt())
            val availableH = (bottomBarTopScreen - headerBottomScreen - (12 * dp).toInt()).coerceAtLeast((260 * dp).toInt())
            val boxW = dm.widthPixels - (20 * dp).toInt()

            win.setLayout(boxW, availableH)
            win.setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            val lp = win.attributes
            lp.y = topOffset
            win.attributes = lp
        }

        btnBrowse.setOnClickListener {
            dialog.dismiss()
            onBrowseSystem()
        }
        btnCancel.setOnClickListener { dialog.dismiss() }
        btnDone.setOnClickListener {
            dialog.dismiss()
            val selectedItems = allItems.filter { workingSelected.contains(it.id) }
            onConfirm(selectedItems)
        }

        dialog.show()
    }
}
