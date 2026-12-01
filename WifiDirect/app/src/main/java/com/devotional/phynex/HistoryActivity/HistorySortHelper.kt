package com.devotional.phynex.HistoryActivity

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class HistoryFilterMode {
    ALL,
    SENT,
    RECEIVED
}

enum class HistorySortField(val label: String) {
    DATE("Date modified"),
    DEVICES_FOLDERS("Devices"),
    NAME("Name"),
    TYPE("Type"),
    SIZE("Size")
}

data class HistorySortConfig(
    val field: HistorySortField = HistorySortField.DATE,
    val ascending: Boolean = false
) {
    fun displayLabel(): String {
        val dir = when (field) {
            HistorySortField.DATE -> if (ascending) "Oldest first" else "Newest first"
            HistorySortField.NAME -> if (ascending) "A → Z" else "Z → A"
            HistorySortField.TYPE -> if (ascending) "A → Z" else "Z → A"
            HistorySortField.SIZE -> if (ascending) "Smallest first" else "Largest first"
            HistorySortField.DEVICES_FOLDERS -> if (ascending) "A → Z" else "Z → A"
        }
        return "${field.label} ($dir)"
    }
}

sealed class HistoryRow {
    data class DateHeaderRow(val label: String) : HistoryRow()

    data class DeviceFolderRow(
        val deviceName: String,
        val fileCount: Int,
        val totalSizeBytes: Long
    ) : HistoryRow()

    data class FileRow(
        val item: HistoryItem
    ) : HistoryRow()
}

object HistorySortHelper {

    private val legacyFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
    private val headerDateFmt = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())

    fun effectiveTimestampMs(item: HistoryItem): Long {
        if (item.timestampMs > 0L) return item.timestampMs
        return try {
            legacyFmt.parse(item.timestamp)?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    fun dateSectionLabel(tsMs: Long): String {
        if (tsMs <= 0L) return "Earlier"
        val cal = Calendar.getInstance()
        val todayCal = Calendar.getInstance()
        cal.timeInMillis = tsMs

        if (cal.get(Calendar.YEAR) == todayCal.get(Calendar.YEAR) &&
            cal.get(Calendar.DAY_OF_YEAR) == todayCal.get(Calendar.DAY_OF_YEAR)
        ) {
            return "Today"
        }

        val yestCal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        if (cal.get(Calendar.YEAR) == yestCal.get(Calendar.YEAR) &&
            cal.get(Calendar.DAY_OF_YEAR) == yestCal.get(Calendar.DAY_OF_YEAR)
        ) {
            return "Yesterday"
        }

        return headerDateFmt.format(Date(tsMs))
    }

    fun buildRows(
        rawItems: List<HistoryItem>,
        config: HistorySortConfig,
        selectedDeviceFolder: String?,
        filterMode: HistoryFilterMode = HistoryFilterMode.ALL
    ): List<HistoryRow> {
        val directionFiltered = when (filterMode) {
            HistoryFilterMode.ALL -> rawItems
            HistoryFilterMode.SENT -> rawItems.filter { it.isSent }
            HistoryFilterMode.RECEIVED -> rawItems.filter { !it.isSent }
        }

        if (config.field == HistorySortField.DEVICES_FOLDERS && selectedDeviceFolder == null) {
            val grouped = directionFiltered.groupBy {
                it.deviceName?.takeIf { n -> n.isNotBlank() } ?: "Unknown device"
            }
            val baseList = grouped.entries.map { (device, files) ->
                HistoryRow.DeviceFolderRow(
                    deviceName = device,
                    fileCount = files.size,
                    totalSizeBytes = files.sumOf { maxOf(0L, it.fileSizeBytes) }
                )
            }
            return if (config.ascending) {
                baseList.sortedBy { it.deviceName.lowercase(Locale.getDefault()) }
            } else {
                baseList.sortedByDescending { it.deviceName.lowercase(Locale.getDefault()) }
            }
        }

        val filtered = if (config.field == HistorySortField.DEVICES_FOLDERS && selectedDeviceFolder != null) {
            directionFiltered.filter {
                val dn = it.deviceName?.takeIf { n -> n.isNotBlank() } ?: "Unknown device"
                dn == selectedDeviceFolder
            }
        } else {
            directionFiltered
        }

        val sorted = when (config.field) {
            HistorySortField.NAME -> if (config.ascending) {
                filtered.sortedBy { it.fileName.lowercase(Locale.getDefault()) }
            } else {
                filtered.sortedByDescending { it.fileName.lowercase(Locale.getDefault()) }
            }
            HistorySortField.TYPE -> if (config.ascending) {
                filtered.sortedBy { FileTypeHelper.getCategory(it.fileName).name + "_" + it.fileName.lowercase(Locale.getDefault()) }
            } else {
                filtered.sortedByDescending { FileTypeHelper.getCategory(it.fileName).name + "_" + it.fileName.lowercase(Locale.getDefault()) }
            }
            HistorySortField.SIZE -> if (config.ascending) {
                filtered.sortedBy { it.fileSizeBytes }
            } else {
                filtered.sortedByDescending { it.fileSizeBytes }
            }
            HistorySortField.DATE, HistorySortField.DEVICES_FOLDERS -> if (config.ascending) {
                filtered.sortedBy { effectiveTimestampMs(it) }
            } else {
                filtered.sortedByDescending { effectiveTimestampMs(it) }
            }
        }

        if (config.field == HistorySortField.DATE || config.field == HistorySortField.DEVICES_FOLDERS) {
            val result = mutableListOf<HistoryRow>()
            var lastHeader: String? = null
            for (item in sorted) {
                val header = dateSectionLabel(effectiveTimestampMs(item))
                if (header != lastHeader) {
                    result.add(HistoryRow.DateHeaderRow(header))
                    lastHeader = header
                }
                result.add(HistoryRow.FileRow(item))
            }
            return result
        }

        return sorted.map { HistoryRow.FileRow(it) }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return ""
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
            bytes < 1024L * 1024L * 1024L -> String.format(Locale.getDefault(), "%.2f MB", bytes / (1024.0 * 1024.0))
            else -> String.format(Locale.getDefault(), "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }
}
