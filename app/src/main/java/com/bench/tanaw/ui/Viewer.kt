package com.bench.tanaw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import com.bench.tanaw.data.LoginStore
import com.bench.tanaw.net.AppItem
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
        val logins = LoginStore(context.applicationContext)
        RelayClient(
            device.id, device.password, logins.token(device.id), { logins.save(device.id, it) }, AudioPlayer(),
        ) { name, _, _ ->
            if (device.name == "PC ${device.id}") onLearnName(name)
        }
    }
    DisposableEffect(client) {
        client.start(context)
        // Keep the process (and so the connection) alive with an ongoing
        // notification while the viewer is open, even if the phone is minimized.
        com.bench.tanaw.net.ConnectionService.start(context, device.name)
        registerResume { client.resume() }
        onDispose {
            com.bench.tanaw.net.ConnectionService.stop(context)
            client.close()
        }
    }

    // Stop a recording off the main thread (finishing the file can take a moment).
    val stopRec: () -> Unit = {
        scope.launch {
            val where = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { client.stopRecording() }
            snackbar.showSnackbar(
                if (where != null) tr("Na-save ang video sa ", "Video saved to ") + where
                else tr("Hindi na-save ang video", "Video couldn't be saved"),
            )
        }
    }

    var quality by remember { mutableStateOf(Quality.Mid) }
    var monitor by remember { mutableStateOf(0) }
    var muted by remember { mutableStateOf(false) }
    var controlOn by remember { mutableStateOf(false) }
    var keyboardOn by remember { mutableStateOf(false) }
    var touchpadOn by remember { mutableStateOf(false) }
    var gamepadOn by remember { mutableStateOf(false) }
    var gamepadEdit by remember { mutableStateOf(false) }
    // Bumped on every touch of the PC screen: tells the side bar to tuck away.
    var screenTouch by remember { mutableStateOf(0) }
    var showChat by remember { mutableStateOf(false) }
    var showApps by remember { mutableStateOf(false) }
    var showTool by remember { mutableStateOf(false) }
    var showGuide by remember { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }

    // Virtual cursor for touchpad mode, as a 0..1 fraction of the monitor. When
    // touchpad mode turns on it starts where the PC cursor currently is.
    var vcur by remember { mutableStateOf(Offset(0.5f, 0.5f)) }
    LaunchedEffect(touchpadOn) {
        if (touchpadOn) {
            val fw = client.frameW; val fh = client.frameH
            vcur = if (fw > 0 && fh > 0 && client.cursorX >= 0)
                Offset((client.cursorX.toFloat() / fw).coerceIn(0f, 1f), (client.cursorY.toFloat() / fh).coerceIn(0f, 1f))
            else Offset(0.5f, 0.5f)
        }
    }

    // Immersive fullscreen: hide the phone's status/nav bars for the viewer.
    LaunchedEffect(fullscreen) {
        val act = context.activity() ?: return@LaunchedEffect
        val w = act.window
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(w, !fullscreen)
        val c = androidx.core.view.WindowInsetsControllerCompat(w, w.decorView)
        if (fullscreen) {
            c.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            c.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            val act = context.activity()
            if (act != null) androidx.core.view.WindowCompat.setDecorFitsSystemWindows(act.window, true)
        }
    }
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
    if (!client.controlSupported && controlOn) { controlOn = false; keyboardOn = false; touchpadOn = false; gamepadOn = false }

    // Pinch-to-zoom of the remote screen (two fingers), with panning while zoomed.
    var zoom by remember { mutableStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    // Where the finger is touching right now (viewport pixels) while controlling —
    // drawn as an instant local ring so aiming on a small screen has immediate
    // feedback, without waiting for the network round-trip to move the PC cursor.
    var touchPt by remember { mutableStateOf<Offset?>(null) }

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
                BoxWithConstraints(
                    Modifier.fillMaxSize().pointerInput(Unit) {
                        // Watch (never consume) touches on the screen so the side bar
                        // hides as soon as you tap the PC screen.
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                            screenTouch++
                        }
                    },
                    contentAlignment = Alignment.Center,
                ) {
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

                    // Touchpad mode: the whole screen is a trackpad (relative cursor +
                    // easy scroll). Otherwise the direct overlay below handles touches.
                    if (touchpadOn) {
                        TouchpadLayer(
                            client = client, dispW = dispW, dispH = dispH,
                            cursor = vcur, onCursor = { vcur = it },
                        )
                    }

                    // Gesture overlay (box/screen space). ONE handler owns every touch so
                    // there is no race between competing detectors: ≥2 fingers pinch-zoom
                    // (around the pinch point) / pan / scroll; one finger (when control is
                    // on) drags the PC cursor and taps click. Hidden in touchpad mode.
                    if (!touchpadOn) Box(
                        Modifier.fillMaxSize()
                            .pointerInput(Unit) {
                                val step = 18f
                                // One machine for the whole session: it owns the one-finger
                                // control logic (drag/tap/double/right) and is driven by this
                                // Unit-keyed handler, which is never torn down — so a long
                                // stream of taps and drags keeps producing input. Two-finger
                                // zoom/pan stays here because it needs Compose's gesture math.
                                val gestures = ControlGestures(
                                    slop = viewConfiguration.touchSlop,
                                    longMs = viewConfiguration.longPressTimeoutMillis,
                                    dblMs = viewConfiguration.doubleTapTimeoutMillis,
                                )
                                fun geomNow(): ViewGeom {
                                    val g = geoLive.value
                                    return ViewGeom(g[0], g[1], g[2], g[3], g[4], g[5], zoom, pan.x, pan.y)
                                }
                                awaitEachGesture {
                                    val first = awaitFirstDown(requireUnconsumed = false)
                                    val downMv = gestures.onDown(
                                        first.position.x, first.position.y, first.uptimeMillis,
                                        controlLive.value, geomNow(),
                                    )
                                    if (downMv != null) {
                                        client.ctlMove(downMv.x, downMv.y)
                                        touchPt = Offset(first.position.x, first.position.y)
                                    }
                                    var accY = 0f; var accX = 0f
                                    do {
                                        val e = awaitPointerEvent()
                                        val pressed = e.changes.count { it.pressed }
                                        val ctl = controlLive.value
                                        if (pressed >= 2) {
                                            gestures.onMulti()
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
                                        } else if (pressed == 1) {
                                            val ch = e.changes.first { it.pressed }
                                            val mv = gestures.onMove(
                                                ch.position.x, ch.position.y, ch.uptimeMillis, ctl, geomNow(),
                                            )
                                            if (mv != null) client.ctlMove(mv.x, mv.y)
                                            if (ctl && gestures.dragging) touchPt = Offset(ch.position.x, ch.position.y)
                                            if (gestures.dragging) ch.consume()
                                        }
                                    } while (e.changes.any { it.pressed })

                                    when (val act = gestures.onUp(controlLive.value, geomNow())) {
                                        is TouchAction.Click -> client.ctlClick(act.x, act.y, act.button)
                                        is TouchAction.Double -> client.ctlDouble(act.x, act.y)
                                        is TouchAction.Move, null -> {}
                                    }
                                    touchPt = null
                                }
                            },
                    )

                    // Instant local touch ring (direct mode): shows exactly where the
                    // press maps, so tapping a small target no longer feels blind.
                    val tp = touchPt
                    if (controlOn && !touchpadOn && tp != null) {
                        Canvas(Modifier.fillMaxSize()) {
                            drawCircle(Color(0xCC2563EB), radius = 26f, center = tp, style = Stroke(width = 4f))
                            drawCircle(Color(0x552563EB), radius = 7f, center = tp)
                        }
                    }
                    // Touchpad mode: draw the virtual cursor spot (the PC's own cursor is
                    // also baked into the frame, but a local dot has zero lag).
                    if (touchpadOn) {
                        val cx = offX + vcur.x * dispW; val cy = offY + vcur.y * dispH
                        Canvas(Modifier.fillMaxSize()) {
                            drawCircle(Color(0xFF22D3EE), radius = 9f, center = Offset(cx, cy), style = Stroke(width = 4f))
                            drawCircle(Color(0x6622D3EE), radius = 4f, center = Offset(cx, cy))
                        }
                    }
                }
            }
            // Floating webcam view from the PC, shown while the camera is on.
            val cam = client.camFrame
            if (client.camOn && cam != null) {
                CamPip(cam, tr("Camera ng ", "Camera of ") + device.name)
            }
            if (showHint) {
                Text(
                    tr("👆 Remote control ON — tap=click, dalawang-tap=double, pindot-tagal=right, hila=galaw, 2-daliri=scroll/zoom. Pindutin ang 🖱️ para sa touchpad mode.",
                        "👆 Remote control ON — tap=click, double-tap=double, long-press=right, drag=move, 2-finger=scroll/zoom. Tap 🖱️ for touchpad mode."),
                    color = Color(0xFFBFE3FF),
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.TopCenter).padding(8.dp)
                        .background(Color(0x99000000), androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            StatusOverlay(client.state, client.note, device, hasFrame = bmp != null, dropped = client.dropped, attempts = client.attempts, onRetry = client::reconnectNow)

            val prompt = client.login
            if (prompt != null && (client.state == ConnState.NeedLogin || client.state == ConnState.Authenticating)) {
                LoginPanel(
                    prompt = prompt, pcName = device.name,
                    busy = client.state == ConnState.Authenticating,
                    onSubmit = client::submitLogin, onCancel = onExit,
                )
            }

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

            // Game pad: W/A/S/D joystick + action buttons, editable keys/layout.
            if (gamepadOn && client.controlSupported) {
                GamePadLayer(
                    client, editing = gamepadEdit, onEditing = { gamepadEdit = it },
                    onRecord = {
                        if (client.recording) stopRec()
                        else scope.launch {
                            snackbar.showSnackbar(
                                if (client.startRecording(context)) tr("Nagre-record…", "Recording…")
                                else tr("Hindi masimulan — hintayin muna ang screen", "Couldn't start — wait for the screen first"),
                            )
                        }
                    },
                )
            }

            // On-screen keyboard (3 tabs), as a bottom overlay while control + keyboard on.
            if (controlOn && keyboardOn) {
                Box(Modifier.align(Alignment.BottomCenter).imePadding()) {
                    KeyboardSheet(client, onClose = { keyboardOn = false })
                }
            }

            // Floating touchpad/mouse button: a draggable circle that toggles touchpad
            // mode. Shown whenever the PC allows control.
            if (client.controlSupported) {
                FloatingMouseButton(active = touchpadOn, onToggle = {
                    touchpadOn = !touchpadOn
                    if (touchpadOn) controlOn = true
                })
                // Floating game pad button: tap shows/hides the pad, long-press
                // opens edit mode (move controls, change keys).
                FloatingMouseButton(
                    active = gamepadOn,
                    onToggle = { gamepadOn = !gamepadOn; if (!gamepadOn) gamepadEdit = false },
                    icon = Icons.Default.SportsEsports,
                    label = tr("Game pad", "Game pad"),
                    startY = 0.36f,
                    activeColor = Color(0xFFF43F5E),
                    onLongPress = { gamepadOn = true; gamepadEdit = true },
                )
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
                    add(BarAction("gamepad", tr("Game pad", "Game pad"), Icons.Default.SportsEsports, Color(0xFFF43F5E), active = gamepadOn, activeColor = Color(0xFF2563EB), onClick = {
                        gamepadOn = !gamepadOn; if (!gamepadOn) gamepadEdit = false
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
                // Voice-only: subtract the PC's own sound from the mic. Shown while the
                // mic is on and the PC supports it.
                if (client.micOn && client.micFilterSupported) {
                    add(BarAction("micfilter", tr("Boses lang", "Voice only"), Icons.Default.GraphicEq, Color(0xFF0EA5E9), active = client.micFilterOn, activeColor = Color(0xFF22C55E), onClick = {
                        client.enableMicFilter(!client.micFilterOn)
                        info(if (client.micFilterOn) tr("Boses lang — aalisin ang tugtog ng PC sa mic", "Voice only — the PC's sound is removed from the mic")
                             else tr("Naka-off ang filter — maririnig lahat ng mic", "Filter off — the mic is unprocessed"))
                    }))
                }
                add(BarAction("tool", tr("Mga tool", "Tools"), Icons.Default.Build, Color(0xFF0EA5E9), onClick = { showTool = true }))
                add(BarAction("chat", tr("Chat", "Chat"), Icons.Default.Chat, Color(0xFFA855F7), onClick = { showChat = true }))
                if (client.appsSupported) add(BarAction("apps", tr("Mga App", "Apps"), Icons.Default.Apps, Color(0xFF8B5CF6), onClick = {
                    client.requestApps(); showApps = true
                }))
                add(BarAction("record", if (client.recording) tr("Ihinto", "Stop rec") else tr("I-record", "Record"),
                    if (client.recording) Icons.Default.Stop else Icons.Default.FiberManualRecord, Color(0xFFDC2626),
                    active = client.recording, activeColor = Color(0xFF991B1B), onClick = {
                        if (client.recording) stopRec()
                        else if (client.startRecording(context)) info(tr("Nagre-record… (tap ulit para ihinto)", "Recording… (tap again to stop)"))
                        else info(tr("Hindi masimulan — hintayin muna ang screen", "Couldn't start — wait for the screen first"))
                    }))
                add(BarAction("screenshot", tr("Screenshot", "Screenshot"), Icons.Default.PhotoCamera, Color(0xFFEC4899), onClick = {
                    val b = client.frame
                    val ok = b != null && saveScreenshot(context, b)
                    info(if (ok) tr("Na-save sa Pictures/TanawPC", "Saved to Pictures/TanawPC") else tr("Walang larawan pa", "No image yet"))
                }))
            }
            SideBar(actions, hideSignal = screenTouch)

            // Small red "REC 01:23" badge while recording (tap to stop).
            if (client.recording) {
                var now by remember { mutableStateOf(System.currentTimeMillis()) }
                LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(500) } }
                val secs = ((now - client.recordStartMs) / 1000).coerceAtLeast(0)
                Text(
                    "● REC %02d:%02d".format(secs / 60, secs % 60),
                    color = Color.White, style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                        .background(Color(0xDDDC2626), androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                        .clickable { stopRec() }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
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

    if (showApps) {
        AppsDialog(
            apps = client.apps,
            onRefresh = { client.requestApps() },
            onKill = { client.killApp(it) },
            onDismiss = { showApps = false },
        )
    }

    if (showTool) {
        ToolPanel(
            client = client,
            fullscreen = fullscreen,
            onToggleFullscreen = { fullscreen = !fullscreen },
            onEsc = { client.ctlKey("escape") },
            onTaskManager = { client.requestApps(); showApps = true },
            onPortrait = { orient = if (orient == 2) 0 else 2 },
            onGestureGuide = { showGuide = true },
            onLogout = { client.logout(); onExit() },
            onDismiss = { showTool = false },
        )
    }

    if (showGuide) GestureGuideDialog(onDismiss = { showGuide = false })
}

@Composable
private fun AppsDialog(
    apps: List<AppItem>,
    onRefresh: () -> Unit,
    onKill: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    // Refresh the list a moment after opening in case it arrives late.
    LaunchedEffect(Unit) { onRefresh() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Mga bukas na app sa PC", "Open apps on the PC")) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    tr("I-tap ang X para isara ang app sa PC.", "Tap X to close an app on the PC."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                if (apps.isEmpty()) {
                    Text(tr("Walang nakitang app.", "No apps found."), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                    ) {
                        for (app in apps) {
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        app.title.ifBlank { app.proc }, maxLines = 1,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    if (app.proc.isNotBlank()) Text(
                                        app.proc, maxLines = 1,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { onKill(app.pid) }) {
                                    Icon(Icons.Default.Close, tr("Isara", "Close"), tint = Color(0xFFEF4444))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onRefresh) { Text(tr("I-refresh", "Refresh")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Isara", "Close")) } },
    )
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
private fun StatusOverlay(
    state: ConnState, note: String?, device: Device, hasFrame: Boolean,
    dropped: Boolean = false, attempts: Int = 0, onRetry: () -> Unit = {},
) {
    // Connecting/reconnecting and streaming notes are shown as a small, unobtrusive
    // chip at the top — never a big block in the center of the screen.
    val chip = when (state) {
        ConnState.Connecting ->
            if (dropped) tr("Naputol ang koneksyon. Kumokonekta ulit…", "Connection lost. Reconnecting…") +
                (if (attempts > 1) " ($attempts)" else "") + tr("  · I-tap para subukan ngayon", "  · Tap to retry now")
            else tr("Kumokonekta…", "Connecting…")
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
                    .clickable(enabled = state == ConnState.Connecting) { onRetry() }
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

