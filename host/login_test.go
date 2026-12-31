package main

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
)

// loginRig is a Host wired to a real WebSocket; ask() plays the relay side.
type loginRig struct {
	t   *testing.T
	h   *Host
	srv *websocket.Conn // host side
	cli *websocket.Conn // relay side
	ctx context.Context
}

func newLoginRig(t *testing.T) *loginRig {
	t.Helper()
	t.Setenv("TANAW_DATA", t.TempDir())
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	t.Cleanup(cancel)
	got := make(chan *websocket.Conn, 1)
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		c, err := websocket.Accept(w, r, nil)
		if err == nil {
			got <- c
			<-ctx.Done()
		}
	}))
	t.Cleanup(func() { cancel(); s.Close() })
	cli, _, err := websocket.Dial(ctx, strings.Replace(s.URL, "http", "ws", 1), nil)
	if err != nil {
		t.Fatal(err)
	}
	h := NewHost(&Config{ID: "123456789", Password: "pairpass", HostKey: "k"}, true, nil)
	h.viewers = map[string]bool{}
	h.viewerTok = map[string]string{}
	r := &loginRig{t: t, h: h, srv: <-got, cli: cli, ctx: ctx}
	h.conn = r.srv
	return r
}

func (r *loginRig) read() map[string]any {
	r.t.Helper()
	_, b, err := r.cli.Read(r.ctx)
	if err != nil {
		r.t.Fatal(err)
	}
	var m map[string]any
	_ = json.Unmarshal(b, &m)
	return m
}

// auth sends an auth message for viewer v and returns the host's answer.
func (r *loginRig) auth(v string, extra map[string]any) map[string]any {
	r.t.Helper()
	m := map[string]any{"t": "auth", "v": v, "pw": "pairpass", "login": 1.0}
	for k, x := range extra {
		m[k] = x
	}
	r.h.handle(r.ctx, r.srv, m)
	return r.read()
}

func (r *loginRig) want(m map[string]any, kv ...string) {
	r.t.Helper()
	for i := 0; i < len(kv); i += 2 {
		if s, _ := m[kv[i]].(string); s != kv[i+1] {
			r.t.Fatalf("%s = %q, want %q in %v", kv[i], s, kv[i+1], m)
		}
	}
}

var goodLogin = map[string]any{"user": "Bench", "pass": "correct horse"}

func (r *loginRig) setup(v string) string {
	r.t.Helper()
	m := r.auth(v, map[string]any{"user": "Bench", "pass": "correct horse", "new": true})
	r.want(m, "t", "auth_ok")
	tok, _ := m["token"].(string)
	if len(tok) != 64 {
		r.t.Fatalf("no token in %v", m)
	}
	return tok
}

func TestLoginFlow(t *testing.T) {
	r := newLoginRig(t)
	// Pairing password alone no longer opens the PC.
	r.want(r.auth("a", nil), "t", "login", "mode", "setup")
	if r.h.viewers["a"] {
		t.Fatal("viewer let in without a login")
	}
	r.want(r.auth("a", map[string]any{"user": "Bench", "pass": "short", "new": true}), "t", "login", "error", "invalid")
	tok := r.setup("a")

	// Neither the password nor the token is stored readable.
	data, err := os.ReadFile(configPath())
	if err != nil {
		t.Fatal(err)
	}
	if s := string(data); strings.Contains(s, "correct horse") || strings.Contains(s, tok) {
		t.Fatal("secret stored in config.json")
	}

	r.want(r.auth("b", nil), "t", "login", "mode", "signin", "error", "")
	r.want(r.auth("b", map[string]any{"token": "nope"}), "t", "login", "error", "expired")
	r.want(r.auth("b", map[string]any{"user": "bench", "pass": "wrong pass"}), "t", "login", "error", "bad")
	r.want(r.auth("b", map[string]any{"user": "other", "pass": "correct horse"}), "t", "login", "error", "bad")
	r.want(r.auth("b", map[string]any{"user": "x2x", "pass": "another pass", "new": true}), "t", "login", "error", "exists")
	r.want(r.auth("b", map[string]any{"token": tok, "pw": "wrong"}), "t", "auth_fail")
	if r.h.viewers["b"] {
		t.Fatal("viewer b let in")
	}
	r.want(r.auth("b", goodLogin), "t", "auth_ok")
	r.want(r.auth("c", map[string]any{"token": tok}), "t", "auth_ok") // no re-prompt

	// The session survives a restart of the host.
	cfg, _, _ := loadConfig()
	if !NewHost(cfg, true, nil).useSession(tok, time.Now()) {
		t.Fatal("session lost after restart")
	}
	if NewHost(cfg, true, nil).useSession(tok, time.Now().Add(sessionTTL+time.Hour)) {
		t.Fatal("old session still valid")
	}

	// Signing out kills only that token.
	r.h.handle(r.ctx, r.srv, map[string]any{"t": "logout", "v": "c"})
	r.want(r.read(), "t", "auth_fail", "v", "c", "reason", "logout")
	r.want(r.auth("c", map[string]any{"token": tok}), "t", "login", "error", "expired")
	if !r.h.viewers["b"] {
		t.Fatal("logout of c dropped b")
	}
}

func TestLoginLockout(t *testing.T) {
	r := newLoginRig(t)
	tok := r.setup("a")
	r.h.loginFails = nil
	now := time.Now()
	for i := 0; i < loginMaxFails; i++ {
		r.h.loginFails = append(r.h.loginFails, now)
	}
	r.want(r.auth("b", goodLogin), "t", "login", "error", "locked")
	// A device that is already signed in is not locked out by someone guessing.
	r.want(r.auth("c", map[string]any{"token": tok}), "t", "auth_ok")
	if err := r.h.checkLogin("bench", "correct horse", now.Add(loginFailWindow+time.Second)); err != nil {
		t.Fatalf("still locked after the window: %v", err)
	}
}

func TestLoginOldAppAndReset(t *testing.T) {
	r := newLoginRig(t)
	// Apps from before the login keep working until an account exists...
	old := map[string]any{"login": 0.0}
	r.want(r.auth("old", old), "t", "auth_ok")
	// ...and are dropped the moment one is created.
	r.h.handle(r.ctx, r.srv, map[string]any{"t": "auth", "v": "a", "pw": "pairpass", "login": 1.0,
		"user": "bench", "pass": "correct horse", "new": true})
	r.want(r.read(), "t", "auth_fail", "v", "old", "reason", "login")
	ok := r.read()
	r.want(ok, "t", "auth_ok", "v", "a")
	r.want(r.auth("old", old), "t", "auth_fail", "reason", "login")

	if err := r.h.ResetLogin(); err != nil {
		t.Fatal(err)
	}
	r.want(r.read(), "t", "auth_fail", "v", "a", "reason", "login")
	r.want(r.auth("a", map[string]any{"token": ok["token"]}), "t", "login", "mode", "setup")
}
