package main

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/coder/websocket"
)

var errIDTaken = errors.New("ginagamit na ng ibang PC ang ID na ito")

// Status is shown in the tray (and drives the on-screen capture badge).
type Status struct {
	Connected bool
	Viewers   int
	Err       string
	CamOn     bool // webcam is being streamed right now
	MicOn     bool // PC microphone is being streamed right now
}

// Host keeps one connection to the relay open and streams the screen while
// at least one viewer has given the right password.
type Host struct {
	cfgMu    sync.Mutex
	cfg      *Config
	fake     bool
	onStatus func(Status)

	mu       sync.Mutex
	viewers  map[string]bool // viewer id -> authenticated
	settings StreamSettings
	audio    AudioSettings
	mic      AudioSettings // PC microphone (off until a viewer turns it on)
	micClean bool          // subtract the PC's own sound from the mic (voice-only)
	micFilt  *micFilter    // shared reference-based mic suppressor for this session
	cam      CamSettings   // webcam (off until a viewer turns it on)
	cur      Status        // authoritative status, so partial updates don't drop fields
	inflight int           // frames sent but not yet shown by a viewer
	fails    []time.Time
	conn     *websocket.Conn // current relay connection
	// Sign-in state: wrong logins, and the token hash each viewer signed in with.
	loginFails []time.Time
	viewerTok  map[string]string
	wake       chan struct{}
	// lastFrameForce asks the stream loop to send a frame even if the screen did not change.
	lastFrameForce bool
}

// emit updates the shared status with f and notifies the listener (tray + badge).
func (h *Host) emit(f func(*Status)) {
	h.mu.Lock()
	f(&h.cur)
	s := h.cur
	h.mu.Unlock()
	h.status(s)
}

func NewHost(cfg *Config, fake bool, onStatus func(Status)) *Host {
	return &Host{cfg: cfg, fake: fake, onStatus: onStatus, wake: make(chan struct{}, 1)}
}

func (h *Host) config() Config {
	h.cfgMu.Lock()
	defer h.cfgMu.Unlock()
	return *h.cfg
}

// SetPassword changes the password; viewers already watching stay connected.
func (h *Host) SetPassword(pw string) error {
	h.cfgMu.Lock()
	defer h.cfgMu.Unlock()
	h.cfg.Password = pw
	return saveConfig(h.cfg)
}

// SetControl turns remote mouse/keyboard control on or off and saves it.
func (h *Host) SetControl(on bool) error {
	h.cfgMu.Lock()
	defer h.cfgMu.Unlock()
	h.cfg.Control = &on
	return saveConfig(h.cfg)
}

func (h *Host) controlEnabled() bool {
	h.cfgMu.Lock()
	defer h.cfgMu.Unlock()
	return h.cfg.ControlEnabled()
}

// SetLang changes the tray language ("tl" or "en") and saves it.
func (h *Host) SetLang(lang string) error {
	h.cfgMu.Lock()
	defer h.cfgMu.Unlock()
	h.cfg.Lang = lang
	return saveConfig(h.cfg)
}

// SetHotkey saves the open-window hotkey digit sequence (Ctrl + these digits).
func (h *Host) SetHotkey(seq string) error {
	h.cfgMu.Lock()
	defer h.cfgMu.Unlock()
	h.cfg.Hotkey = sanitizeHotkey(seq)
	return saveConfig(h.cfg)
}

func (h *Host) lang() string {
	h.cfgMu.Lock()
	defer h.cfgMu.Unlock()
	return h.cfg.LangOrDefault()
}

func (h *Host) status(s Status) {
	if h.onStatus != nil {
		h.onStatus(s)
	}
}

