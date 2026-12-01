package com.devotional.phynex.HistoryActivity

import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.core.content.FileProvider
import com.devotional.phynex.R
import java.io.File
import java.util.Locale

object FileTypeHelper {

    enum class Category {
        IMAGE,
        PDF,
        VIDEO,
        AUDIO,
        ARCHIVE,
        APK,
        DOCUMENT,
        OTHER
    }

    private val imageExts = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
    private val videoExts = setOf("mp4", "mkv", "avi", "mov", "webm", "3gp", "m4v")
    private val audioExts = setOf("mp3", "wav", "aac", "m4a", "flac", "ogg", "opus")
    private val archiveExts = setOf("zip", "rar", "7z", "tar", "gz", "bz2")
    private val documentExts = setOf("doc", "docx", "txt", "rtf", "csv", "xls", "xlsx", "ppt", "pptx", "md", "json", "xml")

    fun getExtension(fileName: String): String {
        return fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
    }

    fun getCategory(fileName: String, mimeType: String? = null): Category {
        val ext = getExtension(fileName)
        return when {
            ext in imageExts || mimeType?.startsWith("image/") == true -> Category.IMAGE
            ext == "pdf" || mimeType == "application/pdf" -> Category.PDF
            ext in videoExts || mimeType?.startsWith("video/") == true -> Category.VIDEO
            ext in audioExts || mimeType?.startsWith("audio/") == true -> Category.AUDIO
            ext in archiveExts || mimeType == "application/zip" -> Category.ARCHIVE
            ext == "apk" || mimeType == "application/vnd.android.package-archive" -> Category.APK
            ext in documentExts || mimeType?.startsWith("text/") == true -> Category.DOCUMENT
            else -> Category.OTHER
        }
    }

    @DrawableRes
    fun getFileIconRes(fileName: String): Int {
        return when (getCategory(fileName)) {
            Category.IMAGE -> R.drawable.ic_m3_image
            Category.PDF -> R.drawable.ic_m3_pdf
            Category.VIDEO -> R.drawable.ic_m3_video
            Category.AUDIO -> R.drawable.ic_m3_audio
            Category.ARCHIVE -> R.drawable.ic_m3_archive
            Category.APK -> R.drawable.ic_m3_apk
            Category.DOCUMENT -> R.drawable.ic_m3_doc
            Category.OTHER -> R.drawable.ic_m3_file
        }
    }

    fun getCategoryColor(category: Category): Int {
        return when (category) {
            Category.IMAGE -> 0xFF38BDF8.toInt()
            Category.PDF -> 0xFFEF4444.toInt()
            Category.VIDEO -> 0xFFA855F7.toInt()
            Category.AUDIO -> 0xFFEC4899.toInt()
            Category.ARCHIVE -> 0xFFF59E0B.toInt()
            Category.APK -> 0xFF10B981.toInt()
            Category.DOCUMENT -> 0xFF06B6D4.toInt()
            Category.OTHER -> 0xFF94A3B8.toInt()
        }
    }

    fun getFileColor(fileName: String): Int {
        return getCategoryColor(getCategory(fileName))
    }

    fun openHistoryItem(context: Context, item: HistoryItem) {
        val uri = resolveReadableUri(context, item)
        if (uri == null) {
            Toast.makeText(
                context,
                "File not available on this device: ${item.fileName}",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        val resolvedMime = try {
            context.contentResolver.getType(uri)
        } catch (_: Exception) {
            null
        } ?: guessMimeType(item.fileName)

        val category = getCategory(item.fileName, resolvedMime)
        if (category == Category.IMAGE || category == Category.PDF) {
            val viewerIntent = Intent(context, FileViewerActivity::class.java).apply {
                putExtra(FileViewerActivity.EXTRA_URI, uri.toString())
                putExtra(FileViewerActivity.EXTRA_FILE_NAME, item.fileName)
                putExtra(FileViewerActivity.EXTRA_IS_PDF, category == Category.PDF)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(viewerIntent)
        } else {
            val mimeType = resolvedMime ?: "*/*"
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                clipData = ClipData.newRawUri(item.fileName, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooserIntent = Intent.createChooser(viewIntent, "Open ${item.fileName} with")
            try {
                context.startActivity(chooserIntent)
            } catch (_: Exception) {
                Toast.makeText(
                    context,
                    "No app found to open ${item.fileName}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun guessMimeType(fileName: String): String? {
        val ext = getExtension(fileName)
        if (ext.isEmpty()) return null
        return when (ext) {
            "md", "log" -> "text/plain"
            "json" -> "application/json"
            "apk" -> "application/vnd.android.package-archive"
            "7z" -> "application/x-7z-compressed"
            "rar" -> "application/vnd.rar"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        }
    }

    fun resolveReadableUri(context: Context, item: HistoryItem): Uri? {
        val path = item.filePath
        if (!path.isNullOrBlank()) {
            if (path.startsWith("content://") || path.startsWith("file://")) {
                val uri = Uri.parse(path)
                if (canOpenUri(context, uri)) {
                    return uri
                }
            } else {
                val file = File(path)
                if (file.exists() && file.canRead()) {
                    val uri = toFileProviderUri(context, file)
                    if (uri != null) return uri
                }
            }
        }

        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val downloadFile = File(downloadsDir, item.fileName)
        if (downloadFile.exists() && downloadFile.canRead()) {
            val uri = toFileProviderUri(context, downloadFile)
            if (uri != null) return uri
        }

        val mediaStoreCollections = mutableListOf<Uri>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mediaStoreCollections.add(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
        }
        mediaStoreCollections.add(MediaStore.Files.getContentUri("external"))

        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
        val selectionArgs = arrayOf(item.fileName)

        for (collection in mediaStoreCollections) {
            try {
                context.contentResolver.query(
                    collection,
                    projection,
                    selection,
                    selectionArgs,
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC"
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                        val id = cursor.getLong(idIdx)
                        val uri = ContentUris.withAppendedId(collection, id)
                        if (canOpenUri(context, uri)) {
                            return uri
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        return null
    }

    private fun toFileProviderUri(context: Context, file: File): Uri? {
        return try {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun canOpenUri(context: Context, uri: Uri): Boolean {
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use {
                true
            } ?: false
        } catch (_: Exception) {
            false
        }
    }
}
