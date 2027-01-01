package main

import (
	"context"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"errors"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/coder/websocket"
)

// Login is the owner's account on this PC. It is a second step after the pairing
// password in the QR code: knowing (or photographing) the QR is not enough to
// watch the PC. The first paired phone creates the account; after that every new
// phone/browser must sign in. Only a salted, slow hash of the password is kept.
type Login struct {
	User string `json:"user"`
	Salt string `json:"salt"` // hex
	Hash string `json:"hash"` // hex PBKDF2-HMAC-SHA256
	Iter int    `json:"iter"`
}

// LoginSession is one signed-in phone/browser. The device keeps a random token;
// the PC keeps only its SHA-256, so config.json can't be used to sign in.
type LoginSession struct {
	Hash string `json:"hash"`
	Used int64  `json:"used"` // unix seconds, refreshed about once a day
}

const (
	loginIter       = 600_000
	loginMinPass    = 8
	loginMaxPass    = 128
	sessionTTL      = 90 * 24 * time.Hour // without use
	maxSessions     = 20
	loginMaxFails   = 5
	loginFailWindow = 5 * time.Minute
)

var (
	errLoginInput  = errors.New("invalid")
	errLoginExists = errors.New("exists")
	errLoginBad    = errors.New("bad")
	errLoginLocked = errors.New("locked")
)

func normUser(s string) string { return strings.ToLower(strings.TrimSpace(s)) }

func hashPass(pass string, salt []byte, iter int) string {
	k, err := pbkdf2.Key(sha256.New, pass, salt, iter, 32)
	if err != nil { // only for impossible parameters
		return ""
	}
	return hex.EncodeToString(k)
}

func hashToken(tok string) string {
	s := sha256.Sum256([]byte(tok))
	return hex.EncodeToString(s[:])
}

func (h *Host) hasLogin() bool { return h.config().Login != nil }

// createLogin sets the account. It fails when one already exists: only a reset
// at the PC itself can replace it.
func (h *Host) createLogin(user, pass string) error {
	user = normUser(user)
	if n := utf8.RuneCountInString(user); n < 3 || n > 32 {
		return errLoginInput
	}
	if utf8.RuneCountInString(pass) < loginMinPass || len(pass) > loginMaxPass {
		return errLoginInput
	}
	salt := make([]byte, 16)
	if _, err := rand.Read(salt); err != nil {
		return err
	}
	l := &Login{User: user, Salt: hex.EncodeToString(salt), Hash: hashPass(pass, salt, loginIter), Iter: loginIter}
	h.cfgMu.Lock()
	defer h.cfgMu.Unlock()
	if h.cfg.Login != nil {
		return errLoginExists
	}
	h.cfg.Login, h.cfg.Sessions = l, nil
	if err := saveConfig(h.cfg); err != nil {
		h.cfg.Login = nil
		return err
	}
	return nil
}

// checkLogin verifies a username + password, with its own lockout.
func (h *Host) checkLogin(user, pass string, now time.Time) error {
	h.mu.Lock()
	recent := h.loginFails[:0]
	for _, f := range h.loginFails {
		if now.Sub(f) < loginFailWindow {
			recent = append(recent, f)
		}
	}
	h.loginFails = recent
	locked := len(recent) >= loginMaxFails
	h.mu.Unlock()
	if locked {
		return errLoginLocked
	}
	l := h.config().Login
	ok := false
	if l != nil && len(pass) <= loginMaxPass {
		salt, err := hex.DecodeString(l.Salt)
		// Always do the slow hash, so timing doesn't tell which part was wrong.
		got := hashPass(pass, salt, l.Iter)
		okPass := subtle.ConstantTimeCompare([]byte(got), []byte(l.Hash))
		okUser := subtle.ConstantTimeCompare([]byte(normUser(user)), []byte(l.User))
		ok = err == nil && got != "" && okPass&okUser == 1
	}
	if !ok {
		h.mu.Lock()
		h.loginFails = append(h.loginFails, now)
		h.mu.Unlock()
		return errLoginBad
	}
	return nil
}

// newSession issues a token for a device that just signed in.
func (h *Host) newSession(now time.Time) (string, error) {
	tok := randHex(32)
	h.cfgMu.Lock()
	defer h.cfgMu.Unlock()
	if h.cfg.Login == nil { // reset at the PC while the password was being checked
		return "", errLoginBad
	}
	keep := []LoginSession{{Hash: hashToken(tok), Used: now.Unix()}}
	for _, s := range h.cfg.Sessions { // newest first
		if len(keep) < maxSessions && now.Sub(time.Unix(s.Used, 0)) < sessionTTL {
			keep = append(keep, s)
		}
	}
	h.cfg.Sessions = keep
	return tok, saveConfig(h.cfg)
}

// useSession reports whether tok belongs to a signed-in device.
func (h *Host) useSession(tok string, now time.Time) bool {
	if tok == "" {
		return false
	}
	want := hashToken(tok)
	h.cfgMu.Lock()
	defer h.cfgMu.Unlock()
	if h.cfg.Login == nil {
		return false
	}
	for i, s := range h.cfg.Sessions {
		if subtle.ConstantTimeCompare([]byte(s.Hash), []byte(want)) != 1 {
			continue
		}
		age := now.Sub(time.Unix(s.Used, 0))
		if age >= sessionTTL {
			return false
		}
		if age > 24*time.Hour {
			next := []LoginSession{{Hash: s.Hash, Used: now.Unix()}}
			next = append(next, h.cfg.Sessions[:i]...)
			h.cfg.Sessions = append(next, h.cfg.Sessions[i+1:]...)
			if err := saveConfig(h.cfg); err != nil {
				logf("login: %v", err)
			}
		}
		return true
	}
	return false
}

