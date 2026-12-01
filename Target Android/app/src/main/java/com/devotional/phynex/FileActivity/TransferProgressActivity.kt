package com.devotional.phynex.FileActivity

import android.app.DownloadManager
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.util.Log
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.devotional.phynex.InsetsHelper
import com.devotional.phynex.R
import com.devotional.phynex.ThemeLogoHelper
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.devotional.phynex.views.FloatingParticlesView
import java.io.File
import java.util.Locale

class TransferProgressActivity : AppCompatActivity(), TransferSessionManager.Listener {

    private lateinit var tvToolbarTitle: TextView
    private lateinit var circularRing: TargetLogoFillView
    private lateinit var transferParticles: FloatingParticlesView
    private lateinit var tvOverallPercent: TextView
    private lateinit var tvTransferStopwatch: TextView
    private lateinit var tvCountTitle: TextView
    private lateinit var tvBytesSummary: TextView
    private lateinit var tvSpeedEta: TextView
    private lateinit var tvTransferEtaPill: TextView
    private lateinit var rvTransferFiles: RecyclerView
    private lateinit var btnAction: TextView
    private lateinit var rowTransferSuccessActions: View
    private lateinit var btnTransferOpenFolder: View
    private lateinit var btnTransferShare: View
    private lateinit var adapter: TransferProgressAdapter

    private var currentFinished = false
    private var latestSnapshot: TransferSessionSnapshot? = null
    private var lastParticleSendingMode: Boolean? = null

    private var transferStartElapsedMs: Long = 0L
    private var timerRunning = false
    private val stopwatchHandler = Handler(Looper.getMainLooper())
    private val stopwatchRunnable = object : Runnable {
        override fun run() {
            if (!timerRunning) return
            updateStopwatchText(SystemClock.elapsedRealtime() - transferStartElapsedMs)
            stopwatchHandler.postDelayed(this, 33L)
        }
    }

