package com.devotional.phynex

import android.app.Activity
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

object InsetsHelper {

    fun enableEdgeToEdge(activity: Activity, lightStatusBar: Boolean? = null) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        if (lightStatusBar != null) {
            val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            controller.isAppearanceLightStatusBars = lightStatusBar
            controller.isAppearanceLightNavigationBars = lightStatusBar
        }
    }

    private fun triggerRequestOnAttach(target: View) {
        if (target.isAttachedToWindow) {
            ViewCompat.requestApplyInsets(target)
        } else {
            target.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    ViewCompat.requestApplyInsets(v)
                }

                override fun onViewDetachedFromWindow(v: View) = Unit
            })
        }
    }

    fun applySystemBarsPadding(
        view: View,
        applyTop: Boolean = true,
        applyBottom: Boolean = true,
        includeIme: Boolean = false,
        extraTopDp: Int = 0,
        extraBottomDp: Int = 0,
        onInsetsApplied: ((imeVisible: Boolean) -> Unit)? = null
    ) {
        val initialLeft = view.paddingLeft
        val initialTop = view.paddingTop
        val initialRight = view.paddingRight
        val initialBottom = view.paddingBottom
        val density = view.resources.displayMetrics.density
        val extraTopPx = (extraTopDp * density).toInt()
        val extraBottomPx = (extraBottomDp * density).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = if (includeIme) {
                insets.getInsets(WindowInsetsCompat.Type.ime())
            } else {
                androidx.core.graphics.Insets.NONE
            }
            val bottomInset = if (includeIme) maxOf(bars.bottom, ime.bottom) else bars.bottom
            val cutoutTop = insets.displayCutout?.safeInsetTop ?: 0
            val fallbackStatusPx = getStatusBarFallbackPx(view)
            val minTopPx = (40 * density).toInt()
            val resolvedTop = if (applyTop) maxOf(bars.top, cutoutTop, fallbackStatusPx, minTopPx) else 0
            v.setPadding(
                initialLeft + bars.left,
                initialTop + resolvedTop + extraTopPx,
                initialRight + bars.right,
                initialBottom + (if (applyBottom) bottomInset else 0) + extraBottomPx
            )
            onInsetsApplied?.invoke(includeIme && ime.bottom > bars.bottom)
            insets
        }
        triggerRequestOnAttach(view)
    }

    /**
     * Listens on android.R.id.content (the parent of DrawerLayout) so DrawerLayout's own
     * fitsSystemWindows / inset interception on Nothing OS / Android 15-16 can never swallow
     * or zero-out top status/cutout insets for topHeader, bottomNav, and sidebarDrawer.
     */
    fun applyDrawerRootInsets(
        activity: Activity,
        topHeader: View,
        bottomNav: View,
        sidebarDrawer: View
    ) {
        enableEdgeToEdge(activity)

        val hdrL = topHeader.paddingLeft
        val hdrT = topHeader.paddingTop
        val hdrR = topHeader.paddingRight
        val hdrB = topHeader.paddingBottom

        val density = topHeader.resources.displayMetrics.density
        val initialStatusPx = (52 * density).toInt() + (6 * density).toInt()
        topHeader.setPadding(hdrL, hdrT + initialStatusPx, hdrR, hdrB)

        val navLpInitial = bottomNav.layoutParams as? android.view.ViewGroup.MarginLayoutParams
        val initMarginL = navLpInitial?.leftMargin ?: 0
        val initMarginR = navLpInitial?.rightMargin ?: 0
        val initMarginB = navLpInitial?.bottomMargin ?: 0

        val sideL = sidebarDrawer.paddingLeft
        val sideT = sidebarDrawer.paddingTop
        val sideR = sidebarDrawer.paddingRight
        val sideB = sidebarDrawer.paddingBottom

        val contentRoot = activity.findViewById<View>(android.R.id.content) ?: activity.window.decorView
        ViewCompat.setOnApplyWindowInsetsListener(contentRoot) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val cutoutTop = insets.displayCutout?.safeInsetTop ?: 0
            val fallbackStatusPx = getStatusBarFallbackPx(topHeader)
            val d = topHeader.resources.displayMetrics.density
            val minTopPx = (52 * d).toInt()
            val resolvedTop = maxOf(bars.top, cutoutTop, fallbackStatusPx, minTopPx) + (6 * d).toInt()

            topHeader.setPadding(
                hdrL + bars.left,
                hdrT + resolvedTop,
                hdrR + bars.right,
                hdrB
            )
            val lp = bottomNav.layoutParams as? android.view.ViewGroup.MarginLayoutParams
            if (lp != null) {
                lp.leftMargin = initMarginL + bars.left
                lp.rightMargin = initMarginR + bars.right
                lp.bottomMargin = initMarginB + bars.bottom
                bottomNav.layoutParams = lp
            }
            sidebarDrawer.setPadding(
                sideL + bars.left,
                sideT + resolvedTop,
                sideR,
                sideB + bars.bottom
            )
            insets
        }
        triggerRequestOnAttach(contentRoot)
    }

    private fun getStatusBarFallbackPx(view: View): Int {
        val resId = view.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) view.resources.getDimensionPixelSize(resId) else 0
    }
}
