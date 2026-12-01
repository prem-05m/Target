package com.devotional.phynex

import android.Manifest
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.p2p.WifiP2pManager
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.devotional.phynex.ChatActivity.ChatDevicesActivity
import com.devotional.phynex.ChatActivity.ChatMessage
import com.devotional.phynex.ChatActivity.ChatNetworkManager
import com.devotional.phynex.ChatActivity.ChatRepository
import com.devotional.phynex.receivers.BatteryBroadcastReceiver

/**
 * @Author: dawidolko
 * @Date: 26.11.2024
 *
 * @Desc: Main app activity with the menu and basic navigation between sections.
 */

class MainActivity : AppCompatActivity(), ChatNetworkManager.Listener {

    private val LOCATION_PERMISSION_REQUEST_CODE = 1001
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var batteryLevelReceiver: BatteryBroadcastReceiver
    private var tvMainChatsBadge: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        supportActionBar?.title = "TARGET"
        ThemeLogoHelper.applyThemeLogo(this, findViewById(R.id.logoImageView))
        ChatNetworkManager.start(this)

        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)

        val wifiP2pManager = getSystemService(WIFI_P2P_SERVICE) as WifiP2pManager
        val wifiP2pChannel = wifiP2pManager.initialize(this, mainLooper, null)
        batteryLevelReceiver = BatteryBroadcastReceiver(this, wifiP2pManager, wifiP2pChannel)

        val grantPermissionsButton = findViewById<Button>(R.id.grantPermissionsButton)
        val checkLocationButton = findViewById<Button>(R.id.checkLocationButton)
        val wifiDirectButton = findViewById<Button>(R.id.wifiDirectButton)
        val btnMainChatsContainer = findViewById<View>(R.id.btnMainChatsContainer)
        tvMainChatsBadge = findViewById(R.id.tvMainChatsBadge)

        btnMainChatsContainer.setOnClickListener {
            startActivity(Intent(this, ChatDevicesActivity::class.java))
        }

        grantPermissionsButton.setOnClickListener {
            checkAndRequestPermissions()
        }

        checkLocationButton.setOnClickListener {
            if (PermissionHelper.isAndroid13OrAbove()) {
                showToast("Android 13+: Location is NOT required for Wi-Fi Direct!")
            } else if (arePermissionsGranted()) {
                getCurrentLocationAndShow()
            } else {
                showToast("Please grant permissions using the button above.")
            }
        }

        wifiDirectButton.setOnClickListener {
            PermissionHelper.ensureWifiDirectReady(this, LOCATION_PERMISSION_REQUEST_CODE) {
                val intent = Intent(this, WifiDirectActivity::class.java)
                startActivity(intent)
            }
        }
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
        }
    }

    private fun arePermissionsGranted(): Boolean {
        return PermissionHelper.hasWifiDirectPermissions(this) &&
            PermissionHelper.isLocationServiceEnabled(this)
    }

    private fun getCurrentLocationAndShow() {
        if (ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED || ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            showToast("Permissions are required to access location.")
            return
        }

        fusedLocationClient.lastLocation.addOnSuccessListener { location ->
            if (location != null) {
                val latitude = location.latitude
                val longitude = location.longitude
                val locationMessage = "Location: $latitude, $longitude"
                showToast(locationMessage)
                openGoogleMaps(latitude, longitude)
            } else {
                showToast("Unable to retrieve location.")
            }
        }
    }

    private fun openGoogleMaps(latitude: Double, longitude: Double) {
        val uri = "geo:$latitude,$longitude"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        intent.setPackage("com.google.android.apps.maps")

        if (intent.resolveActivity(packageManager) != null) {
            startActivity(intent)
        } else {
            val webUri = "https://www.google.com/maps?q=$latitude,$longitude"
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(webUri))
            startActivity(webIntent)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LOCATION_PERMISSION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                showToast("Permissions granted. You can now check location.")
            } else {
                showToast("Permissions denied.")
            }
        }
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        registerReceiver(batteryLevelReceiver, filter)
        ChatNetworkManager.addListener(this)
        updateChatsBadge()
    }

    override fun onStop() {
        ChatNetworkManager.removeListener(this)
        super.onStop()
        unregisterReceiver(batteryLevelReceiver)
    }

    override fun onPeersUpdated() = updateChatsBadge()
    override fun onMessageReceived(message: ChatMessage) = updateChatsBadge()

    private fun updateChatsBadge() {
        val total = ChatRepository.getTotalUnreadCount()
        tvMainChatsBadge?.apply {
            if (total > 0) {
                visibility = View.VISIBLE
                text = if (total > 99) "99+" else total.toString()
            } else {
                visibility = View.GONE
            }
        }
    }
}
