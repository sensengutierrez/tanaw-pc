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

    /** User-added keyboard shortcuts for the Hotkey tab. */
    var customHotkeys by mutableStateOf<List<HotkeySpec>>(emptyList())
        private set

    /** On-screen game pad layout (joystick + buttons and their keys). */
    var gamePad by mutableStateOf(GamePadConfig())
        private set
    /** Separate layout used while the phone is upright. */
    var gamePadPortrait by mutableStateOf(GamePadConfig.PORTRAIT_DEFAULT)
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
        customHotkeys = HotkeySpec.decodeList(p.getString("custom_hotkeys", null))
        gamePad = GamePadConfig.decode(p.getString("game_pad", null))
        gamePadPortrait = GamePadConfig.decode(p.getString("game_pad_portrait", null), GamePadConfig.PORTRAIT_DEFAULT)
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

    fun applyGamePad(c: GamePadConfig) { gamePad = c; prefs?.edit()?.putString("game_pad", c.encode())?.apply() }
    fun applyGamePadPortrait(c: GamePadConfig) {
        gamePadPortrait = c; prefs?.edit()?.putString("game_pad_portrait", c.encode())?.apply()
    }

    fun addHotkey(h: HotkeySpec) {
        customHotkeys = customHotkeys + h
        prefs?.edit()?.putString("custom_hotkeys", HotkeySpec.encodeList(customHotkeys))?.apply()
    }

    fun removeHotkey(h: HotkeySpec) {
        customHotkeys = customHotkeys.filterNot { it === h || (it.label == h.label && it.key == h.key && it.mods == h.mods) }
        prefs?.edit()?.putString("custom_hotkeys", HotkeySpec.encodeList(customHotkeys))?.apply()
    }
}

/** A keyboard shortcut: a label plus the key and modifiers it sends. */
data class HotkeySpec(val label: String, val key: String, val mods: List<String>) {
    companion object {
        fun encodeList(list: List<HotkeySpec>): String {
            val arr = org.json.JSONArray()
            for (h in list) {
                arr.put(
                    org.json.JSONObject()
                        .put("label", h.label).put("key", h.key)
                        .put("mods", org.json.JSONArray(h.mods)),
                )
            }
            return arr.toString()
        }

        fun decodeList(s: String?): List<HotkeySpec> {
            if (s.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = org.json.JSONArray(s)
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val mods = o.optJSONArray("mods")
                    val ml = if (mods != null) (0 until mods.length()).map { mods.optString(it) } else emptyList()
                    HotkeySpec(o.optString("label"), o.optString("key"), ml.filter { it.isNotBlank() })
                }
            }.getOrDefault(emptyList())
        }
    }
}
