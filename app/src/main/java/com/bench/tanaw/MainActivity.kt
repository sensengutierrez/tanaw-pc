package com.bench.tanaw

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.bench.tanaw.data.Device
import com.bench.tanaw.data.DeviceStore
import com.bench.tanaw.data.parseConnect
import android.content.pm.ActivityInfo
import androidx.compose.runtime.LaunchedEffect
import com.bench.tanaw.ui.Chime
import com.bench.tanaw.ui.DeviceListScreen
import com.bench.tanaw.ui.L
import com.bench.tanaw.ui.Settings
import com.bench.tanaw.ui.SplashOverlay
import com.bench.tanaw.ui.TanawTheme
import com.bench.tanaw.ui.ViewerScreen
import kotlinx.coroutines.delay
import com.bench.tanaw.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private lateinit var store: DeviceStore
    private var onResumeHook: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        store = DeviceStore(this)
        L.init(this)
        Settings.init(this)
        requestNotificationPermission()

        setContent {
            TanawTheme {
                // Auto-rotate: when on, rotate by sensor even if the phone's own
                // auto-rotate is off; when off, follow the phone.
                LaunchedEffect(Settings.autoRotate) {
                    requestedOrientation = if (Settings.autoRotate)
                        ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                    else ActivityInfo.SCREEN_ORIENTATION_USER
                }
                var devices by remember { mutableStateOf(store.all()) }
                var active by remember { mutableStateOf<Device?>(null) }
                var update by remember { mutableStateOf<Updater.Release?>(null) }

                // The viewer can lock the orientation (its Rotate button); restore the
                // normal auto-rotate behaviour whenever we are back on the device list,
                // so the Settings button and the rest stay reachable.
                LaunchedEffect(active == null, Settings.autoRotate) {
                    if (active == null) {
                        requestedOrientation = if (Settings.autoRotate)
                            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                        else ActivityInfo.SCREEN_ORIENTATION_USER
                    }
                }

                // Brief open animation + optional chime, once per launch.
                var showSplash by remember { mutableStateOf(true) }
                LaunchedEffect(Unit) {
                    if (Settings.sound) Chime.play()
                    delay(1800)
                    showSplash = false
                }

                // A connect link from an intent (shared QR / tanaw:// link).
                remember {
                    intentConnect()?.let { (id, pw) ->
                        devices = store.upsert(Device(id, pw, "PC $id"))
                    }
                    checkUpdate { update = it }
                    true
                }

                val current = active
                if (current == null) {
                    DeviceListScreen(
                        devices = devices,
                        update = update,
                        onConnect = { active = it },
                        onAdd = { devices = store.upsert(it) },
                        onRename = { id, name -> devices = store.rename(id, name) },
                        onRemove = { devices = store.remove(it) },
                        onUpdate = { rel -> runUpdate(rel) },
                    )
                } else {
                    // Keep the screen awake and on while viewing.
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    ViewerScreen(
                        device = current,
                        registerResume = { hook -> onResumeHook = hook },
                        onExit = {
                            onResumeHook = null
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            // refresh name if the host reported one
                            devices = store.all()
                            active = null
                        },
                        onLearnName = { name -> if (name.isNotBlank()) store.rename(current.id, name) },
                    )
                }
                if (showSplash) SplashOverlay()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        onResumeHook?.invoke()
    }

    // Android 13+ needs runtime permission to show the ongoing "connected"
    // notification. The connection still works without it; only the banner is hidden.
    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1001)
        }
    }

    private fun intentConnect(): Pair<String, String>? {
        val data = intent?.dataString
        val text = intent?.getStringExtra(android.content.Intent.EXTRA_TEXT)
        return (data ?: text)?.let { parseConnect(it) }
    }

    private fun checkUpdate(onFound: (Updater.Release) -> Unit) {
        lifecycleScope.launch {
            val rel = withContext(Dispatchers.IO) { runCatching { Updater(this@MainActivity).check() }.getOrNull() }
            if (rel != null) onFound(rel)
        }
    }

    private fun runUpdate(rel: Updater.Release) {
        val updater = Updater(this)
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                updater.download(rel) { file ->
                    runOnUiThread { updater.install(file) }
                }
            }
        }
    }
}
