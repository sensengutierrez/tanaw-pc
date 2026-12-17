package com.bench.tanaw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bench.tanaw.net.RelayClient
import kotlin.math.min

/**
 * The bottom keyboard panel, with three tabs like a desktop remote client, drawn
 * in our own style:
 *  - Input method: type with the phone's own keyboard, sent live to the PC.
 *  - Hotkey: a grid of common Windows shortcuts (Copy/Paste/Run/Task manager…)
 *    plus user-added ones.
 *  - Keyboard: a full on-screen PC keyboard with sticky Ctrl/Alt/Shift/Win so you
 *    can build any combination.
 */
@Composable
fun KeyboardSheet(client: RelayClient, onClose: () -> Unit) {
    var tab by remember { mutableStateOf(0) }
    Surface(color = Panel, shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TabPill(tr("Input method", "Input method"), tab == 0) { tab = 0 }
                TabPill(tr("Hotkey", "Hotkey"), tab == 1) { tab = 1 }
                TabPill(tr("Keyboard", "Keyboard"), tab == 2) { tab = 2 }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, tr("Isara", "Close"), tint = Color(0xFFEF4444)) }
            }
            Spacer(Modifier.height(4.dp))
            when (tab) {
                0 -> InputMethodTab(client)
                1 -> HotkeyTab(client)
                else -> KeyboardTab(client)
            }
        }
    }
}

@Composable
private fun TabPill(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        color = if (selected) Color(0xFF22D3EE) else Color(0x33FFFFFF),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.padding(end = 6.dp).clickable { onClick() },
    ) {
        Text(
            label,
            color = if (selected) Color(0xFF07121A) else Color(0xFFE6EDF7),
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

// ----- Tab 1: phone IME live typing (moved from the old KeyboardPanel). -----

@Composable
private fun InputMethodTab(client: RelayClient) {
    var text by remember { mutableStateOf("") }
    var prev by remember { mutableStateOf("") }
    var suppress by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        // Quick keys ABOVE the field so they stay visible above the phone keyboard
        // (below the field they were hidden behind the IME). Backspace/Enter here
        // always work, even if the PC app ignores the live text.
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KeyChip("⌫") { client.ctlKey("backspace") }
            KeyChip("⏎") { client.ctlKey("enter") }
            KeyChip("Tab") { client.ctlKey("tab") }
            KeyChip("Esc") { client.ctlKey("escape") }
            KeyChip("←") { client.ctlKey("left") }
            KeyChip("↑") { client.ctlKey("up") }
            KeyChip("↓") { client.ctlKey("down") }
            KeyChip("→") { client.ctlKey("right") }
            KeyChip(tr("Linis", "Clear")) { suppress = true; text = ""; prev = "" }
        }
        OutlinedTextField(
            value = text,
            onValueChange = { new ->
                if (suppress) {
                    suppress = false
                } else {
                    var cp = 0
                    val max = min(prev.length, new.length)
                    while (cp < max && prev[cp] == new[cp]) cp++
                    repeat(prev.length - cp) { client.ctlKey("backspace") }
                    val added = new.substring(cp)
                    if (added.isNotEmpty()) client.ctlText(added)
                }
                prev = new; text = new
            },
            singleLine = true,
            placeholder = { Text(tr("Mag-type dito para sa PC (lalabas sa PC habang nagta-type)", "Type here for the PC (appears on the PC as you type)")) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { client.ctlKey("enter") }),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            tr("Tandaan: i-click muna ang text box sa PC kung saan ka magta-type.",
                "Tip: first click the text box on the PC where you want to type."),
            color = Color(0x99FFFFFF), fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp),
        )
    }
}

@Composable
private fun KeyChip(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.padding(end = 6.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
        Text(label)
    }
}

// ----- Tab 2: hotkey grid. -----

private val builtinHotkeys = listOf(
    HotkeySpec("Copy\nCtrl+C", "c", listOf("ctrl")),
    HotkeySpec("Paste\nCtrl+V", "v", listOf("ctrl")),
    HotkeySpec("Cut\nCtrl+X", "x", listOf("ctrl")),
    HotkeySpec("Select all\nCtrl+A", "a", listOf("ctrl")),
    HotkeySpec("Undo\nCtrl+Z", "z", listOf("ctrl")),
    HotkeySpec("Redo\nCtrl+Y", "y", listOf("ctrl")),
    HotkeySpec("Save\nCtrl+S", "s", listOf("ctrl")),
    HotkeySpec("Delete\nDel", "delete", emptyList()),
    HotkeySpec("Rename\nF2", "f2", emptyList()),
    HotkeySpec("Close\nAlt+F4", "f4", listOf("alt")),
    HotkeySpec("Switch app\nAlt+Tab", "tab", listOf("alt")),
    HotkeySpec("Show desktop\nWin+D", "d", listOf("win")),
    HotkeySpec("Run\nWin+R", "r", listOf("win")),
    HotkeySpec("File Explorer\nWin+E", "e", listOf("win")),
    HotkeySpec("Search\nWin+S", "s", listOf("win")),
    HotkeySpec("Lock\nWin+L", "l", listOf("win")),
    HotkeySpec("Task manager\nCtrl+Shift+Esc", "escape", listOf("ctrl", "shift")),
    HotkeySpec("Screenshot\nWin+Shift+S", "s", listOf("win", "shift")),
    HotkeySpec("Emoji\nWin+;", ";", listOf("win")),
    HotkeySpec("Ctrl+Alt+Del", "delete", listOf("ctrl", "alt")),
)

