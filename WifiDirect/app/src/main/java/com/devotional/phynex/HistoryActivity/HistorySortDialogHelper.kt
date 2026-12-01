package com.devotional.phynex.HistoryActivity

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.View
import android.widget.PopupWindow
import android.widget.TextView
import com.devotional.phynex.R

object HistorySortDialogHelper {

    fun show(
        anchorView: View,
        context: Context,
        currentConfig: HistorySortConfig,
        onApply: (HistorySortConfig) -> Unit
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.popup_history_sort_menu, null)

        val dotName = view.findViewById<TextView>(R.id.dotSortName)
        val dotDate = view.findViewById<TextView>(R.id.dotSortDate)
        val dotType = view.findViewById<TextView>(R.id.dotSortType)
        val dotSize = view.findViewById<TextView>(R.id.dotSortSize)
        val dotFolder = view.findViewById<TextView>(R.id.dotSortFolder)
        val dotAsc = view.findViewById<TextView>(R.id.dotSortAsc)
        val dotDesc = view.findViewById<TextView>(R.id.dotSortDesc)

        fun updateDots(cfg: HistorySortConfig) {
            dotName.visibility = if (cfg.field == HistorySortField.NAME) View.VISIBLE else View.INVISIBLE
            dotDate.visibility = if (cfg.field == HistorySortField.DATE) View.VISIBLE else View.INVISIBLE
            dotType.visibility = if (cfg.field == HistorySortField.TYPE) View.VISIBLE else View.INVISIBLE
            dotSize.visibility = if (cfg.field == HistorySortField.SIZE) View.VISIBLE else View.INVISIBLE
            dotFolder.visibility = if (cfg.field == HistorySortField.DEVICES_FOLDERS) View.VISIBLE else View.INVISIBLE
            dotAsc.visibility = if (cfg.ascending) View.VISIBLE else View.INVISIBLE
            dotDesc.visibility = if (!cfg.ascending) View.VISIBLE else View.INVISIBLE
        }

        updateDots(currentConfig)

        val popup = PopupWindow(
            view,
            (190 * context.resources.displayMetrics.density).toInt(),
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = 20f
            isOutsideTouchable = true
        }

        fun applyAndDismiss(newConfig: HistorySortConfig) {
            popup.dismiss()
            onApply(newConfig)
        }

        view.findViewById<View>(R.id.rowSortName).setOnClickListener {
            applyAndDismiss(currentConfig.copy(field = HistorySortField.NAME))
        }
        view.findViewById<View>(R.id.rowSortDate).setOnClickListener {
            applyAndDismiss(currentConfig.copy(field = HistorySortField.DATE))
        }
        view.findViewById<View>(R.id.rowSortType).setOnClickListener {
            applyAndDismiss(currentConfig.copy(field = HistorySortField.TYPE))
        }
        view.findViewById<View>(R.id.rowSortSize).setOnClickListener {
            applyAndDismiss(currentConfig.copy(field = HistorySortField.SIZE))
        }
        view.findViewById<View>(R.id.rowSortFolder).setOnClickListener {
            applyAndDismiss(currentConfig.copy(field = HistorySortField.DEVICES_FOLDERS))
        }
        view.findViewById<View>(R.id.rowSortAsc).setOnClickListener {
            applyAndDismiss(currentConfig.copy(ascending = true))
        }
        view.findViewById<View>(R.id.rowSortDesc).setOnClickListener {
            applyAndDismiss(currentConfig.copy(ascending = false))
        }

        val xOffset = (-140 * context.resources.displayMetrics.density).toInt()
        val yOffset = (4 * context.resources.displayMetrics.density).toInt()
        popup.showAsDropDown(anchorView, xOffset, yOffset)
    }
}
