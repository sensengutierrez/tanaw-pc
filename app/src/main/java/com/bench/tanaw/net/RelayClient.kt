package com.bench.tanaw.net

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.bench.tanaw.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

enum class ConnState { Connecting, HostOffline, Authenticating, NeedLogin, WrongPassword, Locked, Streaming, Error }

/** The PC wants the account login: [setup] = none exists yet, create it.
 * A plain class on purpose: the same error twice in a row must still count as a new prompt. */
class LoginPrompt(val setup: Boolean, val error: String)

/** One app (visible window) running on the watched PC. */
data class AppItem(val pid: Int, val title: String, val proc: String)

/** Video quality presets, matching the web viewer. */
enum class Quality(val label: String, val w: Int, val q: Int, val fps: Int, val ar: Int, val ach: Int) {
    Low("Mababa (tipid data)", 960, 45, 4, 16000, 1),
    Mid("Katamtaman", 1280, 60, 8, 24000, 2),
    High("Malinaw", 1920, 75, 12, 48000, 2),
}

/**
 * Viewer side of the TanawPC protocol over one relay WebSocket. Decodes JPEG
 * frames and forwards audio packets to [audio]. Reconnects on its own until
 * [close] is called or the password is rejected.
 */
class RelayClient(
    private val pcId: String,
    private val password: String,
    @Volatile private var token: String?,
    private val onToken: (String?) -> Unit,
    private val audio: AudioPlayer,
    private val onConnected: (name: String, monitors: Int, control: Boolean) -> Unit,
) {
    private val http = OkHttpClient.Builder()
        .pingInterval(25, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private val main = Handler(Looper.getMainLooper())

    var state by mutableStateOf(ConnState.Connecting)
        private set
    /** Non-null while the PC is asking for the login (create or sign in). */
    var login by mutableStateOf<LoginPrompt?>(null)
        private set
    /** True when this PC has an account, so "log out" makes sense. */
    var hasLogin by mutableStateOf(false)
        private set
    /** The PC dropped us because its login changed: reconnect and ask again. */
    @Volatile private var relogin = false
    var frame by mutableStateOf<Bitmap?>(null)
        private set
    var frameW = 0; private set
    var frameH = 0; private set
    var cursorX = -1; private set
    var cursorY = -1; private set
    var note by mutableStateOf<String?>(null)
        private set
    /** True after a live stream dropped, until it is streaming again (UI says "reconnecting"). */
    var dropped by mutableStateOf(false)
        private set
    /** How many reconnect attempts since the stream dropped (shown on the chip). */
    var attempts by mutableStateOf(0)
        private set
    var fps by mutableStateOf(0f)
        private set
    var kbps by mutableStateOf(0)
        private set
    var monitors by mutableStateOf(1)
        private set
    var controlSupported by mutableStateOf(false)
        private set

    // Webcam + PC microphone: the PC reports whether each exists, and the user
    // turns them on explicitly. The PC shows a persistent indicator while on.
    var camAvailable by mutableStateOf(false)
        private set
    var micAvailable by mutableStateOf(false)
        private set
    var camOn by mutableStateOf(false)
        private set
    var micOn by mutableStateOf(false)
        private set
    // The PC can subtract its own sound from the mic (voice-only). Supported
    // whenever the host advertises it; on by default.
    var micFilterSupported by mutableStateOf(false)
        private set
    var micFilterOn by mutableStateOf(true)
        private set
    // PC task manager: the PC can list its open apps and close one.
    var appsSupported by mutableStateOf(false)
        private set

    /** Window on the PC that last received our keys/clicks (its title). */
    var inputFg by mutableStateOf("")
        private set
    /** Why input may not reach it: "locked", "admin", "off", or "" when fine. */
    var inputBlock by mutableStateOf("")
        private set
    /** Whether TanawPC on the PC is running as administrator. */
    var hostAdmin by mutableStateOf(false)
        private set
    // The PC can restart / shut down / lock itself on request.
    var powerSupported by mutableStateOf(false)
        private set
    var apps by mutableStateOf<List<AppItem>>(emptyList())
        private set
    var camFrame by mutableStateOf<Bitmap?>(null)
        private set
    var camW = 0; private set
    var camH = 0; private set

    private val micAudio = AudioPlayer()

    private var quality = Quality.Mid
    private var monitor = 0
    @Volatile private var ws: WebSocket? = null
    @Volatile private var closed = false
    @Volatile private var authed = false
    private var retry = 0
    // Dead-link watchdog: the socket can stay "open" after Wi-Fi/data changes or
    // a relay restart while nothing arrives any more. We ping every BEAT_MS (the
    // relay answers {"t":"pong"} even while hibernating) and, if nothing at all
    // has come in for STALE_MS, drop the socket and reconnect right away.
    @Volatile private var lastRecv = 0L
    @Volatile private var opened = false
    private var everStreamed = false
    private val reconnectTask = Runnable { if (!closed) connect() }
    private val beat = object : Runnable {
        override fun run() {
            if (closed) return
            val sock = ws
            if (sock != null && opened) {
                if (SystemClock.elapsedRealtime() - lastRecv > STALE_MS) {
                    forceReconnect()
                } else {
                    sock.send(PING)
                }
            }
            main.postDelayed(this, BEAT_MS)
        }
    }
    private var netCm: ConnectivityManager? = null
    private var netCb: ConnectivityManager.NetworkCallback? = null
    private var lastNet: Network? = null
    private var frames = 0
    private var bytes = 0L
    private var statWindow = SystemClock.elapsedRealtime()

    fun start(context: Context? = null) {
        connect()
        main.postDelayed(beat, BEAT_MS)
        if (context != null) watchNetwork(context.applicationContext)
    }

    /** Wi-Fi <-> mobile data switch: the old socket is dead, reconnect at once. */
    private fun watchNetwork(ctx: Context) {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.post {
                    val prev = lastNet
                    lastNet = network
                    // The first callback just reports the current network.
                    if (prev != null && prev != network && !closed) forceReconnect()
                }
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onSuccess { netCm = cm; netCb = cb }
    }

    /** Drop the current socket (even if it looks open) and connect again now. */
    fun reconnectNow() = forceReconnect()

    private fun forceReconnect() {
        if (closed) return
        val old = ws
        ws = null
        opened = false
        authed = false
        runCatching { old?.cancel() }
        retry = 0
        main.removeCallbacks(reconnectTask)
        if (everStreamed) { dropped = true; attempts++ }
        connect()
    }

    fun setQuality(q: Quality) { quality = q; sendSettings() }
    fun setMonitor(m: Int) { monitor = m; sendSettings() }
    fun setMuted(m: Boolean) { audio.muted = m; sendSettings() }

    /** Active screen recording, if any. Gets every PC frame and sound packet. */
    @Volatile private var recorder: StreamRecorder? = null
    var recording by mutableStateOf(false)
        private set
    var recordStartMs by mutableStateOf(0L)
        private set

    /** Start recording the PC screen + sound. Returns false if it couldn't start. */
    fun startRecording(context: android.content.Context): Boolean {
        if (recorder != null) return true
        val first = frame ?: return false
        val r = StreamRecorder.start(context, first) ?: return false
        recorder = r; recording = true; recordStartMs = r.startedAtMs
        sendSettings() // make sure the PC sends sound even if muted here
        return true
    }

    /** Stop recording; returns where the video was saved, or null on failure. */
    fun stopRecording(): String? {
        val r = recorder ?: return null
        recorder = null; recording = false
        sendSettings()
        return if (r.stop()) r.savedName else null
    }

    fun enableCam(on: Boolean) {
        camOn = on
        if (!on) camFrame = null
        sendSettings()
    }

    fun enableMic(on: Boolean) {
        micOn = on
        if (!on) micAudio.release()
        sendSettings()
    }

    fun enableMicFilter(on: Boolean) {
        micFilterOn = on
        sendSettings()
    }

    // Remote control (only honoured by the PC while it has control enabled and we
    // are authenticated). Coordinates are a 0..1 fraction of the watched monitor.
    private fun control(obj: JSONObject) {
        if (authed) send(obj.put("t", "input"))
    }

    fun ctlMove(x: Float, y: Float) =
        control(JSONObject().put("a", "move").put("x", x.toDouble()).put("y", y.toDouble()))

    fun ctlClick(x: Float, y: Float, button: String = "left") =
        control(JSONObject().put("a", "click").put("x", x.toDouble()).put("y", y.toDouble()).put("b", button))

    fun ctlDouble(x: Float, y: Float) =
        control(JSONObject().put("a", "double").put("x", x.toDouble()).put("y", y.toDouble()))

    fun ctlScroll(dy: Int, dx: Int = 0) =
        control(JSONObject().put("a", "scroll").put("dy", dy).put("dx", dx))

    fun ctlText(s: String) = control(JSONObject().put("a", "text").put("s", s))

    /** Ask the PC for its current list of open apps. */
    fun requestApps() {
        if (authed) send(JSONObject().put("t", "apps"))
    }

    /** Close an app on the PC by its process id. The PC replies with a fresh list. */
    fun killApp(pid: Int) {
        if (authed && pid > 0) send(JSONObject().put("t", "killapp").put("pid", pid))
    }

    /** Restart / shut down / lock the PC. The user confirms before this is sent. */
    fun ctlPower(mode: String) {
        if (authed) send(JSONObject().put("t", "power").put("mode", mode))
    }

    /** Send a chat message that pops up on the PC being viewed. */
    fun sendChat(msg: String) {
        if (authed && msg.isNotBlank()) send(JSONObject().put("t", "chat").put("msg", msg))
    }

    /**
     * Hold ([down] = true) or let go of a key, for the game pad. Sent as a
     * real scan-code key ("game") so games that ignore virtual keys still see it.
     */
    fun ctlKeyHold(k: String, down: Boolean) =
        control(JSONObject().put("a", "key").put("k", k).put("down", down).put("game", true))

    fun ctlKey(k: String, mods: List<String> = emptyList()) {
        val o = JSONObject().put("a", "key").put("k", k)
        if (mods.isNotEmpty()) o.put("mods", org.json.JSONArray(mods))
        control(o)
    }

    private fun connect() {
        if (closed) return
        main.removeCallbacks(reconnectTask)
        // Never leave an old socket hanging around as a second "viewer".
        ws?.let { old -> ws = null; runCatching { old.cancel() } }
        state = ConnState.Connecting
        opened = false
        val base = BuildConfig.RELAY_URL.replace("https://", "wss://").replace("http://", "ws://").trimEnd('/')
        val req = Request.Builder().url("$base/ws/view/$pcId").build()
        ws = http.newWebSocket(req, Listener())
    }

    private fun send(obj: JSONObject) {
        ws?.send(obj.toString())
    }

    private fun sendAuth(extra: JSONObject.() -> Unit) =
        send(JSONObject().put("t", "auth").put("login", 1).put("pw", password).apply(extra))

    /** Answer the PC's [login] prompt. The password is sent, never stored. */
    fun submitLogin(user: String, pass: String) {
        val p = login ?: return
        state = ConnState.Authenticating
        sendAuth { put("user", user); put("pass", pass); put("new", p.setup) }
    }

    /** Sign this phone out: the PC forgets its token right away. */
    fun logout() {
        if (authed) send(JSONObject().put("t", "logout"))
        setToken(null)
    }

    private fun setToken(t: String?) {
        token = t
        onToken(t)
    }

    private fun sendSettings() {
        if (!authed) return
        send(
            JSONObject()
                .put("t", "set").put("w", quality.w).put("q", quality.q).put("fps", quality.fps)
                .put("mon", monitor).put("audio", !audio.muted || recorder != null).put("ar", quality.ar).put("ach", quality.ach)
                .put("cam", camOn).put("mic", micOn).put("micfilter", micFilterOn)
                .put("camw", 640).put("camq", 50).put("camfps", 10)
        )
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (webSocket !== ws) return
            lastRecv = SystemClock.elapsedRealtime()
            opened = true
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (webSocket !== ws) return // a socket we already replaced
            lastRecv = SystemClock.elapsedRealtime()
            val m = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (m.optString("t")) {
                "hello", "status" -> {
                    retry = 0
                    if (m.optString("host") == "online") {
                        main.post { state = ConnState.Authenticating; note = null }
                        sendAuth { token?.let { put("token", it) } }
                    } else {
                        authed = false
                        main.post { state = ConnState.HostOffline }
                    }
                }
                "login" -> {
                    val setup = m.optString("mode") == "setup"
                    val err = m.optString("error")
                    if (err == "expired") setToken(null)
                    main.post {
                        frame = null; camFrame = null // no old picture behind the login
                        login = LoginPrompt(setup, err)
                        state = ConnState.NeedLogin; note = null
                    }
                }
                "auth_ok" -> {
                    authed = true
                    m.optString("token").takeIf { it.isNotEmpty() }?.let { setToken(it) }
                    val account = m.optBoolean("login", false)
                    val info = m.optJSONObject("info")
                    val name = info?.optString("name") ?: pcId
                    val mons = info?.optInt("monitors", 1) ?: 1
                    val control = info?.optBoolean("control", false) ?: false
                    val hasCam = info?.optBoolean("cam", false) ?: false
                    val hasMic = info?.optBoolean("mic", false) ?: false
                    val hasMicFilter = info?.optBoolean("micfilter", false) ?: false
                    val hasApps = info?.optBoolean("apps", false) ?: false
                    val hasPower = info?.optBoolean("power", false) ?: false
                    main.post {
                        login = null; hasLogin = account
                        monitors = mons; controlSupported = control
                        camAvailable = hasCam; micAvailable = hasMic
                        micFilterSupported = hasMicFilter
                        appsSupported = hasApps; powerSupported = hasPower
                        state = ConnState.Streaming; note = null
                        everStreamed = true; dropped = false; attempts = 0
                        onConnected(name, mons, control)
                    }
                    sendSettings()
                }
                "auth_fail" -> {
                    authed = false
                    if (m.optString("reason") == "login") {
                        relogin = true
                        main.post { frame = null; camFrame = null }
                        return
                    }
                    val locked = m.optString("reason") == "locked"
                    main.post { state = if (locked) ConnState.Locked else ConnState.WrongPassword }
                }
                "inputinfo" -> {
                    val fg = m.optString("fg"); val bl = m.optString("block"); val adm = m.optBoolean("admin")
                    main.post { inputFg = fg; inputBlock = bl; hostAdmin = adm }
                }
                "applist" -> {
                    val arr = m.optJSONArray("apps")
                    val list = ArrayList<AppItem>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            list.add(AppItem(o.optInt("pid"), o.optString("title"), o.optString("proc")))
                        }
                    }
                    main.post { apps = list }
                }
                "note" -> main.post { note = m.optString("msg") }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (webSocket !== ws) return
            lastRecv = SystemClock.elapsedRealtime()
            val buf = bytes.toByteArray()
            if (buf.isEmpty()) return
            when (buf[0].toInt()) {
                1 -> onVideo(buf)
                2 -> { audio.play(buf); recorder?.onAudio(buf) }
                3 -> onCamera(buf)
                4 -> micAudio.play(buf)
            }
        }

        // The relay closed us (restart, replaced, wrong password…). OkHttp does not
        // answer the close by itself, so onClosed would never come and the phone
        // used to sit "connected" to nothing. Answer it and reconnect now.
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            runCatching { webSocket.close(1000, null) }
            if (webSocket === ws) handleDown(code)
        }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (webSocket === ws) handleDown(code)
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (webSocket === ws) handleDown(-1)
        }
    }

    private fun onVideo(buf: ByteArray) {
        fun u16(i: Int) = ((buf[i].toInt() and 0xff) shl 8) or (buf[i + 1].toInt() and 0xff)
        val w = u16(1); val h = u16(3)
        val cx = u16(5).toShort().toInt(); val cy = u16(7).toShort().toInt()
        val bmp = runCatching { BitmapFactory.decodeByteArray(buf, 9, buf.size - 9) }.getOrNull() ?: run {
            send(JSONObject().put("t", "ack")); return
        }
        recorder?.onFrame(bmp)
        frames++; bytes += buf.size
        val now = SystemClock.elapsedRealtime()
        val dt = now - statWindow
        val f = if (dt > 1000) (frames * 1000f / dt) else fps
        val kb = if (dt > 1000) (bytes * 1000 / dt / 1024).toInt() else kbps
        if (dt > 1000) { frames = 0; bytes = 0; statWindow = now }
        main.post {
            frameW = w; frameH = h; cursorX = cx; cursorY = cy
            frame = bmp; fps = f; kbps = kb
        }
        // Flow control: tell the host we are ready for the next frame.
        send(JSONObject().put("t", "ack"))
    }

    // Webcam frame: [3][u16 w][u16 h] + JPEG. No flow-control ack (it is a light,
    // secondary stream alongside the screen).
    private fun onCamera(buf: ByteArray) {
        if (buf.size <= 5) return
        fun u16(i: Int) = ((buf[i].toInt() and 0xff) shl 8) or (buf[i + 1].toInt() and 0xff)
        val w = u16(1); val h = u16(3)
        val bmp = runCatching { BitmapFactory.decodeByteArray(buf, 5, buf.size - 5) }.getOrNull() ?: return
        main.post { camW = w; camH = h; camFrame = bmp }
    }

    private fun handleDown(code: Int) {
        authed = false
        opened = false
        ws = null // later events from this socket are ignored
        if (closed) return
        if (code == 4001 && !relogin) { main.post { state = ConnState.WrongPassword }; return }
        if (code == 4002) { main.post { state = ConnState.Locked }; return }
        relogin = false
        val wait = minOf(5000L, 500L shl minOf(retry++, 4))
        main.post {
            if (state == ConnState.Streaming) state = ConnState.Connecting
            if (everStreamed) { dropped = true; attempts++ }
        }
        main.removeCallbacks(reconnectTask)
        main.postDelayed(reconnectTask, wait)
    }

    /** Called when the app returns to the foreground: reconnect fast if needed. */
    fun resume() {
        if (closed) return
        // Back from the background: if nothing arrived for a while the socket is
        // probably dead even though it looks open, so start fresh.
        val stale = opened && SystemClock.elapsedRealtime() - lastRecv > STALE_MS
        if (authed && !stale) return
        if (stale || ws == null) forceReconnect()
    }

    fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        netCb?.let { cb -> runCatching { netCm?.unregisterNetworkCallback(cb) } }
        netCb = null
        // Leaving while recording: finish the video in the background so it's kept.
        recorder?.let { r -> recorder = null; recording = false; Thread { r.stop() }.start() }
        runCatching { ws?.close(1000, "bye") }
        ws = null
        audio.release()
        micAudio.release()
    }

    private companion object {
        const val BEAT_MS = 5_000L
        const val STALE_MS = 15_000L
        val PING = JSONObject().put("t", "ping").toString()
    }
}
