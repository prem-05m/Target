package com.devotional.phynex.FileActivity

import android.net.Uri

enum class SendCategory(val title: String) {
    PHOTOS("Photos"),
    VIDEOS("Videos"),
    MUSIC("Music"),
    DOCUMENTS("Documents"),
    APPS("Apps"),
    OTHERS("Others")
}

data class SendableFileItem(
    val id: String,
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long,
    val category: SendCategory,
    val subtitle: String = "",
    val appPackageName: String? = null,
    val albumName: String = ""
)