// Run connects forever, reconnecting with backoff, until ctx is done.
func (h *Host) Run(ctx context.Context) {
	backoff := 500 * time.Millisecond
	for ctx.Err() == nil {
		started := time.Now()
		err := h.session(ctx)
		if ctx.Err() != nil {
			return
		}
		if errors.Is(err, errIDTaken) {
			// Another PC already owns this random ID (very rare): pick a new one.
			h.cfgMu.Lock()
			h.cfg.ID = randDigits(9)
			_ = saveConfig(h.cfg)
			h.cfgMu.Unlock()
			c := h.config()
			logf("ID was taken, new ID %s", c.PrettyID())
			h.emit(func(s *Status) { s.Err = "bagong PC ID: " + c.PrettyID() })
		}
		msg := "disconnected"
		if err != nil {
			msg = err.Error()
		}
		logf("relay: %s", msg)
		h.emit(func(s *Status) { *s = Status{Connected: false, Err: msg} })
		// Any connection that lasted a little while was healthy: retry quickly so
		// the PC re-registers fast after a Wi-Fi blip or sleep and viewers don't
		// sit on "PC offline". The backoff is capped low for the same reason.
		if time.Since(started) > 20*time.Second {
			backoff = 500 * time.Millisecond
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(backoff):
		}
		if backoff < 5*time.Second {
			backoff *= 2
		} else {
			backoff = 5 * time.Second
		}
	}
}

func (h *Host) session(ctx context.Context) error {
	cfg := h.config()
	base := cfg.RelayURL()
	if base == "" {
		return errors.New("walang relay URL sa config")
	}
	u := strings.Replace(base, "https://", "wss://", 1)
	u = strings.Replace(u, "http://", "ws://", 1)
	u = fmt.Sprintf("%s/ws/host/%s?key=%s", u, cfg.ID, url.QueryEscape(cfg.HostKey))

	dctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	conn, resp, err := websocket.Dial(dctx, u, nil)
	cancel()
	if err != nil {
		if resp != nil && resp.StatusCode == 403 {
			return errIDTaken
		}
		return err
	}
	defer conn.CloseNow()
	defer releaseHeldKeys() // link dropped: let go of any held game keys
	conn.SetReadLimit(64 << 10)
	logf("relay: connected to %s as %s", base, cfg.ID)

	h.mu.Lock()
	h.viewers = map[string]bool{}
	h.viewerTok = map[string]string{}
	h.conn = conn
	h.settings = defaultSettings()
	h.audio = defaultAudio()
	h.mic = defaultMic()
	h.micClean = true // voice-only mic on by default; the viewer can turn it off
	h.micFilt = newMicFilter()
	h.cam = defaultCam()
	h.inflight = 0
	h.mu.Unlock()
	h.emit(func(s *Status) { *s = Status{Connected: true} })

	sctx, stop := context.WithCancel(ctx)
	defer stop()
	var lastRecv atomic.Int64
	lastRecv.Store(time.Now().UnixNano())
	go h.keepalive(sctx, conn, &lastRecv)
	go h.streamLoop(sctx, conn)
	go h.audioLoop(sctx, conn)
	go h.micLoop(sctx, conn)
	go h.camLoop(sctx, conn)

	for {
		typ, data, err := conn.Read(sctx)
		if err != nil {
			return err
		}
		lastRecv.Store(time.Now().UnixNano())
		if typ != websocket.MessageText {
			continue
		}
		var m map[string]any
		if json.Unmarshal(data, &m) != nil {
			continue
		}
		h.handle(sctx, conn, m)
	}
}

// keepalive pings the relay and drops the connection when it is dead, so we
// reconnect fast after Wi-Fi changes or after the PC wakes from sleep.
func (h *Host) keepalive(ctx context.Context, conn *websocket.Conn, lastRecv *atomic.Int64) {
	t := time.NewTicker(5 * time.Second)
	defer t.Stop()
	lastTick := time.Now().Round(0) // wall clock: jumps forward across sleep
	lastPing := time.Time{}
	for {
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
		now := time.Now().Round(0)
		if now.Sub(lastTick) > 30*time.Second {
			logf("relay: PC woke from sleep, reconnecting")
			conn.CloseNow()
			return
		}
		lastTick = now
		// The relay answers every ping (even while idle), so 25s of silence
		// means the link is dead: reconnect instead of looking "online".
		if time.Since(time.Unix(0, lastRecv.Load())) > 25*time.Second {
			logf("relay: no answer for 25s, reconnecting")
			conn.CloseNow()
			return
		}
		if time.Since(lastPing) >= 10*time.Second {
			lastPing = time.Now()
			_ = writeJSON(ctx, conn, map[string]any{"t": "ping"})
		}
	}
}

