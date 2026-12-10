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

    // --- Viewer side bar layout (movable, editable). ---
    /** Button ids, in order. Empty means the default order. */
    var barOrder by mutableStateOf<List<String>>(emptyList())
        private set
    /** Button ids that are turned off. */
    var barHidden by mutableStateOf<Set<String>>(emptySet())
        private set
    /** Which edge the bar sits on. */
    var barSide by mutableStateOf(BarSide.Right)
        private set
    /** Vertical position, 0 (top) .. 1 (bottom). */
    var barAnchor by mutableStateOf(0.5f)
        private set
    /** Show a text label beside each round button. */
    var barLabels by mutableStateOf(true)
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
        barOrder = p.getString("bar_order", null)?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
        barHidden = p.getString("bar_hidden", null)?.split(",")?.filter { it.isNotBlank() }?.toSet() ?: emptySet()
        barSide = if (p.getString("bar_side", "right") == "left") BarSide.Left else BarSide.Right
        barAnchor = p.getFloat("bar_anchor", 0.5f).coerceIn(0f, 1f)
        barLabels = p.getBoolean("bar_labels", true)
    }

    fun applyTheme(m: ThemeMode) { theme = m; prefs?.edit()?.putString("theme", m.name)?.apply() }
    fun applyAutoRotate(on: Boolean) { autoRotate = on; prefs?.edit()?.putBoolean("auto_rotate", on)?.apply() }
    fun applyPanelAlpha(a: Float) {
        panelAlpha = a.coerceIn(0.3f, 1f); prefs?.edit()?.putFloat("panel_alpha", panelAlpha)?.apply()
    }
    fun applyWallpaper(uri: String?) { wallpaperUri = uri; prefs?.edit()?.putString("wallpaper", uri)?.apply() }
    fun applyRating(r: Int) { rating = r.coerceIn(0, 5); prefs?.edit()?.putInt("rating", rating)?.apply() }
    fun applySound(on: Boolean) { sound = on; prefs?.edit()?.putBoolean("sound", on)?.apply() }

    fun applyBarOrder(ids: List<String>) { barOrder = ids; prefs?.edit()?.putString("bar_order", ids.joinToString(","))?.apply() }
    fun applyBarHidden(ids: Set<String>) { barHidden = ids; prefs?.edit()?.putString("bar_hidden", ids.joinToString(","))?.apply() }
    fun applyBarSide(s: BarSide) { barSide = s; prefs?.edit()?.putString("bar_side", if (s == BarSide.Left) "left" else "right")?.apply() }
    fun applyBarAnchor(a: Float) { barAnchor = a.coerceIn(0f, 1f); prefs?.edit()?.putFloat("bar_anchor", barAnchor)?.apply() }
    fun applyBarLabels(on: Boolean) { barLabels = on; prefs?.edit()?.putBoolean("bar_labels", on)?.apply() }
}
