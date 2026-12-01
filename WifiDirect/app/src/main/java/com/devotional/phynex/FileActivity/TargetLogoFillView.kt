package com.devotional.phynex.FileActivity

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.Drawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.devotional.phynex.R
import com.devotional.phynex.ThemeLogoHelper
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.tan

/**
 * Animated real Target app icon liquid gauge with live accelerometer sea-tilt:
 * - Phone-to-Phone: RED (#EF4444); Phone-to-PC: BLUE (#1A84FF).
 * - Send mode: starts 100% full and drains smoothly TOP -> BOTTOM to transparent outline as % increases.
 * - Receive mode: starts empty outline and fills smoothly BOTTOM -> TOP as % increases.
 * - Tilting the phone sloshes and levels the liquid surface to follow gravity.
 */
class TargetLogoFillView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), SensorEventListener {

    private var progressPercent: Int = 0
    private var isSendMode: Boolean = true
    private var activeAccentColor: Int = 0xFFEF4444.toInt()
    private val isDark = ThemeLogoHelper.isDarkModeEnabled(context)

    private var cachedSize = 0
    private var maskBitmap: Bitmap? = null
    private var baseOutlineBitmap: Bitmap? = null

    private var gravityTiltRad: Float = 0f
    private var sensorManager: SensorManager? = null
    private var accelSensor: Sensor? = null

    private val wavePathFront = Path()
    private val wavePathBack = Path()

    private val wavePaintFront = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val wavePaintBack = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        alpha = if (isDark) 52 else 46
    }

    fun setTransferMode(isSend: Boolean) {
        if (isSendMode != isSend) {
            isSendMode = isSend
            invalidate()
        }
    }

    fun setProgress(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        if (progressPercent != clamped) {
            progressPercent = clamped
            invalidate()
        }
    }

    fun setAccentColor(color: Int) {
        if (activeAccentColor != color) {
            activeAccentColor = color
            cachedSize = 0
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        try {
            sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            accelSensor?.let {
                sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
            }
        } catch (_: Exception) {
        }
    }

    override fun onDetachedFromWindow() {
        try {
            sensorManager?.unregisterListener(this)
        } catch (_: Exception) {
        }
        super.onDetachedFromWindow()
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val ax = event.values[0]
        val ay = event.values[1]
        // Tilting phone left (ax > 0) makes right side rise & left side sink naturally
        val targetTilt = (ax / ay.coerceAtLeast(2.2f)).coerceIn(-0.68f, 0.68f) * 0.58f
        gravityTiltRad += (targetTilt - gravityTiltRad) * 0.18f
        invalidate()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun ensureBitmaps(sizePx: Int) {
        if (sizePx <= 0 || cachedSize == sizePx) return
        cachedSize = sizePx
        val d: Drawable = ContextCompat.getDrawable(context, R.mipmap.ic_launcher_foreground) ?: return
        val pad = -(sizePx * 0.16f).toInt()

        val maskBmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val mc = Canvas(maskBmp)
        val maskMut = d.mutate()
        maskMut.colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
        maskMut.setBounds(pad, pad, sizePx - pad, sizePx - pad)
        maskMut.draw(mc)
        maskBitmap = maskBmp

        val ghostColor = if (isDark) Color.WHITE else Color.BLACK
        val ghostBmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val gc = Canvas(ghostBmp)
        val ghostMut = d.mutate()
        ghostMut.colorFilter = PorterDuffColorFilter(ghostColor, PorterDuff.Mode.SRC_IN)
        ghostMut.setBounds(pad, pad, sizePx - pad, sizePx - pad)
        ghostMut.draw(gc)
        baseOutlineBitmap = ghostBmp
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val sizePx = minOf(width, height)
        if (sizePx <= 0) return
        ensureBitmaps(sizePx)

        val left = (width - sizePx) / 2f
        val top = (height - sizePx) / 2f
        val maskBmp = maskBitmap ?: return
        val ghostBmp = baseOutlineBitmap ?: return

        canvas.drawBitmap(ghostBmp, left, top, ghostPaint)

        val blueFraction = if (isSendMode) {
            (100 - progressPercent) / 100f
        } else {
            progressPercent / 100f
        }

        if (blueFraction <= 0.005f) return

        val surfaceY = top + sizePx * (1f - blueFraction)
        val tSec = (SystemClock.uptimeMillis() % 100_000L) / 1000f
        val slope = tan(gravityTiltRad.toDouble()).toFloat()
        val amp1 = sizePx * 0.036f
        val amp2 = sizePx * 0.025f
        val midX = left + sizePx * 0.5f

        val rgb = activeAccentColor and 0x00FFFFFF
        wavePaintFront.color = (0xFF shl 24) or rgb
        wavePaintBack.color = (0x8C shl 24) or rgb

        wavePathBack.reset()
        wavePathFront.reset()
        val bottomY = top + sizePx + amp1 * 2f
        wavePathBack.moveTo(left - 8f, bottomY)
        wavePathFront.moveTo(left - 8f, bottomY)

        val steps = 36
        for (i in 0..steps) {
            val ratio = i / steps.toFloat()
            val x = left - 8f + (sizePx + 16f) * ratio
            val tiltOffset = (x - midX) * slope
            val yBack = surfaceY + tiltOffset +
                sin(ratio * 2.0 * PI * 1.45 - tSec * 3.1 + 1.2).toFloat() * amp2
            val yFront = surfaceY + tiltOffset +
                sin(ratio * 2.0 * PI * 1.85 + tSec * 4.2).toFloat() * amp1
            wavePathBack.lineTo(x, yBack)
            wavePathFront.lineTo(x, yFront)
        }

        wavePathBack.lineTo(left + sizePx + 8f, bottomY)
        wavePathBack.close()
        wavePathFront.lineTo(left + sizePx + 8f, bottomY)
        wavePathFront.close()

        val layerCount = canvas.saveLayer(left, top, left + sizePx, top + sizePx, null)
        canvas.drawPath(wavePathBack, wavePaintBack)
        canvas.drawPath(wavePathFront, wavePaintFront)
        canvas.drawBitmap(maskBmp, left, top, maskPaint)
        canvas.restoreToCount(layerCount)

        if (blueFraction < 0.999f) {
            postInvalidateOnAnimation()
        } else {
            // Still animate gently at 0% send / 100% fill while visible
            postInvalidateOnAnimation()
        }
    }
}
