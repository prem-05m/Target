package com.devotional.phynex.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.sin

/**
 * Animated WhatsApp/TARGET frequency waveform timeline with scrubber thumb dot.
 * Highlights played bars, oscillates bar heights while playing, and supports tap/drag seek.
 */
class AudioWaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onSeek: ((Float) -> Unit)? = null

    private val barCount = 26
    private val baseAmplitudes = FloatArray(barCount) { idx ->
        0.28f + 0.62f * abs(sin((idx + 1) * 0.72f))
    }

    private var progressRatio: Float = 0f
    private var isPlaying: Boolean = false
    private var animPhase: Float = 0f
    private var activeColor: Int = 0xFF38BDF8.toInt()
    private var inactiveColor: Int = 0x5594A3B8
    private var thumbColor: Int = 0xFF38BDF8.toInt()

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    fun setColors(active: Int, inactive: Int, thumb: Int = active) {
        activeColor = active
        inactiveColor = inactive
        thumbColor = thumb
        invalidate()
    }

    fun setPlaybackState(playing: Boolean, progress: Float) {
        isPlaying = playing
        progressRatio = progress.coerceIn(0f, 1f)
        if (playing) {
            animPhase += 0.42f
        } else {
            animPhase = 0f
        }
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val seekCb = onSeek ?: return super.onTouchEvent(event)
        if (width <= 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val ratio = (event.x / width.toFloat()).coerceIn(0f, 1f)
                progressRatio = ratio
                seekCb(ratio)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padX = 8f
        val usableW = (w - padX * 2f).coerceAtLeast(1f)
        val step = usableW / barCount
        barPaint.strokeWidth = (step * 0.54f).coerceIn(3f, 7f)
        val midY = h / 2f
        val maxHalf = (h - barPaint.strokeWidth) * 0.46f
        val playedBars = (progressRatio * barCount).toInt()

        for (i in 0 until barCount) {
            val base = baseAmplitudes[i]
            val mod = if (isPlaying) {
                (0.68f + 0.44f * abs(sin(animPhase + i * 0.65f))).coerceIn(0.30f, 1.0f)
            } else {
                base
            }
            val half = (mod * maxHalf).coerceAtLeast(2.8f)
            val cx = padX + step * (i + 0.5f)
            barPaint.color = if (i <= playedBars && (isPlaying || progressRatio > 0f)) activeColor else inactiveColor
            canvas.drawLine(cx, midY - half, cx, midY + half, barPaint)
        }

        val thumbX = (padX + progressRatio * usableW).coerceIn(padX, w - padX)
        val thumbR = (h * 0.21f).coerceIn(6f, 11f)
        thumbPaint.color = thumbColor
        canvas.drawCircle(thumbX, midY, thumbR, thumbPaint)
    }
}
