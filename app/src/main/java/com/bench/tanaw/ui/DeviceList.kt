package com.bench.tanaw.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.bench.tanaw.data.Device
import com.bench.tanaw.data.parseConnect
import com.bench.tanaw.update.Updater
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceListScreen(
    devices: List<Device>,
    update: Updater.Release?,
    onConnect: (Device) -> Unit,
    onAdd: (Device) -> Unit,
    onRename: (String, String) -> Unit,
    onRemove: (String) -> Unit,
    onUpdate: (Updater.Release) -> Unit,
) {
    var showAdd by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Device?>(null) }
    var scanError by remember { mutableStateOf<String?>(null) }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (contents != null) {
            val parsed = parseConnect(contents)
            if (parsed != null) onAdd(Device(parsed.first, parsed.second, "PC ${parsed.first}"))
            else scanError = tr("Hindi TanawPC QR ang na-scan.", "That is not a TanawPC QR code.")
        }
    }
    fun scan() = scanner.launch(
        ScanOptions().setOrientationLocked(false).setBeepEnabled(false)
            .setCaptureActivity(ScanActivity::class.java)
            .setPrompt(tr("I-scan ang QR code sa tray ng PC", "Scan the QR code in the PC's tray"))
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
    )
    var showSettings by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Logo(size = 26.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("TanawPC")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Panel, scrolledContainerColor = Panel),
                actions = {
                    // Always-visible QR scan, so adding another PC never depends on the FAB.
                    IconButton(onClick = { scan() }) {
                        Icon(Icons.Default.QrCodeScanner, tr("I-scan ang QR", "Scan QR"))
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Default.Settings, tr("Mga setting", "Settings"))
                    }
                },
            )
        },
        containerColor = Color.Transparent,
        floatingActionButton = {
            if (devices.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = { scan() },
                    icon = { Icon(Icons.Default.QrCodeScanner, null) },
                    text = { Text(tr("I-scan ang QR", "Scan QR")) },
                    containerColor = Blue,
                )
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (update != null) UpdateBanner(update, onUpdate)

            if (devices.isEmpty()) {
                EmptyState(onScan = { scan() }, onManual = { showAdd = true })
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
                    items(devices, key = { it.id }) { d ->
                        DeviceCard(d, onConnect = { onConnect(d) }, onEdit = { editing = d }, onDelete = { onRemove(d.id) })
                        Spacer(Modifier.height(10.dp))
                    }
                    item {
                        TextButton(onClick = { showAdd = true }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text(tr("Magdagdag nang manu-mano", "Add manually"))
                        }
                    }
                }
            }
        }
    }

    if (showSettings) SettingsDialog(onDismiss = { showSettings = false })
    if (showAdd) AddDeviceDialog(onDismiss = { showAdd = false }, onAdd = { onAdd(it); showAdd = false })
    editing?.let { d ->
        RenameDialog(d, onDismiss = { editing = null }, onRename = { name -> onRename(d.id, name); editing = null })
    }
    scanError?.let { msg ->
        AlertDialog(
            onDismissRequest = { scanError = null },
            confirmButton = { TextButton(onClick = { scanError = null }) { Text(tr("Ok", "OK")) } },
            text = { Text(msg) },
        )
    }
}

// Our own apps, shown at the bottom of Settings with a clickable download link.
private data class OurApp(val name: String, val desc: Pair<String, String>, val url: String)

private val ourApps = listOf(
    OurApp("TanawPC", "Remote screen + kontrol" to "Remote screen + control",
        "https://github.com/sensengutierrez/tanaw-pc/releases/latest"),
    OurApp("BlueTimpla", "Bluetooth + equalizer" to "Bluetooth + equalizer",
        "https://github.com/sensengutierrez/generic-bluetooth-device-/releases/latest"),
)

// Branding shown on the apps. TODO: replace with Bench's chosen signature.
private const val signature = "TanawPC · Gawa ni Bench"

