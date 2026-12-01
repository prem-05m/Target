package com.devotional.phynex.FileActivity

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Locale

enum class SaveLocationMode {
    DEFAULT,
    ASK,
    CUSTOM
}

object SaveLocationManager {

    private const val PREFS_NAME = "target_save_settings"
    private const val KEY_MODE = "save_mode"
    private const val KEY_CUSTOM_URI = "custom_tree_uri"
    private const val KEY_CUSTOM_LABEL = "custom_folder_label"
    const val DEFAULT_SUBFOLDER = "Target"

    fun getMode(context: Context): SaveLocationMode {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MODE, SaveLocationMode.DEFAULT.name)
        return try {
            SaveLocationMode.valueOf(raw ?: SaveLocationMode.DEFAULT.name)
        } catch (_: Exception) {
            SaveLocationMode.DEFAULT
        }
    }

    fun setMode(context: Context, mode: SaveLocationMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, mode.name)
            .apply()
    }

    fun getCustomTreeUri(context: Context): Uri? {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_URI, null)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return try {
            Uri.parse(raw)
        } catch (_: Exception) {
            null
        }
    }

    fun setCustomTreeUri(context: Context, uri: Uri, label: String? = null) {
        val resolvedLabel = label?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast(':')?.ifBlank { "Selected Folder" }
            ?: "Selected Folder"
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, SaveLocationMode.CUSTOM.name)
            .putString(KEY_CUSTOM_URI, uri.toString())
            .putString(KEY_CUSTOM_LABEL, resolvedLabel)
            .apply()
    }

    fun getDisplaySummary(context: Context): String {
        return when (getMode(context)) {
            SaveLocationMode.DEFAULT -> "Default (Downloads/$DEFAULT_SUBFOLDER)"
            SaveLocationMode.ASK -> "Ask every time"
            SaveLocationMode.CUSTOM -> {
                val label = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_CUSTOM_LABEL, null)
                if (!label.isNullOrBlank()) "Locate ($label)" else "Locate (Custom folder)"
            }
        }
    }

    fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    fun createDocumentInTree(context: Context, treeUri: Uri, fileName: String): Pair<Uri, OutputStream>? {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            val mime = guessMimeType(fileName)
            val createdUri = DocumentsContract.createDocument(context.contentResolver, parentDocUri, mime, fileName)
                ?: return null
            val out = context.contentResolver.openOutputStream(createdUri) ?: return null
            createdUri to out
        } catch (_: Exception) {
            null
        }
    }

    fun saveFileToDefaultDownloadsTarget(
        context: Context,
        fileName: String,
        sourceFile: File
    ): String? {
        val mimeType = guessMimeType(fileName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$DEFAULT_SUBFOLDER")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val insertedUri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (insertedUri != null) {
                context.contentResolver.openOutputStream(insertedUri)?.use { out ->
                    FileInputStream(sourceFile).use { input ->
                        input.copyTo(out, 262144)
                    }
                }
                val doneValues = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                context.contentResolver.update(insertedUri, doneValues, null, null)
                return insertedUri.toString()
            }
        }

        val targetDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            DEFAULT_SUBFOLDER
        ).apply { mkdirs() }
        var destFile = File(targetDir, fileName)
        if (destFile.exists()) {
            val base = destFile.nameWithoutExtension
            val ext = if (destFile.extension.isNotEmpty()) ".${destFile.extension}" else ""
            var i = 1
            while (destFile.exists()) {
                destFile = File(targetDir, "${base}_$i$ext")
                i++
            }
        }
        FileInputStream(sourceFile).use { input ->
            FileOutputStream(destFile).use { out ->
                input.copyTo(out, 262144)
            }
        }
        return destFile.absolutePath
    }

    fun copyFileToTreeUri(context: Context, treeUri: Uri, fileName: String, sourceFile: File): String? {
        val created = createDocumentInTree(context, treeUri, fileName) ?: return null
        val (destUri, out) = created
        out.use { output ->
            FileInputStream(sourceFile).use { input ->
                input.copyTo(output, 262144)
            }
        }
        return destUri.toString()
    }
}