var lastInputInfo atomic.Int64

// reportInputTarget tells the phone, at most ~once a second and only for key or
// click events (not every cursor move), which window is receiving its input and
// whether something is stopping it (PC locked, admin app, control turned off).
// That way "nothing happens in the game" shows a reason instead of silence.
func (h *Host) reportInputTarget(ctx context.Context, conn *websocket.Conn, v string, m map[string]any, forced string) {
	if a, _ := m["a"].(string); a == "move" || a == "scroll" {
		return
	}
	now := time.Now().UnixNano()
	if now-lastInputInfo.Load() < int64(900*time.Millisecond) {
		return
	}
	lastInputInfo.Store(now)
	fg, block := inputTarget()
	if forced != "" {
		block = forced
	}
	_ = writeJSON(ctx, conn, map[string]any{"t": "inputinfo", "v": v, "fg": fg, "block": block, "admin": isElevated()})
}

func writeJSON(ctx context.Context, conn *websocket.Conn, v any) error {
	b, _ := json.Marshal(v)
	wctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	return conn.Write(wctx, websocket.MessageText, b)
}

func num(m map[string]any, k string, def int) int {
	if f, ok := m[k].(float64); ok {
		return int(f)
	}
	return def
}

func (h *Host) handle(ctx context.Context, conn *websocket.Conn, m map[string]any) {
	t, _ := m["t"].(string)
	v, _ := m["v"].(string)
	switch t {
	case "join":
		h.mu.Lock()
		h.viewers[v] = false
		h.mu.Unlock()
		logf("viewer %s joined", v)
	case "leave":
		h.mu.Lock()
		delete(h.viewers, v)
		delete(h.viewerTok, v)
		h.inflight = 0
		n := h.authedLocked()
		h.mu.Unlock()
		logf("viewer %s left", v)
		releaseHeldKeys() // never leave a game key stuck down
		h.emit(func(s *Status) { s.Connected = true; s.Viewers = n })
	case "auth":
		h.auth(ctx, conn, v, m)
	case "logout":
		h.logout(ctx, conn, v)
	case "set":
		h.mu.Lock()
		if h.viewers[v] {
			s := h.settings
			s.MaxWidth = num(m, "w", s.MaxWidth)
			s.Quality = num(m, "q", s.Quality)
			s.FPS = num(m, "fps", s.FPS)
			s.Monitor = num(m, "mon", s.Monitor)
			s.clamp()
			h.settings = s
			a := h.audio
			if on, ok := m["audio"].(bool); ok {
				a.On = on
			}
			a.Rate = clampInt(num(m, "ar", a.Rate), 8000, 48000)
			a.Channels = clampInt(num(m, "ach", a.Channels), 1, 2)
			h.audio = a
			// PC microphone: off unless the viewer explicitly turns it on.
			mic := h.mic
			if on, ok := m["mic"].(bool); ok {
				mic.On = on
			}
			mic.Rate = clampInt(num(m, "micrate", mic.Rate), 8000, 48000)
			h.mic = mic
			if on, ok := m["micfilter"].(bool); ok {
				h.micClean = on
			}
			// Webcam: off unless the viewer explicitly turns it on.
			cam := h.cam
			if on, ok := m["cam"].(bool); ok {
				cam.On = on
			}
			cam.MaxWidth = num(m, "camw", cam.MaxWidth)
			cam.Quality = num(m, "camq", cam.Quality)
			cam.FPS = num(m, "camfps", cam.FPS)
			cam.clamp()
			h.cam = cam
		}
		h.mu.Unlock()
		h.poke()
	case "ack":
		h.mu.Lock()
		if h.inflight > 0 {
			h.inflight--
		}
		h.mu.Unlock()
		h.poke()
	case "input":
		// Remote mouse/keyboard control, only for an authed viewer and only
		// while the owner has left control enabled.
		if h.fake {
			return
		}
		h.mu.Lock()
		authed := h.viewers[v]
		mon := h.settings.Monitor
		h.mu.Unlock()
		if !authed {
			return
		}
		if !h.controlEnabled() {
			h.reportInputTarget(ctx, conn, v, m, "off")
			return
		}
		applyInput(m, controlBounds(mon))
		h.reportInputTarget(ctx, conn, v, m, "")
	case "chat":
		// A message typed on the phone, shown as a visible popup on this PC.
		h.mu.Lock()
		authed := h.viewers[v]
		h.mu.Unlock()
		if authed {
			if msg, ok := m["msg"].(string); ok {
				showChatMessage(msg)
			}
		}
	case "apps":
		// The phone asks for the list of apps (visible windows) on this PC.
		h.mu.Lock()
		authed := h.viewers[v]
		h.mu.Unlock()
		if authed {
			_ = writeJSON(ctx, conn, map[string]any{"t": "applist", "v": v, "apps": listApps()})
		}
	case "killapp":
		// Close one app by PID. Treated as a control action, so it needs the
		// same "remote control allowed" switch the owner can turn off.
		if !h.controlEnabled() {
			return
		}
		h.mu.Lock()
		authed := h.viewers[v]
		h.mu.Unlock()
		if authed {
			if pid := num(m, "pid", 0); pid > 0 {
				_ = killApp(uint32(pid))
			}
			// Send the refreshed list so the phone drops the closed app.
			_ = writeJSON(ctx, conn, map[string]any{"t": "applist", "v": v, "apps": listApps()})
		}
	case "power":
		// Restart / shut down / lock the PC. A control action (needs the owner's
		// "remote control allowed" switch) and gated on an authed viewer. The phone
		// asks the user to confirm before sending this.
		if h.fake || !h.controlEnabled() {
			return
		}
		h.mu.Lock()
		authed := h.viewers[v]
		h.mu.Unlock()
		if authed {
			if mode, ok := m["mode"].(string); ok {
				powerAction(mode)
			}
		}
	}
}