@Composable
private fun SettingsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val pickWallpaper = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Settings.applyWallpaper(uri.toString())
        }
    }
    var suggestion by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Mga setting", "Settings")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SectionLabel(tr("Wika", "Language"))
                LangOption("Tagalog", L.current == Lang.TL) { L.set(Lang.TL) }
                LangOption("English", L.current == Lang.EN) { L.set(Lang.EN) }

                SectionLabel(tr("Hitsura", "Appearance"))
                LangOption(tr("Madilim (dark)", "Dark"), Settings.theme == ThemeMode.DARK) { Settings.applyTheme(ThemeMode.DARK) }
                LangOption(tr("Maliwanag (light)", "Light"), Settings.theme == ThemeMode.LIGHT) { Settings.applyTheme(ThemeMode.LIGHT) }
                LangOption(tr("Sunod sa phone", "Follow phone"), Settings.theme == ThemeMode.SYSTEM) { Settings.applyTheme(ThemeMode.SYSTEM) }

                SwitchRow(tr("Auto-rotate", "Auto-rotate"), Settings.autoRotate) { Settings.applyAutoRotate(it) }
                SwitchRow(tr("Tunog pag-bukas", "Open sound"), Settings.sound) { Settings.applySound(it) }

                SectionLabel(tr("Transparency", "Transparency"))
                Slider(
                    value = Settings.panelAlpha, onValueChange = { Settings.applyPanelAlpha(it) },
                    valueRange = 0.3f..1f,
                )
                Row {
                    TextButton(onClick = { pickWallpaper.launch(arrayOf("image/*")) }) {
                        Icon(Icons.Default.Image, null); Spacer(Modifier.width(6.dp))
                        Text(tr("Palitan ang wallpaper", "Change wallpaper"))
                    }
                    if (Settings.wallpaperUri != null) {
                        TextButton(onClick = { Settings.applyWallpaper(null) }) { Text(tr("Alisin", "Remove")) }
                    }
                }

                SectionLabel(tr("I-rate mo kami", "Rate us"))
                RateRow(Settings.rating) { Settings.applyRating(it) }

                SectionLabel(tr("Suhestiyon", "Suggestion"))
                OutlinedTextField(
                    value = suggestion, onValueChange = { suggestion = it },
                    placeholder = { Text(tr("Isulat ang suhestiyon mo…", "Write your suggestion…")) },
                    modifier = Modifier.fillMaxWidth(), minLines = 2,
                )
                TextButton(
                    enabled = suggestion.isNotBlank(),
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "TanawPC suggestion")
                            putExtra(Intent.EXTRA_TEXT, suggestion)
                        }
                        runCatching { context.startActivity(Intent.createChooser(send, tr("Ipadala", "Send"))) }
                        suggestion = ""
                    },
                ) { Icon(Icons.Default.Send, null); Spacer(Modifier.width(6.dp)); Text(tr("Ipadala", "Send")) }

                SectionLabel(tr("Mga app namin", "Our apps"))
                ourApps.forEach { app ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable {
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, app.url.toUri())) }
                            }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (app.name == "TanawPC") Logo(size = 30.dp) else Icon(Icons.Default.Bluetooth, null, tint = Blue, modifier = Modifier.size(30.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(app.name, style = MaterialTheme.typography.titleSmall)
                            Text(tr(app.desc.first, app.desc.second), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.Default.Download, tr("I-download", "Download"), tint = Blue)
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(signature, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                Text(
                    tr("Bersyon ", "Version ") + com.bench.tanaw.BuildConfig.VERSION_NAME,
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Sara", "Close")) } },
    )
}

@Composable
private fun SectionLabel(text: String) {
    Spacer(Modifier.height(14.dp))
    Text(text, style = MaterialTheme.typography.labelLarge, color = Blue)
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun RateRow(rating: Int, onRate: (Int) -> Unit) {
    Row {
        (1..5).forEach { i ->
            IconButton(onClick = { onRate(i) }) {
                Icon(
                    if (i <= rating) Icons.Default.Star else Icons.Default.StarBorder,
                    "$i", tint = if (i <= rating) Color(0xFFF5B301) else LocalContentColor.current,
                )
            }
        }
    }
}

@Composable
private fun LangOption(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onSelect() }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

@Composable
private fun UpdateBanner(rel: Updater.Release, onUpdate: (Updater.Release) -> Unit) {
    Surface(color = Blue, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Download, null)
            Spacer(Modifier.width(10.dp))
            Text(tr("May bagong bersyon", "New version available") + " (${rel.tag})", modifier = Modifier.weight(1f))
            TextButton(onClick = { onUpdate(rel) }) { Text(tr("I-update", "Update"), color = androidx.compose.ui.graphics.Color.White) }
        }
    }
}

@Composable
private fun EmptyState(onScan: () -> Unit, onManual: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Logo(size = 72.dp)
        Spacer(Modifier.height(20.dp))
        Text(tr("Wala ka pang PC", "No PC yet"), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            tr("I-scan ang QR code sa tray ng TanawPC sa PC mo, o ilagay nang manu-mano ang PC ID at password.", "Scan the QR code in the TanawPC tray on your PC, or enter the PC ID and password manually."),
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onScan, colors = ButtonDefaults.buttonColors(containerColor = Blue)) {
            Icon(Icons.Default.QrCodeScanner, null); Spacer(Modifier.width(8.dp)); Text(tr("I-scan ang QR", "Scan QR"))
        }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onManual) { Text(tr("Magdagdag nang manu-mano", "Add manually")) }
    }
}

@Composable
private fun DeviceCard(device: Device, onConnect: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth().clickable { onConnect() },
        colors = CardDefaults.cardColors(containerColor = Panel),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Computer, null, tint = Blue)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(device.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(device.prettyId(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, tr("Mga option", "Options")) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(tr("Palitan ang pangalan", "Rename")) }, onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text(tr("Tanggalin", "Remove")) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

@Composable
private fun AddDeviceDialog(onDismiss: () -> Unit, onAdd: (Device) -> Unit) {
    var id by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    val idDigits = id.filter { it.isDigit() }.take(9)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Magdagdag ng PC", "Add a PC")) },
        text = {
            Column {
                OutlinedTextField(
                    value = idDigits, onValueChange = { id = it }, label = { Text(tr("PC ID (9 numero)", "PC ID (9 digits)")) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = pw, onValueChange = { pw = it }, label = { Text(tr("Password", "Password")) }, singleLine = true)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(tr("Pangalan (opsyonal)", "Name (optional)")) }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(
                enabled = idDigits.length == 9 && pw.isNotEmpty(),
                onClick = { onAdd(Device(idDigits, pw, name.ifBlank { "PC $idDigits" })) },
            ) { Text(tr("Idagdag", "Add")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Kanselahin", "Cancel")) } },
    )
}

@Composable
private fun RenameDialog(device: Device, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var name by remember { mutableStateOf(device.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Palitan ang pangalan", "Rename")) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onRename(name) }) { Text(tr("I-save", "Save")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Kanselahin", "Cancel")) } },
    )
}
