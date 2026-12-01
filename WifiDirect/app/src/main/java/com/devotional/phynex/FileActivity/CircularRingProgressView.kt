package com.devotional.phynex.FileActivity

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

class CircularRingProgressView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var progressPercent: Int = 0
    private val strokePx = 14f * resources.displayMetrics.density

    private val isDark = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        strokeCap = Paint.Cap.ROUND
        color = if (isDark) 0x2238BDF8 else 0x1A1A84FF
    }

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        strokeCap = Paint.Cap.ROUND
        color = 0xFF1A84FF.toInt()
    }

    private val rectF = RectF()

    fun setProgress(percent: Int) {
        progressPercent = percent.coerceIn(0, 100)
        invalidate()
    }

    fun setRingColor(color: Int) {
        arcPaint.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val half = strokePx / 2f + 4f
        rectF.set(half, half, width - half, height - half)
        canvas.drawArc(rectF, 0f, 360f, false, trackPaint)
        val sweep = 360f * (progressPercent / 100f)
        if (sweep > 0f) {
            canvas.drawArc(rectF, -90f, sweep, false, arcPaint)
        }
    }
}

