package com.bench.tanaw.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.ui.graphics.graphicsLayer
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
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import kotlinx.coroutines.launch
import kotlin.math.min

/** Quality labels, localized (the enum's own label is only a fallback id). */
private fun Quality.locLabel(): String = when (this) {
    Quality.Low -> tr("Mababa (tipid data)", "Low (saves data)")
    Quality.Mid -> tr("Katamtaman", "Medium")
    Quality.High -> tr("Malinaw", "High")
}

private fun Context.activity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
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
    // Manual rotate: 0 = follow the phone / auto-rotate, 1 = landscape, 2 = portrait.
    var orient by remember { mutableStateOf(0) }
    LaunchedEffect(orient) {
        context.activity()?.requestedOrientation = when (orient) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            2 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> if (Settings.autoRotate) ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                    else ActivityInfo.SCREEN_ORIENTATION_USER
        }
    }

    // Control only makes sense once the PC says it allows it.
    if (!client.controlSupported && controlOn) { controlOn = false; keyboardOn = false }

    // Pinch-to-zoom of the remote screen (two fingers), with panning while zoomed.
    var zoom by remember { mutableStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    // Double-tap tracking for remote control (a tap close in time + place = double-click).
    val lastTap = remember { mutableStateOf(0L to Offset.Zero) }

    // The "remote control on" hint shows briefly when control turns on, then hides
    // itself so it doesn't sit over the screen.
    var showHint by remember { mutableStateOf(false) }
    LaunchedEffect(controlOn) {
        if (controlOn) { showHint = true; kotlinx.coroutines.delay(3500); showHint = false }
        else showHint = false
    }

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

                    val pivotX = bw / 2f; val pivotY = bh / 2f

                    // Live geometry + control flag, read fresh inside the gesture handler.
                    // The handler is keyed on Unit (so it is never torn down mid-gesture —
                    // tearing it down was why control used to die after the first touch);
                    // these updated-state holders feed it the current values instead.
                    val geoLive = rememberUpdatedState(
                        floatArrayOf(offX, offY, dispW, dispH, pivotX, pivotY),
                    )
                    val controlLive = rememberUpdatedState(controlOn)

                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = tr("Screen ng ", "Screen of ") + device.name,
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y
                        },
                        contentScale = ContentScale.Fit,
                    )

                    // Gesture overlay (box/screen space). ONE handler owns every touch so
                    // there is no race between competing detectors: ≥2 fingers pinch-zoom
                    // (around the pinch point) / pan / scroll; one finger (when control is
                    // on) drags the PC cursor and taps click.
                    Box(
                        Modifier.fillMaxSize()
                            .pointerInput(Unit) {
                                val slop = viewConfiguration.touchSlop
                                val longMs = viewConfiguration.longPressTimeoutMillis
                                val dblMs = viewConfiguration.doubleTapTimeoutMillis
                                val step = 18f
                                // Turn a box/screen point into a 0..1 screen coordinate,
                                // undoing the current zoom/pan — reads live geometry each time.
                                fun norm(p: Offset): Pair<Float, Float>? {
                                    val g = geoLive.value
                                    val ox = g[0]; val oy = g[1]; val dw = g[2]
                                    val dh = g[3]; val pvx = g[4]; val pvy = g[5]
                                    if (dw <= 0f || dh <= 0f) return null
                                    val cx = pvx + (p.x - pan.x - pvx) / zoom
                                    val cy = pvy + (p.y - pan.y - pvy) / zoom
                                    val x = (cx - ox) / dw
                                    val y = (cy - oy) / dh
                                    if (x < 0f || x > 1f || y < 0f || y > 1f) return null
                                    return x to y
                                }
                                awaitEachGesture {
                                    val first = awaitFirstDown(requireUnconsumed = false)
                                    val startPos = first.position
                                    val downTime = first.uptimeMillis
                                    var multi = false        // ever had ≥2 fingers → no click
                                    var dragging = false     // one-finger control drag active
                                    var accY = 0f; var accX = 0f
                                    var upTime = downTime
                                    var lastMoveSent = 0L     // throttle cursor-follow sends
                                    do {
                                        val e = awaitPointerEvent()
                                        val pressed = e.changes.count { it.pressed }
                                        val ctl = controlLive.value
                                        if (pressed >= 2) {
                                            multi = true
                                            val g = geoLive.value
                                            val dispWv = g[2]; val dispHv = g[3]
                                            val pvx = g[4]; val pvy = g[5]
                                            val centroid = e.calculateCentroid(useCurrent = true)
                                            val zc = e.calculateZoom(); val pc = e.calculatePan()
                                            val z0 = zoom
                                            val z1 = (z0 * zc).coerceIn(1f, 5f)
                                            if (z1 > 1f && centroid != Offset.Unspecified) {
                                                // Zoom toward the pinch point, then apply the pan drag.
                                                val r = z1 / z0
                                                val nx = centroid.x - pvx - r * (centroid.x - pan.x - pvx) + pc.x
                                                val ny = centroid.y - pvy - r * (centroid.y - pan.y - pvy) + pc.y
                                                val maxX = dispWv * (z1 - 1f) / 2f
                                                val maxY = dispHv * (z1 - 1f) / 2f
                                                pan = Offset(nx.coerceIn(-maxX, maxX), ny.coerceIn(-maxY, maxY))
                                                zoom = z1
                                            } else {
                                                // Back to fit; a two-finger drag here scrolls the PC.
                                                zoom = 1f; pan = Offset.Zero
                                                if (ctl) {
                                                    accY += pc.y; accX += pc.x
                                                    while (accY >= step) { client.ctlScroll(120); accY -= step }
                                                    while (accY <= -step) { client.ctlScroll(-120); accY += step }
                                                    while (accX >= step) { client.ctlScroll(0, -120); accX -= step }
                                                    while (accX <= -step) { client.ctlScroll(0, 120); accX += step }
                                                }
                                            }
                                            e.changes.forEach { it.consume() }
                                        } else if (pressed == 1 && ctl && !multi) {
                                            val ch = e.changes.first { it.pressed }
                                            upTime = ch.uptimeMillis
                                            if (!dragging && (ch.position - startPos).getDistance() > slop) {
                                                dragging = true
                                            }
                                            if (dragging) {
                                                // Cursor follows the finger; throttle to ~40/s so a
                                                // long drag can't flood the link.
                                                if (ch.uptimeMillis - lastMoveSent >= 25L) {
                                                    norm(ch.position)?.let { client.ctlMove(it.first, it.second) }
                                                    lastMoveSent = ch.uptimeMillis
                                                }
                                                ch.consume()
                                            }
                                        } else if (pressed == 1) {
                                            upTime = e.changes.first { it.pressed }.uptimeMillis
                                        }
                                    } while (e.changes.any { it.pressed })

                                    // Finger(s) lifted. A clean single-finger press (no second
                                    // finger, no drag) is a click / double-click / right-click.
                                    if (controlLive.value && !multi && !dragging) {
                                        val held = upTime - downTime
                                        val nm = norm(startPos)
                                        if (nm != null) {
                                            if (held >= longMs) {
                                                client.ctlClick(nm.first, nm.second, "right")
                                                lastTap.value = 0L to Offset.Zero
                                            } else {
                                                val (pt, pp) = lastTap.value
                                                if (upTime - pt <= dblMs &&
                                                    (startPos - pp).getDistance() < slop * 4) {
                                                    client.ctlDouble(nm.first, nm.second)
                                                    lastTap.value = 0L to Offset.Zero
                                                } else {
                                                    client.ctlClick(nm.first, nm.second)
                                                    lastTap.value = upTime to startPos
                                                }
                                            }
                                        }
                                    }
                                }
                            },
                    )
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
            if (showHint) {
                Text(
                    tr("👆 Remote control ON — tap=click, dalawang-tap=double, pindot-tagal=right, hila=galaw ng cursor, 2-daliri=scroll/zoom",
                        "👆 Remote control ON — tap=click, double-tap=double, long-press=right, drag=move cursor, 2-finger=scroll/zoom"),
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

            // Movable, editable, auto-hiding side bar of round coloured controls.
            val info: (String) -> Unit = { msg -> scope.launch { snackbar.showSnackbar(msg) } }
            val camOff = tr(
                "Walang webcam ang PC na ito, o naka-off ang camera sa privacy settings ng Windows.",
                "This PC has no webcam, or camera access is off in Windows privacy settings.",
            )
            val micOff = tr(
                "Walang mic ang PC na ito, o naka-off ang mic sa privacy settings ng Windows.",
                "This PC has no microphone, or mic access is off in Windows privacy settings.",
            )
            val orientLabel = when (orient) {
                1 -> tr("Pahiga", "Landscape"); 2 -> tr("Patayo", "Portrait"); else -> tr("Auto", "Auto")
            }
            val actions = buildList {
                add(BarAction("exit", tr("Umalis", "Leave"), Icons.Default.Close, Color(0xFFEF4444), onClick = onExit))
                add(BarAction("quality", quality.locLabel(), Icons.Default.Tune, Color(0xFFF59E0B), onClick = {
                    val next = Quality.entries[(quality.ordinal + 1) % Quality.entries.size]
                    quality = next; client.setQuality(next); info(next.locLabel())
                }))
                if (client.monitors > 1) add(BarAction("monitor", "Monitor ${monitor + 1}", Icons.Default.Monitor, Color(0xFFF97316), onClick = {
                    val next = (monitor + 1) % client.monitors
                    monitor = next; client.setMonitor(next); info("Monitor ${next + 1}")
                }))
                add(BarAction("sound", tr("Tunog", "Sound"), if (muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, Color(0xFFEAB308), active = muted, activeColor = Color(0xFF6B7280), onClick = {
                    muted = !muted; client.setMuted(muted)
                }))
                if (client.controlSupported) {
                    add(BarAction("control", tr("Kontrol", "Control"), Icons.Default.TouchApp, Color(0xFF22C55E), active = controlOn, activeColor = Color(0xFF2563EB), onClick = {
                        controlOn = !controlOn; if (!controlOn) keyboardOn = false
                    }))
                    if (controlOn) add(BarAction("keyboard", tr("Keyboard", "Keyboard"), Icons.Default.Keyboard, Color(0xFF14B8A6), active = keyboardOn, activeColor = Color(0xFF2563EB), onClick = {
                        keyboardOn = !keyboardOn
                    }))
                }
                add(BarAction("rotate", orientLabel, Icons.Default.ScreenRotation, Color(0xFF06B6D4), active = orient != 0, onClick = {
                    orient = (orient + 1) % 3
                }))
                add(BarAction("camera", tr("Camera", "Camera"), if (client.camOn) Icons.Default.Videocam else Icons.Default.VideocamOff, Color(0xFF3B82F6), active = client.camOn, activeColor = Color(0xFFEF4444), onClick = {
                    if (client.camAvailable) client.enableCam(!client.camOn) else info(camOff)
                }))
                add(BarAction("mic", tr("Mic", "Mic"), if (client.micOn) Icons.Default.Mic else Icons.Default.MicOff, Color(0xFF6366F1), active = client.micOn, activeColor = Color(0xFFEF4444), onClick = {
                    if (client.micAvailable) client.enableMic(!client.micOn) else info(micOff)
                }))
                add(BarAction("chat", tr("Chat", "Chat"), Icons.Default.Chat, Color(0xFFA855F7), onClick = { showChat = true }))
                add(BarAction("screenshot", tr("Screenshot", "Screenshot"), Icons.Default.PhotoCamera, Color(0xFFEC4899), onClick = {
                    val b = client.frame
                    val ok = b != null && saveScreenshot(context, b)
                    info(if (ok) tr("Na-save sa Pictures/TanawPC", "Saved to Pictures/TanawPC") else tr("Walang larawan pa", "No image yet"))
                }))
            }
            SideBar(actions)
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