func (h *Host) poke() {
	select {
	case h.wake <- struct{}{}:
	default:
	}
}

func (h *Host) authedLocked() int {
	n := 0
	for _, ok := range h.viewers {
		if ok {
			n++
		}
	}
	return n
}

// auth checks a viewer's pairing password, with a lockout after 5 wrong tries in
// 5 minutes, then the owner's login (login.go).
func (h *Host) auth(ctx context.Context, conn *websocket.Conn, v string, m map[string]any) {
	pw, _ := m["pw"].(string)
	cfg := h.config()
	now := time.Now()
	h.mu.Lock()
	recent := h.fails[:0]
	for _, f := range h.fails {
		if now.Sub(f) < 5*time.Minute {
			recent = append(recent, f)
		}
	}
	h.fails = recent
	locked := len(h.fails) >= 5
	h.mu.Unlock()

	if locked {
		logf("viewer %s: auth refused (locked out)", v)
		_ = writeJSON(ctx, conn, map[string]any{"t": "auth_fail", "v": v, "reason": "locked"})
		return
	}
	if subtle.ConstantTimeCompare([]byte(pw), []byte(cfg.Password)) != 1 {
		h.mu.Lock()
		h.fails = append(h.fails, now)
		h.mu.Unlock()
		logf("viewer %s: wrong password", v)
		_ = writeJSON(ctx, conn, map[string]any{"t": "auth_fail", "v": v})
		return
	}
	token, ok := h.loginStep(ctx, conn, v, m)
	if !ok {
		return
	}
	h.mu.Lock()
	h.viewers[v] = true
	h.inflight = 0
	n := h.authedLocked()
	h.mu.Unlock()
	logf("viewer %s: authenticated", v)
	reply := map[string]any{
		"t": "auth_ok", "v": v, "login": h.hasLogin(),
		"info": map[string]any{
			"name": cfg.Name, "monitors": monitorCount(h.fake), "version": version, "control": h.controlEnabled(),
			"cam": h.fake || cameraAvailable(), "mic": h.fake || micAvailable(),
			"micfilter": true, "apps": true, "power": true,
		},
	}
	if token != "" {
		reply["token"] = token
	}
	_ = writeJSON(ctx, conn, reply)
	h.emit(func(s *Status) { s.Connected = true; s.Viewers = n })
	h.mu.Lock()
	h.lastFrameForce = true
	h.mu.Unlock()
	h.poke()
}

