package com.devotional.phynex.engine

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import android.util.Log
import com.devotional.phynex.FileActivity.PeerTransferHelper

data class WifiDirectState(
    val isHardwareSupported: Boolean = false,
    val isGroupFormed: Boolean = false,
    val isGroupOwner: Boolean = false,
    val groupOwnerIp: String = "",
    val localP2pIp: String = ""
)

class WifiDirectManager(private val context: Context) {

    private var manager: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null
    private var receiver: BroadcastReceiver? = null

    @Volatile
    var currentState: WifiDirectState = WifiDirectState()
        private set

    fun start(onGroupConnected: (WifiDirectState) -> Unit) {
        val appCtx = context.applicationContext
        val mgr = appCtx.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
        manager = mgr
        if (mgr == null) {
            currentState = WifiDirectState(isHardwareSupported = false)
            return
        }
        channel = mgr.initialize(appCtx, Looper.getMainLooper(), null)
        currentState = currentState.copy(isHardwareSupported = true)

        val br = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION) {
                    refreshConnectionInfo(onGroupConnected)
                }
            }
        }
        receiver = br
        try {
            appCtx.registerReceiver(br, IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION))
        } catch (e: Exception) {
            Log.w("WifiDirectManager", "Receiver register failed: ${e.message}")
        }
        refreshConnectionInfo(onGroupConnected)
    }

    @SuppressLint("MissingPermission")
    fun refreshConnectionInfo(onResult: ((WifiDirectState) -> Unit)? = null) {
        val mgr = manager ?: return
        val ch = channel ?: return
        try {
            mgr.requestConnectionInfo(ch) { info: WifiP2pInfo? ->
                val formed = info != null && info.groupFormed
                val goIp = info?.groupOwnerAddress?.hostAddress.orEmpty()
                val localIp = PeerTransferHelper.getWifiDirectIpAddress().orEmpty()
                val state = WifiDirectState(
                    isHardwareSupported = true,
                    isGroupFormed = formed,
                    isGroupOwner = info?.isGroupOwner == true,
                    groupOwnerIp = goIp,
                    localP2pIp = localIp
                )
                currentState = state
                onResult?.invoke(state)
            }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    fun discoverPeers(onStatus: (Boolean) -> Unit) {
        val mgr = manager
        val ch = channel
        if (mgr == null || ch == null) {
            onStatus(false)
            return
        }
        try {
            mgr.discoverPeers(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = onStatus(true)
                override fun onFailure(reason: Int) = onStatus(false)
            })
        } catch (_: SecurityException) {
            onStatus(false)
        }
    }

    fun release() {
        val appCtx = context.applicationContext
        receiver?.let {
            try {
                appCtx.unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        receiver = null
    }
}
