package com.devotional.phynex.HistoryActivity

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.devotional.phynex.R

class FileViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_FILE_NAME = "extra_file_name"
        const val EXTRA_IS_PDF = "extra_is_pdf"
    }

    private lateinit var tvViewerInfo: TextView
    private lateinit var viewerImageView: ImageView
    private lateinit var rvPdfPages: RecyclerView
    private lateinit var progressBar: ProgressBar
    private val pdfBitmaps = mutableListOf<Bitmap>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_file_viewer)

        tvViewerInfo = findViewById(R.id.tvViewerInfo)
        viewerImageView = findViewById(R.id.viewerImageView)
        rvPdfPages = findViewById(R.id.rvPdfPages)
        progressBar = findViewById(R.id.viewerProgressBar)

        val uriStr = intent.getStringExtra(EXTRA_URI)
        val fileName = intent.getStringExtra(EXTRA_FILE_NAME) ?: "FILE PREVIEW"
        val isPdf = intent.getBooleanExtra(EXTRA_IS_PDF, false)

        supportActionBar?.apply {
            title = if (isPdf) "PDF VIEWER" else "IMAGE VIEWER"
            setDisplayHomeAsUpEnabled(true)
        }

        if (uriStr.isNullOrBlank()) {
            Toast.makeText(this, "Unable to load file.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val uri = Uri.parse(uriStr)
        tvViewerInfo.text = fileName

        if (isPdf) {
            renderPdf(uri, fileName)
        } else {
            showImage(uri)
        }
    }

    private fun showImage(uri: Uri) {
        viewerImageView.visibility = View.VISIBLE
        rvPdfPages.visibility = View.GONE
        progressBar.visibility = View.GONE

        viewerImageView.load(uri) {
            crossfade(true)
            listener(
                onError = { _, _ ->
                    Toast.makeText(this@FileViewerActivity, "Unable to display image.", Toast.LENGTH_SHORT).show()
                }
            )
        }
    }

    private fun renderPdf(uri: Uri, fileName: String) {
        viewerImageView.visibility = View.GONE
        rvPdfPages.visibility = View.VISIBLE
        progressBar.visibility = View.VISIBLE

        rvPdfPages.layoutManager = LinearLayoutManager(this)
        val adapter = PdfPagesAdapter(pdfBitmaps)
        rvPdfPages.adapter = adapter

        val targetWidth = resources.displayMetrics.widthPixels.coerceIn(720, 1280)

        lifecycleScope.launch {
            val pages = withContext(Dispatchers.IO) {
                val rendered = mutableListOf<Bitmap>()
                try {
                    contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        PdfRenderer(pfd).use { renderer ->
                            for (i in 0 until renderer.pageCount) {
                                renderer.openPage(i).use { page ->
                                    val aspectHeight = (targetWidth.toFloat() * page.height / page.width.coerceAtLeast(1))
                                        .toInt()
                                        .coerceAtLeast(1)
                                    val bitmap = Bitmap.createBitmap(targetWidth, aspectHeight, Bitmap.Config.ARGB_8888)
                                    val canvas = Canvas(bitmap)
                                    canvas.drawColor(Color.WHITE)
                                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    rendered.add(bitmap)
                                }
                            }
                        }
                    }
                    rendered
                } catch (_: Exception) {
                    rendered.forEach { if (!it.isRecycled) it.recycle() }
                    null
                }
            }

            progressBar.visibility = View.GONE
            if (pages.isNullOrEmpty()) {
                Toast.makeText(this@FileViewerActivity, "Unable to open PDF file.", Toast.LENGTH_SHORT).show()
            } else {
                pdfBitmaps.clear()
                pdfBitmaps.addAll(pages)
                adapter.notifyDataSetChanged()
                tvViewerInfo.text = "$fileName • ${pages.size} ${if (pages.size == 1) "page" else "pages"}"
            }
        }
    }

    override fun onDestroy() {
        pdfBitmaps.forEach { if (!it.isRecycled) it.recycle() }
        pdfBitmaps.clear()
        super.onDestroy()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private class PdfPagesAdapter(private val pages: List<Bitmap>) :
        RecyclerView.Adapter<PdfPagesAdapter.PageViewHolder>() {

        class PageViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val ivPdfPage: ImageView = view.findViewById(R.id.ivPdfPage)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_pdf_page, parent, false)
            return PageViewHolder(view)
        }

        override fun onBindViewHolder(holder: PageViewHolder, position: Int) {
            holder.ivPdfPage.setImageBitmap(pages[position])
        }

        override fun getItemCount(): Int = pages.size
    }
}

