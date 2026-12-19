package com.bench.tanaw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bench.tanaw.net.RelayClient
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * On-screen game pad laid over the PC screen: a W/A/S/D joystick on one side and
 * action buttons on the other. Each control sends a real key press while held
 * and a release when let go (scan-code keys, so games read them).
 *
 * Edit mode: drag any control to move it, tap it to choose its key, label and
 * size; add or remove buttons. The layout is saved on the phone.
 *
 * Only the controls themselves take touches, so the rest of the screen still
 * works for clicking on the PC.
 */
@Composable
fun BoxScope.GamePadLayer(
    client: RelayClient,
    editing: Boolean,
    onEditing: (Boolean) -> Unit,
    onRecord: () -> Unit = {},
) {
    var box by remember { mutableStateOf(IntSize.Zero) }
    // Portrait and landscape each keep their own layout.
    val portrait = box.height > box.width
    var cfg by remember(portrait) { mutableStateOf(if (portrait) Settings.gamePadPortrait else Settings.gamePad) }
    var editStick by remember { mutableStateOf(false) }
    var editBtn by remember { mutableStateOf<String?>(null) }

    val send: (String, Boolean) -> Unit = { k, d -> client.ctlKeyHold(k, d) }
    val stickKeys = remember { HeldKeys(send) }
    val btnKeys = remember { HeldKeys(send) }

    fun save(c: GamePadConfig) {
        cfg = c
        if (portrait) Settings.applyGamePadPortrait(c) else Settings.applyGamePad(c)
    }

    // Never leave a key stuck down on the PC: let go when editing starts or the
    // pad closes.
    LaunchedEffect(editing) { if (editing) { stickKeys.releaseAll(); btnKeys.releaseAll() } }
    DisposableEffect(Unit) { onDispose { stickKeys.releaseAll(); btnKeys.releaseAll() } }

    Box(Modifier.matchParentSize().onSizeChanged { box = it }) {
        if (box.width > 0) {
            Joystick(
                cfg = cfg, box = box, editing = editing, held = stickKeys,
                onMoved = { x, y -> save(cfg.copy(stickX = x, stickY = y)) },
                onTapEdit = { editStick = true },
            )
            if (cfg.showRec) {
                RecButton(
                    cfg = cfg, box = box, editing = editing, recording = client.recording,
                    onMoved = { x, y -> save(cfg.copy(recX = x, recY = y)) },
                    onTap = onRecord,
                )
            }
            for (b in cfg.buttons) {
                PadButtonView(
                    b = b, box = box, editing = editing, held = btnKeys,
                    onMoved = { x, y -> save(cfg.copy(buttons = cfg.buttons.map { if (it.id == b.id) it.copy(x = x, y = y) else it })) },
                    onTapEdit = { editBtn = b.id },
                )
            }
        }

        // Edit tools appear only while editing (long-press the game pad button).
        if (editing) {
            Column(Modifier.align(Alignment.TopCenter).padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(
                    Modifier.background(Color(0xCC111827), RoundedCornerShape(18.dp)).padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ToolChip(tr("+ Button", "+ Button")) {
                        val n = (cfg.buttons.mapNotNull { it.id.removePrefix("b").toIntOrNull() }.maxOrNull() ?: 0) + 1
                        save(cfg.copy(buttons = cfg.buttons + PadButton("b$n", "F", "f", 0.62f, 0.86f)))
                        editBtn = "b$n"
                    }
                    ToolChip(tr("I-reset", "Reset"), Color(0xFF6B7280)) { save(if (portrait) GamePadConfig.PORTRAIT_DEFAULT else GamePadConfig()) }
                    ToolChip(tr("✓ Tapos", "✓ Done"), Color(0xFF22C55E)) { onEditing(false) }
                }
                Text(
                    tr("I-drag para ilipat · I-tap para palitan ang key", "Drag to move · Tap to change the key"),
                    color = Color.White, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(top = 4.dp)
                        .background(Color(0x99000000), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        } else {
            InputTargetChip(client, Modifier.align(Alignment.TopCenter).padding(top = 6.dp))
        }
    }

    if (editStick) {
        StickEditDialog(cfg, onSave = { save(it); editStick = false }, onDismiss = { editStick = false })
    }
    val eb = editBtn?.let { id -> cfg.buttons.firstOrNull { it.id == id } }
    if (eb != null) {
        ButtonEditDialog(
            eb,
            onSave = { nb -> save(cfg.copy(buttons = cfg.buttons.map { if (it.id == nb.id) nb else it })); editBtn = null },
            onDelete = { save(cfg.copy(buttons = cfg.buttons.filterNot { it.id == eb.id })); editBtn = null },
            onDismiss = { editBtn = null },
        )
    } else if (editBtn != null) editBtn = null
}

/**
 * Small chip that says where the keys are going on the PC ("→ MIR4(2)"), or in
 * red why they can't get there (PC locked, admin app, control turned off).
 */
@Composable
private fun InputTargetChip(client: RelayClient, modifier: Modifier) {
    val (text, warn) = when (client.inputBlock) {
        "locked" -> tr("Naka-lock ang PC — i-unlock muna", "PC is locked — unlock it first") to true
        "admin" -> tr(
            "Admin ang app na ito — sa PC: tray ⚙ › Run as Administrator",
            "This app runs as admin — on the PC: tray ⚙ › Run as Administrator",
        ) to true
        "off" -> tr("Naka-off ang remote control sa PC (tray ⚙)", "Remote control is off on the PC (tray ⚙)") to true
        else -> if (client.inputFg.isBlank()) {
            tr("I-click muna ang laro para doon pumasok ang keys", "Click the game first so keys go to it") to false
        } else {
            ("⌨ → " + client.inputFg.take(28)) to false
        }
    }
    Text(
        text, color = Color.White, fontSize = 11.sp, maxLines = 1,
        modifier = modifier
            .background(if (warn) Color(0xDDDC2626) else Color(0x88000000), RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun ToolChip(label: String, color: Color = Color(0xFF2563EB), onClick: () -> Unit) {
    Text(
        label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(3.dp).clip(RoundedCornerShape(14.dp)).background(color)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/**
 * Shared touch handling for one control. In play mode it reports press, drag
 * (offset from the control's centre) and release; in edit mode a drag moves the
 * control and a tap opens its editor. Keyed on Unit with live state, so the
 * handler is never torn down in the middle of a touch.
 */
private fun Modifier.padTouch(
    editing: () -> Boolean,
    centre: () -> Offset,
    boxSize: () -> IntSize,
    onPress: (Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onRelease: () -> Unit,
    onMoved: (Float, Float) -> Unit,
    onTapEdit: () -> Unit,
): Modifier = pointerInput(Unit) {
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false)
        first.consume()
        val half = Offset(size.width / 2f, size.height / 2f)
        if (editing()) {
            val start = centre()
            var acc = Offset.Zero
            var moved = false
            do {
                val e = awaitPointerEvent()
                val ch = e.changes.firstOrNull { it.id == first.id } ?: break
                acc += ch.positionChange()
                if (!moved && acc.getDistance() > slop) moved = true
                if (moved) {
                    val b = boxSize()
                    if (b.width > 0 && b.height > 0) {
                        onMoved(
                            ((start.x + acc.x) / b.width).coerceIn(0.03f, 0.97f),
                            ((start.y + acc.y) / b.height).coerceIn(0.03f, 0.97f),
                        )
                    }
                }
                ch.consume()
            } while (ch.pressed)
            if (!moved) onTapEdit()
        } else {
            onPress(first.position - half)
            do {
                val e = awaitPointerEvent()
                val ch = e.changes.firstOrNull { it.id == first.id } ?: break
                if (ch.pressed) onDrag(ch.position - half)
                ch.consume()
            } while (ch.pressed)
            onRelease()
        }
    }
}

@Composable
private fun Joystick(
    cfg: GamePadConfig, box: IntSize, editing: Boolean, held: HeldKeys,
    onMoved: (Float, Float) -> Unit, onTapEdit: () -> Unit,
) {
    val density = LocalDensity.current
    val sizePx = with(density) { cfg.stickSizeDp.dp.toPx() }
    val cx = cfg.stickX * box.width; val cy = cfg.stickY * box.height
    var knob by remember { mutableStateOf(Offset.Zero) }
    var active by remember { mutableStateOf(setOf<String>()) }
    val live = rememberUpdatedState(cfg)
    val editLive = rememberUpdatedState(editing)
    val centreLive = rememberUpdatedState(Offset(cx, cy))
    val boxLive = rememberUpdatedState(box)
    val moveLive = rememberUpdatedState(onMoved)
    val tapLive = rememberUpdatedState(onTapEdit)

    Box(
        Modifier
            .offset { IntOffset((cx - sizePx / 2).roundToInt(), (cy - sizePx / 2).roundToInt()) }
            .size(cfg.stickSizeDp.dp)
            .clip(CircleShape)
            .background(Color(0x55111827))
            .border(2.dp, if (editing) Color(0xFFFACC15) else Color(0x88FFFFFF), CircleShape)
            .padTouch(
                editing = { editLive.value },
                centre = { centreLive.value },
                boxSize = { boxLive.value },
                onPress = { p -> update(p, sizePx, live.value, held) { k, s -> knob = k; active = s } },
                onDrag = { p -> update(p, sizePx, live.value, held) { k, s -> knob = k; active = s } },
                onRelease = { knob = Offset.Zero; held.releaseAll(); active = emptySet() },
                onMoved = { x, y -> moveLive.value(x, y) },
                onTapEdit = { tapLive.value() },
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Direction letters around the ring, lit while held.
        val lbl: @Composable (String, Alignment) -> Unit = { k, a ->
            Text(
                padKeyLabel(k), color = if (k in active) Color(0xFF60A5FA) else Color(0xCCFFFFFF),
                fontWeight = FontWeight.Bold, fontSize = 15.sp,
                modifier = Modifier.align(a).padding(8.dp),
            )
        }
        lbl(cfg.up, Alignment.TopCenter); lbl(cfg.down, Alignment.BottomCenter)
        lbl(cfg.left, Alignment.CenterStart); lbl(cfg.right, Alignment.CenterEnd)
        Box(
            Modifier
                .offset { IntOffset(knob.x.roundToInt(), knob.y.roundToInt()) }
                .size((cfg.stickSizeDp * 0.42f).dp)
                .clip(CircleShape)
                .background(if (active.isEmpty()) Color(0xAA6B7280) else Color(0xDD2563EB)),
        )
    }
}

private inline fun update(
    p: Offset, sizePx: Float, cfg: GamePadConfig, held: HeldKeys,
    out: (Offset, Set<String>) -> Unit,
) {
    val r = sizePx / 2f
    val maxKnob = r * 0.6f
    val d = hypot(p.x, p.y)
    val k = if (d > maxKnob && d > 0f) p * (maxKnob / d) else p
    val keys = Joystick.keysFor(p.x, p.y, r, cfg)
    held.set(keys)
    out(k, keys)
}

@Composable
private fun PadButtonView(
    b: PadButton, box: IntSize, editing: Boolean, held: HeldKeys,
    onMoved: (Float, Float) -> Unit, onTapEdit: () -> Unit,
) {
    val density = LocalDensity.current
    val sizePx = with(density) { b.sizeDp.dp.toPx() }
    val cx = b.x * box.width; val cy = b.y * box.height
    var down by remember { mutableStateOf(false) }
    val keyLive = rememberUpdatedState(b.key)
    val editLive = rememberUpdatedState(editing)
    val centreLive = rememberUpdatedState(Offset(cx, cy))
    val boxLive = rememberUpdatedState(box)
    val moveLive = rememberUpdatedState(onMoved)
    val tapLive = rememberUpdatedState(onTapEdit)
    var pressedKey by remember { mutableStateOf<String?>(null) }

    Box(
        Modifier
            .offset { IntOffset((cx - sizePx / 2).roundToInt(), (cy - sizePx / 2).roundToInt()) }
            .size(b.sizeDp.dp)
            .clip(CircleShape)
            .background(if (down) Color(0xDD2563EB) else Color(0x88111827))
            .border(2.dp, if (editing) Color(0xFFFACC15) else Color(0xAAFFFFFF), CircleShape)
            .padTouch(
                editing = { editLive.value },
                centre = { centreLive.value },
                boxSize = { boxLive.value },
                onPress = {
                    val k = keyLive.value
                    pressedKey = k; held.press(k); down = true
                },
                onDrag = {},
                onRelease = { pressedKey?.let { held.release(it) }; pressedKey = null; down = false },
                onMoved = { x, y -> moveLive.value(x, y) },
                onTapEdit = { tapLive.value() },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                b.label.ifBlank { padKeyLabel(b.key) }, color = Color.White, fontWeight = FontWeight.Bold,
                fontSize = 15.sp, textAlign = TextAlign.Center, maxLines = 1,
            )
            if (b.label.isNotBlank() && !b.label.equals(padKeyLabel(b.key), ignoreCase = true)) {
                Text(padKeyLabel(b.key), color = Color(0xCCFFFFFF), fontSize = 10.sp)
            }
        }
    }
}

/** Small round Record button on the pad: tap to start/stop recording. */
@Composable
private fun RecButton(
    cfg: GamePadConfig, box: IntSize, editing: Boolean, recording: Boolean,
    onMoved: (Float, Float) -> Unit, onTap: () -> Unit,
) {
    val density = LocalDensity.current
    val size = GamePadConfig.REC_SIZE_DP
    val sizePx = with(density) { size.dp.toPx() }
    val cx = cfg.recX * box.width; val cy = cfg.recY * box.height
    val editLive = rememberUpdatedState(editing)
    val centreLive = rememberUpdatedState(Offset(cx, cy))
    val boxLive = rememberUpdatedState(box)
    val moveLive = rememberUpdatedState(onMoved)
    val tapLive = rememberUpdatedState(onTap)
    Box(
        Modifier
            .offset { IntOffset((cx - sizePx / 2).roundToInt(), (cy - sizePx / 2).roundToInt()) }
            .size(size.dp)
            .clip(CircleShape)
            .background(if (recording) Color(0xEEDC2626) else Color(0x88111827))
            .border(2.dp, if (editing) Color(0xFFFACC15) else Color(0xCCEF4444), CircleShape)
            .padTouch(
                editing = { editLive.value },
                centre = { centreLive.value },
                boxSize = { boxLive.value },
                onPress = {},
                onDrag = {},
                onRelease = { tapLive.value() },
                onMoved = { x, y -> moveLive.value(x, y) },
                onTapEdit = {},
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (recording) {
            // Stop square while recording.
            Box(Modifier.size(16.dp).background(Color.White, RoundedCornerShape(3.dp)))
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(14.dp).clip(CircleShape).background(Color(0xFFEF4444)))
                Text("REC", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun KeyGrid(selected: String, onPick: (String) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(52.dp),
        modifier = Modifier.fillMaxWidth().height(210.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(PAD_KEY_CHOICES) { (label, key) ->
            val sel = key == selected
            Surface(
                color = if (sel) Color(0xFF2563EB) else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.height(40.dp).clickable { onPick(key) },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(label, color = if (sel) Color.White else MaterialTheme.colorScheme.onSurface, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun ButtonEditDialog(b: PadButton, onSave: (PadButton) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var label by remember { mutableStateOf(b.label) }
    var key by remember { mutableStateOf(b.key) }
    var size by remember { mutableStateOf(b.sizeDp.toFloat()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("I-edit ang button", "Edit button")) },
        text = {
            Column {
                Text(tr("Key na pipindutin sa PC: ", "Key pressed on the PC: ") + padKeyLabel(key), fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                KeyGrid(key) { k ->
                    // Keep the label in step with the key unless the user typed their own.
                    if (label.isBlank() || label.equals(padKeyLabel(key), ignoreCase = true)) label = padKeyLabel(k)
                    key = k
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = label, onValueChange = { label = it.take(10) }, singleLine = true,
                    label = { Text(tr("Pangalan (hal. Atake, Skill 1)", "Label (e.g. Attack, Skill 1)")) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(tr("Laki", "Size") + ": ${size.roundToInt()}")
                Slider(value = size, onValueChange = { size = it }, valueRange = 44f..140f)
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(b.copy(label = label.trim(), key = key, sizeDp = size.roundToInt())) }) {
                Text(tr("I-save", "Save"))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDelete) { Text(tr("Tanggalin", "Delete"), color = Color(0xFFEF4444)) }
                TextButton(onClick = onDismiss) { Text(tr("Kanselahin", "Cancel")) }
            }
        },
    )
}

@Composable
private fun StickEditDialog(cfg: GamePadConfig, onSave: (GamePadConfig) -> Unit, onDismiss: () -> Unit) {
    var c by remember { mutableStateOf(cfg) }
    var dir by remember { mutableStateOf(0) } // 0 up, 1 left, 2 down, 3 right
    val names = listOf(tr("Taas", "Up"), tr("Kaliwa", "Left"), tr("Baba", "Down"), tr("Kanan", "Right"))
    val cur = listOf(c.up, c.left, c.down, c.right)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("I-edit ang joystick", "Edit joystick")) },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ToolChip("WASD", Color(0xFF0EA5E9)) { c = c.copy(up = "w", left = "a", down = "s", right = "d") }
                    ToolChip(tr("Arrow keys", "Arrow keys"), Color(0xFF0EA5E9)) {
                        c = c.copy(up = "up", left = "left", down = "down", right = "right")
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (i in 0..3) {
                        Text(
                            "${names[i]}\n${padKeyLabel(cur[i])}", textAlign = TextAlign.Center, fontSize = 12.sp,
                            color = if (dir == i) Color.White else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.width(62.dp).clip(RoundedCornerShape(8.dp))
                                .background(if (dir == i) Color(0xFF2563EB) else MaterialTheme.colorScheme.surfaceVariant)
                                .clickable { dir = i }.padding(4.dp),
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                KeyGrid(cur[dir]) { k ->
                    c = when (dir) {
                        0 -> c.copy(up = k); 1 -> c.copy(left = k); 2 -> c.copy(down = k); else -> c.copy(right = k)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(tr("Laki", "Size") + ": ${c.stickSizeDp}")
                Slider(
                    value = c.stickSizeDp.toFloat(), onValueChange = { c = c.copy(stickSizeDp = it.roundToInt()) },
                    valueRange = 100f..240f,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(c) }) { Text(tr("I-save", "Save")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Kanselahin", "Cancel")) } },
    )
}
