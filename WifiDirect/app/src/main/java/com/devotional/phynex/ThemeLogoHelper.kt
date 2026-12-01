package com.devotional.phynex

import android.content.Context
import android.content.res.Configuration
import android.widget.ImageView
import androidx.appcompat.app.AppCompatDelegate

object ThemeLogoHelper {

    private const val PREFS_NAME = "target_theme_prefs"
    private const val KEY_THEME_MODE = "app_theme_mode"

    const val THEME_SYSTEM = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    const val THEME_DARK = AppCompatDelegate.MODE_NIGHT_YES
    const val THEME_LIGHT = AppCompatDelegate.MODE_NIGHT_NO

    fun initTheme(context: Context) {
        val mode = getSavedThemeMode(context)
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    fun getSavedThemeMode(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_THEME_MODE, THEME_DARK)
    }

    fun setThemeMode(context: Context, mode: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_THEME_MODE, mode)
            .apply()
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    fun toggleTheme(context: Context): Int {
        val current = getSavedThemeMode(context)
        val next = when (current) {
            THEME_DARK -> THEME_LIGHT
            THEME_LIGHT -> THEME_SYSTEM
            else -> THEME_DARK
        }
        setThemeMode(context, next)
        return next
    }

    fun getThemeLabel(context: Context): String {
        return when (getSavedThemeMode(context)) {
            THEME_DARK -> "Theme: Dark Mode 🌙"
            THEME_LIGHT -> "Theme: Light Mode ☀️"
            else -> "Theme: System Default ⚙️"
        }
    }

    fun isDarkModeEnabled(context: Context): Boolean {
        val nightModeFlags =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return nightModeFlags == Configuration.UI_MODE_NIGHT_YES
    }

    fun applyThemeLogo(context: Context, imageView: ImageView?) {
        imageView ?: return
        val logoRes = if (isDarkModeEnabled(context)) {
            R.drawable.logo_target_dark
        } else {
            R.drawable.logo_target_light
        }
        imageView.setImageResource(logoRes)
    }
}
