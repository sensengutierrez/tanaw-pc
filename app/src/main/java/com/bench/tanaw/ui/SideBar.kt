package com.bench.tanaw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
    "keyboard", "rotate", "camera", "mic", "chat", "screenshot",
)

/**
 * A movable, auto-hiding side bar of round coloured icons with labels. The user
 * can drag it to either edge and up/down, and edit which buttons show and in what
 * order. It collapses to a small tab after a few idle seconds.
 *
 * [actions] is the full set of currently-available controls (already reflecting
 * the PC's capabilities); this composable applies the saved order, hidden set,
 * side and position from [Settings].
 */
@Composable
fun BoxScope.SideBar(actions: List<BarAction>) {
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

        var showEdit by remember { mutableStateOf(false) }

        // Order the available actions by the saved order, dropping hidden ones.
        val byId = actions.associateBy { it.id }
        val ordered = (Settings.barOrder.ifEmpty { BAR_DEFAULT_ORDER })
            .filter { it in byId && it !in Settings.barHidden }
            .mapNotNull { byId[it] }

        var barW by remember { mutableStateOf(0) }
        var barH by remember { mutableStateOf(0) }
        var dragging by remember { mutableStateOf(false) }
        var drag by remember { mutableStateOf(Offset.Zero) }

        val snappedX = if (side == BarSide.Left) 0f else (maxW - barW).coerceAtLeast(0f)
        val snappedY = (anchor * (maxH - barH).coerceAtLeast(0f))
        val x = if (dragging) drag.x else snappedX
        val y = if (dragging) drag.y else snappedY

        if (!open) {
            // Collapsed: a small tab on the saved edge, at the saved height.
            val tabShape = if (side == BarSide.Left)
                RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp)
            else RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp)
            Surface(
                color = Panel, shape = tabShape,
                modifier = Modifier
                    .onSizeChanged { barW = it.width; barH = it.height }
                    .offset { IntOffset(snappedX.roundToInt(), snappedY.roundToInt()) }
                    .align(Alignment.TopStart),
            ) {
                IconButton(onClick = { open = true }) {
                    Icon(
                        if (side == BarSide.Left) Icons.Default.ChevronRight else Icons.Default.ChevronLeft,
                        tr("Buksan ang menu", "Open menu"),
                    )
                }
            }
            if (showEdit) BarEditDialog(byId.keys) { showEdit = false; held = false; side = Settings.barSide; anchor = Settings.barAnchor }
            return@BoxWithConstraints
        }

        val barShape = if (side == BarSide.Left)
            RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp)
        else RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp)

        Surface(
            color = Panel, shape = barShape,
            modifier = Modifier
                .onSizeChanged { barW = it.width; barH = it.height }
                .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                .align(Alignment.TopStart),
        ) {
            Column(
                Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Drag handle + quick actions (hide / edit). Dragging this moves the bar.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.pointerInput(maxW, maxH, barW, barH) {
                        detectDragGestures(
                            onDragStart = { held = true; dragging = true; drag = Offset(snappedX, snappedY) },
                            onDrag = { ch, amt ->
                                ch.consume()
                                val nx = (drag.x + amt.x).coerceIn(0f, (maxW - barW).coerceAtLeast(0f))
                                val ny = (drag.y + amt.y).coerceIn(0f, (maxH - barH).coerceAtLeast(0f))
                                drag = Offset(nx, ny)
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
                    Icon(
                        Icons.Default.DragIndicator, tr("Hilahin para ilipat", "Drag to move"),
                        tint = Color(0x99FFFFFF), modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = { showEdit = true; held = true }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Tune, tr("I-edit ang bar", "Edit bar"), tint = Color(0xBBFFFFFF), modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { open = false }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        if (side == BarSide.Left) Icons.Default.ChevronLeft else Icons.Default.ChevronRight,
                        tr("Itago", "Hide"), tint = Color(0xBBFFFFFF), modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.height(2.dp))
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ordered.forEach { a ->
                        RoundIcon(a, labelsOn, side) { poke++; a.onClick() }
                    }
                }
            }
        }

        if (showEdit) BarEditDialog(byId.keys) { showEdit = false; held = false; side = Settings.barSide; anchor = Settings.barAnchor }
    }
}

@Composable
private fun RoundIcon(a: BarAction, labelsOn: Boolean, side: BarSide, onClick: () -> Unit) {
    val circle = @Composable {
        Surface(
            shape = CircleShape,
            color = if (a.active) (a.activeColor ?: a.color) else a.color,
            modifier = Modifier.size(44.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                IconButton(onClick = onClick, modifier = Modifier.size(44.dp)) {
                    Icon(a.icon, a.label, tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }
        }
    }
    val label = @Composable {
        Text(
            a.label, color = Color.White, maxLines = 1,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier
                .background(Color(0x99000000), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
        modifier = Modifier.padding(vertical = 3.dp).widthIn(min = 44.dp),
    ) {
        if (labelsOn && side == BarSide.Right) { label(); Spacer(Modifier.width(6.dp)) }
        circle()
        if (labelsOn && side == BarSide.Left) { Spacer(Modifier.width(6.dp)); label() }
    }
}

/** Edit which buttons show, their order, labels, and which side. */
@Composable
private fun BarEditDialog(allIds: Set<String>, onDismiss: () -> Unit) {
    // Work on a local copy of the order, seeded with any new/available ids.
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
    )
    val base = (Settings.barOrder.ifEmpty { BAR_DEFAULT_ORDER }).toMutableList()
    BAR_DEFAULT_ORDER.forEach { if (it !in base) base.add(it) }
    var order by remember { mutableStateOf(base.toList()) }
    var hidden by remember { mutableStateOf(Settings.barHidden) }
    var labels by remember { mutableStateOf(Settings.barLabels) }
    var side by remember { mutableStateOf(Settings.barSide) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("I-ayos ang side bar", "Arrange the side bar")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    tr("Piliin, i-off, o baguhin ang pagkakasunod ng mga button. Puwede mo ring hilahin ang bar sa screen para ilipat.",
                        "Choose, turn off, or reorder the buttons. You can also drag the bar on the screen to move it."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Panig:", "Side:"), modifier = Modifier.padding(end = 8.dp))
                    FilterChip(selected = side == BarSide.Left, onClick = { side = BarSide.Left }, label = { Text(tr("Kaliwa", "Left")) })
                    Spacer(Modifier.width(6.dp))
                    FilterChip(selected = side == BarSide.Right, onClick = { side = BarSide.Right }, label = { Text(tr("Kanan", "Right")) })
                }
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
                    order = BAR_DEFAULT_ORDER; hidden = emptySet(); labels = true; side = BarSide.Right
                }) { Text(tr("Ibalik sa default", "Reset to default")) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                Settings.applyBarOrder(order); Settings.applyBarHidden(hidden)
                Settings.applyBarLabels(labels); Settings.applyBarSide(side)
                onDismiss()
            }) { Text(tr("I-save", "Save")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Isara", "Close")) } },
    )
}