// streamLoop captures and sends frames while someone is watching.
// Flow control: at most 2 frames in flight; a viewer "ack" frees a slot, so a
// slow phone connection automatically gets fewer frames instead of lag.
func (h *Host) streamLoop(ctx context.Context, conn *websocket.Conn) {
	capt := &Capturer{fake: h.fake}
	var last time.Time
	lockedNoted := false
	keyframe := time.Now()
	for {
		h.mu.Lock()
		watching := h.authedLocked() > 0
		s := h.settings
		inflight := h.inflight
		force := h.lastFrameForce
		h.mu.Unlock()

		if !watching || inflight >= 2 {
			select {
			case <-ctx.Done():
				return
			case <-h.wake:
			case <-time.After(3 * time.Second):
				// Recover if acks were lost.
				if watching {
					h.mu.Lock()
					h.inflight = 0
					h.mu.Unlock()
				}
			}
			continue
		}
		if wait := time.Second/time.Duration(s.FPS) - time.Since(last); wait > 0 {
			select {
			case <-ctx.Done():
				return
			case <-h.wake:
			case <-time.After(wait):
			}
			continue
		}

		last = time.Now()
		// Re-send an unchanged screen every 5s so a new viewer always gets a picture.
		if time.Since(keyframe) > 5*time.Second {
			force = true
		}
		frame, err := capt.Grab(s, force)
		if err != nil {
			if !lockedNoted {
				lockedNoted = true
				_ = writeJSON(ctx, conn, map[string]any{"t": "note", "msg": "Hindi makuha ang screen (naka-lock o nasa login screen ang PC)."})
			}
			continue
		}
		lockedNoted = false
		if frame == nil {
			continue
		}
		keyframe = time.Now()
		h.mu.Lock()
		h.lastFrameForce = false
		h.inflight++
		h.mu.Unlock()
		wctx, cancel := context.WithTimeout(ctx, 15*time.Second)
		err = conn.Write(wctx, websocket.MessageBinary, frame)
		cancel()
		if err != nil {
			logf("send frame: %v", err)
			conn.CloseNow()
			return
		}
	}
}

// audioLoop streams the PC's system sound (speaker loopback). It also tees the
// captured audio into the mic suppressor as the reference signal, so the mic
// path can subtract whatever the PC is playing.
func (h *Host) audioLoop(ctx context.Context, conn *websocket.Conn) {
	src := audioSource(systemAudio)
	if h.fake {
		src = fakeAudio
	}
	if f := h.micFilt; f != nil && !h.fake {
		inner := src
		src = func(c context.Context, deliver func([]float32, int, int)) error {
			return inner(c, func(s []float32, rate, ch int) {
				f.pushRef(s, rate, ch)
				deliver(s, rate, ch)
			})
		}
	}
	h.runAudioSupervisor(ctx, conn, src, 2, "audio",
		func() AudioSettings { h.mu.Lock(); defer h.mu.Unlock(); return h.audio }, nil)
}

// micLoop streams the PC microphone. Because the person at the PC is being
// listened to, it reports its active state so the tray + badge light up. When
// voice-only is on, each mic block is run through the suppressor (which uses the
// system audio as a reference) before it is encoded.
func (h *Host) micLoop(ctx context.Context, conn *websocket.Conn) {
	src := audioSource(micAudio)
	if h.fake {
		src = fakeAudio
	}
	if f := h.micFilt; f != nil && !h.fake {
		inner := src
		src = func(c context.Context, deliver func([]float32, int, int)) error {
			return inner(c, func(s []float32, rate, ch int) {
				h.mu.Lock()
				clean := h.micClean
				h.mu.Unlock()
				if clean {
					if out := f.process(s, rate, ch); len(out) > 0 {
						deliver(out, aecRate, 1)
					}
					return
				}
				deliver(s, rate, ch)
			})
		}
	}
	h.runAudioSupervisor(ctx, conn, src, 4, "mic",
		func() AudioSettings { h.mu.Lock(); defer h.mu.Unlock(); return h.mic },
		func(on bool) { h.emit(func(s *Status) { s.MicOn = on }) })
}

