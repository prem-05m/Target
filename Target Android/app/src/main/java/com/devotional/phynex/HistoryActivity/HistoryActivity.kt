package com.devotional.phynex.HistoryActivity

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.devotional.phynex.InsetsHelper
import com.devotional.phynex.R
import com.devotional.phynex.ThemeLogoHelper
import com.google.gson.Gson

class HistoryActivity : AppCompatActivity() {

    private lateinit var rvHistoryList: RecyclerView
    private lateinit var tvEmptyMessage: TextView
    private lateinit var tvHistorySortSubtitle: TextView
    private lateinit var tvFolderBackBar: TextView
    private lateinit var pillAll: TextView
    private lateinit var pillSent: TextView
    private lateinit var pillReceived: TextView
    private lateinit var btnHistoryViewToggle: ImageButton
    private lateinit var btnHistorySort: ImageButton
    private lateinit var adapter: TransferHistoryAdapter

    private var historyList = mutableListOf<HistoryItem>()
    private var sortConfig = HistorySortConfig(HistorySortField.DATE, ascending = false)
    private var filterMode = HistoryFilterMode.ALL
    private var selectedDeviceFolder: String? = null
    private var isGridMode = false
    private var zoomModeIndex = 7
    private val zoomModeLabels = arrayOf(
        "Extra large icons", "Large icons", "Medium icons", "Small icons",
        "Tiles", "Content", "List", "Details"
    )
    private lateinit var scaleDetector: android.view.ScaleGestureDetector
    private var scaleAccum = 1.0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isDark = ThemeLogoHelper.isDarkModeEnabled(this)
        InsetsHelper.enableEdgeToEdge(this, lightStatusBar = !isDark)
        setContentView(R.layout.activity_history)
        supportActionBar?.hide()
        InsetsHelper.applySystemBarsPadding(
            view = findViewById(R.id.historyHeaderCard),
            applyTop = true,
            applyBottom = false
        )

