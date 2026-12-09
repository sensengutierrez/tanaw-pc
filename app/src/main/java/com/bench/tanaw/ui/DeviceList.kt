package com.bench.tanaw.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Panel),
                actions = {
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Default.Settings, tr("Mga setting", "Settings"))
                    }
                },
            )
        },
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

@Composable
private fun SettingsDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Mga setting", "Settings")) },
        text = {
            Column {
                Text(tr("Wika", "Language"), style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                LangOption("Tagalog", L.current == Lang.TL) { L.set(Lang.TL) }
                LangOption("English", L.current == Lang.EN) { L.set(Lang.EN) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Sara", "Close")) } },
    )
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
