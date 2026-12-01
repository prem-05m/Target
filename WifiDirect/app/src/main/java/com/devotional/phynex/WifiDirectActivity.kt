package com.devotional.phynex

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.ActivityCompat
import com.devotional.phynex.FileActivity.ReceiverSelectionAdapter
import com.devotional.phynex.FileActivity.TransferProgressActivity
import com.devotional.phynex.FileActivity.TransferSessionManager
import com.devotional.phynex.FileActivity.TransferSessionSnapshot
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.devotional.phynex.ChatActivity.ChatDevicesAdapter
import com.devotional.phynex.ChatActivity.ChatMessage
import com.devotional.phynex.ChatActivity.ChatNetworkManager
import com.devotional.phynex.ChatActivity.ChatRepository
import com.devotional.phynex.ChatActivity.ChatRoomActivity
import com.devotional.phynex.ChatActivity.DeviceType
import com.devotional.phynex.FileActivity.FileReceiverActivity
import com.devotional.phynex.FileActivity.FileSenderActivity
import com.devotional.phynex.FileActivity.PeerTransferHelper
import com.devotional.phynex.FileActivity.SaveLocationManager
import com.devotional.phynex.FileActivity.SaveLocationMode
import com.devotional.phynex.HistoryActivity.FileTypeHelper
import com.devotional.phynex.HistoryActivity.HistoryFilterMode
import com.devotional.phynex.HistoryActivity.HistoryItem
import com.devotional.phynex.HistoryActivity.HistorySortConfig
import com.devotional.phynex.HistoryActivity.HistorySortDialogHelper
import com.devotional.phynex.HistoryActivity.HistorySortField
import com.devotional.phynex.HistoryActivity.HistorySortHelper
import com.devotional.phynex.HistoryActivity.TransferHistoryAdapter
import com.devotional.phynex.TrustedDevicesActivity.TrustedDevicesActivity
import com.devotional.phynex.receivers.BatteryBroadcastReceiver
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.gson.Gson

class WifiDirectActivity : AppCompatActivity(), ChatNetworkManager.Listener {

    private val LOCATION_PERMISSION_REQUEST_CODE = 1001
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var batteryLevelReceiver: BatteryBroadcastReceiver
    private lateinit var wifiP2pManager: WifiP2pManager
    private lateinit var wifiP2pChannel: WifiP2pManager.Channel
    private lateinit var drawerLayout: DrawerLayout

    private lateinit var tabHome: View
    private lateinit var tabPcSharing: View
    private lateinit var tabHistory: View
    private lateinit var tabChats: View
    private lateinit var curvedBottomNav: CurvedNotchBottomNavView

    private lateinit var gestureDetector: GestureDetector

    private lateinit var tvDrawerSaveLocationSummary: TextView
    private lateinit var tvHomeNearbyStatus: TextView
    private lateinit var rvHomeNearbyDevices: RecyclerView
    private lateinit var nearbyAdapter: HomeNearbyDevicesAdapter

    private lateinit var rvHubHistory: RecyclerView
    private lateinit var tvHistoryEmpty: TextView
    private lateinit var tvHistorySortLabel: TextView
    private lateinit var tvHistoryFolderBack: TextView
    private lateinit var pillHubHistoryAll: TextView
    private lateinit var pillHubHistorySent: TextView
    private lateinit var pillHubHistoryReceived: TextView
    private lateinit var btnHistoryViewToggle: ImageButton
    private lateinit var rvHubChats: RecyclerView
    private lateinit var tvChatsEmpty: TextView
    private lateinit var etHubChatSearch: EditText
    private lateinit var pillChatAll: TextView
    private lateinit var pillChatUnread: TextView
    private lateinit var pillChatMobiles: TextView
    private lateinit var pillChatPcs: TextView
    private lateinit var tvPcTabLocalIp: TextView
    private lateinit var rvDiscoveredPcs: RecyclerView
    private lateinit var tvDiscoveredPcsEmpty: TextView
    private lateinit var pcDevicesAdapter: ReceiverSelectionAdapter

    private lateinit var chatsAdapter: ChatDevicesAdapter
    private var btnActiveTransferShortcut: ImageButton? = null
    private val activeTransferListener = object : TransferSessionManager.Listener {
        override fun onSessionUpdated(snapshot: TransferSessionSnapshot) {
            updateActiveTransferShortcut()
        }
    }
    private var currentTabIndex = 0
    private var isHistoryGridMode = false
    private var historyZoomModeIndex = 7 // 0=ExtraLarge,1=Large,2=Medium,3=Small,4=Tiles,5=Content,6=List,7=Details
    private val historyModeLabels = arrayOf(
        "Extra large icons", "Large icons", "Medium icons", "Small icons",
        "Tiles", "Content", "List", "Details"
    )
    private lateinit var historyScaleDetector: android.view.ScaleGestureDetector
    private var historyScaleAccumulator = 1.0f
    private var chatFilterMode = "ALL"
    private var chatSearchQuery = ""
    private var historySortConfig = HistorySortConfig(HistorySortField.DATE, ascending = false)
    private var historyFilterMode = HistoryFilterMode.ALL
    private var selectedHistoryFolderDevice: String? = null
    private var discoveredWfdDevices: List<WifiP2pDevice> = emptyList()
    private var p2pReceiverRegistered = false

