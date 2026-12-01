package com.devotional.phynex.FileActivity

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.Dialog
import android.content.ContentUris
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.Cursor
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.InputType
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.transition.Slide
import androidx.transition.TransitionManager
import coil.load
import com.devotional.phynex.ChatActivity.ChatNetworkManager
import com.devotional.phynex.ChatActivity.ChatRepository
import com.devotional.phynex.ChatActivity.DeviceType
import com.devotional.phynex.ChatActivity.PeerDevice
import com.devotional.phynex.engine.ConnectionManager
import com.devotional.phynex.HistoryActivity.FileTypeHelper
import com.devotional.phynex.HistoryActivity.HistoryItem
import com.devotional.phynex.InsetsHelper
import com.devotional.phynex.PermissionHelper
import com.devotional.phynex.R
import com.devotional.phynex.ThemeLogoHelper
import com.devotional.phynex.TransferNotificationHelper
import com.devotional.phynex.views.FloatingParticlesView
import com.google.android.material.button.MaterialButton
import com.google.gson.Gson
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FileSenderActivity : AppCompatActivity(), IpAddressCallback {

    private var port = 8778
    private val SOCKET_TIMEOUT = 5000
    private val controlPort = PeerTransferHelper.CONTROL_PORT

    private lateinit var tvSenderHeaderTitle: TextView
    private lateinit var tvPhotosCount: TextView
    private lateinit var tvVideosCount: TextView
    private lateinit var tvMusicCount: TextView
    private lateinit var tvDocumentsCount: TextView
    private lateinit var tvAppsCount: TextView
    private lateinit var tvOthersCount: TextView
    private lateinit var tvSelectedHeader: TextView
    private lateinit var tvSelectedTotalSize: TextView
    private lateinit var tvSelectedEmptyHint: TextView
    private lateinit var rvSelectedFiles: RecyclerView
    private lateinit var btnSendFile: TextView

    private lateinit var selectedFilesAdapter: SelectedFilesAdapter
    private lateinit var expandedFilesAdapter: SelectedFilesAdapter
    private lateinit var layoutPickerMode: View
    private lateinit var layoutExpandedMode: View
    private lateinit var rvExpandedSelectedFiles: RecyclerView
    private lateinit var tvExpandedSelectedHeader: TextView
    private lateinit var tvExpandedSelectedSize: TextView
    private lateinit var btnExpandedSelectAll: ImageButton
    private lateinit var btnExpandedRemove: ImageButton
    private lateinit var btnExpandedViewToggle: ImageButton
    private lateinit var btnExpandedSendNow: TextView
    private var isExpandedMode = false
    private var isExpandedGridMode = true
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var swipeTriggeredInGesture = false
    private val selectedFilesMap = linkedMapOf<String, SendableFileItem>()

    companion object {
        val persistentSelectedFiles = linkedMapOf<String, SendableFileItem>()
        fun clearPersistentSelection() {
            persistentSelectedFiles.clear()
        }
    }

    private var activeDocumentPickCategory: SendCategory = SendCategory.OTHERS
    private var pendingMediaPermissionCategory: SendCategory? = null

    private lateinit var multiFilePickerLauncher: ActivityResultLauncher<Intent>
    private lateinit var mediaPermissionLauncher: ActivityResultLauncher<String>

    private var manager: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null

    @Volatile
    private var sessionClientIp: String? = null

    @Volatile
    private var sessionPeerDeviceName: String? = null

    @Volatile
    private var sessionPeerDeviceId: String? = null

    @Volatile
    private var isControlServerRunning = false
    private var controlServerSocket: ServerSocket? = null
    private var preferPcMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_file_sender)
        supportActionBar?.hide()

        val isDark = ThemeLogoHelper.isDarkModeEnabled(this)
        InsetsHelper.enableEdgeToEdge(this, lightStatusBar = !isDark)
        InsetsHelper.applySystemBarsPadding(
            view = findViewById(R.id.senderTopHeaderContainer),
            applyTop = true,
            applyBottom = false
        )
        InsetsHelper.applySystemBarsPadding(
            view = findViewById(R.id.bottomSendBar),
            applyTop = false,
            applyBottom = true
        )
        InsetsHelper.applySystemBarsPadding(
            view = findViewById(R.id.bottomExpandedSendBar),
            applyTop = false,
            applyBottom = true
        )

        preferPcMode = intent.getBooleanExtra("extra_prefer_pc", false)
        ChatNetworkManager.start(this)
        requestMissingP2pPermissions()

        tvSenderHeaderTitle = findViewById(R.id.tvSenderHeaderTitle)
        tvSenderHeaderTitle.text = if (preferPcMode) "Send to PC" else "Send Files"

        tvPhotosCount = findViewById(R.id.tvPhotosCount)
        tvVideosCount = findViewById(R.id.tvVideosCount)
        tvMusicCount = findViewById(R.id.tvMusicCount)
        tvDocumentsCount = findViewById(R.id.tvDocumentsCount)
        tvAppsCount = findViewById(R.id.tvAppsCount)
        tvOthersCount = findViewById(R.id.tvOthersCount)
        tvSelectedHeader = findViewById(R.id.tvSelectedHeader)
        tvSelectedTotalSize = findViewById(R.id.tvSelectedTotalSize)
        tvSelectedEmptyHint = findViewById(R.id.tvSelectedEmptyHint)
        rvSelectedFiles = findViewById(R.id.rvSelectedFiles)
        btnSendFile = findViewById(R.id.btnSendFile)
        layoutPickerMode = findViewById(R.id.layoutSenderPickerMode)
        layoutExpandedMode = findViewById(R.id.layoutSenderExpandedMode)
        rvExpandedSelectedFiles = findViewById(R.id.rvExpandedSelectedFiles)
        tvExpandedSelectedHeader = findViewById(R.id.tvExpandedSelectedHeader)
        tvExpandedSelectedSize = findViewById(R.id.tvExpandedSelectedSize)
        btnExpandedSelectAll = findViewById(R.id.btnExpandedSelectAll)
        btnExpandedRemove = findViewById(R.id.btnExpandedRemove)
        btnExpandedViewToggle = findViewById(R.id.btnExpandedViewToggle)
        btnExpandedSendNow = findViewById(R.id.btnExpandedSendNow)

        findViewById<FloatingParticlesView>(R.id.senderParticles)
            ?.configure(FloatingParticlesView.MotionMode.UP, showWatermark = false)

        findViewById<ImageButton>(R.id.btnSenderBack).setOnClickListener {
            if (isExpandedMode) {
                setExpandedMode(false)
            } else {
                finish()
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isExpandedMode) {
                    setExpandedMode(false)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        rvSelectedFiles.layoutManager = GridLayoutManager(this, 3)
        selectedFilesAdapter = SelectedFilesAdapter(
            items = emptyList(),
            onRemoveClick = { removed ->
                selectedFilesMap.remove(removed.id)
                updateSelectedTrayUi()
            },
            onItemClick = { item ->
                showFullscreenMedia(item)
            },
            displayMode = SelectedFilesAdapter.MODE_CHIP
        )
        rvSelectedFiles.adapter = selectedFilesAdapter

        expandedFilesAdapter = SelectedFilesAdapter(
            items = emptyList(),
            onRemoveClick = { removed ->
                selectedFilesMap.remove(removed.id)
                updateSelectedTrayUi()
                if (selectedFilesMap.isEmpty() && isExpandedMode) {
                    setExpandedMode(false)
                }
            },
            onItemClick = { item ->
                showFullscreenMedia(item)
            },
            displayMode = SelectedFilesAdapter.MODE_GRID,
            onMarkChanged = { markedCount ->
                val allMarked = markedCount > 0 && expandedFilesAdapter.isAllMarked()
                if (allMarked) {
                    btnExpandedSelectAll.setBackgroundResource(R.drawable.bg_grid_check_selected)
                    btnExpandedSelectAll.setImageDrawable(null)
                } else {
                    btnExpandedSelectAll.setBackgroundResource(0)
                    btnExpandedSelectAll.setImageResource(R.drawable.ic_m3_circle_outline)
                    btnExpandedSelectAll.setColorFilter(ContextCompat.getColor(this, R.color.screen_text))
                }
            }
        )
        syncExpandedLayoutManager()

        btnExpandedSelectAll.setOnClickListener {
            expandedFilesAdapter.toggleSelectAll()
        }

        btnExpandedRemove.setOnClickListener {
            val marked = expandedFilesAdapter.getMarkedIds()
            if (marked.isNotEmpty()) {
                marked.forEach { selectedFilesMap.remove(it) }
                expandedFilesAdapter.clearMarks()
            } else if (selectedFilesMap.isNotEmpty()) {
                selectedFilesMap.clear()
            }
            updateSelectedTrayUi()
            if (selectedFilesMap.isEmpty() && isExpandedMode) {
                setExpandedMode(false)
            }
        }

        btnExpandedViewToggle.setOnClickListener {
            isExpandedGridMode = !isExpandedGridMode
            syncExpandedLayoutManager()
        }

        findViewById<View>(R.id.btnCollapseExpanded).setOnClickListener {
            setExpandedMode(false)
        }
        findViewById<View>(R.id.btnQuickImg).setOnClickListener { onCategoryClicked(SendCategory.PHOTOS) }
        findViewById<View>(R.id.btnQuickVideo).setOnClickListener { onCategoryClicked(SendCategory.VIDEOS) }
        findViewById<View>(R.id.btnQuickFiles).setOnClickListener { onCategoryClicked(SendCategory.DOCUMENTS) }
        findViewById<View>(R.id.btnQuickPlus).setOnClickListener { launchSystemMultiPicker(SendCategory.OTHERS) }

        setupSwipeUpExpandGestures()

        manager = getSystemService(WIFI_P2P_SERVICE) as WifiP2pManager
        channel = manager?.initialize(this, mainLooper, null)

        multiFilePickerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK && result.data != null) {
                val uris = mutableListOf<Uri>()
                val clip = result.data?.clipData
                if (clip != null && clip.itemCount > 0) {
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i)?.uri?.let { uris.add(it) }
                    }
                } else {
                    result.data?.data?.let { uris.add(it) }
                }
                addPickedUris(uris, activeDocumentPickCategory)
            }
        }

        mediaPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val cat = pendingMediaPermissionCategory
            pendingMediaPermissionCategory = null
            loadCategoryCountsAsync()
            if (cat != null) {
                if (granted) {
                    openInAppCategoryPicker(cat)
                } else {
                    launchSystemMultiPicker(cat)
                }
            }
        }

        bindCategoryZoom(R.id.cardCatPhotos, R.id.iconCatPhotos) { onCategoryClicked(SendCategory.PHOTOS) }
        bindCategoryZoom(R.id.cardCatVideos, R.id.iconCatVideos) { onCategoryClicked(SendCategory.VIDEOS) }
        bindCategoryZoom(R.id.cardCatMusic, R.id.iconCatMusic) { onCategoryClicked(SendCategory.MUSIC) }
        bindCategoryZoom(R.id.cardCatDocuments, R.id.iconCatDocuments) { onCategoryClicked(SendCategory.DOCUMENTS) }
        bindCategoryZoom(R.id.cardCatApps, R.id.iconCatApps) { onCategoryClicked(SendCategory.APPS) }
        bindCategoryZoom(R.id.cardCatOthers, R.id.iconCatOthers) { launchSystemMultiPicker(SendCategory.OTHERS) }

        findViewById<View>(R.id.btnAddMoreFiles)?.setOnClickListener {
            launchSystemMultiPicker(SendCategory.OTHERS)
        }

        btnSendFile.setOnClickListener {
            if (selectedFilesMap.isEmpty()) {
                Toast.makeText(this, "Please select at least 1 file first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            setExpandedMode(true)
        }

        btnExpandedSendNow.setOnClickListener {
            if (selectedFilesMap.isEmpty()) {
                Toast.makeText(this, "Please select at least 1 file first", Toast.LENGTH_SHORT).show()
                setExpandedMode(false)
                return@setOnClickListener
            }
            if (preferPcMode) {
                showSelectReceiverBottomSheet(this)
            } else {
                checkWifiDirectAndSend()
            }
        }

        val sharedUris: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra("extra_shared_uris", Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra("extra_shared_uris")
        }
        if (!sharedUris.isNullOrEmpty()) {
            addPickedUris(sharedUris, SendCategory.OTHERS)
            if (intent.getBooleanExtra("extra_auto_prompt_receiver", false)) {
                window.decorView.postDelayed({
                    if (!isFinishing && !isDestroyed && selectedFilesMap.isNotEmpty()) {
                        showSelectReceiverBottomSheet(this)
                    }
                }, 400)
            }
        }

        selectedFilesMap.clear()
        selectedFilesMap.putAll(persistentSelectedFiles)
        updateSelectedTrayUi()
        loadCategoryCountsAsync()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindCategoryZoom(containerId: Int, iconId: Int, onClick: () -> Unit) {
        val container = findViewById<View>(containerId)
        val iconView = findViewById<View>(iconId)
        container.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    iconView.animate()
                        .scaleX(1.13f)
                        .scaleY(1.13f)
                        .setDuration(110)
                        .setInterpolator(OvershootInterpolator(1.5f))
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    iconView.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .setDuration(140)
                        .setInterpolator(OvershootInterpolator(1.2f))
                        .start()
                }
            }
            false
        }
        container.setOnClickListener { onClick() }
    }

    override fun onStart() {
        super.onStart()
        setupP2pSessionHandshake()
    }

    override fun onStop() {
        stopControlServer()
        super.onStop()
    }

    private fun onCategoryClicked(category: SendCategory) {
        when (category) {
            SendCategory.PHOTOS -> ensureMediaPermAndOpen(category, Manifest.permission.READ_MEDIA_IMAGES)
            SendCategory.VIDEOS -> ensureMediaPermAndOpen(category, Manifest.permission.READ_MEDIA_VIDEO)
            SendCategory.MUSIC -> ensureMediaPermAndOpen(category, Manifest.permission.READ_MEDIA_AUDIO)
            SendCategory.DOCUMENTS -> openInAppCategoryPicker(SendCategory.DOCUMENTS)
            SendCategory.APPS -> openInAppCategoryPicker(SendCategory.APPS)
            SendCategory.OTHERS -> launchSystemMultiPicker(SendCategory.OTHERS)
        }
    }

    private fun ensureMediaPermAndOpen(category: SendCategory, modernPerm: String) {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            modernPerm
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) {
            openInAppCategoryPicker(category)
        } else {
            pendingMediaPermissionCategory = category
            mediaPermissionLauncher.launch(perm)
        }
    }

    private fun launchSystemMultiPicker(category: SendCategory) {
        activeDocumentPickCategory = category
        val mime = when (category) {
            SendCategory.PHOTOS -> "image/*"
            SendCategory.VIDEOS -> "video/*"
            SendCategory.MUSIC -> "audio/*"
            SendCategory.DOCUMENTS -> "*/*"
            else -> "*/*"
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
            if (category == SendCategory.DOCUMENTS) {
                putExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf(
                        "application/pdf",
                        "application/msword",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        "application/vnd.ms-excel",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        "application/vnd.ms-powerpoint",
                        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                        "text/plain",
                        "text/csv"
                    )
                )
            }
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        multiFilePickerLauncher.launch(intent)
    }

    private fun addPickedUris(uris: List<Uri>, category: SendCategory) {
        if (uris.isEmpty()) return
        for (uri in uris) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            val size = queryUriSize(uri)
            val name = getFileNameFromUri(uri) ?: "file_${System.currentTimeMillis()}"
            val id = uri.toString()
            selectedFilesMap[id] = SendableFileItem(
                id = id,
                uri = uri,
                displayName = name,
                sizeBytes = maxOf(0L, size),
                category = category
            )
        }
        updateSelectedTrayUi()
        Toast.makeText(this, "Added ${uris.size} item(s)", Toast.LENGTH_SHORT).show()
    }

    private fun queryUriSize(uri: Uri): Long {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (idx != -1 && !c.isNull(idx)) {
                        return c.getLong(idx)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return try {
            contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun syncExpandedLayoutManager() {
        rvExpandedSelectedFiles.layoutManager = if (isExpandedGridMode) {
            GridLayoutManager(this, 3)
        } else {
            LinearLayoutManager(this)
        }
        expandedFilesAdapter.setDisplayMode(
            if (isExpandedGridMode) SelectedFilesAdapter.MODE_GRID else SelectedFilesAdapter.MODE_LIST
        )
        rvExpandedSelectedFiles.adapter = expandedFilesAdapter
        btnExpandedViewToggle.setImageResource(
            if (isExpandedGridMode) R.drawable.ic_m3_list else R.drawable.ic_m3_grid
        )
    }

    private fun setExpandedMode(expand: Boolean) {
        if (expand && selectedFilesMap.isEmpty()) {
            Toast.makeText(this, "Please select at least 1 file first", Toast.LENGTH_SHORT).show()
            return
        }
        if (isExpandedMode == expand) return
        isExpandedMode = expand
        val container = findViewById<android.view.ViewGroup>(R.id.senderContentContainer)
        val slide = Slide(android.view.Gravity.BOTTOM).apply { duration = 220 }
        TransitionManager.beginDelayedTransition(container, slide)
        if (expand) {
            layoutPickerMode.visibility = View.GONE
            layoutExpandedMode.visibility = View.VISIBLE
        } else {
            layoutExpandedMode.visibility = View.GONE
            layoutPickerMode.visibility = View.VISIBLE
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupSwipeUpExpandGestures() {
        val density = resources.displayMetrics.density
        val upDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (e1 == null) return false
                val dy = e2.y - e1.y
                if (dy < -40 * density && Math.abs(velocityY) > 200 && selectedFilesMap.isNotEmpty()) {
                    setExpandedMode(true)
                    return true
                }
                return false
            }
        })
        val downDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (e1 == null) return false
                val dy = e2.y - e1.y
                if (dy > 40 * density && Math.abs(velocityY) > 200) {
                    setExpandedMode(false)
                    return true
                }
                return false
            }
        })

        findViewById<View>(R.id.selectedSectionContainer).setOnTouchListener { _, event ->
            upDetector.onTouchEvent(event)
            false
        }
        findViewById<View>(R.id.bottomSendBar).setOnTouchListener { _, event ->
            upDetector.onTouchEvent(event)
            false
        }
        findViewById<View>(R.id.expandedTopGestureArea).setOnTouchListener { _, event ->
            downDetector.onTouchEvent(event)
            true
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val density = resources.displayMetrics.density
        if (!isExpandedMode && selectedFilesMap.isNotEmpty()) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchDownX = ev.rawX
                    touchDownY = ev.rawY
                    swipeTriggeredInGesture = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!swipeTriggeredInGesture) {
                        val dy = ev.rawY - touchDownY
                        val dx = ev.rawX - touchDownX
                        if (dy < -72f * density && Math.abs(dy) > Math.abs(dx) * 1.4f) {
                            swipeTriggeredInGesture = true
                            setExpandedMode(true)
                        }
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun updateSelectedTrayUi() {
        persistentSelectedFiles.clear()
        persistentSelectedFiles.putAll(selectedFilesMap)
        val list = selectedFilesMap.values.toList()
        val count = list.size
        val totalBytes = list.sumOf { maxOf(0L, it.sizeBytes) }
        val sizeStr = TransferSessionManager.formatSize(totalBytes)
        tvSelectedHeader.text = "Selected ($count)"
        tvSelectedTotalSize.text = sizeStr
        btnSendFile.text = if (count == 0) "Confirm Files" else "Confirm Files ($count)"

        tvExpandedSelectedHeader.text = "Selected ($count)"
        tvExpandedSelectedSize.text = sizeStr
        btnExpandedSendNow.text = if (count == 1) "Send Now (1 File)" else "Send Now ($count Files)"

        val trayContainer = findViewById<View>(R.id.traySelectedContainer)
        val swipeHandle = findViewById<View>(R.id.selectedSwipeHandle)
        if (count == 0) {
            tvSelectedEmptyHint.visibility = View.VISIBLE
            trayContainer?.visibility = View.GONE
            swipeHandle?.visibility = View.GONE
            rvSelectedFiles.visibility = View.GONE
        } else {
            tvSelectedEmptyHint.visibility = View.GONE
            trayContainer?.visibility = View.VISIBLE
            swipeHandle?.visibility = View.VISIBLE
            rvSelectedFiles.visibility = View.VISIBLE
        }
        selectedFilesAdapter.submitList(list)
        expandedFilesAdapter.submitList(list)
    }

    private fun loadCategoryCountsAsync() {
        Thread {
            val photosCount = countMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            val videosCount = countMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            val musicCount = countMedia(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
            val docsCount = countDocuments()
            val appsCount = queryLaunchableApps().size
            runOnUiThread {
                tvPhotosCount.text = if (photosCount >= 0) "$photosCount items" else "Tap to pick"
                tvVideosCount.text = if (videosCount >= 0) "$videosCount items" else "Tap to pick"
                tvMusicCount.text = if (musicCount >= 0) "$musicCount items" else "Tap to pick"
                tvDocumentsCount.text = if (docsCount > 0) "$docsCount items" else "0 items"
                tvAppsCount.text = "$appsCount items"
                tvOthersCount.text = "Browse all"
            }
        }.start()
    }

    private fun countDocuments(): Int {
        var count = 0
        val seenNames = HashSet<String>()
        try {
            val projection = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME
            )
            val collections = mutableListOf<Uri>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                collections.add(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
            }
            collections.add(MediaStore.Files.getContentUri("external"))

            for (col in collections) {
                try {
                    contentResolver.query(col, projection, null, null, null)?.use { c ->
                        val nameIdx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                        if (nameIdx >= 0) {
                            while (c.moveToNext()) {
                                val name = c.getString(nameIdx) ?: continue
                                val cat = FileTypeHelper.getCategory(name)
                                if (cat == FileTypeHelper.Category.PDF ||
                                    cat == FileTypeHelper.Category.DOCUMENT ||
                                    cat == FileTypeHelper.Category.ARCHIVE) {
                                    if (seenNames.add(name.lowercase(java.util.Locale.ROOT))) {
                                        count++
                                    }
                                }
                            }
                        }
                    }
                } catch (_: Exception) { }
            }
        } catch (_: Exception) { }

        // Also count files in public Downloads and Documents directories if accessible
        try {
            val publicDirs = listOf(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            )
            for (dir in publicDirs) {
                if (dir != null && dir.exists() && dir.canRead()) {
                    dir.walkTopDown().maxDepth(3).filter { it.isFile }.forEach { file: java.io.File ->
                        val cat = FileTypeHelper.getCategory(file.name)
                        if (cat == FileTypeHelper.Category.PDF ||
                            cat == FileTypeHelper.Category.DOCUMENT ||
                            cat == FileTypeHelper.Category.ARCHIVE) {
                            if (seenNames.add(file.name.lowercase(java.util.Locale.ROOT))) {
                                count++
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) { }

        return count
    }

    private fun countMedia(collectionUri: Uri): Int {
        return try {
            contentResolver.query(collectionUri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use {
                it.count
            } ?: -1
        } catch (_: Exception) {
            -1
        }
    }

    private fun openInAppCategoryPicker(category: SendCategory) {
        Toast.makeText(this, "Loading ${category.title}...", Toast.LENGTH_SHORT).show()
        Thread {
            val items = when (category) {
                SendCategory.PHOTOS -> queryMediaStore(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, SendCategory.PHOTOS)
                SendCategory.VIDEOS -> queryMediaStore(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, SendCategory.VIDEOS)
                SendCategory.MUSIC -> queryMediaStore(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, SendCategory.MUSIC)
                SendCategory.DOCUMENTS -> queryDocuments()
                SendCategory.APPS -> queryLaunchableApps()
                SendCategory.OTHERS -> emptyList()
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (items.isEmpty() && category == SendCategory.DOCUMENTS) {
                    launchSystemMultiPicker(SendCategory.DOCUMENTS)
                    return@runOnUiThread
                }
                CategoryFilesPickerDialog.show(
                    context = this,
                    category = category,
                    allItems = items,
                    alreadySelectedIds = selectedFilesMap.keys,
                    onBrowseSystem = { launchSystemMultiPicker(category) },
                    onConfirm = { pickedInCat ->
                        val categoryItemIds = items.map { it.id }.toSet()
                        selectedFilesMap.keys.removeAll(categoryItemIds)
                        for (picked in pickedInCat) {
                            selectedFilesMap[picked.id] = picked
                        }
                        updateSelectedTrayUi()
                    }
                )
            }
        }.start()
    }

    private fun queryMediaStore(collectionUri: Uri, category: SendCategory): List<SendableFileItem> {
        val list = mutableListOf<SendableFileItem>()
        val bucketCol = "bucket_display_name"
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            bucketCol
        )
        try {
            contentResolver.query(
                collectionUri,
                projection,
                null,
                null,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val bucketIdx = c.getColumnIndex(bucketCol)
                while (c.moveToNext() && list.size < 1200) {
                    val id = c.getLong(idIdx)
                    val name = c.getString(nameIdx) ?: continue
                    val size = c.getLong(sizeIdx)
                    if (size <= 0L) continue
                    val album = if (bucketIdx != -1) c.getString(bucketIdx)?.trim().orEmpty() else ""
                    val uri = ContentUris.withAppendedId(collectionUri, id)
                    list.add(
                        SendableFileItem(
                            id = uri.toString(),
                            uri = uri,
                            displayName = name,
                            sizeBytes = size,
                            category = category,
                            albumName = album
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun queryDocuments(): List<SendableFileItem> {
        val list = mutableListOf<SendableFileItem>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val projection = arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE
                )
                val collections = listOf(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    MediaStore.Files.getContentUri("external")
                )
                val seenIds = HashSet<String>()
                for (col in collections) {
                    contentResolver.query(
                        col,
                        projection,
                        null,
                        null,
                        "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
                    )?.use { c ->
                        val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                        val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                        val sizeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                        while (c.moveToNext() && list.size < 3000) {
                            val id = c.getLong(idIdx)
                            val name = c.getString(nameIdx) ?: continue
                            val cat = FileTypeHelper.getCategory(name)
                            if (cat != FileTypeHelper.Category.PDF && cat != FileTypeHelper.Category.DOCUMENT && cat != FileTypeHelper.Category.ARCHIVE) {
                                continue
                            }
                            val size = c.getLong(sizeIdx)
                            if (size <= 0L) continue
                            val uri = ContentUris.withAppendedId(col, id)
                            val key = uri.toString()
                            if (seenIds.add(key)) {
                                list.add(
                                    SendableFileItem(
                                        id = key,
                                        uri = uri,
                                        displayName = name,
                                        sizeBytes = size,
                                        category = SendCategory.DOCUMENTS
                                    )
                                )
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return list
    }

    private fun queryLaunchableApps(): List<SendableFileItem> {
        val list = mutableListOf<SendableFileItem>()
        val seenPkgs = HashSet<String>()
        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                packageManager.queryIntentActivities(launcherIntent, 0)
            }
        } catch (_: Exception) {
            emptyList()
        }

        for (ri in resolveInfos) {
            val appInfo = ri.activityInfo?.applicationInfo ?: continue
            val pkg = appInfo.packageName ?: continue
            if (!seenPkgs.add(pkg)) continue
            val apkPath = appInfo.publicSourceDir ?: appInfo.sourceDir ?: continue
            val apkFile = File(apkPath)
            if (!apkFile.exists() || !apkFile.canRead()) continue
            val label = ri.loadLabel(packageManager)?.toString()?.trim()?.ifEmpty { pkg } ?: pkg
            val safeName = label.replace(Regex("[^a-zA-Z0-9._ -]"), "_") + ".apk"
            val uri = Uri.fromFile(apkFile)
            list.add(
                SendableFileItem(
                    id = "app:$pkg",
                    uri = uri,
                    displayName = safeName,
                    sizeBytes = apkFile.length(),
                    category = SendCategory.APPS,
                    subtitle = label,
                    appPackageName = pkg
                )
            )
        }
        return list.sortedBy { it.subtitle.lowercase(Locale.getDefault()) }
    }

    private fun requestMissingP2pPermissions() {
        PermissionHelper.ensureWifiDirectReady(this, 1) {
            setupP2pSessionHandshake()
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupP2pSessionHandshake() {
        PeerTransferHelper.getPeerDeviceNameFromGroup(manager, channel) { groupPeerName ->
            if (!groupPeerName.isNullOrBlank()) {
                sessionPeerDeviceName = groupPeerName
                getSharedPreferences(PeerTransferHelper.PREFS_CLIENT_INFO, MODE_PRIVATE)
                    .edit()
                    .putString(PeerTransferHelper.KEY_PEER_DEVICE_NAME, groupPeerName)
                    .apply()
            }
        }

        try {
            manager?.requestConnectionInfo(channel) { info ->
                val groupOwnerAddress = info?.groupOwnerAddress?.hostAddress
                if (info != null && info.groupFormed) {
                    if (info.isGroupOwner) {
                        startControlServer()
                    } else if (groupOwnerAddress != null) {
                        sendIpAddressToGroupOwner(groupOwnerAddress)
                    }
                }
            }
        } catch (e: SecurityException) {
            Log.w("FileSender", "Missing permission for requestConnectionInfo: ${e.message}")
        }
    }

    private fun startControlServer() {
        if (isControlServerRunning) return
        isControlServerRunning = true
        Thread {
            try {
                val server = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(controlPort))
                }
                controlServerSocket = server
                while (isControlServerRunning && !server.isClosed) {
                    val clientSocket = server.accept()
                    try {
                        val reader = BufferedReader(InputStreamReader(clientSocket.getInputStream()))
                        val rawLine = reader.readLine()
                        val remoteIp = clientSocket.inetAddress?.hostAddress
                        val (parsedIp, peerDeviceName) = PeerTransferHelper.parseControlMessage(rawLine, remoteIp)

                        if (!parsedIp.isNullOrBlank()) {
                            sessionClientIp = parsedIp
                            val editor = getSharedPreferences(PeerTransferHelper.PREFS_CLIENT_INFO, MODE_PRIVATE).edit()
                            editor.putString(PeerTransferHelper.KEY_CLIENT_IP, parsedIp)
                            if (!peerDeviceName.isNullOrBlank()) {
                                sessionPeerDeviceName = peerDeviceName
                                editor.putString(PeerTransferHelper.KEY_PEER_DEVICE_NAME, peerDeviceName)
                            }
                            editor.apply()
                        }

                        val writer = BufferedWriter(OutputStreamWriter(clientSocket.getOutputStream()))
                        val localName = PeerTransferHelper.getLocalDeviceName(this@FileSenderActivity)
                            .replace("|", "_")
                            .replace("\n", " ")
                        writer.write("ACK|DEVICENAME:$localName\n")
                        writer.flush()
                    } catch (_: Exception) {
                    } finally {
                        try {
                            clientSocket.close()
                        } catch (_: Exception) {
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                isControlServerRunning = false
            }
        }.start()
    }

    private fun stopControlServer() {
        isControlServerRunning = false
        try {
            controlServerSocket?.close()
        } catch (_: Exception) {
        }
        controlServerSocket = null
    }

    private fun getFileNameFromUri(uri: Uri): String? {
        var name: String? = null
        try {
            val cursor: Cursor? = contentResolver.query(uri, null, null, null, null)
            cursor?.use {
                if (it.moveToFirst()) {
                    val nameIndex = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex != -1) {
                        name = it.getString(nameIndex)
                    }
                }
            }
        } catch (_: Exception) {
        }
        if (name == null) {
            name = uri.lastPathSegment
        }
        return name
    }

    private fun isReceiverListening(targetIp: String): Boolean {
        return try {
            ChatNetworkManager.openConnectedTcpSocket(targetIp, port, 1000).use { probe ->
                probe.soTimeout = 1000
                val out = BufferedWriter(OutputStreamWriter(probe.getOutputStream()))
                out.write("PROBE\n")
                out.flush()
                val reply = BufferedReader(InputStreamReader(probe.getInputStream())).readLine().orEmpty()
                reply == "READY"
            }
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun resolveWifiDirectTargetIp(
        info: WifiP2pInfo?,
        onResolved: (wfdConnected: Boolean, targetIp: String?) -> Unit
    ) {
        val groupFormed = info != null && info.groupFormed
        val groupOwnerAddress = info?.groupOwnerAddress?.hostAddress
        if (!groupFormed || groupOwnerAddress.isNullOrBlank()) {
            onResolved(false, null)
            return
        }
        if (info.isGroupOwner != true) {
            onResolved(true, groupOwnerAddress)
            return
        }
        startControlServer()
        Thread {
            if (sessionClientIp.isNullOrBlank()) {
                PeerTransferHelper.sendDiscoveryPing(getLocalIpAddress())
                val deadline = System.currentTimeMillis() + 1800L
                while (sessionClientIp.isNullOrBlank() && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(100)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
            val sharedPreferences = getSharedPreferences(PeerTransferHelper.PREFS_CLIENT_INFO, MODE_PRIVATE)
            val fallbackWfdPeer = ChatRepository.getAllPeers(this).firstOrNull {
                it.deviceType != DeviceType.PC && it.ipAddress.startsWith("192.168.49.")
            }?.ipAddress
            val targetIpAddress = sessionClientIp
                ?: sharedPreferences.getString(PeerTransferHelper.KEY_CLIENT_IP, null)
                ?: fallbackWfdPeer
            onResolved(true, targetIpAddress)
        }.start()
    }

    @SuppressLint("MissingPermission")
    private fun checkWifiDirectAndSend() {
        manager?.requestConnectionInfo(channel) { info ->
            resolveWifiDirectTargetIp(info) { wfdOk, targetIp ->
                if (!wfdOk) {
                    runOnUiThread { showWifiDirectRequiredDialog() }
                    return@resolveWifiDirectTargetIp
                }
                if (targetIp.isNullOrBlank()) {
                    runOnUiThread { showWifiDirectRequiredDialog() }
                    return@resolveWifiDirectTargetIp
                }
                Thread {
                    val listening = isReceiverListening(targetIp)
                    runOnUiThread {
                        if (listening) {
                            onIpAddressReceived(targetIp)
                        } else {
                            showWifiDirectRequiredDialog()
                        }
                    }
                }.start()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun showWifiDirectRequiredDialog() {
        val dialog = Dialog(this)
        val dialogView = layoutInflater.inflate(R.layout.dialog_wifi_direct_checklist, null)
        dialog.setContentView(dialogView)
        dialog.setCancelable(true)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                (resources.displayMetrics.widthPixels * 0.90).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT
            )
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.45f)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                attributes.blurBehindRadius = 36
            }
        }

        val chkWfdConnected = dialogView.findViewById<CheckBox>(R.id.chkWfdConnected)
        val tvWfdCheckSub = dialogView.findViewById<TextView>(R.id.tvWfdCheckSub)
        val chkReceiverReady = dialogView.findViewById<CheckBox>(R.id.chkReceiverReady)
        val tvReceiverCheckSub = dialogView.findViewById<TextView>(R.id.tvReceiverCheckSub)
        val rowCheckWfd = dialogView.findViewById<View>(R.id.rowCheckWfd)
        val rowCheckReceiverReady = dialogView.findViewById<View>(R.id.rowCheckReceiverReady)
        val btnCancel = dialogView.findViewById<TextView>(R.id.btnChecklistCancel)
        val btnAction = dialogView.findViewById<TextView>(R.id.btnChecklistAction)

        var isWfdConnectedNow = false
        var isReceiverReadyNow = false

        fun updateActionButtonText() {
            btnAction.text = when {
                !isWfdConnectedNow -> "Connect Wi-Fi Direct"
                isReceiverReadyNow -> "Send Now"
                else -> "Check Receiver"
            }
        }

        fun refreshChecklistStatus() {
            try {
                manager?.requestConnectionInfo(channel) { info ->
                    resolveWifiDirectTargetIp(info) { wfdOk, targetIp ->
                        val listening = wfdOk && !targetIp.isNullOrBlank() && isReceiverListening(targetIp)
                        runOnUiThread {
                            isWfdConnectedNow = wfdOk
                            isReceiverReadyNow = listening
                            chkWfdConnected.isChecked = wfdOk
                            tvWfdCheckSub.text = if (wfdOk) {
                                "Wi-Fi Direct link is connected"
                            } else {
                                "Pair both phones under Nearby Devices on Home"
                            }
                            chkReceiverReady.isChecked = listening
                            tvReceiverCheckSub.text = if (listening) {
                                "Receiver phone is listening and ready"
                            } else {
                                "Tap 'Start Receiving' on the receiving phone"
                            }
                            updateActionButtonText()
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        refreshChecklistStatus()
        updateActionButtonText()

        rowCheckWfd.setOnClickListener {
            if (!isWfdConnectedNow) {
                dialog.dismiss()
                val intent = Intent(this, com.devotional.phynex.WifiDirectActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                startActivity(intent)
            }
        }

        rowCheckReceiverReady.setOnClickListener {
            refreshChecklistStatus()
        }

        btnAction.setOnClickListener {
            try {
                manager?.requestConnectionInfo(channel) { info ->
                    resolveWifiDirectTargetIp(info) { wfdOk, targetIp ->
                        val listening = wfdOk && !targetIp.isNullOrBlank() && isReceiverListening(targetIp)
                        runOnUiThread {
                            isWfdConnectedNow = wfdOk
                            isReceiverReadyNow = listening
                            chkWfdConnected.isChecked = wfdOk
                            chkReceiverReady.isChecked = listening
                            if (!wfdOk) {
                                dialog.dismiss()
                                val intent = Intent(this, com.devotional.phynex.WifiDirectActivity::class.java).apply {
                                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                                }
                                startActivity(intent)
                            } else if (listening && !targetIp.isNullOrBlank()) {
                                dialog.dismiss()
                                onIpAddressReceived(targetIp)
                            } else {
                                // Receiver has not tapped 'Start Receiving' yet: stay on checklist dialog
                                tvReceiverCheckSub.text = "Not ready yet — tap 'Start Receiving' on receiving phone"
                                updateActionButtonText()
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                dialog.dismiss()
                val intent = Intent(this, com.devotional.phynex.WifiDirectActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                startActivity(intent)
            }
        }

        btnCancel.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    @SuppressLint("MissingPermission")
    private fun getReceiverIpAddress(callback: IpAddressCallback) {
        manager?.requestConnectionInfo(channel) { info ->
            resolveWifiDirectTargetIp(info) { wfdOk, targetIp ->
                if (!wfdOk || targetIp.isNullOrBlank()) {
                    runOnUiThread {
                        if (preferPcMode) {
                            showSelectReceiverBottomSheet(callback)
                        } else {
                            showWifiDirectRequiredDialog()
                        }
                    }
                    return@resolveWifiDirectTargetIp
                }
                Thread {
                    if (isReceiverListening(targetIp)) {
                        callback.onIpAddressReceived(targetIp)
                    } else {
                        runOnUiThread { showWifiDirectRequiredDialog() }
                    }
                }.start()
            }
        }
    }

    private fun showSelectReceiverBottomSheet(callback: IpAddressCallback) {
        ChatNetworkManager.triggerImmediateDiscovery()
        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        val sheetView = layoutInflater.inflate(R.layout.dialog_select_receiver, null)
        dialog.setContentView(sheetView)

        val tvTitle = sheetView.findViewById<TextView>(R.id.tvSelectReceiverTitle)
        val tvSub = sheetView.findViewById<TextView>(R.id.tvSelectReceiverSub)
        val btnRefresh = sheetView.findViewById<ImageButton>(R.id.btnRefreshReceivers)
        val rvPeers = sheetView.findViewById<RecyclerView>(R.id.rvReceiverDevices)
        val scanningLayout = sheetView.findViewById<View>(R.id.layoutReceiverScanning)
        val emptyLayout = sheetView.findViewById<View>(R.id.layoutReceiverEmpty)
        val btnManualIp = sheetView.findViewById<TextView>(R.id.btnReceiverManualIp)
        val btnCancel = sheetView.findViewById<TextView>(R.id.btnReceiverCancel)
        btnManualIp.visibility = View.GONE

        tvTitle.text = if (preferPcMode) "Select PC / Laptop" else "Select Android Device"
        tvSub.visibility = View.GONE

        val rvSelectedFiles = sheetView.findViewById<RecyclerView>(R.id.rvSelectedFilesPreview)
        val tvCountHeader = sheetView.findViewById<TextView>(R.id.tvSelectedFilesCountHeader)
        val tvSizeHeader = sheetView.findViewById<TextView>(R.id.tvSelectedFilesSizeHeader)
        val filesList = selectedFilesMap.values.toList()
        tvCountHeader.text = "Selected Files (${filesList.size})"
        val totalSize = filesList.sumOf { it.sizeBytes }
        tvSizeHeader.text = TransferSessionManager.formatSize(totalSize)
        rvSelectedFiles.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rvSelectedFiles.adapter = SelectedFilesPreviewAdapter(this, filesList) { item ->
            showFullscreenMedia(item)
        }

        rvPeers.layoutManager = LinearLayoutManager(this)
        val peerAdapter = ReceiverSelectionAdapter(emptyList()) { chosen ->
            if (!preferPcMode && !chosen.isWifiDirect && !chosen.ipAddress.startsWith("192.168.49.")) {
                Toast.makeText(
                    this,
                    "Wi-Fi Direct connection required for phone-to-phone. Please link via Wi-Fi Direct first.",
                    Toast.LENGTH_LONG
                ).show()
                return@ReceiverSelectionAdapter
            }
            if (preferPcMode && !ConnectionManager.getInstance(this).interfaces.isHotspotIpAllowedForPc(this, chosen.ipAddress)) {
                Toast.makeText(
                    this,
                    "Connect Laptop Wi-Fi to this phone's Hotspot to share files with PC.",
                    Toast.LENGTH_LONG
                ).show()
                return@ReceiverSelectionAdapter
            }
            if (!preferPcMode && chosen.deviceType != DeviceType.PC && !chosen.receivingFiles) {
                Toast.makeText(
                    this,
                    "Please tap 'Start Receiving' on ${chosen.deviceName} to accept transfer",
                    Toast.LENGTH_LONG
                ).show()
                return@ReceiverSelectionAdapter
            }
            sessionPeerDeviceName = chosen.deviceName
            sessionPeerDeviceId = chosen.deviceId
            dialog.dismiss()
            Thread {
                val resolvedIp = if (preferPcMode) {
                    chosen.ipAddress
                } else {
                    val best = ConnectionManager.getInstance(this).resolveBestRoute(chosen.deviceId)
                    best?.ipAddress?.ifBlank { chosen.ipAddress } ?: chosen.ipAddress
                }
                runOnUiThread {
                    callback.onIpAddressReceived(resolvedIp)
                }
            }.start()
        }
        rvPeers.adapter = peerAdapter

        fun refreshList() {
            val expectedType = if (preferPcMode) DeviceType.PC else DeviceType.MOBILE
            val ifDetector = ConnectionManager.getInstance(this).interfaces
            val allPeers = ChatRepository.getAllPeers(this)
            val filtered = allPeers.filter {
                it.ipAddress.isNotBlank() &&
                    it.deviceId != ChatRepository.WAIT_CHANNEL_ID &&
                    it.deviceType == expectedType &&
                    if (preferPcMode) {
                        ifDetector.isHotspotIpAllowedForPc(this, it.ipAddress)
                    } else {
                        it.isWifiDirect || it.ipAddress.startsWith("192.168.49.")
                    }
            }.sortedWith(
                compareByDescending<PeerDevice> { it.receivingFiles }
                    .thenByDescending { it.isOnline }
                    .thenByDescending { it.lastSeenMs }
            )

            peerAdapter.submitList(filtered)
            if (filtered.isEmpty()) {
                emptyLayout.visibility = View.VISIBLE
            } else {
                emptyLayout.visibility = View.GONE
            }
        }

        refreshList()

        val listener = object : ChatNetworkManager.Listener {
            override fun onPeersUpdated() {
                runOnUiThread { refreshList() }
            }
        }
        ChatNetworkManager.addListener(listener)
        dialog.setOnDismissListener {
            ChatNetworkManager.removeListener(listener)
        }

        btnRefresh.setOnClickListener {
            scanningLayout.visibility = View.VISIBLE
            ChatNetworkManager.triggerImmediateDiscovery()
            window.decorView.postDelayed({
                if (dialog.isShowing) {
                    scanningLayout.visibility = View.GONE
                    refreshList()
                }
            }, 1000)
        }

        btnCancel.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun showFullscreenMedia(item: SendableFileItem) {
        val cat = item.category
        val fileCat = FileTypeHelper.getCategory(item.displayName)
        val isAudio = cat == SendCategory.MUSIC || fileCat == FileTypeHelper.Category.AUDIO
        val isVideo = cat == SendCategory.VIDEOS || fileCat == FileTypeHelper.Category.VIDEO
        val isPhoto = cat == SendCategory.PHOTOS || fileCat == FileTypeHelper.Category.IMAGE
        if (!isPhoto && !isVideo && !isAudio) return

        try {
            val dialog = Dialog(
                this,
                if (isAudio) android.R.style.Theme_Translucent_NoTitleBar else android.R.style.Theme_Black_NoTitleBar_Fullscreen
            )
            val view = layoutInflater.inflate(R.layout.dialog_fullscreen_media, null)
            dialog.setContentView(view)
            if (isAudio) {
                dialog.setCanceledOnTouchOutside(true)
                dialog.window?.apply {
                    setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                    setDimAmount(0.28f)
                    addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                }
            }

            val backdrop = view.findViewById<View>(R.id.fullscreenBackdrop)
            val ivFull = view.findViewById<android.widget.ImageView>(R.id.ivFullscreenImage)
            val vvFull = view.findViewById<android.widget.VideoView>(R.id.vvFullscreenVideo)
            val audioCard = view.findViewById<View>(R.id.audioPreviewCard)
            val tvAudioTitle = view.findViewById<TextView>(R.id.tvAudioPreviewTitle)
            val tvAudioSize = view.findViewById<TextView>(R.id.tvAudioPreviewSize)
            val btnAudioPlayPause = view.findViewById<View>(R.id.btnAudioPreviewPlayPause)
            val ivAudioPlayStateIcon = view.findViewById<ImageView>(R.id.ivAudioPreviewStateIcon)
            val tvAudioCurrent = view.findViewById<TextView>(R.id.tvAudioCurrentTime)
            val sbAudio = view.findViewById<SeekBar>(R.id.sbAudioProgress)
            val tvAudioDuration = view.findViewById<TextView>(R.id.tvAudioDuration)

            val tapOverlay = view.findViewById<View>(R.id.viewVideoTapOverlay)
            val ivCenterPlay = view.findViewById<ImageView>(R.id.ivCenterPlayPause)
            val controlsBottom = view.findViewById<View>(R.id.videoControlsBottomBar)
            val videoTopBar = view.findViewById<View>(R.id.videoTopBar)
            val btnPlayPause = view.findViewById<ImageButton>(R.id.btnVideoPlayPause)
            val tvCurrentTime = view.findViewById<TextView>(R.id.tvVideoCurrentTime)
            val tvDuration = view.findViewById<TextView>(R.id.tvVideoDuration)
            val sbProgress = view.findViewById<SeekBar>(R.id.sbVideoProgress)
            val btnOrientation = view.findViewById<ImageButton>(R.id.btnVideoToggleLandscape)
            val tvTitle = view.findViewById<TextView>(R.id.tvFullscreenTitle)
            val tvSubtitle = view.findViewById<TextView>(R.id.tvFullscreenSubtitle)
            val btnClose = view.findViewById<View>(R.id.btnFullscreenClose)

            tvTitle.text = item.displayName

            var isLandscape = false
            val progressHandler = android.os.Handler(android.os.Looper.getMainLooper())
            var progressRunnable: Runnable? = null
            var audioPlayer: MediaPlayer? = null

            fun formatDuration(ms: Int): String {
                val totalSec = (ms / 1000).coerceAtLeast(0)
                val m = totalSec / 60
                val s = totalSec % 60
                return String.format(java.util.Locale.getDefault(), "%d:%02d", m, s)
            }

            if (isAudio) {
                backdrop.setBackgroundColor(Color.TRANSPARENT)
                ivFull.visibility = View.GONE
                vvFull.visibility = View.GONE
                tapOverlay.visibility = View.GONE
                controlsBottom.visibility = View.GONE
                ivCenterPlay.visibility = View.GONE
                videoTopBar.visibility = View.GONE
                audioCard.visibility = View.VISIBLE
                tvAudioTitle.text = item.displayName
                tvAudioSize.text = "${TransferSessionManager.formatSize(item.sizeBytes)} • Tap outside to close"

                audioPlayer = MediaPlayer().apply {
                    setDataSource(this@FileSenderActivity, item.uri)
                    setOnPreparedListener { mp ->
                        val dur = mp.duration.coerceAtLeast(0)
                        sbAudio.max = dur
                        tvAudioDuration.text = formatDuration(dur)
                        mp.start()
                        ivAudioPlayStateIcon.setImageResource(R.drawable.ic_m3_pause)

                        progressRunnable = object : Runnable {
                            override fun run() {
                                try {
                                    if (mp.isPlaying) {
                                        val cur = mp.currentPosition
                                        sbAudio.progress = cur
                                        tvAudioCurrent.text = formatDuration(cur)
                                    }
                                } catch (_: Exception) {}
                                progressHandler.postDelayed(this, 250)
                            }
                        }
                        progressHandler.post(progressRunnable!!)
                    }
                    setOnCompletionListener {
                        ivAudioPlayStateIcon.setImageResource(R.drawable.ic_m3_play)
                        sbAudio.progress = 0
                        tvAudioCurrent.text = "0:00"
                    }
                    prepareAsync()
                }

                btnAudioPlayPause.setOnClickListener {
                    val mp = audioPlayer ?: return@setOnClickListener
                    try {
                        if (mp.isPlaying) {
                            mp.pause()
                            ivAudioPlayStateIcon.setImageResource(R.drawable.ic_m3_play)
                        } else {
                            mp.start()
                            ivAudioPlayStateIcon.setImageResource(R.drawable.ic_m3_pause)
                        }
                    } catch (_: Exception) {}
                }

                sbAudio.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (fromUser) {
                            try {
                                audioPlayer?.seekTo(progress)
                                tvAudioCurrent.text = formatDuration(progress)
                            } catch (_: Exception) {}
                        }
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })

                // Tap anywhere outside the card to close; tapping card without hitting controls also dismisses or keep controls clickable
                view.setOnClickListener { dialog.dismiss() }
            } else if (isVideo) {
                ivFull.visibility = View.GONE
                vvFull.visibility = View.VISIBLE
                tapOverlay.visibility = View.VISIBLE
                controlsBottom.visibility = View.VISIBLE
                tvSubtitle.text = "${TransferSessionManager.formatSize(item.sizeBytes)} • Tap to play/pause"

                vvFull.setVideoURI(item.uri)
                vvFull.setOnPreparedListener { mp ->
                    val dur = mp.duration.coerceAtLeast(0)
                    sbProgress.max = dur
                    tvDuration.text = formatDuration(dur)
                    vvFull.start()
                    btnPlayPause.setImageResource(R.drawable.ic_m3_pause)
                    ivCenterPlay.visibility = View.GONE

                    progressRunnable = object : Runnable {
                        override fun run() {
                            try {
                                if (vvFull.isPlaying) {
                                    val cur = vvFull.currentPosition
                                    sbProgress.progress = cur
                                    tvCurrentTime.text = formatDuration(cur)
                                }
                            } catch (_: Exception) {}
                            progressHandler.postDelayed(this, 300)
                        }
                    }
                    progressHandler.post(progressRunnable!!)
                }

                vvFull.setOnCompletionListener {
                    btnPlayPause.setImageResource(R.drawable.ic_m3_play)
                    ivCenterPlay.setImageResource(R.drawable.ic_m3_play)
                    ivCenterPlay.visibility = View.VISIBLE
                    controlsBottom.visibility = View.VISIBLE
                }

                fun togglePlayPause() {
                    if (vvFull.isPlaying) {
                        vvFull.pause()
                        btnPlayPause.setImageResource(R.drawable.ic_m3_play)
                        ivCenterPlay.setImageResource(R.drawable.ic_m3_play)
                        ivCenterPlay.visibility = View.VISIBLE
                    } else {
                        vvFull.start()
                        btnPlayPause.setImageResource(R.drawable.ic_m3_pause)
                        ivCenterPlay.visibility = View.GONE
                    }
                }

                tapOverlay.setOnClickListener {
                    togglePlayPause()
                }

                btnPlayPause.setOnClickListener {
                    togglePlayPause()
                }

                sbProgress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (fromUser) {
                            vvFull.seekTo(progress)
                            tvCurrentTime.text = formatDuration(progress)
                        }
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })

                btnOrientation.setOnClickListener {
                    isLandscape = !isLandscape
                    requestedOrientation = if (isLandscape) {
                        btnOrientation.setImageResource(R.drawable.ic_m3_fullscreen_exit)
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    } else {
                        btnOrientation.setImageResource(R.drawable.ic_m3_fullscreen)
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    }
                }

                vvFull.setOnErrorListener { _, _, _ ->
                    try {
                        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(item.uri, "video/*")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(viewIntent)
                    } catch (_: Exception) {}
                    true
                }
            } else {
                vvFull.visibility = View.GONE
                tapOverlay.visibility = View.GONE
                controlsBottom.visibility = View.GONE
                ivCenterPlay.visibility = View.GONE
                ivFull.visibility = View.VISIBLE
                tvSubtitle.text = "${TransferSessionManager.formatSize(item.sizeBytes)} • Tap to close"

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    try {
                        val bmp = contentResolver.loadThumbnail(item.uri, android.util.Size(1080, 1920), null)
                        ivFull.setImageBitmap(bmp)
                    } catch (_: Exception) {
                        ivFull.load(item.uri) { crossfade(true) }
                    }
                } else {
                    ivFull.load(item.uri) { crossfade(true) }
                }
                view.setOnClickListener { dialog.dismiss() }
            }

            btnClose.setOnClickListener { dialog.dismiss() }
            dialog.setOnDismissListener {
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                progressRunnable?.let { progressHandler.removeCallbacks(it) }
                if (isVideo) {
                    try {
                        vvFull.stopPlayback()
                    } catch (_: Exception) {}
                }
                if (audioPlayer != null) {
                    try {
                        if (audioPlayer!!.isPlaying) audioPlayer!!.stop()
                        audioPlayer!!.release()
                    } catch (_: Exception) {}
                    audioPlayer = null
                }
            }
            dialog.show()
        } catch (e: Exception) {
            Log.e("FileSenderActivity", "Failed to show fullscreen media", e)
        }
    }

    private fun getLocalIpAddress(): String? = PeerTransferHelper.getWifiDirectIpAddress()

    override fun onIpAddressReceived(ipAddress: String) {
        val batch = selectedFilesMap.values.toList()
        if (batch.isEmpty()) return

        val cachedPeerName = getSharedPreferences(PeerTransferHelper.PREFS_CLIENT_INFO, MODE_PRIVATE)
            .getString(PeerTransferHelper.KEY_PEER_DEVICE_NAME, null)
        val initialPeerLabel = sessionPeerDeviceName ?: cachedPeerName ?: ipAddress

        val sessionItems = batch.map { item ->
            TransferItemState(
                id = item.id,
                fileName = item.displayName,
                totalBytes = maxOf(0L, item.sizeBytes),
                transferredBytes = 0L,
                status = TransferItemStatus.QUEUED,
                thumbnailUri = item.uri,
                iconRes = FileTypeHelper.getFileIconRes(item.displayName)
            )
        }

        TransferSessionManager.startSendSession(initialPeerLabel, sessionItems, isPc = preferPcMode)
        runOnUiThread {
            val intent = Intent(this, TransferProgressActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            }
            startActivity(intent)
        }

        Thread {
            var errorSummary: String? = null
            val totalBatchBytes = batch.sumOf { maxOf(0L, it.sizeBytes) }
            var batchBytesCompletedBeforeCurrent = 0L
            val cm = ConnectionManager.getInstance(this)
            val transferId = java.util.UUID.randomUUID().toString().replace("-", "")
            val resolvedPeerId = sessionPeerDeviceId
                ?: ChatRepository.getAllPeers(this).firstOrNull { it.ipAddress == ipAddress }?.deviceId

            for ((itemIndex, item) in batch.withIndex()) {
                if (TransferSessionManager.isCancelRequested()) break
                try {
                    TransferSessionManager.markItemActive(item.id)
                    val statSize = queryUriSize(item.uri)
                    val fileSize = if (statSize > 0L) statSize else maxOf(0L, item.sizeBytes)
                    var lastTransferred = 0L
                    var lastNotifMs = 0L
                    var receiverNameFromSocket: String? = null

                    val initialPct = if (totalBatchBytes > 0L) ((batchBytesCompletedBeforeCurrent * 100) / totalBatchBytes).toInt().coerceIn(0, 100) else 0
                    TransferNotificationHelper.showTransferProgress(this, true, if (batch.size > 1) "Sending ${batch.size} files" else item.displayName, initialPct)

                    cm.transfer.sendUriWithFailover(
                        peerDeviceId = resolvedPeerId,
                        fallbackIp = ipAddress,
                        uri = item.uri,
                        displayName = item.displayName,
                        expectedSize = fileSize,
                        batchIndex = itemIndex,
                        batchTotal = batch.size,
                        batchTotalBytes = totalBatchBytes,
                        transferId = transferId,
                        isCancelled = { TransferSessionManager.isCancelRequested() },
                        onSocketOpened = { sock -> TransferSessionManager.registerActiveSocket(sock) },
                        onPeerNameResolved = { name -> if (!name.isNullOrBlank()) receiverNameFromSocket = name },
                        onProgress = { transferred, total, bytesPerSec ->
                            lastTransferred = transferred
                            TransferSessionManager.updateItemProgress(
                                id = item.id,
                                transferredBytes = transferred,
                                totalBytes = total,
                                instantBytesPerSec = bytesPerSec
                            )
                            val now = System.currentTimeMillis()
                            if (now - lastNotifMs >= 1000L || (total > 0 && transferred >= total)) {
                                lastNotifMs = now
                                val currentOverall = batchBytesCompletedBeforeCurrent + transferred
                                val overallPct = if (totalBatchBytes > 0L) ((currentOverall * 100) / totalBatchBytes).toInt().coerceIn(0, 100) else 0
                                val mbps = bytesPerSec / (1024.0 * 1024.0)
                                val notifTitle = if (batch.size > 1) {
                                    "Sending ${batch.size} files (${TransferSessionManager.formatSize(currentOverall)} / ${TransferSessionManager.formatSize(totalBatchBytes)})"
                                } else {
                                    item.displayName
                                }
                                TransferNotificationHelper.showTransferProgress(
                                    this,
                                    true,
                                    notifTitle,
                                    overallPct,
                                    String.format(Locale.getDefault(), "%.1f MB/s", mbps)
                                )
                            }
                        }
                    )

                    val completedBytes = maxOf(fileSize, lastTransferred)
                    TransferSessionManager.registerActiveSocket(null)
                    TransferSessionManager.markItemDone(item.id, completedBytes, item.uri.toString())
                    TransferNotificationHelper.showTransferCompleted(this, true, item.displayName)
                    batchBytesCompletedBeforeCurrent += completedBytes

                    val resolvedPeerName = receiverNameFromSocket
                        ?: sessionPeerDeviceName
                        ?: cachedPeerName
                        ?: "Unknown device"

                    val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                    saveHistoryItem(
                        HistoryItem(
                            fileName = item.displayName,
                            timestamp = timestamp,
                            isSent = true,
                            filePath = item.uri.toString(),
                            deviceName = resolvedPeerName,
                            fileSizeBytes = completedBytes,
                            timestampMs = System.currentTimeMillis()
                        )
                    )
                } catch (e: Exception) {
                    TransferSessionManager.registerActiveSocket(null)
                    TransferSessionManager.markItemFailed(item.id, e.message)
                    val errMsg = e.message ?: "Transfer failed"
                    errorSummary = errMsg
                    TransferNotificationHelper.showTransferError(this, true, errMsg)
                    if (TransferSessionManager.isCancelRequested()) break
                }
            }
            if (errorSummary == null && !TransferSessionManager.isCancelRequested()) {
                clearPersistentSelection()
                runOnUiThread {
                    selectedFilesMap.clear()
                    updateSelectedTrayUi()
                }
            }
            TransferSessionManager.finishSession(errorSummary)
        }.start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                setupP2pSessionHandshake()
            }
        }
    }

    private fun sendIpAddressToGroupOwner(groupOwnerAddress: String) {
        Thread {
            try {
                val socket = Socket()
                socket.connect(InetSocketAddress(groupOwnerAddress, controlPort), SOCKET_TIMEOUT)
                val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream()))
                val localIp = getLocalIpAddress()
                val localName = PeerTransferHelper.getLocalDeviceName(this)
                writer.write(PeerTransferHelper.formatControlMessage(localIp, localName))
                writer.newLine()
                writer.flush()
                try {
                    socket.soTimeout = 1500
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    val ackLine = reader.readLine()
                    if (ackLine != null && ackLine.contains("|DEVICENAME:")) {
                        val peerName = ackLine.substringAfter("|DEVICENAME:").trim().ifBlank { null }
                        if (peerName != null) {
                            sessionPeerDeviceName = peerName
                        }
                    }
                } catch (_: Exception) {
                }
                socket.close()
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun saveHistoryItem(historyItem: HistoryItem) {
        val sharedPreferences = getSharedPreferences("file_history", MODE_PRIVATE)
        val editor = sharedPreferences.edit()
        val historyListJson = sharedPreferences.getString("history_list", "[]")
        val gson = Gson()
        val historyList = gson.fromJson(historyListJson, Array<HistoryItem>::class.java)?.toMutableList() ?: mutableListOf()
        historyList.add(historyItem)
        editor.putString("history_list", gson.toJson(historyList))
        editor.apply()
    }
}
