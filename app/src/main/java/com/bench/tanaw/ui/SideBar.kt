package com.bench.tanaw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

enum class BarSide { Left, Right }

/** One round, coloured control on the side bar. */
class BarAction(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val color: Color,
    val active: Boolean = false,
    val activeColor: Color? = null,
    val onClick: () -> Unit,
)

/** The fixed catalogue of bar items, in their default order. */
val BAR_DEFAULT_ORDER = listOf(
    "exit", "quality", "monitor", "sound", "control",
    "keyboard", "gamepad", "rotate", "camera", "mic", "micfilter", "tool", "chat", "apps", "record", "screenshot",
)

/**
 * A movable, auto-hiding side bar of round coloured icons with labels. Long-press
 * the bar and drag to move it to either edge and up/down; the circles always line
 * up in one straight column. It collapses to a slim edge handle after a few idle
 * seconds. The edit sheet chooses which buttons show and their order.
 */
@Composable
fun BoxScope.SideBar(actions: List<BarAction>, hideSignal: Int = 0) {
    BoxWithConstraints(Modifier.matchParentSize()) {
        val maxW = constraints.maxWidth.toFloat()
        val maxH = constraints.maxHeight.toFloat()

        var side by remember { mutableStateOf(Settings.barSide) }
        var anchor by remember { mutableStateOf(Settings.barAnchor) }
        val labelsOn = Settings.barLabels

        var open by remember { mutableStateOf(true) }
        var held by remember { mutableStateOf(false) } // editing or dragging: don't hide
        var poke by remember { mutableStateOf(0) }
        LaunchedEffect(open, held, poke) {
            if (open && !held) { kotlinx.coroutines.delay(5000); open = false }
        }

        // Tapping the PC screen tucks the bar away straight away.
        LaunchedEffect(hideSignal) { if (hideSignal > 0 && !held) open = false }

        var showEdit by remember { mutableStateOf(false) }

        val byId = actions.associateBy { it.id }
        // Start from the saved order, then append any catalogue buttons it does not
        // list yet, so buttons added in a new app version still appear.
        val savedOrder = Settings.barOrder.ifEmpty { BAR_DEFAULT_ORDER }
        val fullOrder = savedOrder + BAR_DEFAULT_ORDER.filter { it !in savedOrder }
        val ordered = fullOrder
            .filter { it in byId && it !in Settings.barHidden }
            .mapNotNull { byId[it] }

        var barW by remember { mutableStateOf(0) }
        var barH by remember { mutableStateOf(0) }
        var dragging by remember { mutableStateOf(false) }
        var drag by remember { mutableStateOf(Offset.Zero) }

        val snappedX = if (side == BarSide.Left) 0f else (maxW - barW).coerceAtLeast(0f)
        val snappedY = (anchor * (maxH - barH).coerceAtLeast(0f))

        if (!open) {
            // Collapsed: a small but clearly visible edge tab, at the saved side and
            // height, with a chevron pointing inward. Tap it to bring the bar back.
            val handleShape = if (side == BarSide.Left)
                RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp)
            else RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp)
            Box(
                Modifier
                    .onSizeChanged { barW = it.width; barH = it.height }
                    .offset { IntOffset(snappedX.roundToInt(), snappedY.roundToInt()) }
                    .align(Alignment.TopStart)
                    .padding(vertical = 2.dp)
                    .size(width = 22.dp, height = 68.dp)
                    .background(Blue.copy(alpha = 0.9f), handleShape)
                    // Tap opens; long-press and drag re-opens and moves it.
                    .pointerInput(Unit) {
                        detectTapGestures(onTap = { open = true })
                    }
                    .pointerInput(maxW, maxH, barW, barH) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { open = true; held = true; dragging = true; drag = Offset(snappedX, snappedY) },
                            onDrag = { ch, amt ->
                                ch.consume()
                                drag = Offset(
                                    (drag.x + amt.x).coerceIn(0f, (maxW - barW).coerceAtLeast(0f)),
                                    (drag.y + amt.y).coerceIn(0f, (maxH - barH).coerceAtLeast(0f)),
                                )
                            },
                            onDragEnd = { dragging = false; held = false },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (side == BarSide.Left) Icons.Default.ChevronRight else Icons.Default.ChevronLeft,
                    tr("Ipakita ang menu", "Show menu"), tint = Color.White, modifier = Modifier.size(20.dp),
                )
            }
            if (showEdit) BarEditDialog { showEdit = false; held = false }
            return@BoxWithConstraints
        }

        val x = if (dragging) drag.x else snappedX
        val y = if (dragging) drag.y else snappedY
        val barShape = if (side == BarSide.Left)
            RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp)
        else RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp)
        val colAlign = if (side == BarSide.Left) Alignment.Start else Alignment.End

        Surface(
            color = Panel, shape = barShape,
            modifier = Modifier
                .onSizeChanged { barW = it.width; barH = it.height }
                .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                .align(Alignment.TopStart)
                // Long-press anywhere on the bar, then drag, to move it to either side.
                .pointerInput(maxW, maxH, barW, barH) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { held = true; dragging = true; drag = Offset(snappedX, snappedY) },
                        onDrag = { ch, amt ->
                            ch.consume()
                            drag = Offset(
                                (drag.x + amt.x).coerceIn(0f, (maxW - barW).coerceAtLeast(0f)),
                                (drag.y + amt.y).coerceIn(0f, (maxH - barH).coerceAtLeast(0f)),
                            )
                        },
                        onDragEnd = {
                            dragging = false; held = false; poke++
                            val newSide = if (drag.x + barW / 2f < maxW / 2f) BarSide.Left else BarSide.Right
                            val denom = (maxH - barH).coerceAtLeast(1f)
                            val newAnchor = (drag.y / denom).coerceIn(0f, 1f)
                            side = newSide; anchor = newAnchor
                            Settings.applyBarSide(newSide); Settings.applyBarAnchor(newAnchor)
                        },
                    )
                },
        ) {
            Column(
                Modifier.padding(horizontal = 6.dp, vertical = 4.dp).verticalScroll(rememberScrollState()),
                horizontalAlignment = colAlign,
            ) {
                // Small, quiet top controls: a move affordance, edit, and hide.
                Icon(
                    Icons.Default.DragIndicator, tr("Pindutin nang matagal para ilipat", "Long-press to move"),
                    tint = Color(0x77FFFFFF), modifier = Modifier.padding(4.dp).size(16.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { showEdit = true; held = true }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.Tune, tr("I-edit ang bar", "Edit bar"), tint = Color(0xBBFFFFFF), modifier = Modifier.size(17.dp))
                    }
                    IconButton(onClick = { open = false }, modifier = Modifier.size(30.dp)) {
                        Icon(
                            if (side == BarSide.Left) Icons.Default.ChevronLeft else Icons.Default.ChevronRight,
                            tr("Itago", "Hide"), tint = Color(0xBBFFFFFF), modifier = Modifier.size(17.dp),
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                ordered.forEach { a ->
                    RoundIcon(a, labelsOn, side) { poke++; a.onClick() }
                }
            }
        }

        if (showEdit) BarEditDialog { showEdit = false; held = false }
    }
}

