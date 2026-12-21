//go:build windows

package main

import (
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

var (
	user32                        = windows.NewLazySystemDLL("user32.dll")
	procMessageBoxW               = user32.NewProc("MessageBoxW")
	procGetCursorPos              = user32.NewProc("GetCursorPos")
	procSetProcessDpiAwarenessCtx = user32.NewProc("SetProcessDpiAwarenessContext")
	procSetProcessDPIAware        = user32.NewProc("SetProcessDPIAware")
	mutexHandle                   windows.Handle
)

const runKey = `Software\Microsoft\Windows\CurrentVersion\Run`
const runValue = "TanawPC"

func isConsole() bool { return false }

// prepareCapture makes the process DPI aware so we capture real pixels, not a
// scaled-down 96-DPI view, on laptops with 125%/150% display scaling.
func prepareCapture() {
	if procSetProcessDpiAwarenessCtx.Find() == nil {
		const perMonitorV2 = ^uintptr(3) // DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 = -4
		if r, _, _ := procSetProcessDpiAwarenessCtx.Call(perMonitorV2); r != 0 {
			return
		}
	}
	if procSetProcessDPIAware.Find() == nil {
		procSetProcessDPIAware.Call()
	}
}

func cursorPos() (int, int, bool) {
	var pt struct{ X, Y int32 }
	r, _, _ := procGetCursorPos.Call(uintptr(unsafe.Pointer(&pt)))
	return int(pt.X), int(pt.Y), r != 0
}

// singleInstance acquires the one-host lock. When waitForRelease is set (the
// elevated copy started by "Run as administrator"), it retries for a few seconds
// so the old, non-elevated copy has time to exit and drop the lock.
func singleInstance(waitForRelease bool) (func(), bool) {
	name, _ := windows.UTF16PtrFromString(`Local\TanawPC-host`)
	deadline := time.Now().Add(6 * time.Second)
	for {
		h, err := windows.CreateMutex(nil, false, name)
		if err == windows.ERROR_ALREADY_EXISTS {
			if h != 0 {
				windows.CloseHandle(h)
			}
			if waitForRelease && time.Now().Before(deadline) {
				time.Sleep(200 * time.Millisecond)
				continue
			}
			return func() {}, false
		}
		if err != nil {
			return func() {}, true // can't tell; run anyway
		}
		mutexHandle = h
		return releaseSingleInstance, true
	}
}

func releaseSingleInstance() {
	if mutexHandle != 0 {
		windows.CloseHandle(mutexHandle)
		mutexHandle = 0
	}
}

func installDir() string {
	base := os.Getenv("LOCALAPPDATA")
	if base == "" {
		base = dataDir()
	}
	return filepath.Join(base, "Programs", "TanawPC")
}

func installedExe() string { return filepath.Join(installDir(), "TanawPC.exe") }

// installIfNeeded copies this exe to %LOCALAPPDATA%\Programs\TanawPC and turns
// on auto-start. It returns true when it started the installed copy and this
// process should exit. No admin rights needed.
func installIfNeeded() (bool, error) {
	cur := currentExe()
	target := installedExe()
	if strings.EqualFold(filepath.Clean(cur), filepath.Clean(target)) {
		return false, setAutostartIfUnset()
	}
	if err := os.MkdirAll(installDir(), 0o755); err != nil {
		return false, err
	}
	if _, err := os.Stat(target); err == nil {
		// An older copy may be running: move it aside (allowed on Windows) before copying.
		old := filepath.Join(installDir(), "TanawPC.old.exe")
		_ = os.Remove(old)
		if err := os.Rename(target, old); err != nil {
			return false, fmt.Errorf("hindi mapalitan ang lumang TanawPC: %w", err)
		}
	}
	if err := copyFile(cur, target); err != nil {
		return false, err
	}
	if err := setAutostart(true); err != nil {
		logf("autostart: %v", err)
	}
	cmd := exec.Command(target)
	detach(cmd)
	if err := cmd.Start(); err != nil {
		return false, err
	}
	logf("installed to %s", target)
	return true, nil
}

func copyFile(src, dst string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	out, err := os.Create(dst)
	if err != nil {
		return err
	}
	if _, err := io.Copy(out, in); err != nil {
		out.Close()
		return err
	}
	return out.Close()
}

func autostartEnabled() bool {
	k, err := registry.OpenKey(registry.CURRENT_USER, runKey, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	_, _, err = k.GetStringValue(runValue)
	return err == nil
}

// setAutostartIfUnset turns auto-start on the first time only, so that if the
// user switched it off in the tray menu, it stays off.
func setAutostartIfUnset() error {
	marker := filepath.Join(dataDir(), "autostart-set")
	if _, err := os.Stat(marker); err == nil {
		return nil
	}
	_ = os.MkdirAll(dataDir(), 0o700)
	_ = os.WriteFile(marker, []byte("1"), 0o600)
	return setAutostart(true)
}

func setAutostart(on bool) error {
	k, _, err := registry.CreateKey(registry.CURRENT_USER, runKey, registry.SET_VALUE)
	if err != nil {
		return err
	}
	defer k.Close()
	if !on {
		err = k.DeleteValue(runValue)
		if err == registry.ErrNotExist {
			return nil
		}
		return err
	}
	_ = os.MkdirAll(dataDir(), 0o700)
	_ = os.WriteFile(filepath.Join(dataDir(), "autostart-set"), []byte("1"), 0o600)
	return k.SetStringValue(runValue, `"`+installedExe()+`" --autostart`)
}

func detach(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{CreationFlags: windows.CREATE_NEW_PROCESS_GROUP | 0x00000008 /* DETACHED_PROCESS */}
}

func openURL(u string) {
	_ = exec.Command("rundll32", "url.dll,FileProtocolHandler", u).Start()
}
