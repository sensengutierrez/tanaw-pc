package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"unsafe"

	webview2 "github.com/jchv/go-webview2"
	"golang.org/x/sys/windows"
)

// runViewerWindow opens the remote viewer in TanawPC's own app window (an
// embedded Edge WebView2, built into Windows 10/11), not in a browser tab, so
// you can watch and control another PC from this PC like a normal program.
// The page itself comes from the relay, so viewer fixes arrive without an
// update. Returns false if WebView2 is missing, so the caller can fall back.
func runViewerWindow(url string) bool {
	data := filepath.Join(dataDir(), "viewer")
	_ = os.MkdirAll(data, 0o700)
	w := webview2.NewWithOptions(webview2.WebViewOptions{
		AutoFocus: true,
		DataPath:  data, // keeps the saved PC ID/password between runs
		WindowOptions: webview2.WindowOptions{
			Title:  "TanawPC Viewer",
			Width:  1280,
			Height: 780,
			Center: true,
		},
	})
	if w == nil {
		return false
	}
	defer w.Destroy()
	setViewerIcon(w.Window())
	w.SetSize(480, 320, webview2.HintMin)
	w.Navigate(url)
	w.Run()
	return true
}

// setViewerIcon gives the window (title bar + taskbar) the TanawPC logo.
func setViewerIcon(hwnd unsafe.Pointer) {
	if hwnd == nil {
		return
	}
	ico := filepath.Join(dataDir(), "viewer.ico")
	if err := os.WriteFile(ico, makeIcon(false), 0o644); err != nil {
		return
	}
	p, err := windows.UTF16PtrFromString(ico)
	if err != nil {
		return
	}
	const (
		imageIcon      = 1
		lrLoadFromFile = 0x10
		wmSetIcon      = 0x0080
	)
	loadImage := u32.NewProc("LoadImageW")
	sendMsg := u32.NewProc("SendMessageW")
	for _, sz := range []struct{ which, px uintptr }{{0, 16}, {1, 32}} {
		h, _, _ := loadImage.Call(0, uintptr(unsafe.Pointer(p)), imageIcon, sz.px, sz.px, lrLoadFromFile)
		if h != 0 {
			sendMsg.Call(uintptr(hwnd), wmSetIcon, sz.which, h)
		}
	}
}

// launchViewer starts a separate viewer window process (used by the tray).
func launchViewer() {
	cmd := exec.Command(currentExe(), "--viewer")
	if err := cmd.Start(); err != nil {
		logf("viewer: %v", err)
	}
}
