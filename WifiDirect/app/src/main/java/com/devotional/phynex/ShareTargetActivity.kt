package com.devotional.phynex

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.devotional.phynex.FileActivity.FileSenderActivity

class ShareTargetActivity : AppCompatActivity() {

    private val targetUris = arrayListOf<Uri>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isDark = ThemeLogoHelper.isDarkModeEnabled(this)
        InsetsHelper.enableEdgeToEdge(this, lightStatusBar = !isDark)
        setContentView(R.layout.activity_share_target)
        supportActionBar?.hide()

        parseIncomingUris()

        if (targetUris.isEmpty()) {
            Toast.makeText(this, "No valid files received to share", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val tvSubtitle = findViewById<TextView>(R.id.tvShareTargetSubtitle)
        val count = targetUris.size
        tvSubtitle.text = if (count == 1) "1 file ready to share" else "$count files ready to share"

        findViewById<View>(R.id.btnShareToPhone).setOnClickListener {
            launchSender(preferPc = false)
        }

        findViewById<View>(R.id.btnShareToPc).setOnClickListener {
            launchSender(preferPc = true)
        }

        findViewById<View>(R.id.btnShareTargetCancel).setOnClickListener {
            finish()
        }

        findViewById<View>(R.id.rootShareTarget).setOnClickListener {
            finish()
        }
    }

    private fun parseIncomingUris() {
        targetUris.clear()
        val action = intent.action
        val type = intent.type

        if (Intent.ACTION_SEND == action) {
            val streamUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
            }
            if (streamUri != null) {
                targetUris.add(streamUri)
            } else if (intent.data != null) {
                targetUris.add(intent.data!!)
            }
        } else if (Intent.ACTION_SEND_MULTIPLE == action) {
            val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            }
            if (!list.isNullOrEmpty()) {
                targetUris.addAll(list)
            }
        }

        // Also check ClipData if targetUris is still empty
        if (targetUris.isEmpty() && intent.clipData != null) {
            val clipData = intent.clipData!!
            for (i in 0 until clipData.itemCount) {
                clipData.getItemAt(i).uri?.let { targetUris.add(it) }
            }
        }
    }

    private fun launchSender(preferPc: Boolean) {
        val nextIntent = Intent(this, FileSenderActivity::class.java).apply {
            action = Intent.ACTION_SEND_MULTIPLE
            putParcelableArrayListExtra("extra_shared_uris", targetUris)
            putExtra("extra_prefer_pc", preferPc)
            putExtra("extra_auto_prompt_receiver", true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(nextIntent)
        finish()
    }
}

