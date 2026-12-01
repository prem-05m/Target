package com.devotional.phynex.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.random.Random

/**
 * Animated racing wind speed stripes and thrust lines pushing the logo upward.
 */
class SpeedStripesView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class Stripe(
        var xRatio: Float,
        var y: Float,
        var length: Float,
        var width: Float,
        var speed: Float,
        var alpha: Int
    )

    private val stripes = mutableListOf<Stripe>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private var animator: ValueAnimator? = null
    private var globalAlpha = 1.0f

    init {
        // Generate random speed stripes concentrated in center-bottom
        for (i in 0 until 40) {
            stripes.add(
                Stripe(
                    xRatio = 0.15f + Random.nextFloat() * 0.70f,
                    y = Random.nextFloat() * 1200f,
                    length = 70f + Random.nextFloat() * 180f,
                    width = 2.5f + Random.nextFloat() * 4.5f,
                    speed = 22f + Random.nextFloat() * 32f,
                    alpha = 140 + Random.nextInt(115)
                )
            )
        }
    }

    fun startSpeedAnimation() {
        globalAlpha = 1.0f
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val h = if (height > 0) height.toFloat() else 1200f
                for (s in stripes) {
                    s.y -= s.speed
                    if (s.y + s.length < 0) {
                        s.y = h + Random.nextFloat() * 300f
                        s.xRatio = 0.20f + Random.nextFloat() * 0.60f
                        s.speed = 24f + Random.nextFloat() * 36f
                    }
                }
                invalidate()
            }
            start()
        }
    }

    fun fadeOut(durationMs: Long = 500) {
        animate().alpha(0f).setDuration(durationMs).withEndAction {
            animator?.cancel()
            visibility = GONE
        }.start()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return

        for (s in stripes) {
            val startX = s.xRatio * w
            val topY = s.y
            val bottomY = s.y + s.length

            val currentAlpha = ((s.alpha * globalAlpha)).toInt().coerceIn(0, 255)
            val topColor = Color.argb(currentAlpha, 56, 189, 248)
            val bottomColor = Color.argb(0, 56, 189, 248)

            paint.shader = LinearGradient(
                startX, topY,
                startX, bottomY,
                topColor, bottomColor,
                Shader.TileMode.CLAMP
            )
            paint.strokeWidth = s.width
            canvas.drawLine(startX, topY, startX, bottomY, paint)
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
