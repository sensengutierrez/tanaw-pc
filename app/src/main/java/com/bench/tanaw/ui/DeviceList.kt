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
            else scanError = "Hindi TanawPC QR ang na-scan."
        }
    }
    fun scan() = scanner.launch(
        ScanOptions().setOrientationLocked(false).setBeepEnabled(false)
            .setPrompt("I-scan ang QR code sa tray ng PC")
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
    )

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
            )
        },
        floatingActionButton = {
            if (devices.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = { scan() },
                    icon = { Icon(Icons.Default.QrCodeScanner, null) },
                    text = { Text("I-scan ang QR") },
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
                            Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text("Magdagdag nang manu-mano")
                        }
                    }
                }
            }
        }
    }

    if (showAdd) AddDeviceDialog(onDismiss = { showAdd = false }, onAdd = { onAdd(it); showAdd = false })
    editing?.let { d ->
        RenameDialog(d, onDismiss = { editing = null }, onRename = { name -> onRename(d.id, name); editing = null })
    }
    scanError?.let { msg ->
        AlertDialog(
            onDismissRequest = { scanError = null },
            confirmButton = { TextButton(onClick = { scanError = null }) { Text("Ok") } },
            text = { Text(msg) },
        )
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
            Text("May bagong bersyon (${rel.tag})", modifier = Modifier.weight(1f))
            TextButton(onClick = { onUpdate(rel) }) { Text("I-update", color = androidx.compose.ui.graphics.Color.White) }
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
        Text("Wala ka pang PC", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            "I-scan ang QR code sa tray ng TanawPC sa PC mo, o ilagay nang manu-mano ang PC ID at password.",
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onScan, colors = ButtonDefaults.buttonColors(containerColor = Blue)) {
            Icon(Icons.Default.QrCodeScanner, null); Spacer(Modifier.width(8.dp)); Text("I-scan ang QR")
        }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onManual) { Text("Magdagdag nang manu-mano") }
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
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Mga option") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Palitan ang pangalan") }, onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text("Tanggalin") }, onClick = { menu = false; onDelete() })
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
        title = { Text("Magdagdag ng PC") },
        text = {
            Column {
                OutlinedTextField(
                    value = idDigits, onValueChange = { id = it }, label = { Text("PC ID (9 numero)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = pw, onValueChange = { pw = it }, label = { Text("Password") }, singleLine = true)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Pangalan (opsyonal)") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(
                enabled = idDigits.length == 9 && pw.isNotEmpty(),
                onClick = { onAdd(Device(idDigits, pw, name.ifBlank { "PC $idDigits" })) },
            ) { Text("Idagdag") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Kanselahin") } },
    )
}

@Composable
private fun RenameDialog(device: Device, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var name by remember { mutableStateOf(device.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Palitan ang pangalan") },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onRename(name) }) { Text("I-save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Kanselahin") } },
    )
}