@Composable
private fun RoundIcon(a: BarAction, labelsOn: Boolean, side: BarSide, onClick: () -> Unit) {
    val circle = @Composable {
        Surface(
            shape = CircleShape,
            color = if (a.active) (a.activeColor ?: a.color) else a.color,
            modifier = Modifier.size(36.dp),
        ) {
            IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
                Icon(a.icon, a.label, tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }
    val label = @Composable {
        Text(
            a.label, color = Color.White, maxLines = 1,
            style = MaterialTheme.typography.labelSmall, fontSize = 10.sp,
            modifier = Modifier
                .background(Color(0x99000000), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
    // Circle always sits on the bar's edge so the circles form one straight column;
    // the label hangs toward the screen on the inner side.
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        if (labelsOn && side == BarSide.Right) { label(); Spacer(Modifier.width(8.dp)) }
        circle()
        if (labelsOn && side == BarSide.Left) { Spacer(Modifier.width(8.dp)); label() }
    }
}

/** Edit which buttons show, their order, and labels. (Side is changed by dragging.) */
@Composable
private fun BarEditDialog(onDismiss: () -> Unit) {
    val labelOf = mapOf(
        "exit" to tr("Umalis", "Leave"),
        "quality" to tr("Kalidad", "Quality"),
        "monitor" to tr("Monitor", "Monitor"),
        "sound" to tr("Tunog", "Sound"),
        "control" to tr("Kontrol", "Control"),
        "keyboard" to tr("Keyboard", "Keyboard"),
        "rotate" to tr("I-rotate", "Rotate"),
        "camera" to tr("Camera", "Camera"),
        "mic" to tr("Mic", "Mic"),
        "chat" to tr("Chat", "Chat"),
        "screenshot" to tr("Screenshot", "Screenshot"),
        "record" to tr("I-record", "Record"),
        "gamepad" to tr("Game pad", "Game pad"),
    )
    val base = (Settings.barOrder.ifEmpty { BAR_DEFAULT_ORDER }).toMutableList()
    BAR_DEFAULT_ORDER.forEach { if (it !in base) base.add(it) }
    var order by remember { mutableStateOf(base.toList()) }
    var hidden by remember { mutableStateOf(Settings.barHidden) }
    var labels by remember { mutableStateOf(Settings.barLabels) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("I-ayos ang side bar", "Arrange the side bar")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    tr("Piliin, i-off, o baguhin ang pagkakasunod ng mga button. Para ilipat ang bar, pindutin ito nang matagal sa screen tapos hilahin.",
                        "Choose, turn off, or reorder the buttons. To move the bar, long-press it on the screen and drag."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Ipakita ang label", "Show labels"), modifier = Modifier.weight(1f))
                    Switch(checked = labels, onCheckedChange = { labels = it })
                }
                Divider(Modifier.padding(vertical = 4.dp))
                order.forEachIndexed { i, id ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 1.dp)) {
                        Checkbox(
                            checked = id !in hidden,
                            onCheckedChange = { on -> hidden = if (on) hidden - id else hidden + id },
                        )
                        Text(labelOf[id] ?: id, modifier = Modifier.weight(1f))
                        IconButton(
                            enabled = i > 0,
                            onClick = { order = order.toMutableList().also { it.add(i - 1, it.removeAt(i)) } },
                        ) { Icon(Icons.Default.KeyboardArrowUp, tr("Itaas", "Up")) }
                        IconButton(
                            enabled = i < order.size - 1,
                            onClick = { order = order.toMutableList().also { it.add(i + 1, it.removeAt(i)) } },
                        ) { Icon(Icons.Default.KeyboardArrowDown, tr("Ibaba", "Down")) }
                    }
                }
                TextButton(onClick = {
                    order = BAR_DEFAULT_ORDER; hidden = emptySet(); labels = true
                }) { Text(tr("Ibalik sa default", "Reset to default")) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                Settings.applyBarOrder(order); Settings.applyBarHidden(hidden)
                Settings.applyBarLabels(labels)
                onDismiss()
            }) { Text(tr("I-save", "Save")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Isara", "Close")) } },
    )
}
