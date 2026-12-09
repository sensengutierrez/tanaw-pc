package com.bench.tanaw.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/** The app's UI language. Tagalog is the default; English is available. */
enum class Lang { TL, EN }

/**
 * App language state, persisted in SharedPreferences. [current] is observable, so
 * every string read through [tr] updates live when the user switches language.
 */
object L {
    var current by mutableStateOf(Lang.TL)
        private set

    private var prefs: android.content.SharedPreferences? = null

    fun init(context: Context) {
        val p = context.getSharedPreferences("tanaw_settings", Context.MODE_PRIVATE)
        prefs = p
        current = when (p.getString("lang", null)) {
            "EN" -> Lang.EN
            "TL" -> Lang.TL
            // First run: match the phone's language if it is English, else Tagalog.
            else -> if (Locale.getDefault().language == "en") Lang.EN else Lang.TL
        }
    }

    fun set(lang: Lang) {
        current = lang
        prefs?.edit()?.putString("lang", lang.name)?.apply()
    }
}

/**
 * Returns the Tagalog or English string for the current language. Call it inside a
 * @Composable (or an onClick) so reading [L.current] subscribes to changes.
 */
fun tr(tl: String, en: String): String = if (L.current == Lang.EN) en else tl
