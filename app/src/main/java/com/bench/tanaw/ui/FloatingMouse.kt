package com.bench.tanaw.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.bench.tanaw.net.RelayClient
import kotlin.math.roundToInt

/**
 * Touchpad mode: the whole screen behaves like a laptop trackpad instead of
 * absolute "tap where you want the cursor" control. One finger slides a virtual
 * cursor (sent as absolute moves so the PC cursor follows), a short tap clicks,
 * a held tap right-clicks, and two fingers scroll. This is the reliable way to
 * aim and to scroll on a small phone screen.
 *
 * Double-clicking needs no special case: two quick taps land at the same virtual
 * cursor spot, and Windows itself turns two clicks at one point into a double.
 */
@Composable
fun BoxScope.TouchpadLayer(
    client: RelayClient,
    dispW: Float,
    dispH: Float,
    cursor: Offset,            // virtual cursor, normalized 0..1 of the monitor
    onCursor: (Offset) -> Unit,
    sensitivity: Float = 1.3f,
) {
    val sens = rememberUpdatedState(sensitivity)
    val cur = rememberUpdatedState(cursor)
    val geo = rememberUpdatedState(floatArrayOf(dispW, dispH))
    androidx.compose.foundation.layout.Box(
        Modifier.matchParentSize().pointerInput(Unit) {
            val slop = viewConfiguration.touchSlop
            val longMs = viewConfiguration.longPressTimeoutMillis
            val step = 18f
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false)
                val downT = first.uptimeMillis
                var last = first.position
                var moved = false
                var maxP = 1
                var scrolled = false
                var accY = 0f
                var accX = 0f
                do {
                    val e = awaitPointerEvent()
                    val pressed = e.changes.count { it.pressed }
                    if (pressed > maxP) maxP = pressed
                    if (pressed >= 2) {
                        val pc = e.calculatePan()
                        accY += pc.y; accX += pc.x
                        while (accY >= step) { client.ctlScroll(120); accY -= step; scrolled = true }
                        while (accY <= -step) { client.ctlScroll(-120); accY += step; scrolled = true }
                        while (accX >= step) { client.ctlScroll(0, -120); accX -= step; scrolled = true }
                        while (accX <= -step) { client.ctlScroll(0, 120); accX += step; scrolled = true }
                        e.changes.forEach { it.consume() }
                    } else if (pressed == 1 && maxP < 2) {
                        val ch = e.changes.first { it.pressed }
                        val d = ch.positionChange()
                        last = ch.position
                        val dw = geo.value[0]; val dh = geo.value[1]
                        if (dw > 0f && dh > 0f) {
                            if (!moved && (ch.position - first.position).getDistance() > slop) moved = true
                            if (moved) {
                                val c = cur.value
                                val nx = (c.x + d.x * sens.value / dw).coerceIn(0f, 1f)
                                val ny = (c.y + d.y * sens.value / dh).coerceIn(0f, 1f)
                                onCursor(Offset(nx, ny))
                                client.ctlMove(nx, ny)
                                ch.consume()
                            }
                        }
                    }
                } while (e.changes.any { it.pressed })

                // A clean single-finger tap (no drag, no scroll): click at the
                // virtual cursor. Held long = right-click.
                if (maxP < 2 && !moved && !scrolled) {
                    val c = cur.value
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - downT >= longMs) client.ctlClick(c.x, c.y, "right")
                    else client.ctlClick(c.x, c.y, "left")
                }
            }
        },
    )
}

/**
 * A small draggable round button that toggles touchpad mode. Tap toggles; drag
 * repositions it so it never sits over something you need. Inspired by the
 * floating mouse button in other remote apps, drawn in our own style.
 */
@Composable
fun BoxScope.FloatingMouseButton(
    active: Boolean,
    onToggle: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Default.Mouse,
    label: String = tr("Touchpad", "Touchpad"),
    startY: Float = 0.62f,
    activeColor: Color = Color(0xFF2563EB),
    onLongPress: (() -> Unit)? = null,
) {
    val longLive = rememberUpdatedState(onLongPress)
    val density = LocalDensity.current
    val sizePx = with(density) { 54.dp.toPx() }
    val marginPx = with(density) { 14.dp.toPx() }
    var box by remember { mutableStateOf(IntOffset.Zero) }
    var pos by remember { mutableStateOf<Offset?>(null) }
    androidx.compose.foundation.layout.Box(
        Modifier
            .matchParentSize()
            .onSizeChanged { box = IntOffset(it.width, it.height) },
    ) {
        val maxW = box.x.toFloat(); val maxH = box.y.toFloat()
        val here = pos ?: Offset(
            (maxW - sizePx - marginPx).coerceAtLeast(0f),
            (maxH * startY).coerceIn(0f, (maxH - sizePx).coerceAtLeast(0f)),
        )
        Surface(
            color = if (active) activeColor else Color(0xCC1F2430),
            shape = CircleShape,
            tonalElevation = 6.dp,
            shadowElevation = 6.dp,
            modifier = Modifier
                .offset { IntOffset(here.x.roundToInt(), here.y.roundToInt()) }
                .size(54.dp)
                .pointerInput(maxW, maxH) {
                    val slop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val base = pos ?: here
                        val longMs = viewConfiguration.longPressTimeoutMillis
                        var acc = Offset.Zero
                        var dragged = false
                        do {
                            val e = awaitPointerEvent()
                            val ch = e.changes.firstOrNull { it.pressed }
                            if (ch != null) {
                                acc += ch.positionChange()
                                if (!dragged && acc.getDistance() > slop) dragged = true
                                if (dragged) {
                                    val nx = (base.x + acc.x).coerceIn(0f, (maxW - sizePx).coerceAtLeast(0f))
                                    val ny = (base.y + acc.y).coerceIn(0f, (maxH - sizePx).coerceAtLeast(0f))
                                    pos = Offset(nx, ny)
                                    ch.consume()
                                }
                            }
                        } while (e.changes.any { it.pressed })
                        if (!dragged) {
                            val held = android.os.SystemClock.uptimeMillis() - down.uptimeMillis
                            val lp = longLive.value
                            if (lp != null && held >= longMs) lp() else onToggle()
                        }
                    }
                },
        ) {
            androidx.compose.foundation.layout.Box(
                Modifier.size(54.dp),
                contentAlignment = androidx.compose.ui.Alignment.Center,
            ) {
                Icon(icon, label, tint = Color.White, modifier = Modifier.size(26.dp))
            }
        }
    }
}
