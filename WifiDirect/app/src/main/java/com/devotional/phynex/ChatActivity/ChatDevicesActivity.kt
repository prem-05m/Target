package com.devotional.phynex.ChatActivity

import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.devotional.phynex.R

class ChatDevicesActivity : AppCompatActivity(), ChatNetworkManager.Listener {

    private lateinit var rvChatDevices: RecyclerView
    private lateinit var tvEmptyChats: TextView
    private lateinit var adapter: ChatDevicesAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_chat_devices)

        supportActionBar?.apply {
            title = "CHATS"
            setDisplayHomeAsUpEnabled(true)
        }

        ChatNetworkManager.start(this)

        tvEmptyChats = findViewById(R.id.tvEmptyChats)
        rvChatDevices = findViewById(R.id.rvChatDevices)
        rvChatDevices.layoutManager = LinearLayoutManager(this)

        adapter = ChatDevicesAdapter(emptyList()) { peer ->
            val intent = Intent(this, ChatRoomActivity::class.java).apply {
                putExtra(ChatRoomActivity.EXTRA_PEER_ID, peer.deviceId)
                putExtra(ChatRoomActivity.EXTRA_PEER_NAME, peer.deviceName)
                putExtra(ChatRoomActivity.EXTRA_PEER_TYPE, peer.deviceType.name)
            }
            startActivity(intent)
        }
        rvChatDevices.adapter = adapter
        refreshUi()
    }

    override fun onStart() {
        super.onStart()
        ChatNetworkManager.addListener(this)
        ChatNetworkManager.triggerImmediateDiscovery()
        refreshUi()
    }

    override fun onStop() {
        ChatNetworkManager.removeListener(this)
        super.onStop()
    }

    private fun refreshUi() {
        val knownPeers = ChatRepository.getAllPeers(this)
        adapter.submitList(knownPeers)
        tvEmptyChats.visibility = if (knownPeers.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onPeersUpdated() {
        refreshUi()
    }

    override fun onMessageReceived(message: ChatMessage) {
        refreshUi()
    }

    override fun onMessageStatusChanged(conversationId: String) {
        refreshUi()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}
