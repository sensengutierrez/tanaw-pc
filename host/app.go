package main

import (
	"context"
	"os"
	"os/exec"
	"sync"
)

// App ties the host connection, the settings window and the updater together.
type App struct {
	cfg    *Config
	host   *Host
	cancel context.CancelFunc

	mu       sync.Mutex
	st       Status
	listener func(Status)
}

func (a *App) setStatus(s Status) {
	a.mu.Lock()
	a.st = s
	l := a.listener
	a.mu.Unlock()
	// Drive the persistent on-screen badge: it is visible the whole time the
	// webcam or microphone is streaming (no hidden capture mode).
	setCaptureIndicator(s.CamOn, s.MicOn)
	if l != nil {
		l(s)
	}
}

func (a *App) onStatus(f func(Status)) {
	a.mu.Lock()
	a.listener = f
	s := a.st
	a.mu.Unlock()
	f(s)
}

func (a *App) viewerURL() string {
	return a.cfg.RelayURL() + "/#id=" + a.cfg.ID
}

// applyUpdate swaps in the downloaded exe and restarts. It waits while someone
// is watching, so an update never cuts off a viewer mid-session.
func (a *App) applyUpdate(newPath, tag string) {
	a.mu.Lock()
	watching := a.st.Viewers > 0
	a.mu.Unlock()
	if watching {
		logf("update %s postponed: viewer connected", tag)
		_ = os.Remove(newPath)
		return
	}
	exe, err := swapInNewExe(newPath)
	if err != nil {
		logf("update %s: %v", tag, err)
		return
	}
	logf("update: restarting into %s", tag)
	cmd := exec.Command(exe, "--updated")
	detach(cmd)
	releaseSingleInstance()
	if err := cmd.Start(); err != nil {
		logf("update restart: %v", err)
		return
	}
	a.cancel()
	quitUI()
	os.Exit(0)
}