    private val wifiDirectReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    requestWfdPeers()
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    requestWfdPeers()
                    try {
                        wifiP2pManager.requestConnectionInfo(wifiP2pChannel) { info ->
                            if (info != null && info.groupFormed) {
                                TransferNotificationHelper.showNetworkConnectedNotification(
                                    this@WifiDirectActivity,
                                    "Wi-Fi Direct Connected",
                                    "Ready to send & receive files"
                                )
                                ChatNetworkManager.triggerImmediateDiscovery()
                            }
                        }
                    } catch (_: SecurityException) {
                    }
                }
                WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> {
                    @Suppress("DEPRECATION")
                    val thisDevice: WifiP2pDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE, WifiP2pDevice::class.java)
                    } else {
                        intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE)
                    }
                    PeerTransferHelper.saveWfdDeviceName(this@WifiDirectActivity, thisDevice?.deviceName)
                    setupYourDeviceCard()
                }
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                    if (state == WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                        discoverWfdPeers(showToastOnFail = false)
                    } else {
                        discoveredWfdDevices = emptyList()
                        refreshHomeNearbyDevices("Turn on Wi-Fi to discover nearby Wi-Fi Direct devices")
                    }
                }
            }
        }
    }

    private val pickCustomSaveFolderLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                try {
                    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    contentResolver.takePersistableUriPermission(uri, flags)
                } catch (_: Exception) {
                }
                SaveLocationManager.setCustomTreeUri(this, uri)
                updateSaveLocationSummary()
                showToast("Save location updated: ${SaveLocationManager.getDisplaySummary(this)}")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wifi_direct)
        supportActionBar?.hide()

        ThemeLogoHelper.initTheme(this)
        val isDark = ThemeLogoHelper.isDarkModeEnabled(this)
        InsetsHelper.enableEdgeToEdge(this, lightStatusBar = !isDark)

        drawerLayout = findViewById(R.id.drawerLayout)
        InsetsHelper.applyDrawerRootInsets(
            activity = this,
            topHeader = findViewById(R.id.topHeaderContainer),
            bottomNav = findViewById(R.id.curvedBottomNav),
            sidebarDrawer = findViewById(R.id.sidebarDrawer)
        )

        findViewById<View>(R.id.topHeaderContainer).addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val topPad = v.height
            if (topPad > 0) {
                findViewById<View>(R.id.tabHomeInnerContent)?.setPadding(dpToPx(24).toInt(), topPad + dpToPx(8).toInt(), dpToPx(24).toInt(), dpToPx(24).toInt())
                findViewById<View>(R.id.tabPcInnerContent)?.setPadding(dpToPx(24).toInt(), topPad + dpToPx(8).toInt(), dpToPx(24).toInt(), dpToPx(24).toInt())
                findViewById<View>(R.id.tabHistoryInnerContent)?.setPadding(dpToPx(20).toInt(), topPad, dpToPx(20).toInt(), 0)
                findViewById<View>(R.id.tabChatsInnerContent)?.setPadding(dpToPx(14).toInt(), topPad, dpToPx(14).toInt(), 0)
            }
        }

        drawerLayout.addDrawerListener(object : androidx.drawerlayout.widget.DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerSlide(drawerView: View, slideOffset: Float) {
                val dark = ThemeLogoHelper.isDarkModeEnabled(this@WifiDirectActivity)
                if (slideOffset > 0.5f || dark) {
                    InsetsHelper.enableEdgeToEdge(this@WifiDirectActivity, lightStatusBar = false)
                } else {
                    InsetsHelper.enableEdgeToEdge(this@WifiDirectActivity, lightStatusBar = true)
                }
            }
        })

        ThemeLogoHelper.applyThemeLogo(this, findViewById(R.id.navLogoImageView))
        ChatNetworkManager.start(this)

        if (!PermissionHelper.hasWifiDirectPermissions(this)) {
            PermissionHelper.requestMissingWifiDirectPermissions(this, LOCATION_PERMISSION_REQUEST_CODE)
        }

        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        wifiP2pManager = getSystemService(WIFI_P2P_SERVICE) as WifiP2pManager
        wifiP2pChannel = wifiP2pManager.initialize(this, mainLooper, null)
        batteryLevelReceiver = BatteryBroadcastReceiver(this, wifiP2pManager, wifiP2pChannel)

        bindViews()
        setupYourDeviceCard()
        setupTabActions()
        setupDrawerActions()
        selectTab(0)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    drawerLayout.isDrawerOpen(GravityCompat.START) -> drawerLayout.closeDrawer(GravityCompat.START)
                    currentTabIndex == 2 && historySortConfig.field == HistorySortField.DEVICES_FOLDERS && selectedHistoryFolderDevice != null -> {
                        selectedHistoryFolderDevice = null
                        refreshHistoryList()
                    }
                    currentTabIndex != 0 -> selectTab(0)
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })
    }

    private fun bindViews() {
        tabHome = findViewById(R.id.tabHome)
        tabPcSharing = findViewById(R.id.tabPcSharing)
        tabHistory = findViewById(R.id.tabHistory)
        tabChats = findViewById(R.id.tabChats)

        btnActiveTransferShortcut = findViewById(R.id.btnActiveTransferShortcut)
        btnActiveTransferShortcut?.setOnClickListener {
            if (TransferSessionManager.hasOngoingTransfer()) {
                startActivity(Intent(this, TransferProgressActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                })
            }
        }

        curvedBottomNav = findViewById(R.id.curvedBottomNav)
        curvedBottomNav.onTabSelectedListener = { tabIndex ->
            selectTab(tabIndex)
        }
        tvDrawerSaveLocationSummary = findViewById(R.id.tvDrawerSaveLocationSummary)
        updateSaveLocationSummary()

        tvHomeNearbyStatus = findViewById(R.id.tvHomeNearbyStatus)
        rvHomeNearbyDevices = findViewById(R.id.rvHomeNearbyDevices)
        rvHomeNearbyDevices.layoutManager = LinearLayoutManager(this)
        nearbyAdapter = HomeNearbyDevicesAdapter(emptyList()) { entry ->
            handleNearbyDeviceTapped(entry)
        }
        rvHomeNearbyDevices.adapter = nearbyAdapter

        rvHubHistory = findViewById(R.id.rvHubHistory)
        rvHubHistory.layoutManager = LinearLayoutManager(this)
        tvHistoryEmpty = findViewById(R.id.tvHistoryEmpty)
        tvHistorySortLabel = findViewById(R.id.tvHistorySortLabel)
        tvHistoryFolderBack = findViewById(R.id.tvHistoryFolderBack)
        pillHubHistoryAll = findViewById(R.id.pillHubHistoryAll)
        pillHubHistorySent = findViewById(R.id.pillHubHistorySent)
        pillHubHistoryReceived = findViewById(R.id.pillHubHistoryReceived)
        btnHistoryViewToggle = findViewById(R.id.btnHistoryViewToggle)

        findViewById<com.devotional.phynex.views.FloatingParticlesView>(R.id.homeParticles)?.apply {
            configure(
                com.devotional.phynex.views.FloatingParticlesView.MotionMode.HOME,
                showWatermark = true,
                theme = com.devotional.phynex.views.FloatingParticlesView.ThemeType.SHARE
            )
            setWatermarkDrawable(R.mipmap.ic_launcher_foreground)
        }
        findViewById<com.devotional.phynex.views.FloatingParticlesView>(R.id.pcParticles)?.apply {
            configure(
                com.devotional.phynex.views.FloatingParticlesView.MotionMode.HOME,
                showWatermark = true,
                theme = com.devotional.phynex.views.FloatingParticlesView.ThemeType.PC_SHARE
            )
            setWatermarkDrawable(R.mipmap.ic_launcher_foreground)
        }
        findViewById<com.devotional.phynex.views.FloatingParticlesView>(R.id.historyParticles)?.apply {
            configure(
                com.devotional.phynex.views.FloatingParticlesView.MotionMode.HOME,
                showWatermark = true,
                theme = com.devotional.phynex.views.FloatingParticlesView.ThemeType.HISTORY
            )
            setWatermarkDrawable(R.mipmap.ic_launcher_foreground)
        }
        findViewById<com.devotional.phynex.views.FloatingParticlesView>(R.id.chatsParticles)?.apply {
            configure(
                com.devotional.phynex.views.FloatingParticlesView.MotionMode.HOME,
                showWatermark = true,
                theme = com.devotional.phynex.views.FloatingParticlesView.ThemeType.CHATS
            )
            setWatermarkDrawable(R.mipmap.ic_launcher_foreground)
        }

        rvHubChats = findViewById(R.id.rvHubChats)
        rvHubChats.layoutManager = LinearLayoutManager(this)
        tvChatsEmpty = findViewById(R.id.tvChatsEmpty)
        etHubChatSearch = findViewById(R.id.etHubChatSearch)
        val layoutHubChatSearch = findViewById<View>(R.id.layoutHubChatSearch)
        findViewById<View>(R.id.btnHubChatSearchToggle)?.setOnClickListener {
            val opening = layoutHubChatSearch.visibility != View.VISIBLE
            layoutHubChatSearch.visibility = if (opening) View.VISIBLE else View.GONE
            if (opening) {
                etHubChatSearch.requestFocus()
            } else {
                etHubChatSearch.setText("")
                chatSearchQuery = ""
                refreshPcAndChatData()
            }
        }
        pillChatAll = findViewById(R.id.pillChatAll)
        pillChatUnread = findViewById(R.id.pillChatUnread)
        pillChatMobiles = findViewById(R.id.pillChatMobiles)
        pillChatPcs = findViewById(R.id.pillChatPcs)
        tvPcTabLocalIp = findViewById(R.id.tvPcTabLocalIp)
        rvDiscoveredPcs = findViewById(R.id.rvDiscoveredPcs)
        tvDiscoveredPcsEmpty = findViewById(R.id.tvDiscoveredPcsEmpty)
        rvDiscoveredPcs.layoutManager = LinearLayoutManager(this)
        pcDevicesAdapter = ReceiverSelectionAdapter(emptyList()) { chosenPc ->
            val intent = Intent(this, FileSenderActivity::class.java).apply {
                putExtra("extra_prefer_pc", true)
                putExtra("extra_target_peer_id", chosenPc.deviceId)
                putExtra("extra_target_peer_ip", chosenPc.ipAddress)
                putExtra("extra_target_peer_name", chosenPc.deviceName)
            }
            startActivity(intent)
        }
        rvDiscoveredPcs.adapter = pcDevicesAdapter

        chatsAdapter = ChatDevicesAdapter(emptyList()) { peer ->
            val intent = Intent(this, ChatRoomActivity::class.java).apply {
                putExtra(ChatRoomActivity.EXTRA_PEER_ID, peer.deviceId)
                putExtra(ChatRoomActivity.EXTRA_PEER_NAME, peer.deviceName)
                putExtra(ChatRoomActivity.EXTRA_PEER_TYPE, peer.deviceType.name)
            }
            startActivity(intent)
        }
        rvHubChats.adapter = chatsAdapter
    }

    private fun setupYourDeviceCard() {
        val localName = PeerTransferHelper.getLocalDeviceName(this)
        val initial = localName.firstOrNull()?.uppercaseChar()?.toString() ?: "T"
        val modelText = listOf(Build.MANUFACTURER, Build.MODEL)
            .filter { !it.isNullOrBlank() }
            .joinToString(" ")
            .trim()
            .ifEmpty { "Android" }

        findViewById<TextView>(R.id.tvDeviceInitial).text = initial
        findViewById<TextView>(R.id.tvMyDeviceName).text = localName
        findViewById<TextView>(R.id.tvMyDeviceModel).text = modelText

        findViewById<View>(R.id.cardYourDevice).setOnClickListener {
            openWifiDirectSettings()
        }
    }

    private fun setupTabActions() {
        findViewById<ImageButton>(R.id.btnOpenDrawer).setOnClickListener {
            drawerLayout.openDrawer(GravityCompat.START)
        }

        setupGestures()

        // Home Tab Actions (Mobile <-> Mobile) with icon zoom effect (no gray hover circle)
        attachZoomTapEffect(findViewById(R.id.btnHomeSend), findViewById(R.id.ivHomeSendIcon))
        findViewById<View>(R.id.btnHomeSend).setOnClickListener {
            startActivity(Intent(this, FileSenderActivity::class.java))
        }
        attachZoomTapEffect(findViewById(R.id.btnHomeReceive), findViewById(R.id.ivHomeReceiveIcon))
        findViewById<View>(R.id.btnHomeReceive).setOnClickListener {
            startActivity(Intent(this, FileReceiverActivity::class.java))
        }
        val btnScanNearby = findViewById<ImageButton>(R.id.btnHomeScanNearby)
        attachZoomTapEffect(btnScanNearby, btnScanNearby)
        btnScanNearby.setOnClickListener {
            btnScanNearby.animate().rotationBy(360f).setDuration(420).start()
            discoverWfdPeers(showToastOnFail = true)
            ChatNetworkManager.triggerImmediateDiscovery()
            refreshHomeNearbyDevices()
        }

        // PC Sharing Tab Actions (Red Send & Receive) with icon zoom effect
        attachZoomTapEffect(findViewById(R.id.btnPcSend), findViewById(R.id.ivPcSendIcon))
        findViewById<View>(R.id.btnPcSend).setOnClickListener {
            val intent = Intent(this, FileSenderActivity::class.java).apply {
                putExtra("extra_prefer_pc", true)
            }
            startActivity(intent)
        }
        attachZoomTapEffect(findViewById(R.id.btnPcReceive), findViewById(R.id.ivPcReceiveIcon))
        findViewById<View>(R.id.btnPcReceive).setOnClickListener {
            val intent = Intent(this, FileReceiverActivity::class.java).apply {
                putExtra("extra_prefer_pc", true)
            }
            startActivity(intent)
        }
        findViewById<View>(R.id.btnPcScan).setOnClickListener {
            ChatNetworkManager.triggerImmediateDiscovery()
            refreshPcAndChatData()
            Toast.makeText(this, "Scanning for PCs on Wi-Fi...", Toast.LENGTH_SHORT).show()
        }
        findViewById<View>(R.id.btnPcManualIp).visibility = View.GONE

        // History Tab Filter Pills, Sort & Folder Navigation
        pillHubHistoryAll.setOnClickListener {
            historyFilterMode = HistoryFilterMode.ALL
            refreshHistoryList()
        }
        pillHubHistorySent.setOnClickListener {
            historyFilterMode = HistoryFilterMode.SENT
            refreshHistoryList()
        }
        pillHubHistoryReceived.setOnClickListener {
            historyFilterMode = HistoryFilterMode.RECEIVED
            refreshHistoryList()
        }
        btnHistoryViewToggle.setOnClickListener {
            historyZoomModeIndex = (historyZoomModeIndex + 1) % historyModeLabels.size
            isHistoryGridMode = historyZoomModeIndex <= 4
            btnHistoryViewToggle.setImageResource(
                if (isHistoryGridMode) R.drawable.ic_m3_list else R.drawable.ic_m3_grid
            )
            refreshHistoryList()
        }
        historyScaleDetector = android.view.ScaleGestureDetector(this, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {
                historyScaleAccumulator *= detector.scaleFactor
                if (historyScaleAccumulator >= 1.18f) {
                    historyScaleAccumulator = 1.0f
                    historyZoomModeIndex = (historyZoomModeIndex - 1).coerceAtLeast(0)
                    isHistoryGridMode = historyZoomModeIndex <= 4
                    refreshHistoryList()
                    return true
                } else if (historyScaleAccumulator <= 0.85f) {
                    historyScaleAccumulator = 1.0f
                    historyZoomModeIndex = (historyZoomModeIndex + 1).coerceAtMost(historyModeLabels.lastIndex)
                    isHistoryGridMode = historyZoomModeIndex <= 4
                    refreshHistoryList()
                    return true
                }
                return false
            }
        })
        rvHubHistory.setOnTouchListener { _, event ->
            if (event.pointerCount >= 2) {
                historyScaleDetector.onTouchEvent(event)
            } else false
        }
        findViewById<ImageButton>(R.id.btnHistorySort).setOnClickListener {
            showHistorySortDialog()
        }
        tvHistoryFolderBack.setOnClickListener {
            selectedHistoryFolderDevice = null
            refreshHistoryList()
        }

        // WhatsApp Mobile Style Chat Search & Filter Pills
        etHubChatSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                chatSearchQuery = s?.toString()?.trim().orEmpty()
                refreshPcAndChatData()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        pillChatAll.setOnClickListener { chatFilterMode = "ALL"; refreshPcAndChatData() }
        pillChatUnread.setOnClickListener { chatFilterMode = "UNREAD"; refreshPcAndChatData() }
        pillChatMobiles.setOnClickListener { chatFilterMode = "MOBILE"; refreshPcAndChatData() }
        pillChatPcs.setOnClickListener { chatFilterMode = "PC"; refreshPcAndChatData() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachZoomTapEffect(container: View, zoomTarget: View) {
        container.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    zoomTarget.animate()
                        .scaleX(1.15f)
                        .scaleY(1.15f)
                        .setDuration(120)
                        .setInterpolator(OvershootInterpolator(1.6f))
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    zoomTarget.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .setDuration(150)
                        .setInterpolator(OvershootInterpolator(1.2f))
                        .start()
                }
            }
            false
        }
    }

    private fun setupDrawerActions() {
        findViewById<Button>(R.id.btnWifiDirect).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            openWifiDirectSettings()
        }
        findViewById<Button>(R.id.btnNavSaveLocation).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            showSaveLocationSettingsDialog()
        }
        findViewById<Button>(R.id.btnTrustedDevices).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(Intent(this, TrustedDevicesActivity::class.java))
        }
        val btnTheme = findViewById<com.google.android.material.button.MaterialButton>(R.id.btnNavThemeToggle)
        btnTheme.text = ThemeLogoHelper.getThemeLabel(this)
        btnTheme.setOnClickListener {
            ThemeLogoHelper.toggleTheme(this)
            btnTheme.text = ThemeLogoHelper.getThemeLabel(this)
        }
        findViewById<Button>(R.id.btnNavGrantPermissions).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            checkAndRequestPermissions()
        }
        findViewById<Button>(R.id.btnNavCheckLocation).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            if (PermissionHelper.isAndroid13OrAbove()) {
                showToast("Android 13+: Location is NOT required for Wi-Fi Direct!")
            } else if (arePermissionsGranted()) {
                getCurrentLocationAndShow()
            } else {
                showToast("Please grant permissions using the button above.")
            }
        }
        findViewById<Button>(R.id.btnNavTargetHub).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            selectTab(0)
        }
        findViewById<Button>(R.id.btnNavPrivacyPolicy).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(Intent(this, LegalPolicyActivity::class.java))
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val activeParticleView = when (currentTabIndex) {
            0 -> findViewById<com.devotional.phynex.views.FloatingParticlesView>(R.id.homeParticles)
            1 -> findViewById<com.devotional.phynex.views.FloatingParticlesView>(R.id.pcParticles)
            2 -> findViewById<com.devotional.phynex.views.FloatingParticlesView>(R.id.historyParticles)
            3 -> findViewById<com.devotional.phynex.views.FloatingParticlesView>(R.id.chatsParticles)
            else -> null
        }
        val active = ev.actionMasked == MotionEvent.ACTION_DOWN || ev.actionMasked == MotionEvent.ACTION_MOVE
        activeParticleView?.updateTouchPoint(ev.rawX, ev.rawY, active)
        if (::gestureDetector.isInitialized) {
            gestureDetector.onTouchEvent(ev)
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun dpToPx(dp: Int): Float = dp * resources.displayMetrics.density

    private fun setupGestures() {
        val swipeThresholdVelocity = 250
        val minSwipeDistance = dpToPx(48)

        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                if (::drawerLayout.isInitialized && drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    return false
                }
                val diffX = e2.x - e1.x
                val diffY = e2.y - e1.y
                val absDiffX = Math.abs(diffX)
                val absDiffY = Math.abs(diffY)

                if (absDiffX > absDiffY * 1.35f && absDiffX > minSwipeDistance && Math.abs(velocityX) > swipeThresholdVelocity) {
                    if (diffX < 0) {
                        // Swiped right-to-left -> Next tab
                        if (currentTabIndex < 3) {
                            selectTab(currentTabIndex + 1)
                            return true
                        }
                    } else {
                        // Swiped left-to-right -> Previous tab, or open drawer from Home
                        if (currentTabIndex > 0) {
                            selectTab(currentTabIndex - 1)
                            return true
                        } else {
                            drawerLayout.openDrawer(GravityCompat.START)
                            return true
                        }
                    }
                }
                return false
            }
        })
    }

    private fun selectTab(index: Int) {
        currentTabIndex = index

        tabHome.visibility = if (index == 0) View.VISIBLE else View.GONE
        tabPcSharing.visibility = if (index == 1) View.VISIBLE else View.GONE
        tabHistory.visibility = if (index == 2) View.VISIBLE else View.GONE
        tabChats.visibility = if (index == 3) View.VISIBLE else View.GONE

        curvedBottomNav.setSelectedTab(index, animate = true)

        when (index) {
            0 -> {
                discoverWfdPeers(showToastOnFail = false)
                refreshHomeNearbyDevices()
            }
            1 -> {
                ChatNetworkManager.triggerImmediateDiscovery()
                refreshPcAndChatData()
            }
            2 -> refreshHistoryList()
            3 -> {
                ChatNetworkManager.triggerImmediateDiscovery()
                refreshPcAndChatData()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun discoverWfdPeers(showToastOnFail: Boolean) {
        if (!PermissionHelper.hasWifiDirectPermissions(this)) {
            refreshHomeNearbyDevices("Grant Wi-Fi Direct / Location permission to scan nearby phones")
            return
        }
        try {
            if (showToastOnFail) {
                tvHomeNearbyStatus.text = "Scanning nearby Wi-Fi Direct phones..."
            }
            wifiP2pManager.discoverPeers(wifiP2pChannel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    requestWfdPeers()
                }

                override fun onFailure(reason: Int) {
                    if (showToastOnFail) {
                        val msg = when (reason) {
                            WifiP2pManager.P2P_UNSUPPORTED -> "Wi-Fi Direct not supported on this device"
                            WifiP2pManager.BUSY -> "Wi-Fi Direct busy — try again in a moment"
                            else -> "Turn on Wi-Fi to discover nearby phones"
                        }
                        showToast(msg)
                        tvHomeNearbyStatus.text = msg
                    }
                    requestWfdPeers()
                }
            })
        } catch (_: SecurityException) {
            refreshHomeNearbyDevices("Grant Wi-Fi Direct permission to scan nearby phones")
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestWfdPeers() {
        if (!PermissionHelper.hasWifiDirectPermissions(this)) {
            refreshHomeNearbyDevices()
            return
        }
        try {
            wifiP2pManager.requestPeers(wifiP2pChannel) { peerList ->
                discoveredWfdDevices = peerList?.deviceList?.toList().orEmpty()
                runOnUiThread {
                    refreshHomeNearbyDevices()
                }
            }
        } catch (_: SecurityException) {
            refreshHomeNearbyDevices()
        }
    }

    private fun refreshHomeNearbyDevices(customStatus: String? = null) {
        if (!::nearbyAdapter.isInitialized) return
        val entries = mutableListOf<HomeNearbyEntry>()
        val seenNames = HashSet<String>()

        for (wfd in discoveredWfdDevices) {
            val nameKey = (wfd.deviceName ?: wfd.deviceAddress).lowercase()
            // Android devices only in Home! Laptop/PC devices belong exclusively to PC Share tab
            val isPc = nameKey.contains("pc") || nameKey.contains("laptop") ||
                       nameKey.contains("windows") || nameKey.contains("desktop") ||
                       nameKey.contains("desk")
            if (isPc) continue
            seenNames.add(nameKey)
            entries.add(HomeNearbyEntry.WifiDirectEntry(wfd))
        }

        nearbyAdapter.submitList(entries)
        if (!customStatus.isNullOrBlank()) {
            tvHomeNearbyStatus.visibility = View.VISIBLE
            tvHomeNearbyStatus.text = customStatus
            rvHomeNearbyDevices.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
        } else if (entries.isEmpty()) {
            tvHomeNearbyStatus.visibility = View.VISIBLE
            tvHomeNearbyStatus.text = "No nearby devices found"
            rvHomeNearbyDevices.visibility = View.GONE
        } else {
            tvHomeNearbyStatus.visibility = View.GONE
            rvHomeNearbyDevices.visibility = View.VISIBLE
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleNearbyDeviceTapped(entry: HomeNearbyEntry) {
        when (entry) {
            is HomeNearbyEntry.WifiDirectEntry -> {
                val dev = entry.device
                val label = dev.deviceName?.ifBlank { dev.deviceAddress } ?: "device"
                when (dev.status) {
                    WifiP2pDevice.CONNECTED -> {
                        AlertDialog.Builder(this)
                            .setTitle("Connected to $label")
                            .setMessage("This phone is connected over Wi-Fi Direct. Do you want to send files or disconnect?")
                            .setPositiveButton("Send Files") { _, _ ->
                                startActivity(Intent(this, FileSenderActivity::class.java))
                            }
                            .setNegativeButton("Disconnect") { _, _ ->
                                wifiP2pManager.removeGroup(wifiP2pChannel, object : WifiP2pManager.ActionListener {
                                    override fun onSuccess() {
                                        showToast("Disconnected from $label")
                                        discoverWfdPeers(showToastOnFail = false)
                                    }

                                    override fun onFailure(reason: Int) {
                                        showToast("Could not disconnect right now")
                                    }
                                })
                            }
                            .setNeutralButton("Close", null)
                            .show()
                    }
                    WifiP2pDevice.INVITED -> {
                        wifiP2pManager.cancelConnect(wifiP2pChannel, object : WifiP2pManager.ActionListener {
                            override fun onSuccess() {
                                showToast("Cancelled invitation to $label")
                                requestWfdPeers()
                            }

                            override fun onFailure(reason: Int) {
                                showToast("Waiting for $label to accept...")
                            }
                        })
                    }
                    else -> {
                        val config = WifiP2pConfig().apply {
                            deviceAddress = dev.deviceAddress
                        }
                        showToast("Connecting to $label...")
                        try {
                            wifiP2pManager.connect(wifiP2pChannel, config, object : WifiP2pManager.ActionListener {
                                override fun onSuccess() {
                                    showToast("Connection invite sent to $label")
                                    requestWfdPeers()
                                }

                                override fun onFailure(reason: Int) {
                                    showToast("Connection failed ($reason). Try again or open Target on the other phone.")
                                    requestWfdPeers()
                                }
                            })
                        } catch (_: SecurityException) {
                            checkAndRequestPermissions()
                        }
                    }
                }
            }

            is HomeNearbyEntry.LanEntry -> {
                val p = entry.peer
                showToast("Connecting to ${p.deviceName}...")
                ChatNetworkManager.probeAndSyncPeer(p.ipAddress) { ok, message ->
                    showToast(message)
                    if (ok) refreshHomeNearbyDevices()
                }
            }
        }
    }

    private fun updateSaveLocationSummary() {
        if (::tvDrawerSaveLocationSummary.isInitialized) {
            tvDrawerSaveLocationSummary.text = SaveLocationManager.getDisplaySummary(this)
        }
    }

    private fun showSaveLocationSettingsDialog() {
        val currentMode = SaveLocationManager.getMode(this)
        val options = arrayOf(
            "Default (Downloads/Target)",
            "Ask every time when receiving",
            "Locate (Choose custom folder...)"
        )
        val checkedIdx = when (currentMode) {
            SaveLocationMode.DEFAULT -> 0
            SaveLocationMode.ASK -> 1
            SaveLocationMode.CUSTOM -> 2
        }
        AlertDialog.Builder(this)
            .setTitle("Where to Save Received Files")
            .setSingleChoiceItems(options, checkedIdx) { dialog, which ->
                when (which) {
                    0 -> {
                        SaveLocationManager.setMode(this, SaveLocationMode.DEFAULT)
                        updateSaveLocationSummary()
                        showToast("Saved files go to Downloads/Target")
                        dialog.dismiss()
                    }
                    1 -> {
                        SaveLocationManager.setMode(this, SaveLocationMode.ASK)
                        updateSaveLocationSummary()
                        showToast("Target will ask where to save every time")
                        dialog.dismiss()
                    }
                    2 -> {
                        dialog.dismiss()
                        pickCustomSaveFolderLauncher.launch(null)
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showHistorySortDialog() {
        val anchor = findViewById<View>(R.id.btnHistorySort) ?: findViewById(R.id.curvedBottomNav)
        HistorySortDialogHelper.show(anchor, this, historySortConfig) { updated ->
            historySortConfig = updated
            if (updated.field != HistorySortField.DEVICES_FOLDERS) {
                selectedHistoryFolderDevice = null
            }
            refreshHistoryList()
        }
    }

    private fun updateHistoryFilterPills() {
        val activeTextColor = ContextCompat.getColor(this, R.color.nav_active_pill_text)
        val inactiveColor = ContextCompat.getColor(this, R.color.screen_secondary_text)
        val pills = listOf(
            HistoryFilterMode.ALL to pillHubHistoryAll,
            HistoryFilterMode.SENT to pillHubHistorySent,
            HistoryFilterMode.RECEIVED to pillHubHistoryReceived
        )
        for ((mode, pill) in pills) {
            val active = mode == historyFilterMode
            pill.setBackgroundResource(
                if (active) R.drawable.bg_pill_active_blue else R.drawable.bg_pill_inactive_soft
            )
            pill.setTextColor(if (active) activeTextColor else inactiveColor)
        }
    }

    private fun refreshHistoryList() {
        updateHistoryFilterPills()
        val sharedPreferences = getSharedPreferences("file_history", MODE_PRIVATE)
        val historyListJson = sharedPreferences.getString("history_list", "[]")
        val items = Gson().fromJson(historyListJson, Array<HistoryItem>::class.java)?.toList() ?: emptyList()

        val rows = HistorySortHelper.buildRows(items, historySortConfig, selectedHistoryFolderDevice, historyFilterMode)
        val folderOpen = historySortConfig.field == HistorySortField.DEVICES_FOLDERS && selectedHistoryFolderDevice != null
        tvHistoryFolderBack.visibility = if (folderOpen) View.VISIBLE else View.GONE
        tvHistorySortLabel.text = if (folderOpen) {
            val dirText = if (historySortConfig.ascending) "Oldest first" else "Newest first"
            "Folder: $selectedHistoryFolderDevice ($dirText) • ${historyModeLabels[historyZoomModeIndex]}"
        } else {
            "Sorted by: ${historySortConfig.displayLabel()} • ${historyModeLabels[historyZoomModeIndex]}"
        }

        if (rows.isEmpty()) {
            tvHistoryEmpty.visibility = View.VISIBLE
            rvHubHistory.visibility = View.GONE
        } else {
            tvHistoryEmpty.visibility = View.GONE
            rvHubHistory.visibility = View.VISIBLE
            val adapter = TransferHistoryAdapter(
                rows = rows,
                onFileClick = { item -> FileTypeHelper.openHistoryItem(this, item) },
                onFolderClick = { deviceName ->
                    selectedHistoryFolderDevice = deviceName
                    refreshHistoryList()
                }
            ).apply {
                isGridMode = isHistoryGridMode
            }
            if (isHistoryGridMode) {
                val span = when (historyZoomModeIndex) {
                    0 -> 1
                    1 -> 2
                    2 -> 3
                    3 -> 4
                    else -> 2
                }
                val glm = androidx.recyclerview.widget.GridLayoutManager(this, span)
                glm.spanSizeLookup = object : androidx.recyclerview.widget.GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int {
                        val vt = adapter.getItemViewType(position)
                        return if (vt == TransferHistoryAdapter.TYPE_FILE) 1 else span
                    }
                }
                rvHubHistory.layoutManager = glm
            } else {
                rvHubHistory.layoutManager = LinearLayoutManager(this)
            }
            rvHubHistory.adapter = adapter
        }
    }

    private fun updateChatFilterPills() {
        val activeTextColor = ContextCompat.getColor(this, R.color.nav_active_pill_text)
        val inactiveColor = ContextCompat.getColor(this, R.color.screen_secondary_text)
        val mapping = listOf(
            "ALL" to pillChatAll,
            "UNREAD" to pillChatUnread,
            "MOBILE" to pillChatMobiles,
            "PC" to pillChatPcs
        )
        for ((mode, pill) in mapping) {
            val active = chatFilterMode == mode
            pill.setBackgroundResource(
                if (active) R.drawable.bg_pill_active_blue else R.drawable.bg_pill_inactive_soft
            )
            pill.setTextColor(if (active) activeTextColor else inactiveColor)
        }
    }

    private fun refreshPcAndChatData() {
        val ifDetector = com.devotional.phynex.engine.ConnectionManager.getInstance(this).interfaces
        val hotspotIfs = ifDetector.getActiveHotspotInterfaces(this)
        val ipStr = if (hotspotIfs.isEmpty()) {
            "Turn on Phone Hotspot & connect Laptop Wi-Fi to share with PC"
        } else {
            "Hotspot Active (${hotspotIfs.first().ipAddress}) • Ready for Laptop Wi-Fi"
        }
        tvPcTabLocalIp.text = ipStr

        val allPeers = ChatRepository.getAllPeers(this)
            .filter { it.deviceId != ChatRepository.WAIT_CHANNEL_ID }

        val pcPeers = allPeers.filter {
            it.deviceType == DeviceType.PC && ifDetector.isHotspotIpAllowedForPc(this, it.ipAddress)
        }
        pcDevicesAdapter.submitList(pcPeers)
        tvDiscoveredPcsEmpty.visibility = if (pcPeers.isEmpty()) View.VISIBLE else View.GONE
        rvDiscoveredPcs.visibility = if (pcPeers.isEmpty()) View.GONE else View.VISIBLE

        updateChatFilterPills()
        val filteredChats = allPeers.filter { peer ->
            val modeOk = when (chatFilterMode) {
                "UNREAD" -> ChatRepository.getUnreadCount(peer.deviceId) > 0
                "MOBILE" -> peer.deviceType == DeviceType.MOBILE
                "PC" -> peer.deviceType == DeviceType.PC
                else -> true
            }
            if (!modeOk) return@filter false
            if (chatSearchQuery.isBlank()) return@filter true
            val lastText = ChatRepository.getLastMessage(this, peer.deviceId)?.text.orEmpty()
            peer.deviceName.contains(chatSearchQuery, ignoreCase = true) ||
                lastText.contains(chatSearchQuery, ignoreCase = true)
        }
        chatsAdapter.submitList(filteredChats)
        tvChatsEmpty.visibility = if (filteredChats.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun openWifiDirectSettings() {
        val candidates = listOf(
            Intent("com.samsung.settings.WIFI_DIRECT_SETTINGS"),
            Intent(Intent.ACTION_MAIN).apply {
                component = ComponentName(
                    "com.android.settings",
                    "com.android.settings.Settings\$WifiP2pSettingsActivity"
                )
            },
            Intent(Settings.ACTION_WIFI_IP_SETTINGS),
            Intent(Settings.ACTION_WIFI_SETTINGS)
        )
        for (intent in candidates) {
            try {
                startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
        showToast("Unable to open Wi-Fi Direct settings.")
    }

    private fun checkAndRequestPermissions() {
        PermissionHelper.ensureWifiDirectReady(this, LOCATION_PERMISSION_REQUEST_CODE) {
            showToast(
                if (PermissionHelper.isAndroid13OrAbove()) {
                    "Permissions granted (Location not needed on Android 13+)"
                } else {
                    "Permissions & Location ready"
                }
            )
            discoverWfdPeers(showToastOnFail = false)
        }
    }

    private fun arePermissionsGranted(): Boolean {
        return PermissionHelper.hasWifiDirectPermissions(this) &&
            PermissionHelper.isLocationServiceEnabled(this)
    }

    private fun getCurrentLocationAndShow() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED ||
            ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            showToast("Permissions are required to access location.")
            return
        }
        fusedLocationClient.lastLocation.addOnSuccessListener { location ->
            if (location != null) {
                val latitude = location.latitude
                val longitude = location.longitude
                showToast("Location: $latitude, $longitude")
                val uri = "geo:$latitude,$longitude"
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage("com.google.android.apps.maps")
                if (intent.resolveActivity(packageManager) != null) {
                    startActivity(intent)
                } else {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps?q=$latitude,$longitude")))
                }
            } else {
                showToast("Unable to retrieve location.")
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LOCATION_PERMISSION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                showToast("Permissions granted.")
                discoverWfdPeers(showToastOnFail = false)
            }
        }
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(batteryLevelReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val p2pFilter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(wifiDirectReceiver, p2pFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(wifiDirectReceiver, p2pFilter)
        }
        p2pReceiverRegistered = true

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && PermissionHelper.hasWifiDirectPermissions(this)) {
            try {
                wifiP2pManager.requestDeviceInfo(wifiP2pChannel) { dev ->
                    PeerTransferHelper.saveWfdDeviceName(this, dev?.deviceName)
                    runOnUiThread { setupYourDeviceCard() }
                }
            } catch (_: SecurityException) {
            }
        }

        ChatNetworkManager.addListener(this)
        TransferSessionManager.addListener(activeTransferListener)
        updateActiveTransferShortcut()
        updateChatsBadge()
        refreshPcAndChatData()
        discoverWfdPeers(showToastOnFail = false)
        if (currentTabIndex == 2) refreshHistoryList()
    }

    override fun onStop() {
        TransferSessionManager.removeListener(activeTransferListener)
        ChatNetworkManager.removeListener(this)
        super.onStop()
        unregisterReceiver(batteryLevelReceiver)
        if (p2pReceiverRegistered) {
            try {
                unregisterReceiver(wifiDirectReceiver)
            } catch (_: Exception) {
            }
            p2pReceiverRegistered = false
        }
    }

    override fun onPeersUpdated() {
        updateChatsBadge()
        refreshPcAndChatData()
        refreshHomeNearbyDevices()
    }

    override fun onMessageReceived(message: ChatMessage) {
        updateChatsBadge()
        refreshPcAndChatData()
    }

    override fun onMessageStatusChanged(conversationId: String) {
        refreshPcAndChatData()
    }

    private fun updateActiveTransferShortcut() {
        val btn = btnActiveTransferShortcut ?: return
        val ongoing = TransferSessionManager.hasOngoingTransfer()
        btn.visibility = if (ongoing) View.VISIBLE else View.GONE
        if (ongoing) {
            val isPc = TransferSessionManager.snapshot().isPcSession
            btn.setColorFilter(if (isPc) 0xFFEF4444.toInt() else 0xFF1A84FF.toInt())
        }
    }

    private fun updateChatsBadge() {
        val total = ChatRepository.getTotalUnreadCount()
        if (::curvedBottomNav.isInitialized) {
            curvedBottomNav.setChatsBadge(total)
        }
    }
}