@Composable
private fun HotkeyTab(client: RelayClient) {
    var showAdd by remember { mutableStateOf(false) }
    val custom = Settings.customHotkeys
    val all = builtinHotkeys + custom
    Column(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
        all.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                row.forEach { h ->
                    val isCustom = h in custom
                    HotkeyButton(
                        spec = h,
                        modifier = Modifier.weight(1f).padding(horizontal = 3.dp),
                        onClick = { client.ctlKey(h.key, h.mods) },
                        onLongPress = if (isCustom) ({ Settings.removeHotkey(h) }) else null,
                    )
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f).padding(horizontal = 3.dp)) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
            Surface(
                color = Color(0x332563EB),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f).padding(horizontal = 3.dp).height(62.dp).clickable { showAdd = true },
            ) {
                Column(Modifier.fillMaxSize().padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(Icons.Default.Add, null, tint = Color(0xFF60A5FA))
                    Text(tr("Magdagdag", "Add shortcut"), color = Color(0xFF60A5FA), fontSize = 12.sp, textAlign = TextAlign.Center)
                }
            }
            repeat(3) { Spacer(Modifier.weight(1f).padding(horizontal = 3.dp)) }
        }
        if (custom.isNotEmpty()) Text(
            tr("Pindutin nang matagal ang sarili mong shortcut para burahin.", "Long-press your own shortcut to delete it."),
            color = Color(0x99FFFFFF), fontSize = 11.sp, modifier = Modifier.padding(4.dp),
        )
    }
    if (showAdd) AddHotkeyDialog(onDismiss = { showAdd = false }, onAdd = { Settings.addHotkey(it); showAdd = false })
}

@Composable
private fun HotkeyButton(spec: HotkeySpec, modifier: Modifier, onClick: () -> Unit, onLongPress: (() -> Unit)?) {
    Surface(
        color = Color(0xFFF4F6FB),
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.height(62.dp).pointerClicks(onClick, onLongPress),
    ) {
        Box(Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
            Text(spec.label, color = Color(0xFF1F2937), fontSize = 12.sp, textAlign = TextAlign.Center, lineHeight = 14.sp)
        }
    }
}

/**
 * Tap = onClick; optional long-press = onLongPress. A SINGLE detectTapGestures
 * decides between them internally — never two sibling detectors (that race killed
 * control in v0.15).
 */
private fun Modifier.pointerClicks(onClick: () -> Unit, onLongPress: (() -> Unit)?): Modifier =
    this.pointerInput(onLongPress) {
        detectTapGestures(
            onTap = { onClick() },
            onLongPress = onLongPress?.let { lp -> { _ -> lp() } },
        )
    }

// ----- Tab 3: full on-screen PC keyboard with sticky modifiers. -----