    private fun updateStopwatchText(elapsedMs: Long) {
        val safe = elapsedMs.coerceAtLeast(0L)
        val mins = (safe / 60000L)
        val secs = (safe % 60000L) / 1000L
        val centis = (safe % 1000L) / 10L
        tvTransferStopwatch.text = String.format(Locale.US, "%02d:%02d:%02d", mins, secs, centis)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isDark = ThemeLogoHelper.isDarkModeEnabled(this)
        InsetsHelper.enableEdgeToEdge(this, lightStatusBar = !isDark)
        setContentView(R.layout.activity_transfer_progress)
        supportActionBar?.hide()
        InsetsHelper.applySystemBarsPadding(
            view = findViewById(R.id.transferTopHeaderContainer),
            applyTop = true,
            applyBottom = false
        )
        InsetsHelper.applySystemBarsPadding(
            view = findViewById(R.id.bottomTransferActionContainer),
            applyTop = false,
            applyBottom = true
        )

        tvToolbarTitle = findViewById(R.id.tvTransferToolbarTitle)
        circularRing = findViewById(R.id.circularRingProgress)
        transferParticles = findViewById(R.id.transferParticles)
        tvOverallPercent = findViewById(R.id.tvOverallPercent)
        tvTransferStopwatch = findViewById(R.id.tvTransferStopwatch)
        tvCountTitle = findViewById(R.id.tvTransferCountTitle)
        tvBytesSummary = findViewById(R.id.tvTransferBytesSummary)
        tvSpeedEta = findViewById(R.id.tvTransferSpeedEta)
        tvTransferEtaPill = findViewById(R.id.tvTransferEtaPill)
        rvTransferFiles = findViewById(R.id.rvTransferFiles)
        btnAction = findViewById(R.id.btnTransferAction)
        rowTransferSuccessActions = findViewById(R.id.rowTransferSuccessActions)
        btnTransferOpenFolder = findViewById(R.id.btnTransferOpenFolder)
        btnTransferShare = findViewById(R.id.btnTransferShare)

        findViewById<ImageButton>(R.id.btnTransferBack).setOnClickListener {
            finish()
        }

        btnTransferOpenFolder.setOnClickListener {
            openDownloadsFolder()
        }

        btnTransferShare.setOnClickListener {
            shareTransferredFiles()
        }

        rvTransferFiles.layoutManager = LinearLayoutManager(this)
        adapter = TransferProgressAdapter(emptyList())
        rvTransferFiles.adapter = adapter

        btnAction.setOnClickListener {
            if (currentFinished) {
                finish()
            } else {
                TransferSessionManager.cancelSession()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        TransferSessionManager.addListener(this)
    }

    override fun onStop() {
        timerRunning = false
        stopwatchHandler.removeCallbacks(stopwatchRunnable)
        TransferSessionManager.removeListener(this)
        super.onStop()
    }

    override fun onSessionUpdated(snapshot: TransferSessionSnapshot) {
        latestSnapshot = snapshot
        currentFinished = snapshot.isFinished

        if (lastParticleSendingMode != snapshot.isSending) {
            lastParticleSendingMode = snapshot.isSending
            transferParticles.configure(
                mode = if (snapshot.isSending) FloatingParticlesView.MotionMode.UP else FloatingParticlesView.MotionMode.DOWN,
                showWatermark = false,
                theme = FloatingParticlesView.ThemeType.SHARE
            )
        }

        if (!snapshot.isFinished && !snapshot.isCancelled) {
            if (!timerRunning) {
                transferStartElapsedMs = SystemClock.elapsedRealtime()
                timerRunning = true
                stopwatchHandler.removeCallbacks(stopwatchRunnable)
                stopwatchHandler.post(stopwatchRunnable)
            }
        } else if (timerRunning) {
            timerRunning = false
            stopwatchHandler.removeCallbacks(stopwatchRunnable)
            updateStopwatchText(SystemClock.elapsedRealtime() - transferStartElapsedMs)
        }

        tvToolbarTitle.text = when {
            snapshot.isCancelled -> "Transfer Cancelled"
            snapshot.isFinished -> "Transfer Complete"
            snapshot.isSending -> "Sending..."
            else -> "Receiving..."
        }

        circularRing.setAccentColor(if (snapshot.isPcSession) 0xFFEF4444.toInt() else 0xFF1A84FF.toInt())
        circularRing.setTransferMode(snapshot.isSending)
        circularRing.setProgress(snapshot.overallPercent)
        tvOverallPercent.text = "${snapshot.overallPercent}%"

        val count = snapshot.items.size
        val verb = if (snapshot.isSending) "Sending" else "Receiving"
        val noun = if (count == 1) "File" else "Files"
        tvCountTitle.text = when {
            snapshot.isCancelled -> "Cancelled (${snapshot.items.count { it.status == TransferItemStatus.DONE }}/$count Done)"
            snapshot.isFinished -> "${if (snapshot.isSending) "Sent" else "Received"} $count $noun"
            else -> "$verb $count $noun"
        }

        tvBytesSummary.text = "${TransferSessionManager.formatSize(snapshot.transferredBytes)} / ${TransferSessionManager.formatSize(snapshot.totalBytes)}"

        val speedMb = snapshot.speedBytesPerSec / (1024.0 * 1024.0)
        tvSpeedEta.text = when {
            snapshot.isCancelled -> "Cancelled"
            snapshot.isFinished -> String.format(Locale.getDefault(), "%.1f MB/s • Done", speedMb.coerceAtLeast(0.0))
            speedMb > 0.01 -> String.format(Locale.getDefault(), "%.1f MB/s", speedMb)
            else -> "0.0 MB/s"
        }

        tvTransferEtaPill.text = when {
            snapshot.isCancelled -> "Stopped"
            snapshot.isFinished -> "Completed"
            else -> TransferSessionManager.formatEta(snapshot.etaSeconds)
        }

        adapter.submitList(snapshot.items)

        if (snapshot.isFinished) {
            // Show Open Folder and Share actions ONLY when receiving files, not when sending
            rowTransferSuccessActions.visibility = if (!snapshot.isSending) View.VISIBLE else View.GONE
            btnAction.text = "Done"
            btnAction.setBackgroundResource(R.drawable.bg_blue_pill_btn)
            btnAction.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.nav_active_pill_text))
        } else {
            rowTransferSuccessActions.visibility = View.GONE
            btnAction.text = "⏹  Cancel Transfer"
            btnAction.setBackgroundResource(R.drawable.bg_red_pill_btn)
            btnAction.setTextColor(0xFFEF4444.toInt())
        }
    }

    private fun openDownloadsFolder() {
        val subfolder = SaveLocationManager.DEFAULT_SUBFOLDER
        val targetDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            subfolder
        )
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }
        try {
            val docId = "primary:Download/$subfolder"
            val docUri = android.provider.DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                docId
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(docUri, android.provider.DocumentsContract.Document.MIME_TYPE_DIR)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
            return
        } catch (_: Exception) {
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", targetDir)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "resource/folder")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
            return
        } catch (_: Exception) {
        }
        try {
            startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (_: Exception) {
            Toast.makeText(this, "Files saved in Downloads/$subfolder", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareTransferredFiles() {
        val snapshot = latestSnapshot ?: return
        val uris = arrayListOf<Uri>()

        for (item in snapshot.items) {
            try {
                val path = item.savedPath ?: item.thumbnailUri?.toString()
                if (!path.isNullOrBlank()) {
                    if (path.startsWith("content://")) {
                        uris.add(Uri.parse(path))
                    } else {
                        val file = File(path)
                        if (file.exists()) {
                            val uri = FileProvider.getUriForFile(
                                this,
                                "${packageName}.fileprovider",
                                file
                            )
                            uris.add(uri)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("TransferProgress", "Failed to resolve uri for share: ${e.message}")
            }
        }

        if (uris.isEmpty()) {
            Toast.makeText(this, "No files available to share", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            if (uris.size == 1) {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "*/*"
                    putExtra(Intent.EXTRA_STREAM, uris[0])
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(shareIntent, "Share Transferred File"))
            } else {
                val shareIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(shareIntent, "Share ${uris.size} Files"))
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Failed to share: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}

