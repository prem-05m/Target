package com.devotional.phynex.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import com.devotional.phynex.ThemeLogoHelper
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Ambient floating symbols background layer with optional centered plain-background app icon watermark.
 * - Theme-aware: pure white symbols on black dark mode, pure black symbols on white light mode.
 * - Supports HOME, UP (Send), DOWN (Receive), PC_SHARE, HISTORY, CHATS symbol sets.
 */
class FloatingParticlesView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class MotionMode {
        HOME,
        UP,
        DOWN
    }

    enum class ThemeType {
        SHARE,
        PC_SHARE,
        HISTORY,
        CHATS
    }

    private enum class SymbolKind {
        STAR,
        STONE,
        WIFI,
        BOLT,
        SHARE_PLANE,
        SYNC,
        PC_LAPTOP,
        WINDOWS_GRID,
        FILE_DOC,
        MEDIA_PLAY,
        CHAT_BUBBLE,
        TEXT_GLYPH
    }

    private data class Particle(
        var xRatio: Float,
        var yRatio: Float,
        var homeXRatio: Float,
        var homeYRatio: Float,
        var vx: Float,
        var vy: Float,
        var sizeDp: Float,
        var alpha: Int,
        var kind: SymbolKind,
        var textGlyph: String,
        var rotation: Float,
        var rotSpeed: Float,
        var phase: Float
    )

    private var motionMode: MotionMode = MotionMode.HOME
    private var themeType: ThemeType = ThemeType.SHARE
    private var showWatermark: Boolean = false
    private var watermarkBitmap: Bitmap? = null
    private var touchX: Float = -1f
    private var touchY: Float = -1f
    private var touchActiveUntilMs: Long = 0L

    fun updateTouchPoint(rawX: Float, rawY: Float, active: Boolean) {
        if (motionMode != MotionMode.HOME) return
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        touchX = rawX - loc[0]
        touchY = rawY - loc[1]
        touchActiveUntilMs = if (active) android.os.SystemClock.uptimeMillis() + 1200L else android.os.SystemClock.uptimeMillis() + 650L
    }

    private val isDark = ThemeLogoHelper.isDarkModeEnabled(context)
    private val particleColor = if (isDark) Color.WHITE else Color.BLACK

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = particleColor
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = particleColor
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = particleColor
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val watermarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        alpha = if (isDark) 18 else 16
        isFilterBitmap = true
    }

    private val tmpPath = Path()
    private val tmpRect = RectF()
    private val particles = mutableListOf<Particle>()
    private var animator: ValueAnimator? = null

    private val chatGlyphs = arrayOf("A", "B", "T", "1", "2", "7", "@", "#", "✓✓", "Hi")

    init {
        populateParticles()
    }

    fun configure(
        mode: MotionMode,
        showWatermark: Boolean = false,
        theme: ThemeType = ThemeType.SHARE
    ) {
        this.motionMode = mode
        this.showWatermark = showWatermark
        this.themeType = theme
        populateParticles()
        invalidate()
    }

    fun setWatermarkDrawable(resId: Int) {
        try {
            val d: Drawable = ContextCompat.getDrawable(context, resId) ?: return
            // Large plain transparent foreground icon (scale slightly inside canvas so adaptive padding crops out cleanly)
            val sz = (330f * resources.displayMetrics.density).toInt().coerceAtLeast(240)
            val pad = -(sz * 0.16f).toInt()
            val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            d.setBounds(pad, pad, sz - pad, sz - pad)
            d.draw(c)
            watermarkBitmap = bmp
            invalidate()
        } catch (_: Exception) {
        }
    }

    private fun kindsForTheme(): List<SymbolKind> {
        return when (themeType) {
            ThemeType.PC_SHARE -> listOf(
                SymbolKind.PC_LAPTOP,
                SymbolKind.WINDOWS_GRID,
                SymbolKind.SHARE_PLANE,
                SymbolKind.BOLT,
                SymbolKind.WIFI,
                SymbolKind.STAR,
                SymbolKind.STONE
            )
            ThemeType.HISTORY -> listOf(
                SymbolKind.FILE_DOC,
                SymbolKind.MEDIA_PLAY,
                SymbolKind.SYNC,
                SymbolKind.STAR,
                SymbolKind.STONE
            )
            ThemeType.CHATS -> listOf(
                SymbolKind.CHAT_BUBBLE,
                SymbolKind.TEXT_GLYPH,
                SymbolKind.TEXT_GLYPH,
                SymbolKind.STAR,
                SymbolKind.STONE
            )
            ThemeType.SHARE -> listOf(
                SymbolKind.STAR,
                SymbolKind.STONE,
                SymbolKind.WIFI,
                SymbolKind.BOLT,
                SymbolKind.SHARE_PLANE,
                SymbolKind.SYNC
            )
        }
    }

    private fun populateParticles() {
        particles.clear()
        val count = 64
        val cols = 8
        val rows = (count + cols - 1) / cols
        val rng = Random(2069)
        val kinds = kindsForTheme()
        for (i in 0 until count) {
            val col = i % cols
            val row = i / cols
            val gx = (col + 0.14f + rng.nextFloat() * 0.72f) / cols.toFloat()
            val gy = (row + 0.10f + rng.nextFloat() * 0.80f) / rows.toFloat()

            val baseSpeed = when (motionMode) {
                MotionMode.HOME -> 0.00025f + rng.nextFloat() * 0.00035f
                MotionMode.UP -> -(0.0022f + rng.nextFloat() * 0.0020f)
                MotionMode.DOWN -> 0.0022f + rng.nextFloat() * 0.0020f
            }
            val vx = if (motionMode == MotionMode.HOME) {
                (rng.nextFloat() - 0.5f) * 0.0004f
            } else {
                0f
            }
            val vy = if (motionMode == MotionMode.HOME) {
                (rng.nextFloat() - 0.5f) * 0.0004f
            } else {
                baseSpeed
            }
            val kind = kinds[i % kinds.size]
            particles.add(
                Particle(
                    xRatio = gx,
                    yRatio = gy,
                    homeXRatio = gx,
                    homeYRatio = gy,
                    vx = vx,
                    vy = vy,
                    sizeDp = if (kind == SymbolKind.STONE || kind == SymbolKind.STAR) {
                        3.6f + rng.nextFloat() * 3.8f
                    } else {
                        6.4f + rng.nextFloat() * 5.2f
                    },
                    alpha = 16 + rng.nextInt(30),
                    kind = kind,
                    textGlyph = chatGlyphs[i % chatGlyphs.size],
                    rotation = rng.nextFloat() * 40f - 20f,
                    rotSpeed = (rng.nextFloat() - 0.5f) * 0.45f,
                    phase = rng.nextFloat() * 6.28f
                )
            )
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAnimating()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    private fun startAnimating() {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val now = android.os.SystemClock.uptimeMillis()
                val hasTouch = motionMode == MotionMode.HOME && touchX >= 0f && now < touchActiveUntilMs && width > 0 && height > 0
                val cxR = if (hasTouch) touchX / width.toFloat() else 0f
                val cyR = if (hasTouch) touchY / height.toFloat() else 0f
                val wF = width.coerceAtLeast(1).toFloat()
                val hF = height.coerceAtLeast(1).toFloat()
                val aspect = hF / wF
                val repelR = (76f * resources.displayMetrics.density) / wF

                for (i in particles.indices) {
                    val p = particles[i]
                    p.phase += 0.024f
                    if (motionMode == MotionMode.HOME) {
                        // Gentle home ambient drift + smooth restoration to balanced grid
                        val targetX = (p.homeXRatio + cos(p.phase) * 0.012f).coerceIn(0.02f, 0.98f)
                        val targetY = (p.homeYRatio + sin(p.phase) * 0.012f).coerceIn(0.02f, 0.98f)
                        p.xRatio += (targetX - p.xRatio) * 0.055f
                        p.yRatio += (targetY - p.yRatio) * 0.055f

                        if (hasTouch) {
                            val dx = p.xRatio - cxR
                            val dy = (p.yRatio - cyR) * aspect
                            val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                            if (dist < repelR) {
                                val safeDist = dist.coerceAtLeast(0.008f)
                                val nx = if (dist < 0.008f) cos(p.phase) else dx / safeDist
                                val ny = if (dist < 0.008f) sin(p.phase) else dy / safeDist
                                val force = ((repelR - dist) / repelR) * 0.11f
                                p.xRatio += nx * force
                                p.yRatio += (ny * force) / aspect.coerceAtLeast(0.4f)
                            }
                        }
                        p.xRatio = p.xRatio.coerceIn(0.01f, 0.99f)
                        p.yRatio = p.yRatio.coerceIn(0.01f, 0.99f)
                    } else {
                        // Pure UP or DOWN flow with zero horizontal drift
                        p.yRatio += p.vy
                        if (p.yRatio < -0.05f) p.yRatio = 1.05f
                        if (p.yRatio > 1.05f) p.yRatio = -0.05f
                    }
                    p.rotation = (p.rotation + p.rotSpeed * 0.6f) % 360f
                }
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density

        if (showWatermark) {
            val bmp = watermarkBitmap
            if (bmp != null) {
                val left = (w - bmp.width) / 2f
                val top = (h - bmp.height) / 2f
                canvas.drawBitmap(bmp, left, top, watermarkPaint)
            }
        }

        for (p in particles) {
            val cx = p.xRatio * w
            val cy = p.yRatio * h
            val r = p.sizeDp * density
            fillPaint.alpha = p.alpha
            strokePaint.alpha = p.alpha
            strokePaint.strokeWidth = (1.0f * density).coerceAtLeast(1.1f)
            textPaint.alpha = p.alpha

            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(p.rotation)
            when (p.kind) {
                SymbolKind.STAR -> {
                    tmpPath.reset()
                    val inner = r * 0.36f
                    tmpPath.moveTo(0f, -r)
                    tmpPath.lineTo(inner, -inner)
                    tmpPath.lineTo(r, 0f)
                    tmpPath.lineTo(inner, inner)
                    tmpPath.lineTo(0f, r)
                    tmpPath.lineTo(-inner, inner)
                    tmpPath.lineTo(-r, 0f)
                    tmpPath.lineTo(-inner, -inner)
                    tmpPath.close()
                    canvas.drawPath(tmpPath, fillPaint)
                }
                SymbolKind.STONE -> {
                    tmpRect.set(-r * 0.72f, -r * 0.52f, r * 0.72f, r * 0.52f)
                    canvas.drawRoundRect(tmpRect, r * 0.4f, r * 0.4f, fillPaint)
                }
                SymbolKind.WIFI -> {
                    tmpRect.set(-r * 0.9f, -r * 0.4f, r * 0.9f, r * 1.1f)
                    canvas.drawArc(tmpRect, 225f, 90f, false, strokePaint)
                    tmpRect.set(-r * 0.55f, -r * 0.05f, r * 0.55f, r * 0.95f)
                    canvas.drawArc(tmpRect, 225f, 90f, false, strokePaint)
                    canvas.drawCircle(0f, r * 0.55f, r * 0.14f, fillPaint)
                }
                SymbolKind.BOLT -> {
                    tmpPath.reset()
                    tmpPath.moveTo(r * 0.15f, -r * 0.9f)
                    tmpPath.lineTo(-r * 0.55f, r * 0.08f)
                    tmpPath.lineTo(0f, r * 0.08f)
                    tmpPath.lineTo(-r * 0.2f, r * 0.9f)
                    tmpPath.lineTo(r * 0.55f, -r * 0.08f)
                    tmpPath.lineTo(0f, -r * 0.08f)
                    tmpPath.close()
                    canvas.drawPath(tmpPath, fillPaint)
                }
                SymbolKind.SHARE_PLANE -> {
                    tmpPath.reset()
                    tmpPath.moveTo(r * 0.9f, -r * 0.3f)
                    tmpPath.lineTo(-r * 0.75f, -r * 0.75f)
                    tmpPath.lineTo(-r * 0.35f, 0f)
                    tmpPath.lineTo(-r * 0.75f, r * 0.75f)
                    tmpPath.close()
                    canvas.drawPath(tmpPath, strokePaint)
                }
                SymbolKind.SYNC -> {
                    tmpRect.set(-r * 0.75f, -r * 0.75f, r * 0.75f, r * 0.75f)
                    canvas.drawArc(tmpRect, -30f, 130f, false, strokePaint)
                    canvas.drawArc(tmpRect, 150f, 130f, false, strokePaint)
                }
                SymbolKind.PC_LAPTOP -> {
                    tmpRect.set(-r * 0.72f, -r * 0.55f, r * 0.72f, r * 0.35f)
                    canvas.drawRoundRect(tmpRect, r * 0.14f, r * 0.14f, strokePaint)
                    canvas.drawLine(-r * 0.95f, r * 0.52f, r * 0.95f, r * 0.52f, strokePaint)
                }
                SymbolKind.WINDOWS_GRID -> {
                    val g = r * 0.12f
                    val s = r * 0.48f
                    tmpRect.set(-s - g, -s - g, -g, -g)
                    canvas.drawRect(tmpRect, fillPaint)
                    tmpRect.set(g, -s - g, s + g, -g)
                    canvas.drawRect(tmpRect, fillPaint)
                    tmpRect.set(-s - g, g, -g, s + g)
                    canvas.drawRect(tmpRect, fillPaint)
                    tmpRect.set(g, g, s + g, s + g)
                    canvas.drawRect(tmpRect, fillPaint)
                }
                SymbolKind.FILE_DOC -> {
                    tmpRect.set(-r * 0.55f, -r * 0.72f, r * 0.55f, r * 0.72f)
                    canvas.drawRoundRect(tmpRect, r * 0.16f, r * 0.16f, strokePaint)
                    canvas.drawLine(-r * 0.28f, -r * 0.2f, r * 0.28f, -r * 0.2f, strokePaint)
                    canvas.drawLine(-r * 0.28f, r * 0.18f, r * 0.20f, r * 0.18f, strokePaint)
                }
                SymbolKind.MEDIA_PLAY -> {
                    canvas.drawCircle(0f, 0f, r * 0.78f, strokePaint)
                    tmpPath.reset()
                    tmpPath.moveTo(-r * 0.24f, -r * 0.36f)
                    tmpPath.lineTo(r * 0.42f, 0f)
                    tmpPath.lineTo(-r * 0.24f, r * 0.36f)
                    tmpPath.close()
                    canvas.drawPath(tmpPath, fillPaint)
                }
                SymbolKind.CHAT_BUBBLE -> {
                    tmpRect.set(-r * 0.8f, -r * 0.55f, r * 0.8f, r * 0.45f)
                    canvas.drawRoundRect(tmpRect, r * 0.32f, r * 0.32f, strokePaint)
                    canvas.drawLine(-r * 0.35f, r * 0.45f, -r * 0.55f, r * 0.80f, strokePaint)
                }
                SymbolKind.TEXT_GLYPH -> {
                    textPaint.textSize = r * 1.45f
                    val ty = -((textPaint.descent() + textPaint.ascent()) / 2f)
                    canvas.drawText(p.textGlyph, 0f, ty, textPaint)
                }
            }
            canvas.restore()
        }
    }
}
