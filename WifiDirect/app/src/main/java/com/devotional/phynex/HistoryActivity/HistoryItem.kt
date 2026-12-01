package com.devotional.phynex.HistoryActivity

import java.io.Serializable

data class HistoryItem(
    val fileName: String,
    val timestamp: String,
    /*
     * true - sent, false - received
     */
    val isSent: Boolean,
    val filePath: String? = null,
    val deviceName: String? = null,
    val fileSizeBytes: Long = 0L,
    val timestampMs: Long = 0L
) : Serializable
