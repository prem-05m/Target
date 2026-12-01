package com.devotional.phynex

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * Shared rounded frosted-glass modal dialog builder matching TARGET's glassy aesthetic.
 */
object GlassDialogHelper {

    fun showConfirm(
        context: Context,
        title: String,
        message: String,
        positiveText: String,
        negativeText: String = "Cancel",
        neutralText: String? = null,
        cancelable: Boolean = true,
        onPositive: () -> Unit,
        onNeutral: (() -> Unit)? = null,
        onNegative: (() -> Unit)? = null
    ): Dialog {
        val dp = context.resources.displayMetrics.density
        val textPrimary = ContextCompat.getColor(context, R.color.screen_text)
        val textSecondary = ContextCompat.getColor(context, R.color.screen_secondary_text)
        val accent = ContextCompat.getColor(context, R.color.glass_accent)

        val dlg = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(cancelable)
            setCanceledOnTouchOutside(cancelable)
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_glass_dialog_surface)
            setPadding((22 * dp).toInt(), (20 * dp).toInt(), (22 * dp).toInt(), (18 * dp).toInt())
        }

        val tvTitle = TextView(context).apply {
            text = title
            textSize = 18f
            setTextColor(textPrimary)
            setTypeface(null, Typeface.BOLD)
        }
        val tvMsg = TextView(context).apply {
            text = message
            textSize = 14f
            setTextColor(textSecondary)
            setLineSpacing(4 * dp, 1f)
            setPadding(0, (10 * dp).toInt(), 0, (18 * dp).toInt())
        }
        root.addView(tvTitle)
        root.addView(tvMsg)

        if (!neutralText.isNullOrBlank() && onNeutral != null) {
            val btnNeutral = TextView(context).apply {
                text = neutralText
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(accent)
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_drawer_button_glass)
                setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * dp).toInt() }
                setOnClickListener {
                    dlg.dismiss()
                    onNeutral()
                }
            }
            root.addView(btnNeutral)
        }

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val btnNeg = TextView(context).apply {
            text = negativeText
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textSecondary)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_drawer_button_glass)
            setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (8 * dp).toInt()
            }
            setOnClickListener {
                dlg.dismiss()
                onNegative?.invoke()
            }
        }
        val btnPos = TextView(context).apply {
            text = positiveText
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_blue_pill_btn)
            setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                dlg.dismiss()
                onPositive()
            }
        }
        row.addView(btnNeg)
        row.addView(btnPos)
        root.addView(row)

        dlg.setContentView(root)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.42f)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            val dm = context.resources.displayMetrics
            val w = (dm.widthPixels - (48 * dp).toInt()).coerceAtMost((360 * dp).toInt())
            setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
        dlg.show()
        return dlg
    }

    fun showInput(
        context: Context,
        title: String,
        message: String,
        hint: String,
        positiveText: String,
        negativeText: String = "Cancel",
        initialText: String = "",
        onSubmit: (String) -> Unit
    ): Dialog {
        val dp = context.resources.displayMetrics.density
        val textPrimary = ContextCompat.getColor(context, R.color.screen_text)
        val textSecondary = ContextCompat.getColor(context, R.color.screen_secondary_text)

        val dlg = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(true)
            setCanceledOnTouchOutside(true)
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_glass_dialog_surface)
            setPadding((22 * dp).toInt(), (20 * dp).toInt(), (22 * dp).toInt(), (18 * dp).toInt())
        }
        val tvTitle = TextView(context).apply {
            text = title
            textSize = 18f
            setTextColor(textPrimary)
            setTypeface(null, Typeface.BOLD)
        }
        val tvMsg = TextView(context).apply {
            text = message
            textSize = 13.5f
            setTextColor(textSecondary)
            setPadding(0, (8 * dp).toInt(), 0, (12 * dp).toInt())
        }
        val input = EditText(context).apply {
            this.hint = hint
            setText(initialText)
            setSelection(initialText.length)
            textSize = 14.5f
            setTextColor(textPrimary)
            setHintTextColor(textSecondary)
            setBackgroundResource(R.drawable.bg_drawer_button_glass)
            setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (16 * dp).toInt() }
        }
        root.addView(tvTitle)
        root.addView(tvMsg)
        root.addView(input)

        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val btnNeg = TextView(context).apply {
            text = negativeText
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textSecondary)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_drawer_button_glass)
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (8 * dp).toInt()
            }
            setOnClickListener { dlg.dismiss() }
        }
        val btnPos = TextView(context).apply {
            text = positiveText
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_blue_pill_btn)
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                dlg.dismiss()
                onSubmit(input.text?.toString()?.trim().orEmpty())
            }
        }
        row.addView(btnNeg)
        row.addView(btnPos)
        root.addView(row)

        dlg.setContentView(root)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.42f)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            val dm = context.resources.displayMetrics
            val w = (dm.widthPixels - (48 * dp).toInt()).coerceAtMost((360 * dp).toInt())
            setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
        dlg.show()
        return dlg
    }
}
