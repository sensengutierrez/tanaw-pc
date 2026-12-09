package com.bench.tanaw.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bench.tanaw.data.Device
import com.bench.tanaw.net.AudioPlayer
import com.bench.tanaw.net.ConnState
import com.bench.tanaw.net.Quality
import com.bench.tanaw.net.RelayClient
import kotlinx.coroutines.launch
import kotlin.math.min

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

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = Color.Black,
        bottomBar = {
            ControlBar(
                client = client,
                quality = quality, onQuality = { quality = it; client.setQuality(it) },
                monitor = monitor, onMonitor = { monitor = it; client.setMonitor(it) },
                muted = muted, onMute = { muted = !muted; client.setMuted(muted) },
                onScreenshot = {
                    val bmp = client.frame
                    val ok = bmp != null && saveScreenshot(context, bmp)
                    scope.launch { snackbar.showSnackbar(if (ok) tr("Na-save sa Pictures/TanawPC", "Saved to Pictures/TanawPC") else tr("Walang larawan pa", "No image yet")) }
                },
                onInfo = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                onExit = onExit,
            )
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            val bmp = client.frame
            if (bmp != null) {
                BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = tr("Screen ng ", "Screen of ") + device.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                    // Cursor overlay, mapped from frame pixels to the displayed image.
                    val fw = client.frameW; val fh = client.frameH
                    if (fw > 0 && fh > 0 && client.cursorX >= 0 && client.cursorY >= 0) {
                        val bw = constraints.maxWidth.toFloat(); val bh = constraints.maxHeight.toFloat()
                        val scale = min(bw / fw, bh / fh)
                        val dispW = fw * scale; val dispH = fh * scale
                        val offX = (bw - dispW) / 2f; val offY = (bh - dispH) / 2f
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
            StatusOverlay(client.state, client.note, device)
        }
    }
}

@Composable
private fun StatusOverlay(state: ConnState, note: String?, device: Device) {
    val text = when (state) {
        ConnState.Connecting -> tr("Kumokonekta…", "Connecting…")
        ConnState.HostOffline -> tr("Offline ang PC. Hihintayin itong mag-online…\n(Naka-on at naka-login ba ang PC?)", "The PC is offline. Waiting for it to come online…\n(Is the PC on and logged in?)")
        ConnState.Authenticating -> tr("Sinusuri ang password…", "Checking password…")
        ConnState.WrongPassword -> tr("Mali ang password para sa ", "Wrong password for ") + device.name + "."
        ConnState.Locked -> tr("Masyadong maraming maling subok. Maghintay ng ilang minuto.", "Too many wrong attempts. Wait a few minutes.")
        ConnState.Streaming -> note
        ConnState.Error -> tr("May problema sa koneksyon.", "There is a connection problem.")
    }
    if (text != null) {
        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Text(text, color = Color(0xFFCBD2DE), textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun ControlBar(
    client: RelayClient,
    quality: Quality, onQuality: (Quality) -> Unit,
    monitor: Int, onMonitor: (Int) -> Unit,
    muted: Boolean, onMute: () -> Unit,
    onScreenshot: () -> Unit,
    onInfo: (String) -> Unit,
    onExit: () -> Unit,
) {
    Surface(color = Panel) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().horizontalScroll(rememberScrollState()).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onExit) { Icon(Icons.Default.Close, tr("Umalis", "Leave")) }
            QualityMenu(quality, onQuality)
            if (client.monitors > 1) MonitorMenu(client.monitors, monitor, onMonitor)
            IconButton(onClick = onMute) {
                Icon(if (muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, tr("Tunog", "Sound"))
            }
            // Camera + mic of the PC. Always shown so they're discoverable; when the
            // PC has no webcam/mic (or Windows blocks it) the button is dimmed and
            // tapping explains why, instead of silently hiding.
            val camOff = tr(
                "Walang webcam ang PC na ito, o naka-off ang camera sa privacy settings ng Windows.",
                "This PC has no webcam, or camera access is off in Windows privacy settings.",
            )
            IconButton(onClick = { if (client.camAvailable) client.enableCam(!client.camOn) else onInfo(camOff) }) {
                Icon(
                    if (client.camOn) Icons.Default.Videocam else Icons.Default.VideocamOff,
                    tr("Camera ng PC", "PC camera"),
                    tint = when {
                        !client.camAvailable -> Color(0x55FFFFFF)
                        client.camOn -> Color(0xFFEF4444)
                        else -> LocalContentColor.current
                    },
                )
            }
            val micOff = tr(
                "Walang mic ang PC na ito, o naka-off ang mic sa privacy settings ng Windows.",
                "This PC has no microphone, or mic access is off in Windows privacy settings.",
            )
            IconButton(onClick = { if (client.micAvailable) client.enableMic(!client.micOn) else onInfo(micOff) }) {
                Icon(
                    if (client.micOn) Icons.Default.Mic else Icons.Default.MicOff,
                    tr("Mic ng PC", "PC microphone"),
                    tint = when {
                        !client.micAvailable -> Color(0x55FFFFFF)
                        client.micOn -> Color(0xFFEF4444)
                        else -> LocalContentColor.current
                    },
                )
            }
            IconButton(onClick = onScreenshot) { Icon(Icons.Default.PhotoCamera, tr("Screenshot", "Screenshot")) }
            Spacer(Modifier.weight(1f))
            if (client.state == ConnState.Streaming) {
                Text(
                    "${"%.0f".format(client.fps)} fps · ${client.kbps} KB/s",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(end = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun QualityMenu(quality: Quality, onQuality: (Quality) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Icon(Icons.Default.Tune, null); Spacer(Modifier.width(4.dp)); Text(quality.label.substringBefore(" ("))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Quality.entries.forEach { q ->
                DropdownMenuItem(text = { Text(q.label) }, onClick = { open = false; onQuality(q) })
            }
        }
    }
}

@Composable
private fun MonitorMenu(count: Int, monitor: Int, onMonitor: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Icon(Icons.Default.Monitor, null); Spacer(Modifier.width(4.dp)); Text("Mon ${monitor + 1}")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            (0 until count).forEach { i ->
                DropdownMenuItem(text = { Text("Monitor ${i + 1}") }, onClick = { open = false; onMonitor(i) })
            }
        }
    }
}
