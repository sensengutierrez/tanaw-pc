package com.bench.tanaw.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bench.tanaw.data.Device
import com.bench.tanaw.net.AudioPlayer
import com.bench.tanaw.net.ConnState
import com.bench.tanaw.net.Quality
import com.bench.tanaw.net.RelayClient
import kotlinx.coroutines.launch
import kotlin.math.min

/** Quality labels, localized (the enum's own label is only a fallback id). */
@Composable
private fun Quality.locLabel(): String = when (this) {
    Quality.Low -> tr("Mababa (tipid data)", "Low (saves data)")
    Quality.Mid -> tr("Katamtaman", "Medium")
    Quality.High -> tr("Malinaw", "High")
}

@Composable
fun ViewerScreen(
    device: Device,
    registerResume: (() -> Unit) -> Unit,
    onExit: () -> Unit,
    onLearnName: (String) -> Unit,
) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val client = remember(device.id) {
        RelayClient(device.id, device.password, AudioPlayer()) { name, _, _ ->
            if (device.name == "PC ${device.id}") onLearnName(name)
        }
    }
    DisposableEffect(client) {
        client.start()
        registerResume { client.resume() }
        onDispose { client.close() }
    }

    var quality by remember { mutableStateOf(Quality.Mid) }
    var monitor by remember { mutableStateOf(0) }
    var muted by remember { mutableStateOf(false) }
    var controlOn by remember { mutableStateOf(false) }
    var keyboardOn by remember { mutableStateOf(false) }
    var showChat by remember { mutableStateOf(false) }

    // Control only makes sense once the PC says it allows it.
    if (!client.controlSupported && controlOn) { controlOn = false; keyboardOn = false }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = Color.Black,
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            val bmp = client.frame
            if (bmp != null) {
                BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val fw = client.frameW; val fh = client.frameH
                    val bw = constraints.maxWidth.toFloat(); val bh = constraints.maxHeight.toFloat()
                    val scale = if (fw > 0 && fh > 0) min(bw / fw, bh / fh) else 1f
                    val dispW = fw * scale; val dispH = fh * scale
                    val offX = (bw - dispW) / 2f; val offY = (bh - dispH) / 2f

                    // Map a touch point on the displayed image to a 0..1 screen coordinate.
                    fun toNorm(p: Offset): Pair<Float, Float>? {
                        if (dispW <= 0f || dispH <= 0f) return null
                        val x = (p.x - offX) / dispW
                        val y = (p.y - offY) / dispH
                        if (x < 0f || x > 1f || y < 0f || y > 1f) return null
                        return x to y
                    }

                    val controlMod = if (controlOn) {
                        Modifier
                            .pointerInput(fw, fh, bw, bh) {
                                detectTapGestures(
                                    onTap = { p -> toNorm(p)?.let { client.ctlClick(it.first, it.second) } },
                                    onDoubleTap = { p -> toNorm(p)?.let { client.ctlDouble(it.first, it.second) } },
                                    onLongPress = { p -> toNorm(p)?.let { client.ctlClick(it.first, it.second, "right") } },
                                )
                            }
                            .pointerInput(fw, fh, bw, bh) {
                                // One-finger drag scrolls (mouse wheel), ~18px per notch.
                                var accY = 0f; var accX = 0f
                                val step = 18f
                                detectDragGestures(
                                    onDragStart = { accY = 0f; accX = 0f },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        accY += amount.y; accX += amount.x
                                        while (accY >= step) { client.ctlScroll(120); accY -= step }
                                        while (accY <= -step) { client.ctlScroll(-120); accY += step }
                                        while (accX >= step) { client.ctlScroll(0, -120); accX -= step }
                                        while (accX <= -step) { client.ctlScroll(0, 120); accX += step }
                                    },
                                )
                            }
                    } else Modifier

                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = tr("Screen ng ", "Screen of ") + device.name,
                        modifier = Modifier.fillMaxSize().then(controlMod),
                        contentScale = ContentScale.Fit,
                    )
                    // Cursor overlay, mapped from frame pixels to the displayed image.
                    if (fw > 0 && fh > 0 && client.cursorX >= 0 && client.cursorY >= 0) {
                        val density = LocalContext.current.resources.displayMetrics.density
                        Box(
                            Modifier
                                .offset(
                                    x = ((offX + client.cursorX * scale) / density - 6).dp,
                                    y = ((offY + client.cursorY * scale) / density - 6).dp,
                                )
                                .size(12.dp)
                                .background(Color(0xDDEF4444), shape = androidx.compose.foundation.shape.CircleShape),
                        )
                    }
                }
            }
            // Floating webcam view from the PC, shown while the camera is on.
            val cam = client.camFrame
            if (client.camOn && cam != null) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .fillMaxWidth(0.34f)
                        .background(Color(0xCC000000), shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                        .padding(3.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Image(
                            bitmap = cam.asImageBitmap(),
                            contentDescription = tr("Camera ng ", "Camera of ") + device.name,
                            modifier = Modifier.fillMaxWidth(),
                            contentScale = ContentScale.FillWidth,
                        )
                        Text(
                            tr("📷 Camera ng PC", "📷 PC camera"),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
            if (controlOn) {
                Text(
                    tr("👆 Remote control ON — tap=click, dalawang-tap=double, pindot-tagal=right, hila=scroll",
                        "👆 Remote control ON — tap=click, double-tap=double, long-press=right, drag=scroll"),
                    color = Color(0xFFBFE3FF),
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.TopCenter).padding(8.dp)
                        .background(Color(0x99000000), androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            StatusOverlay(client.state, client.note, device, hasFrame = bmp != null)

            // Speed readout, tucked at the bottom-left out of the way.
            if (client.state == ConnState.Streaming) {
                Text(
                    "${"%.0f".format(client.fps)} fps · ${client.kbps} KB/s",
                    color = Color(0xFFCBD2DE), style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.BottomStart).padding(8.dp)
                        .background(Color(0x99000000), androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }

            // On-screen keyboard, as a bottom overlay while control + keyboard are on.
            if (controlOn && keyboardOn) {
                Box(Modifier.align(Alignment.BottomCenter).imePadding()) { KeyboardPanel(client) }
            }

            // Auto-hiding side menu bar holding every viewer control.
            SideMenuBar(
                client = client,
                quality = quality, onQuality = { quality = it; client.setQuality(it) },
                monitor = monitor, onMonitor = { monitor = it; client.setMonitor(it) },
                muted = muted, onMute = { muted = !muted; client.setMuted(muted) },
                controlOn = controlOn,
                onControl = { controlOn = !controlOn; if (!controlOn) keyboardOn = false },
                keyboardOn = keyboardOn, onKeyboard = { keyboardOn = !keyboardOn },
                onChat = { showChat = true },
                onScreenshot = {
                    val b = client.frame
                    val ok = b != null && saveScreenshot(context, b)
                    scope.launch { snackbar.showSnackbar(if (ok) tr("Na-save sa Pictures/TanawPC", "Saved to Pictures/TanawPC") else tr("Walang larawan pa", "No image yet")) }
                },
                onInfo = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                onExit = onExit,
            )
        }
    }

    if (showChat) {
        ChatDialog(
            onDismiss = { showChat = false },
            onSend = { msg ->
                client.sendChat(msg)
                showChat = false
                scope.launch { snackbar.showSnackbar(tr("Naipadala sa PC", "Sent to the PC")) }
            },
        )
    }
}

@Composable
private fun ChatDialog(onDismiss: () -> Unit, onSend: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Mag-chat sa PC", "Chat to the PC")) },
        text = {
            Column {
                Text(
                    tr("Lalabas ito bilang popup sa PC na nire-remote mo.", "This shows as a popup on the PC you're viewing."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    placeholder = { Text(tr("Isulat ang mensahe…", "Write a message…")) },
                    modifier = Modifier.fillMaxWidth(), minLines = 2,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = { onSend(text) }) { Text(tr("Ipadala", "Send")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Kanselahin", "Cancel")) } },
    )
}

@Composable
private fun StatusOverlay(state: ConnState, note: String?, device: Device, hasFrame: Boolean) {
    // Connecting/reconnecting and streaming notes are shown as a small, unobtrusive
    // chip at the top — never a big block in the center of the screen.
    val chip = when (state) {
        ConnState.Connecting -> tr("Kumokonekta…", "Connecting…")
        ConnState.Authenticating -> tr("Sinusuri ang password…", "Checking password…")
        ConnState.Streaming -> note
        else -> null
    }
    val center = when (state) {
        ConnState.HostOffline -> tr("Offline ang PC. Hihintayin itong mag-online…\n(Naka-on at naka-login ba ang PC?)", "The PC is offline. Waiting for it to come online…\n(Is the PC on and logged in?)")
        ConnState.WrongPassword -> tr("Mali ang password para sa ", "Wrong password for ") + device.name + "."
        ConnState.Locked -> tr("Masyadong maraming maling subok. Maghintay ng ilang minuto.", "Too many wrong attempts. Wait a few minutes.")
        ConnState.Error -> tr("May problema sa koneksyon.", "There is a connection problem.")
        else -> null
    }
    Box(Modifier.fillMaxSize()) {
        if (chip != null) {
            Text(
                chip, color = Color(0xFFE6EDF7), style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.align(Alignment.TopCenter).padding(10.dp)
                    .background(Color(0xCC1B1F27), androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        // A real problem gets a centered message only when there is no picture
        // behind it; otherwise it's a top chip so it doesn't cover the screen.
        if (center != null) {
            if (hasFrame) {
                Text(
                    center, color = Color(0xFFFFD7D7), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.TopCenter).padding(10.dp)
                        .background(Color(0xCC3A1B1B), androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            } else {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(center, color = Color(0xFFCBD2DE), textAlign = TextAlign.Center)
                }
            }
        }
    }
}

/** On-screen keyboard panel: live typing (with backspace) plus common keys. */
@Composable
private fun KeyboardPanel(client: RelayClient) {
    var text by remember { mutableStateOf("") }
    var prev by remember { mutableStateOf("") }
    var suppress by remember { mutableStateOf(false) }
    Surface(color = Panel) {
        Column(Modifier.fillMaxWidth().padding(6.dp)) {
            OutlinedTextField(
                value = text,
                onValueChange = { new ->
                    if (suppress) {
                        suppress = false
                    } else {
                        // Diff against the previous value: send backspaces for removed
                        // characters and type the newly added ones.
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
                placeholder = { Text(tr("Mag-type dito para sa PC", "Type here for the PC")) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { client.ctlKey("enter") }),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KeyChip("⏎") { client.ctlKey("enter") }
                KeyChip("⌫") { client.ctlKey("backspace") }
                KeyChip("Tab") { client.ctlKey("tab") }
                KeyChip("Esc") { client.ctlKey("escape") }
                KeyChip("←") { client.ctlKey("left") }
                KeyChip("↑") { client.ctlKey("up") }
                KeyChip("↓") { client.ctlKey("down") }
                KeyChip("→") { client.ctlKey("right") }
                KeyChip(tr("Linis", "Clear")) { suppress = true; text = ""; prev = "" }
            }
        }
    }
}

@Composable
private fun KeyChip(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.padding(end = 6.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
        Text(label)
    }
}

/**
 * Auto-hiding vertical control bar on the right edge. It collapses to a thin
 * handle after a few idle seconds (or when tapped shut) and re-opens on tap, so
 * it stays out of the way of the screen — like a floating side toolbar.
 */
@Composable
private fun BoxScope.SideMenuBar(
    client: RelayClient,
    quality: Quality, onQuality: (Quality) -> Unit,
    monitor: Int, onMonitor: (Int) -> Unit,
    muted: Boolean, onMute: () -> Unit,
    controlOn: Boolean, onControl: () -> Unit,
    keyboardOn: Boolean, onKeyboard: () -> Unit,
    onChat: () -> Unit,
    onScreenshot: () -> Unit,
    onInfo: (String) -> Unit,
    onExit: () -> Unit,
) {
    var open by remember { mutableStateOf(true) }
    var held by remember { mutableStateOf(false) } // a dropdown is open: don't auto-hide
    var poke by remember { mutableStateOf(0) }      // bump to restart the idle timer
    LaunchedEffect(open, held, poke) {
        if (open && !held) { kotlinx.coroutines.delay(4500); open = false }
    }
    val tap: (() -> Unit) -> Unit = { action -> poke++; action() }
    val edgeShape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp)

    if (!open) {
        Surface(
            color = Panel, shape = edgeShape,
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            IconButton(onClick = { open = true }) {
                Icon(Icons.Default.ChevronLeft, tr("Buksan ang menu", "Open menu"))
            }
        }
        return
    }
    Surface(
        color = Panel, shape = edgeShape,
        modifier = Modifier.align(Alignment.CenterEnd).padding(vertical = 10.dp),
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 2.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            IconButton(onClick = { open = false }) { Icon(Icons.Default.ChevronRight, tr("Itago", "Hide")) }
            IconButton(onClick = { tap(onExit) }) { Icon(Icons.Default.Close, tr("Umalis", "Leave")) }
            QualityMenuV(quality, onQuality) { h -> held = h; poke++ }
            if (client.monitors > 1) MonitorMenuV(client.monitors, monitor, onMonitor) { h -> held = h; poke++ }
            IconButton(onClick = { tap(onMute) }) {
                Icon(if (muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, tr("Tunog", "Sound"))
            }
            if (client.controlSupported) {
                IconButton(onClick = { tap(onControl) }) {
                    Icon(Icons.Default.TouchApp, tr("Remote control", "Remote control"),
                        tint = if (controlOn) Color(0xFF4C8DFF) else LocalContentColor.current)
                }
                if (controlOn) {
                    IconButton(onClick = { tap(onKeyboard) }) {
                        Icon(Icons.Default.Keyboard, tr("Keyboard", "Keyboard"),
                            tint = if (keyboardOn) Color(0xFF4C8DFF) else LocalContentColor.current)
                    }
                }
            }
            val camOff = tr(
                "Walang webcam ang PC na ito, o naka-off ang camera sa privacy settings ng Windows.",
                "This PC has no webcam, or camera access is off in Windows privacy settings.",
            )
            IconButton(onClick = { tap { if (client.camAvailable) client.enableCam(!client.camOn) else onInfo(camOff) } }) {
                Icon(if (client.camOn) Icons.Default.Videocam else Icons.Default.VideocamOff, tr("Camera ng PC", "PC camera"),
                    tint = when {
                        !client.camAvailable -> Color(0x55FFFFFF)
                        client.camOn -> Color(0xFFEF4444)
                        else -> LocalContentColor.current
                    })
            }
            val micOff = tr(
                "Walang mic ang PC na ito, o naka-off ang mic sa privacy settings ng Windows.",
                "This PC has no microphone, or mic access is off in Windows privacy settings.",
            )
            IconButton(onClick = { tap { if (client.micAvailable) client.enableMic(!client.micOn) else onInfo(micOff) } }) {
                Icon(if (client.micOn) Icons.Default.Mic else Icons.Default.MicOff, tr("Mic ng PC", "PC microphone"),
                    tint = when {
                        !client.micAvailable -> Color(0x55FFFFFF)
                        client.micOn -> Color(0xFFEF4444)
                        else -> LocalContentColor.current
                    })
            }
            IconButton(onClick = { tap(onChat) }) { Icon(Icons.Default.Chat, tr("Mag-chat sa PC", "Chat to PC")) }
            IconButton(onClick = { tap(onScreenshot) }) { Icon(Icons.Default.PhotoCamera, tr("Screenshot", "Screenshot")) }
        }
    }
}

@Composable
private fun QualityMenuV(quality: Quality, onQuality: (Quality) -> Unit, onHold: (Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true; onHold(true) }) { Icon(Icons.Default.Tune, quality.locLabel()) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false; onHold(false) }) {
            Quality.entries.forEach { q ->
                DropdownMenuItem(text = { Text(q.locLabel()) }, onClick = { open = false; onHold(false); onQuality(q) })
            }
        }
    }
}

@Composable
private fun MonitorMenuV(count: Int, monitor: Int, onMonitor: (Int) -> Unit, onHold: (Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true; onHold(true) }) { Icon(Icons.Default.Monitor, "Monitor ${monitor + 1}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false; onHold(false) }) {
            (0 until count).forEach { i ->
                DropdownMenuItem(text = { Text("Monitor ${i + 1}") }, onClick = { open = false; onHold(false); onMonitor(i) })
            }
        }
    }
}
