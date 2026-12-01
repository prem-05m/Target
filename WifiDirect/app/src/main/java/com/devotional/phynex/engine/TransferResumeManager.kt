package com.devotional.phynex.engine

import android.content.Context
import com.google.gson.reflect.TypeToken
import java.io.File

class TransferResumeManager(context: Context) {

    private val transfersDir = File(context.applicationContext.filesDir, "transfers").apply { mkdirs() }
    private val resumeFile = File(transfersDir, "resume_state.json")
    private val lock = Any()
    private val records = LinkedHashMap<String, TransferResumeRecord>()

    init {
        load()
    }

    fun buildKey(peerDeviceId: String, relativeOrFileName: String, totalSize: Long): String {
        return "$peerDeviceId|$relativeOrFileName|$totalSize"
    }

    fun findResumable(peerDeviceId: String, relativeOrFileName: String, totalSize: Long): TransferResumeRecord? {
        val key = buildKey(peerDeviceId, relativeOrFileName, totalSize)
        synchronized(lock) {
            val rec = records[key] ?: return null
            if (rec.state == TransferJobState.COMPLETED) return null
            val partial = File(rec.partialFilePath)
            if (rec.partialFilePath.isNotBlank() && partial.exists()) {
                val len = partial.length().coerceAtMost(totalSize)
                return rec.copy(transferredBytes = len, chunkOffset = len)
            }
            return null
        }
    }

    fun upsertRecord(record: TransferResumeRecord) {
        val relKey = record.relativePath.ifBlank { record.fileName }
        val key = buildKey(record.peerDeviceId, relKey, record.totalSize)
        synchronized(lock) {
            records[key] = record.copy(updatedAtUtcMs = System.currentTimeMillis())
            saveLocked()
        }
    }

    fun markCompleted(peerDeviceId: String, relativeOrFileName: String, totalSize: Long) {
        val key = buildKey(peerDeviceId, relativeOrFileName, totalSize)
        synchronized(lock) {
            if (records.remove(key) != null) {
                saveLocked()
            }
        }
    }

    fun getActiveOrPaused(): List<TransferResumeRecord> {
        synchronized(lock) {
            return records.values
                .filter { it.state == TransferJobState.PAUSED || it.state == TransferJobState.IN_PROGRESS || it.state == TransferJobState.FAILED }
                .sortedByDescending { it.updatedAtUtcMs }
        }
    }

    private fun load() {
        try {
            if (!resumeFile.exists()) return
            val json = resumeFile.readText(Charsets.UTF_8)
            val type = object : TypeToken<List<TransferResumeRecord>>() {}.type
            val list: List<TransferResumeRecord> = ProtocolConstants.gson.fromJson(json, type) ?: emptyList()
            synchronized(lock) {
                records.clear()
                for (r in list) {
                    val relKey = r.relativePath.ifBlank { r.fileName }
                    records[buildKey(r.peerDeviceId, relKey, r.totalSize)] = r
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun saveLocked() {
        try {
            resumeFile.writeText(ProtocolConstants.gson.toJson(records.values.toList()), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }
}