        findViewById<ImageButton>(R.id.btnHistoryBack).setOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }

        rvHistoryList = findViewById(R.id.rvHistoryList)
        tvEmptyMessage = findViewById(R.id.tvEmptyMessage)
        tvHistorySortSubtitle = findViewById(R.id.tvHistorySortSubtitle)
        tvFolderBackBar = findViewById(R.id.tvFolderBackBar)
        pillAll = findViewById(R.id.pillHistoryAll)
        pillSent = findViewById(R.id.pillHistorySent)
        pillReceived = findViewById(R.id.pillHistoryReceived)

        btnHistoryViewToggle = findViewById(R.id.btnHistoryViewToggle)
        btnHistorySort = findViewById(R.id.btnHistorySort)

        fun updateLayoutManager() {
            isGridMode = zoomModeIndex <= 4
            if (isGridMode) {
                val span = when (zoomModeIndex) {
                    0 -> 1
                    1 -> 2
                    2 -> 3
                    3 -> 4
                    else -> 2
                }
                val glm = androidx.recyclerview.widget.GridLayoutManager(this, span)
                glm.spanSizeLookup = object : androidx.recyclerview.widget.GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int {
                        return when (adapter.getItemViewType(position)) {
                            TransferHistoryAdapter.TYPE_DATE_HEADER, TransferHistoryAdapter.TYPE_FOLDER -> span
                            else -> 1
                        }
                    }
                }
                rvHistoryList.layoutManager = glm
            } else {
                rvHistoryList.layoutManager = LinearLayoutManager(this)
            }
            adapter.isGridMode = isGridMode
            adapter.notifyDataSetChanged()
            tvHistorySortSubtitle.text = "View: ${zoomModeLabels[zoomModeIndex]}"
        }

        btnHistoryViewToggle.setOnClickListener {
            zoomModeIndex = (zoomModeIndex + 1) % zoomModeLabels.size
            isGridMode = zoomModeIndex <= 4
            btnHistoryViewToggle.setImageResource(if (isGridMode) R.drawable.ic_m3_list else R.drawable.ic_m3_grid)
            updateLayoutManager()
        }
        scaleDetector = android.view.ScaleGestureDetector(this, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {
                scaleAccum *= detector.scaleFactor
                if (scaleAccum >= 1.18f) {
                    scaleAccum = 1.0f
                    zoomModeIndex = (zoomModeIndex - 1).coerceAtLeast(0)
                    updateLayoutManager()
                    return true
                } else if (scaleAccum <= 0.85f) {
                    scaleAccum = 1.0f
                    zoomModeIndex = (zoomModeIndex + 1).coerceAtMost(zoomModeLabels.lastIndex)
                    updateLayoutManager()
                    return true
                }
                return false
            }
        })
        rvHistoryList.setOnTouchListener { _, event ->
            if (event.pointerCount >= 2) scaleDetector.onTouchEvent(event) else false
        }

        rvHistoryList.layoutManager = LinearLayoutManager(this)
        adapter = TransferHistoryAdapter(
            rows = emptyList(),
            onFileClick = { item -> FileTypeHelper.openHistoryItem(this, item) },
            onFolderClick = { deviceName ->
                selectedDeviceFolder = deviceName
                refreshView()
            }
        )
        rvHistoryList.adapter = adapter

        pillAll.setOnClickListener {
            filterMode = HistoryFilterMode.ALL
            refreshView()
        }
        pillSent.setOnClickListener {
            filterMode = HistoryFilterMode.SENT
            refreshView()
        }
        pillReceived.setOnClickListener {
            filterMode = HistoryFilterMode.RECEIVED
            refreshView()
        }

        btnHistorySort.setOnClickListener {
            HistorySortDialogHelper.show(btnHistorySort, this, sortConfig) { updated ->
                sortConfig = updated
                if (updated.field != HistorySortField.DEVICES_FOLDERS) {
                    selectedDeviceFolder = null
                }
                refreshView()
            }
        }
        tvFolderBackBar.setOnClickListener {
            selectedDeviceFolder = null
            refreshView()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (sortConfig.field == HistorySortField.DEVICES_FOLDERS && selectedDeviceFolder != null) {
                    selectedDeviceFolder = null
                    refreshView()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        loadHistory()
        refreshView()
    }

    private fun loadHistory() {
        val sharedPreferences = getSharedPreferences("file_history", MODE_PRIVATE)
        val historyListJson = sharedPreferences.getString("history_list", "[]")
        val historyItems = Gson().fromJson(historyListJson, Array<HistoryItem>::class.java)
        historyList = historyItems?.toMutableList() ?: mutableListOf()
    }

    private fun updateFilterPills() {
        val inactiveColor = ContextCompat.getColor(this, R.color.screen_secondary_text)
        val pills = listOf(
            HistoryFilterMode.ALL to pillAll,
            HistoryFilterMode.SENT to pillSent,
            HistoryFilterMode.RECEIVED to pillReceived
        )
        for ((mode, pill) in pills) {
            val active = mode == filterMode
            pill.setBackgroundResource(
                if (active) R.drawable.bg_pill_active_blue else R.drawable.bg_pill_inactive_soft
            )
            pill.setTextColor(if (active) Color.WHITE else inactiveColor)
        }
    }

    private fun refreshView() {
        updateFilterPills()
        val rows = HistorySortHelper.buildRows(historyList, sortConfig, selectedDeviceFolder, filterMode)
        val folderOpen = sortConfig.field == HistorySortField.DEVICES_FOLDERS && selectedDeviceFolder != null
        tvFolderBackBar.visibility = if (folderOpen) View.VISIBLE else View.GONE
        tvHistorySortSubtitle.text = if (folderOpen) {
            val dirText = if (sortConfig.ascending) "Oldest first" else "Newest first"
            "Folder: $selectedDeviceFolder ($dirText)"
        } else {
            "Sorted by: ${sortConfig.displayLabel()}"
        }
        val empty = rows.isEmpty()
        tvEmptyMessage.visibility = if (empty) View.VISIBLE else View.GONE
        rvHistoryList.visibility = if (empty) View.GONE else View.VISIBLE
        adapter.submitRows(rows)
    }
}
