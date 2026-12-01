package com.devotional.phynex

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils

/**
 * Modern Expanding Pill Floating Bottom Navigation Bar:
 * - Fully transparent floating container with a sleek glass border.
 * - Active tab smoothly expands into a vibrant pill with its label sliding out.
 * - Inactive tabs shrink down to compact outline icons.
 * - Unread chat badge support.
 */
class CurvedNotchBottomNavView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    // Design parameters
    private val pillHeight = 44f * density
    private val iconSize = 22f * density
    private val iconTextGap = 7f * density
    private val containerPaddingX = 8f * density

    private val isDark = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
    private val containerBorderColor = if (isDark) Color.argb(55, 56, 189, 248) else Color.argb(38, 26, 132, 255)
    private val containerBgColor = if (isDark) Color.BLACK else Color.WHITE
    private val pillGlassFill = if (isDark) Color.argb(38, 255, 255, 255) else Color.argb(24, 0, 0, 0)
    private val pillGlassStroke = if (isDark) Color.argb(85, 255, 255, 255) else Color.argb(55, 0, 0, 0)
    private val inactiveIconColor = Color.parseColor(if (isDark) "#94A3B8" else "#64748B")
    private val activeIconColor = if (isDark) Color.WHITE else Color.BLACK
    private val activeTextColor = if (isDark) Color.WHITE else Color.BLACK

    // Container paints
    private val containerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = containerBgColor
        style = Paint.Style.FILL
    }

    private val containerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = containerBorderColor
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }

    // Active pill paints
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.TRANSPARENT
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }

    // Text paint
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = activeTextColor
        textSize = 13.5f * density
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }

    // Badge paints (WhatsApp-style green unread badge)
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22C55E")
        style = Paint.Style.FILL
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 9.5f * density
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    private val tabLabels = listOf("Home", "PC Share", "History", "Chats")

    private val tabIcons: List<Drawable?> = listOf(
        ContextCompat.getDrawable(context, R.drawable.ic_m3_home),
        ContextCompat.getDrawable(context, R.drawable.ic_m3_pc),
        ContextCompat.getDrawable(context, R.drawable.ic_m3_history),
        ContextCompat.getDrawable(context, R.drawable.ic_m3_chat)
    )

    private val tabCount = tabLabels.size
    private var selectedIndex = 0
    private var chatsBadgeCount = 0

    // Animation state: fraction from 0f (collapsed) to 1f (fully expanded)
    private val fractions = FloatArray(tabCount) { if (it == 0) 1f else 0f }
    private var animator: ValueAnimator? = null
    private var isInitialized = false

    // Cache tab segment bounds for touch handling
    private val tabBounds = Array(tabCount) { RectF() }

    var onTabSelectedListener: ((Int) -> Unit)? = null

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    fun setSelectedTab(index: Int, animate: Boolean = true) {
        val safeIndex = index.coerceIn(0, tabCount - 1)
        if (safeIndex == selectedIndex && isInitialized) return

        selectedIndex = safeIndex

        if (!animate || !isInitialized) {
            for (i in 0 until tabCount) {
                fractions[i] = if (i == selectedIndex) 1f else 0f
            }
            invalidate()
        } else {
            animator?.cancel()
            val startFractions = fractions.clone()
            val targetFractions = FloatArray(tabCount) { if (it == selectedIndex) 1f else 0f }

            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 280
                interpolator = DecelerateInterpolator(1.8f)
                addUpdateListener { va ->
                    val progress = va.animatedFraction
                    for (i in 0 until tabCount) {
                        fractions[i] = startFractions[i] + (targetFractions[i] - startFractions[i]) * progress
                    }
                    invalidate()
                }
                start()
            }
        }
    }

    fun getSelectedTab(): Int = selectedIndex

    fun setChatsBadge(count: Int) {
        if (chatsBadgeCount != count) {
            chatsBadgeCount = count
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        isInitialized = true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            val x = event.x
            for (i in 0 until tabCount) {
                if (x >= tabBounds[i].left && x <= tabBounds[i].right) {
                    if (i != selectedIndex) {
                        setSelectedTab(i, animate = true)
                        onTabSelectedListener?.invoke(i)
                    }
                    performClick()
                    return true
                }
            }
            performClick()
            return true
        }
        return true
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. Draw Clean Floating Container without outer border stroke
        val containerPad = 2f * density
        val containerRect = RectF(containerPad, containerPad, w - containerPad, h - containerPad)
        val containerCornerRadius = containerRect.height() / 2f

        canvas.drawRoundRect(containerRect, containerCornerRadius, containerCornerRadius, containerFillPaint)

        // 2. Measure tab widths
        val usableW = w - (2f * containerPaddingX)
        val collapsedW = iconSize + (22f * density)
        val desiredWidths = FloatArray(tabCount)
        val expandedWidths = FloatArray(tabCount)

        for (i in 0 until tabCount) {
            val textW = textPaint.measureText(tabLabels[i])
            val badgeExtra = if (i == 3 && chatsBadgeCount > 0) 18f * density else 0f
            // Full expanded width: icon + gap + label + badge + horizontal padding
            val fullExpandedW = iconSize + iconTextGap + textW + badgeExtra + (26f * density)
            expandedWidths[i] = fullExpandedW
            desiredWidths[i] = collapsedW + (fullExpandedW - collapsedW) * fractions[i]
        }

        val sumDesired = desiredWidths.sum()
        val extraSpacing = (usableW - sumDesired).coerceAtLeast(0f) / tabCount.toFloat()

        // 3. Compute tab layout positions
        var curX = containerPaddingX
        val tabCentersX = FloatArray(tabCount)

        for (i in 0 until tabCount) {
            val allocatedW = desiredWidths[i] + extraSpacing
            tabBounds[i].set(curX, 0f, curX + allocatedW, h)
            tabCentersX[i] = curX + (allocatedW / 2f)
            curX += allocatedW
        }

        // 4. Draw each tab
        val pillTop = (h - pillHeight) / 2f
        val pillBottom = pillTop + pillHeight

        for (i in 0 until tabCount) {
            val f = fractions[i]
            val cx = tabCentersX[i]
            val d = tabIcons[i] ?: continue
            val label = tabLabels[i]

            // A. Draw Expanding Pill Background for active/expanding tab
            if (f > 0.001f) {
                val fullPillW = expandedWidths[i]
                val currentPillW = collapsedW + (fullPillW - collapsedW) * f
                val pillLeft = cx - (currentPillW / 2f)
                val pillRight = cx + (currentPillW / 2f)
                val pillRect = RectF(pillLeft, pillTop, pillRight, pillBottom)

                // Transparent Glass Active Tab Highlight (no solid blue fill)
                pillPaint.shader = null
                pillPaint.color = pillGlassFill
                pillPaint.alpha = (f * Color.alpha(pillGlassFill)).toInt()
                pillStrokePaint.color = pillGlassStroke
                pillStrokePaint.alpha = (f * Color.alpha(pillGlassStroke)).toInt()

                canvas.drawRoundRect(pillRect, pillHeight / 2f, pillHeight / 2f, pillPaint)
                canvas.drawRoundRect(pillRect, pillHeight / 2f, pillHeight / 2f, pillStrokePaint)

                // B. Draw Icon & Sliding Label
                val textW = textPaint.measureText(label)
                val hasBadge = (i == 3 && chatsBadgeCount > 0)
                val badgeExtra = if (hasBadge) 18f * density else 0f
                val fullContentW = iconSize + iconTextGap + textW + badgeExtra

                // When expanding, content slides from center to left
                val targetContentLeft = cx - (fullContentW / 2f)
                val collapsedContentLeft = cx - (iconSize / 2f)
                val iconLeft = collapsedContentLeft + (targetContentLeft - collapsedContentLeft) * f
                val iconTop = (h - iconSize) / 2f

                // Draw Icon
                d.mutate()
                d.setTint(ColorUtils.blendARGB(inactiveIconColor, activeIconColor, f))
                d.setBounds(
                    iconLeft.toInt(),
                    iconTop.toInt(),
                    (iconLeft + iconSize).toInt(),
                    (iconTop + iconSize).toInt()
                )
                d.draw(canvas)

                // Draw Sliding Label with clipping inside pill
                if (f > 0.05f) {
                    canvas.save()
                    canvas.clipRect(pillRect)

                    val textLeft = iconLeft + iconSize + iconTextGap
                    val textY = (h / 2f) - ((textPaint.descent() + textPaint.ascent()) / 2f)
                    textPaint.alpha = (f * 255).toInt()
                    canvas.drawText(label, textLeft, textY, textPaint)

                    // Active badge inside pill
                    if (hasBadge) {
                        val badgeX = textLeft + textW + (10f * density)
                        val badgeY = h / 2f
                        val badgeR = 7.5f * density
                        badgePaint.alpha = (f * 255).toInt()
                        badgeTextPaint.alpha = (f * 255).toInt()
                        canvas.drawCircle(badgeX, badgeY, badgeR, badgePaint)
                        val badgeStr = if (chatsBadgeCount > 99) "99+" else chatsBadgeCount.toString()
                        val badgeTextY = badgeY - ((badgeTextPaint.descent() + badgeTextPaint.ascent()) / 2f)
                        canvas.drawText(badgeStr, badgeX, badgeTextY, badgeTextPaint)
                    }

                    canvas.restore()
                }
            } else {
                // Inactive / Shrunk tab: draw compact icon centered
                val iconLeft = cx - (iconSize / 2f)
                val iconTop = (h - iconSize) / 2f

                d.mutate()
                d.setTint(inactiveIconColor)
                d.setBounds(
                    iconLeft.toInt(),
                    iconTop.toInt(),
                    (iconLeft + iconSize).toInt(),
                    (iconTop + iconSize).toInt()
                )
                d.draw(canvas)

                // Inactive Chats badge at top-right of icon
                if (i == 3 && chatsBadgeCount > 0) {
                    val badgeX = iconLeft + iconSize + (1f * density)
                    val badgeY = iconTop - (1f * density)
                    val badgeR = 6.5f * density
                    badgePaint.alpha = 255
                    badgeTextPaint.alpha = 255
                    canvas.drawCircle(badgeX, badgeY, badgeR, badgePaint)
                    val badgeStr = if (chatsBadgeCount > 99) "99+" else chatsBadgeCount.toString()
                    val badgeTextY = badgeY - ((badgeTextPaint.descent() + badgeTextPaint.ascent()) / 2f)
                    canvas.drawText(badgeStr, badgeX, badgeTextY, badgeTextPaint)
                }
            }
        }
    }
}
