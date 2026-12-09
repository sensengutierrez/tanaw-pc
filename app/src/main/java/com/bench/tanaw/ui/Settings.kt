package com.bench.tanaw.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Light/dark preference. SYSTEM follows the phone. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * App-wide, persisted UI settings (separate from language in [L]). Every value is
 * observable so the UI updates live when the user changes it in Settings.
 */
object Settings {
    var theme by mutableStateOf(ThemeMode.DARK)
        private set
    var autoRotate by mutableStateOf(true)
        private set
    /** Panel/surface opacity, 0.3..1. Below 1 lets the wallpaper show through. */
    var panelAlpha by mutableStateOf(1f)
        private set
    var wallpaperUri by mutableStateOf<String?>(null)
        private set
    var rating by mutableStateOf(0)
        private set
    /** Play a short chime when the app opens. */
    var sound by mutableStateOf(true)
        private set

    private var prefs: android.content.SharedPreferences? = null

    fun init(context: Context) {
        val p = context.getSharedPreferences("tanaw_settings", Context.MODE_PRIVATE)
        prefs = p
        theme = when (p.getString("theme", null)) {
            "LIGHT" -> ThemeMode.LIGHT
            "SYSTEM" -> ThemeMode.SYSTEM
            "DARK" -> ThemeMode.DARK
            else -> ThemeMode.DARK
        }
        autoRotate = p.getBoolean("auto_rotate", true)
        panelAlpha = p.getFloat("panel_alpha", 1f).coerceIn(0.3f, 1f)
        wallpaperUri = p.getString("wallpaper", null)
        rating = p.getInt("rating", 0)
        sound = p.getBoolean("sound", true)
    }

    fun applyTheme(m: ThemeMode) { theme = m; prefs?.edit()?.putString("theme", m.name)?.apply() }
    fun applyAutoRotate(on: Boolean) { autoRotate = on; prefs?.edit()?.putBoolean("auto_rotate", on)?.apply() }
    fun applyPanelAlpha(a: Float) {
        panelAlpha = a.coerceIn(0.3f, 1f); prefs?.edit()?.putFloat("panel_alpha", panelAlpha)?.apply()
    }
    fun applyWallpaper(uri: String?) { wallpaperUri = uri; prefs?.edit()?.putString("wallpaper", uri)?.apply() }
    fun applyRating(r: Int) { rating = r.coerceIn(0, 5); prefs?.edit()?.putInt("rating", rating)?.apply() }
    fun applySound(on: Boolean) { sound = on; prefs?.edit()?.putBoolean("sound", on)?.apply() }
}