// runAudioSupervisor captures while someone is watching and the source is on,
// restarting it when settings change or the device changes. onActive (optional)
// is called with true while capture is running and false when it stops.
func (h *Host) runAudioSupervisor(ctx context.Context, conn *websocket.Conn, src audioSource, typ byte, tag string, getWant func() AudioSettings, onActive func(bool)) {
	var running *AudioSettings
	var stop context.CancelFunc = func() {}
	active := false
	setActive := func(on bool) {
		if on != active {
			active = on
			if onActive != nil {
				onActive(on)
			}
		}
	}
	done := make(chan error, 1)
	defer func() { stop(); setActive(false) }()
	t := time.NewTicker(500 * time.Millisecond)
	defer t.Stop()
	failures := 0
	for {
		select {
		case <-ctx.Done():
			return
		case err := <-done:
			if err != nil {
				failures++
				if failures <= 3 || failures%20 == 0 {
					logf("%s: %v", tag, err)
				}
			}
			running = nil
			setActive(false)
			stop()
		case <-t.C:
		}
		want := getWant()
		h.mu.Lock()
		watching := h.authedLocked() > 0
		h.mu.Unlock()
		wanted := watching && want.On
		if running != nil && (!wanted || *running != want) {
			stop()
			<-done
			running = nil
			setActive(false)
		}
		if running == nil && wanted {
			if failures > 0 && failures%3 == 0 {
				// Back off a little if the device keeps failing.
				select {
				case <-ctx.Done():
					return
				case <-time.After(5 * time.Second):
				}
			}
			actx, cancel := context.WithCancel(ctx)
			stop = cancel
			w := want
			running = &w
			setActive(true)
			go func() {
				done <- runAudio(actx, src, w, typ, func(pkt []byte) error {
					wctx, c := context.WithTimeout(actx, 5*time.Second)
					defer c()
					return conn.Write(wctx, websocket.MessageBinary, pkt)
				})
			}()
		}
	}
}

// camLoop streams the webcam while a viewer has turned it on. Like the mic, it
// reports its active state so the PC always shows the camera is in use.
func (h *Host) camLoop(ctx context.Context, conn *websocket.Conn) {
	src := cameraSource(captureCamera)
	if h.fake {
		src = fakeCamera
	}
	getWant := func() CamSettings { h.mu.Lock(); defer h.mu.Unlock(); return h.cam }
	var stop context.CancelFunc = func() {}
	running := false
	active := false
	setActive := func(on bool) {
		if on != active {
			active = on
			h.emit(func(s *Status) { s.CamOn = on })
		}
	}
	done := make(chan error, 1)
	defer func() { stop(); setActive(false) }()
	t := time.NewTicker(500 * time.Millisecond)
	defer t.Stop()
	failures := 0
	for {
		select {
		case <-ctx.Done():
			return
		case err := <-done:
			if err != nil {
				failures++
				if failures <= 3 || failures%20 == 0 {
					logf("camera: %v", err)
				}
				// Tell the viewer WHY, instead of a camera box that never appears.
				if failures == 1 || failures%20 == 0 {
					_ = writeJSON(ctx, conn, map[string]any{"t": "note", "msg": cameraErrorText(err)})
				}
			}
			running = false
			setActive(false)
			stop()
		case <-t.C:
		}
		want := getWant()
		h.mu.Lock()
		watching := h.authedLocked() > 0
		h.mu.Unlock()
		wanted := watching && want.On
		if running && !wanted {
			stop()
			<-done
			running = false
			setActive(false)
		}
		if !running && wanted {
			if failures > 0 && failures%3 == 0 {
				select {
				case <-ctx.Done():
					return
				case <-time.After(5 * time.Second):
				}
			}
			actx, cancel := context.WithCancel(ctx)
			stop = cancel
			running = true
			setActive(true)
			go func() {
				done <- runCamera(actx, src, getWant, func(pkt []byte) error {
					wctx, c := context.WithTimeout(actx, 10*time.Second)
					defer c()
					return conn.Write(wctx, websocket.MessageBinary, pkt)
				})
			}()
		}
	}
}
