package com.bench.tanaw.ui

import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Pure (non-Compose) model of the on-screen game pad, so its decisions can be
 * unit-tested on the JVM: which PC keys a joystick position holds, and how the
 * layout is saved.
 *
 * Positions are a 0..1 fraction of the viewer (centre of the control), so the
 * layout survives rotation and different phone sizes.
 */
data class PadButton(
    val id: String,
    val label: String,
    val key: String,
    val x: Float,
    val y: Float,
    val sizeDp: Int = 72,
)

data class GamePadConfig(
    /** Keys the joystick holds for up / left / down / right. */
    val up: String = "w",
    val left: String = "a",
    val down: String = "s",
    val right: String = "d",
    val stickX: Float = 0.16f,
    val stickY: Float = 0.72f,
    val stickSizeDp: Int = 150,
    /** Small Record button (start/stop screen recording while playing). */
    val recX: Float = 0.75f,
    val recY: Float = 0.58f,
    val showRec: Boolean = true,
    val buttons: List<PadButton> = DEFAULT_BUTTONS,
) {
    fun encode(): String {
        val o = org.json.JSONObject()
            .put("up", up).put("left", left).put("down", down).put("right", right)
            .put("sx", stickX.toDouble()).put("sy", stickY.toDouble()).put("ss", stickSizeDp)
            .put("rx", recX.toDouble()).put("ry", recY.toDouble()).put("rec", showRec)
        val arr = org.json.JSONArray()
        for (b in buttons) {
            arr.put(
                org.json.JSONObject().put("id", b.id).put("label", b.label).put("key", b.key)
                    .put("x", b.x.toDouble()).put("y", b.y.toDouble()).put("size", b.sizeDp),
            )
        }
        return o.put("buttons", arr).toString()
    }

    companion object {
        val DEFAULT_BUTTONS = listOf(
            PadButton("b1", "Space", "space", 0.88f, 0.78f),
            PadButton("b2", "E", "e", 0.75f, 0.84f),
        )

        /**
         * Portrait starts with its own, narrower layout: a phone held upright is
         * only ~400dp wide, so the landscape spots made the controls pile on top
         * of each other. Controls sit in the empty space below the PC picture.
         */
        val PORTRAIT_DEFAULT = GamePadConfig(
            stickX = 0.24f, stickY = 0.80f, stickSizeDp = 140,
            recX = 0.50f, recY = 0.92f,
            buttons = listOf(
                PadButton("b1", "Space", "space", 0.84f, 0.76f, 66),
                PadButton("b2", "E", "e", 0.64f, 0.86f, 66),
            ),
        )

        const val REC_SIZE_DP = 48

        fun decode(s: String?, fallback: GamePadConfig = GamePadConfig()): GamePadConfig {
            if (s.isNullOrBlank()) return fallback
            return runCatching {
                val o = org.json.JSONObject(s)
                val d = fallback
                val arr = o.optJSONArray("buttons")
                val btns = if (arr == null) d.buttons else (0 until arr.length()).mapNotNull { i ->
                    val b = arr.optJSONObject(i) ?: return@mapNotNull null
                    PadButton(
                        b.optString("id", "b$i"), b.optString("label"), b.optString("key"),
                        b.optDouble("x", 0.8).toFloat().coerceIn(0f, 1f),
                        b.optDouble("y", 0.8).toFloat().coerceIn(0f, 1f),
                        b.optInt("size", 72).coerceIn(44, 140),
                    )
                }
                GamePadConfig(
                    up = o.optString("up", d.up), left = o.optString("left", d.left),
                    down = o.optString("down", d.down), right = o.optString("right", d.right),
                    stickX = o.optDouble("sx", d.stickX.toDouble()).toFloat().coerceIn(0f, 1f),
                    stickY = o.optDouble("sy", d.stickY.toDouble()).toFloat().coerceIn(0f, 1f),
                    stickSizeDp = o.optInt("ss", d.stickSizeDp).coerceIn(100, 240),
                    recX = o.optDouble("rx", d.recX.toDouble()).toFloat().coerceIn(0f, 1f),
                    recY = o.optDouble("ry", d.recY.toDouble()).toFloat().coerceIn(0f, 1f),
                    showRec = o.optBoolean("rec", d.showRec),
                    buttons = btns,
                )
            }.getOrDefault(fallback)
        }
    }
}

/**
 * Turns a joystick knob offset into the set of directional keys to hold.
 * 8-way: a diagonal holds two keys (e.g. W+D), like pressing them on a real
 * keyboard. Inside [deadZone] (fraction of the radius) nothing is held.
 */
object Joystick {
    fun keysFor(dx: Float, dy: Float, radius: Float, cfg: GamePadConfig, deadZone: Float = 0.28f): Set<String> {
        if (radius <= 0f) return emptySet()
        if (hypot(dx, dy) < radius * deadZone) return emptySet()
        // Angle with 0 = right, counter-clockwise positive (screen y points down).
        var deg = Math.toDegrees(atan2(-dy, dx).toDouble())
        if (deg < 0) deg += 360.0
        val sector = (((deg + 22.5) % 360.0) / 45.0).toInt() // 0=E,1=NE,2=N,...7=SE
        return when (sector) {
            0 -> setOf(cfg.right)
            1 -> setOf(cfg.up, cfg.right)
            2 -> setOf(cfg.up)
            3 -> setOf(cfg.up, cfg.left)
            4 -> setOf(cfg.left)
            5 -> setOf(cfg.down, cfg.left)
            6 -> setOf(cfg.down)
            else -> setOf(cfg.down, cfg.right)
        }.filter { it.isNotBlank() }.toSet()
    }
}

/**
 * Tracks which keys are held on the PC and works out the press/release events
 * needed to go from one set to the next, so a key is never pressed twice or
 * left stuck down.
 */
class HeldKeys(private val send: (key: String, down: Boolean) -> Unit) {
    private val held = linkedSetOf<String>()
    val current: Set<String> get() = held.toSet()

    fun set(target: Set<String>) {
        for (k in held.toList()) if (k !in target) { held.remove(k); send(k, false) }
        for (k in target) if (held.add(k)) send(k, true)
    }

    fun press(k: String) { if (k.isNotBlank() && held.add(k)) send(k, true) }
    fun release(k: String) { if (held.remove(k)) send(k, false) }
    fun releaseAll() = set(emptySet())
}

/** Keys offered in the button/joystick key picker, as (label, key name sent to the PC). */
val PAD_KEY_CHOICES: List<Pair<String, String>> = buildList {
    for (c in 'A'..'Z') add(c.toString() to c.lowercaseChar().toString())
    for (c in '0'..'9') add(c.toString() to c.toString())
    add("Space" to "space"); add("Shift" to "shift"); add("Ctrl" to "ctrl"); add("Alt" to "alt")
    add("Tab" to "tab"); add("Esc" to "esc"); add("Enter" to "enter"); add("Bksp" to "backspace")
    add("↑" to "up"); add("↓" to "down"); add("←" to "left"); add("→" to "right")
    for (i in 1..12) add("F$i" to "f$i")
    add("`" to "`"); add("-" to "-"); add("=" to "="); add("[" to "["); add("]" to "]")
    add(";" to ";"); add("'" to "'"); add("," to ","); add("." to "."); add("/" to "/")
    add("Ins" to "insert"); add("Del" to "delete"); add("Home" to "home"); add("End" to "end")
    add("PgUp" to "pageup"); add("PgDn" to "pagedown")
}

fun padKeyLabel(key: String): String =
    PAD_KEY_CHOICES.firstOrNull { it.second == key }?.first ?: key.uppercase()
