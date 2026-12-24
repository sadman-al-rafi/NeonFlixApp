package com.neonflix.app.ui

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import com.neonflix.app.R

/**
 * Native NeonFlix visual identity and system-bar configuration.
 *
 * Colors are mirrored from the website's premium, minimal dark theme:
 * dark backgrounds, royal-blue accent, no glow or decorative effects.
 */
object NeonFlixTheme {

    private val hexColorRegex = Regex("^#[0-9a-fA-F]{6}$")

    /**
     * Enables edge-to-edge drawing with transparent system bars.
     * Icon appearance is updated later to match the website's active theme.
     */
    fun enableEdgeToEdge(activity: ComponentActivity) {
        activity.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            activity.window.isNavigationBarContrastEnforced = false
        }
    }

    /**
     * Applies a validated #RRGGBB theme color to the app background and system-bar icons.
     */
    fun applySystemBars(activity: Activity, backgroundColor: Int, isDark: Boolean) {
        val window = activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isDark
        controller.isAppearanceLightNavigationBars = !isDark
        activity.findViewById<View>(R.id.root)?.setBackgroundColor(backgroundColor)
    }

    fun parseThemeColor(value: String): Int? {
        val trimmed = value.trim()
        if (!hexColorRegex.matches(trimmed)) return null
        return try {
            Color.parseColor(trimmed)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