@Composable
private fun KeyboardTab(client: RelayClient) {
    // Sticky modifiers: tapping one holds it; the next normal key is sent with the
    // held modifiers, then the non-locked ones clear (like a one-shot Shift).
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var shift by remember { mutableStateOf(false) }
    var win by remember { mutableStateOf(false) }

    fun mods(): List<String> = buildList {
        if (ctrl) add("ctrl"); if (alt) add("alt"); if (shift) add("shift"); if (win) add("win")
    }
    fun clearMods() { ctrl = false; alt = false; shift = false; win = false }
    fun sendKey(k: String) { client.ctlKey(k, mods()); clearMods() }

    val combo = buildString {
        if (ctrl) append("Ctrl + "); if (alt) append("Alt + "); if (win) append("Win + "); if (shift) append("Shift + ")
    }

    Column(Modifier.fillMaxWidth()) {
        // Combination readout.
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Kombinasyon: ", "Combination: "), color = Color(0xFFBFE3FF), fontSize = 12.sp)
            Text(if (combo.isBlank()) "—" else combo, color = Color(0xFF22D3EE), fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        val rows: List<List<Key>> = listOf(
            listOf(k("Esc", "escape"), sp(0.3f), k("F1", "f1"), k("F2", "f2"), k("F3", "f3"), k("F4", "f4"), k("F5", "f5"), k("F6", "f6"), k("F7", "f7"), k("F8", "f8"), k("F9", "f9"), k("F10", "f10"), k("F11", "f11"), k("F12", "f12")),
            listOf(k("`", "`"), k("1", "1"), k("2", "2"), k("3", "3"), k("4", "4"), k("5", "5"), k("6", "6"), k("7", "7"), k("8", "8"), k("9", "9"), k("0", "0"), k("-", "-"), k("=", "="), k("⌫", "backspace", 1.6f)),
            listOf(k("Tab", "tab", 1.4f), k("q", "q"), k("w", "w"), k("e", "e"), k("r", "r"), k("t", "t"), k("y", "y"), k("u", "u"), k("i", "i"), k("o", "o"), k("p", "p"), k("[", "["), k("]", "]"), k("\\", "\\")),
            listOf(k("Caps", "capslock", 1.6f), k("a", "a"), k("s", "s"), k("d", "d"), k("f", "f"), k("g", "g"), k("h", "h"), k("j", "j"), k("k", "k"), k("l", "l"), k(";", ";"), k("'", "'"), k("Enter", "enter", 1.8f)),
            listOf(mk("Shift", { shift }, { shift = !shift }, 2f), k("z", "z"), k("x", "x"), k("c", "c"), k("v", "v"), k("b", "b"), k("n", "n"), k("m", "m"), k(",", ","), k(".", "."), k("/", "/"), k("↑", "up"), k("Del", "delete", 1.2f)),
            listOf(mk("Ctrl", { ctrl }, { ctrl = !ctrl }, 1.4f), mk("Win", { win }, { win = !win }, 1.2f), mk("Alt", { alt }, { alt = !alt }, 1.2f), k("Space", "space", 5f), k("Menu", "menu"), k("←", "left"), k("↓", "down"), k("→", "right")),
        )
        Column(Modifier.fillMaxWidth()) {
            for (row in rows) {
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    for (key in row) {
                        when (key) {
                            is Key.Spacer -> Spacer(Modifier.weight(key.weight))
                            is Key.Normal -> KeyCap(key.label, Modifier.weight(key.weight)) { sendKey(key.send) }
                            is Key.Mod -> KeyCap(key.label, Modifier.weight(key.weight), active = key.active()) { key.toggle() }
                        }
                    }
                }
            }
        }
    }
}

private sealed interface Key {
    val weight: Float
    data class Normal(val label: String, val send: String, override val weight: Float = 1f) : Key
    data class Mod(val label: String, val active: () -> Boolean, val toggle: () -> Unit, override val weight: Float = 1f) : Key
    data class Spacer(override val weight: Float) : Key
}

private fun k(label: String, send: String, weight: Float = 1f): Key = Key.Normal(label, send, weight)
private fun sp(weight: Float): Key = Key.Spacer(weight)
private fun mk(label: String, active: () -> Boolean, toggle: () -> Unit, weight: Float = 1f): Key = Key.Mod(label, active, toggle, weight)

@Composable
private fun KeyCap(label: String, modifier: Modifier, active: Boolean = false, onClick: () -> Unit) {
    // A FIXED height is essential: with heightIn(min=…)+fillMaxSize inside the
    // (unbounded) sheet column, the first row grabbed all the height and the keys
    // stretched into tall "piano" bars. A fixed height keeps real keyboard rows.
    Surface(
        color = if (active) Color(0xFF2563EB) else Color(0xFFFFFFFF),
        shape = RoundedCornerShape(6.dp),
        modifier = modifier.padding(1.5.dp).height(44.dp).clickable { onClick() },
    ) {
        Box(Modifier.fillMaxSize().padding(1.dp), contentAlignment = Alignment.Center) {
            Text(label, color = if (active) Color.White else Color(0xFF1F2937), fontSize = 13.sp, textAlign = TextAlign.Center, maxLines = 1)
        }
    }
}

// ----- Add-shortcut dialog. -----

@Composable
private fun AddHotkeyDialog(onDismiss: () -> Unit, onAdd: (HotkeySpec) -> Unit) {
    var name by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var shift by remember { mutableStateOf(false) }
    var win by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Magdagdag ng shortcut", "Add a shortcut")) },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(tr("Pangalan", "Name")) }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    key, { key = it.take(12) }, singleLine = true,
                    label = { Text(tr("Key (hal. c, f5, enter, delete)", "Key (e.g. c, f5, enter, delete)")) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(tr("Mga modifier:", "Modifiers:"), style = MaterialTheme.typography.labelLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ModChk("Ctrl", ctrl) { ctrl = it }; ModChk("Alt", alt) { alt = it }
                    ModChk("Shift", shift) { shift = it }; ModChk("Win", win) { win = it }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = key.isNotBlank(), onClick = {
                val mods = buildList { if (ctrl) add("ctrl"); if (alt) add("alt"); if (shift) add("shift"); if (win) add("win") }
                val lbl = name.ifBlank {
                    (mods.joinToString("+") { it.replaceFirstChar(Char::uppercase) } + if (mods.isEmpty()) "" else "+") + key
                }
                onAdd(HotkeySpec(lbl, key.trim().lowercase(), mods))
            }) { Text(tr("Idagdag", "Add")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Kanselahin", "Cancel")) } },
    )
}

@Composable
private fun ModChk(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 6.dp)) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label, fontSize = 13.sp)
    }
}