// dropSession signs one device out.
func (h *Host) dropSession(tokHash string) {
	h.cfgMu.Lock()
	defer h.cfgMu.Unlock()
	var keep []LoginSession
	for _, s := range h.cfg.Sessions {
		if s.Hash != tokHash {
			keep = append(keep, s)
		}
	}
	h.cfg.Sessions = keep
	if err := saveConfig(h.cfg); err != nil {
		logf("login: %v", err)
	}
}

// ResetLogin (settings window) forgets the account, signs out every device and
// disconnects whoever is watching. The next paired device creates a new login.
func (h *Host) ResetLogin() error {
	h.cfgMu.Lock()
	h.cfg.Login, h.cfg.Sessions = nil, nil
	err := saveConfig(h.cfg)
	h.cfgMu.Unlock()
	h.mu.Lock()
	h.loginFails = nil
	h.mu.Unlock()
	logf("login: reset at the PC")
	h.kickUnsigned()
	return err
}

// kickViewers disconnects every watching viewer except one. The relay closes a
// viewer's socket on auth_fail; the app reconnects and asks for the login.
func (h *Host) kickViewers(ctx context.Context, conn *websocket.Conn, except string) {
	h.mu.Lock()
	var out []string
	for v, ok := range h.viewers {
		if ok && v != except {
			h.viewers[v] = false
			delete(h.viewerTok, v)
			out = append(out, v)
		}
	}
	n := h.authedLocked()
	h.mu.Unlock()
	if len(out) == 0 {
		return
	}
	releaseHeldKeys()
	h.emit(func(s *Status) { s.Viewers = n })
	for _, v := range out {
		_ = writeJSON(ctx, conn, map[string]any{"t": "auth_fail", "v": v, "reason": "login"})
	}
}

// kickUnsigned drops everyone watching, after a login was created at the PC.
func (h *Host) kickUnsigned() {
	h.mu.Lock()
	conn := h.conn
	h.mu.Unlock()
	if conn != nil {
		go h.kickViewers(context.Background(), conn, "")
	}
}

// logout handles a viewer's "sign out": its token stops working at once.
func (h *Host) logout(ctx context.Context, conn *websocket.Conn, v string) {
	h.mu.Lock()
	tok := h.viewerTok[v]
	authed := h.viewers[v]
	h.viewers[v] = false
	delete(h.viewerTok, v)
	n := h.authedLocked()
	h.mu.Unlock()
	if !authed {
		return
	}
	if tok != "" {
		h.dropSession(tok)
	}
	logf("viewer %s: signed out", v)
	h.emit(func(s *Status) { s.Viewers = n })
	_ = writeJSON(ctx, conn, map[string]any{"t": "auth_fail", "v": v, "reason": "logout"})
}

// loginStep runs after the pairing password was right. It returns ok=true when
// the viewer may watch; otherwise it already told the viewer what is needed.
// token is non-empty when the device just signed in and must remember it.
func (h *Host) loginStep(ctx context.Context, conn *websocket.Conn, v string, m map[string]any) (token string, ok bool) {
	str := func(k string) string { s, _ := m[k].(string); return s }
	ask := func(mode, problem string) (string, bool) {
		r := map[string]any{"t": "login", "v": v, "mode": mode}
		if problem != "" {
			r["error"] = problem
		}
		_ = writeJSON(ctx, conn, r)
		return "", false
	}
	now := time.Now()
	has := h.hasLogin()

	if num(m, "login", 0) < 1 {
		// An app/page from before v0.39 can't show the login screen. Until an
		// account exists it works as before; afterwards it must be updated.
		if !has {
			return "", true
		}
		logf("viewer %s: refused, app too old to sign in", v)
		_ = writeJSON(ctx, conn, map[string]any{"t": "auth_fail", "v": v, "reason": "login"})
		return "", false
	}

	user, pass := str("user"), str("pass")
	create, _ := m["new"].(bool)
	switch {
	case pass != "" && create:
		if err := h.createLogin(user, pass); err != nil {
			logf("viewer %s: create login: %v", v, err)
			switch err {
			case errLoginExists:
				return ask("signin", "exists")
			case errLoginInput:
				return ask("setup", "invalid")
			}
			return ask("setup", "save")
		}
		logf("viewer %s: login created", v)
		h.kickViewers(ctx, conn, v) // anyone already watching must sign in too
	case !has:
		return ask("setup", "")
	case pass != "":
		if err := h.checkLogin(user, pass, now); err != nil {
			logf("viewer %s: login refused (%v)", v, err)
			return ask("signin", err.Error())
		}
	default:
		tok := str("token")
		if h.useSession(tok, now) {
			h.mu.Lock()
			h.viewerTok[v] = hashToken(tok)
			h.mu.Unlock()
			return "", true
		}
		if tok != "" {
			return ask("signin", "expired")
		}
		return ask("signin", "")
	}

	tok, err := h.newSession(now)
	if tok == "" {
		return ask("setup", "")
	}
	if err != nil {
		logf("login: session not saved: %v", err)
	}
	h.mu.Lock()
	h.viewerTok[v] = hashToken(tok)
	h.mu.Unlock()
	return tok, true
}
