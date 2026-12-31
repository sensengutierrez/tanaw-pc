package com.bench.tanaw.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bench.tanaw.net.RelayClient

/** One tile in the Tool panel grid. */
private data class Tool(val label: String, val icon: ImageVector, val color: Color, val onClick: () -> Unit)

/**
 * The Tool panel: a sheet of quick actions for the remote session, drawn in our
 * own style (coloured rounded tiles). Power actions ask for confirmation first.
 */
@Composable
fun ToolPanel(
    client: RelayClient,
    fullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onEsc: () -> Unit,
    onTaskManager: () -> Unit,
    onPortrait: () -> Unit,
    onGestureGuide: () -> Unit,
    onLogout: () -> Unit,
    onDismiss: () -> Unit,
) {
    var confirm by remember { mutableStateOf<String?>(null) } // "restart" | "shutdown" | null

    val tools = buildList {
        add(Tool(if (fullscreen) tr("Lumabas sa fullscreen", "Exit fullscreen") else tr("Fullscreen", "Fullscreen"),
            if (fullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, Color(0xFF06B6D4)) { onToggleFullscreen() })
        add(Tool("Esc", Icons.Default.KeyboardReturn, Color(0xFFF59E0B)) { onEsc(); onDismiss() })
        add(Tool(tr("Task manager", "Task manager"), Icons.Default.Monitor, Color(0xFF8B5CF6)) { onTaskManager(); onDismiss() })
        add(Tool(tr("Portrait mode", "Portrait mode"), Icons.Default.ScreenRotation, Color(0xFF14B8A6)) { onPortrait() })
        if (client.powerSupported) {
            add(Tool(tr("I-restart ang PC", "Restart computer"), Icons.Default.RestartAlt, Color(0xFFEF4444)) { confirm = "restart" })
            add(Tool(tr("I-shutdown ang PC", "Shut down PC"), Icons.Default.PowerSettingsNew, Color(0xFFDC2626)) { confirm = "shutdown" })
            add(Tool(tr("I-lock ang PC", "Lock PC"), Icons.Default.Lock, Color(0xFF64748B)) { client.ctlPower("lock"); onDismiss() })
        }
        add(Tool(tr("Gabay sa galaw", "Gesture guide"), Icons.Default.TouchApp, Color(0xFF2563EB)) { onGestureGuide(); onDismiss() })
        if (client.hasLogin) {
            add(Tool(tr("Mag-log out", "Log out"), Icons.Default.Logout, Color(0xFF64748B)) { onDismiss(); onLogout() })
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Mga tool", "Tools")) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                tools.chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        row.forEach { t -> ToolTile(t, Modifier.weight(1f).padding(horizontal = 4.dp)) }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f).padding(horizontal = 4.dp)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Isara", "Close")) } },
    )

    confirm?.let { mode ->
        val restart = mode == "restart"
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (restart) tr("I-restart ang PC?", "Restart the PC?") else tr("I-shutdown ang PC?", "Shut down the PC?")) },
            text = {
                Text(
                    if (restart) tr("Isasara ang lahat ng app at magre-restart ang PC. Mawawala ang koneksyon hanggang bumalik ito.",
                        "All apps will close and the PC will restart. The connection drops until it comes back.")
                    else tr("Isasara ang lahat ng app at papatayin ang PC. Kailangan mong pisikal na buksan ito ulit.",
                        "All apps will close and the PC will turn off. You must physically turn it back on."),
                )
            },
            confirmButton = {
                TextButton(onClick = { client.ctlPower(mode); confirm = null; onDismiss() }) {
                    Text(if (restart) tr("I-restart", "Restart") else tr("I-shutdown", "Shut down"), color = Color(0xFFEF4444))
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(tr("Huwag", "Cancel")) } },
        )
    }
}

@Composable
private fun ToolTile(t: Tool, modifier: Modifier) {
    Surface(
        color = Color(0x22FFFFFF),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.height(90.dp).clickable { t.onClick() },
    ) {
        Column(Modifier.fillMaxSize().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Surface(color = t.color, shape = RoundedCornerShape(10.dp)) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(t.icon, t.label, tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.height(5.dp))
            Text(t.label, fontSize = 11.sp, textAlign = TextAlign.Center, lineHeight = 13.sp, maxLines = 2)
        }
    }
}

/** A short help card explaining every gesture, including touchpad mode. */
@Composable
fun GestureGuideDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Gabay sa galaw", "Gesture guide")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                GuideLine("👆", tr("Tap", "Tap"), tr("kaliwang click", "left click"))
                GuideLine("👆👆", tr("Double tap", "Double tap"), tr("double click", "double click"))
                GuideLine("👇", tr("Pindot-tagal", "Long-press"), tr("kanang click", "right click"))
                GuideLine("✋", tr("Hila (1 daliri)", "Drag (1 finger)"), tr("galaw ng cursor", "move the cursor"))
                GuideLine("✌️", tr("Hila (2 daliri)", "Drag (2 fingers)"), tr("scroll pataas/pababa", "scroll up/down"))
                GuideLine("🤏", tr("Pinch (2 daliri)", "Pinch (2 fingers)"), tr("zoom in/out", "zoom in/out"))
                Spacer(Modifier.height(6.dp))
                Text(tr("🖱️ Touchpad mode (floating button):", "🖱️ Touchpad mode (floating button):"), style = MaterialTheme.typography.labelLarge)
                GuideLine("✋", tr("Hila kahit saan", "Drag anywhere"), tr("gumagalaw ang cursor na parang laptop", "cursor moves like a laptop touchpad"))
                GuideLine("👆", tr("Tap", "Tap"), tr("click sa kinalalagyan ng cursor", "click where the cursor is"))
                GuideLine("✌️", tr("Hila 2 daliri", "Drag 2 fingers"), tr("scroll", "scroll"))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Sige", "Got it")) } },
    )
}

@Composable
private fun GuideLine(emoji: String, action: String, meaning: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(emoji, fontSize = 18.sp, modifier = Modifier.width(44.dp))
        Text(action, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(meaning, modifier = Modifier.weight(1.4f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
