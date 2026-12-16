//go:build windows

package main

import (
	"os/exec"
	"syscall"

	"golang.org/x/sys/windows"
)

var pLockWorkStation = inUser32.NewProc("LockWorkStation")

// powerAction performs a machine power command requested by an authed viewer.
// Only "restart", "shutdown" and "lock" are honoured; anything else is ignored.
// shutdown.exe is launched with a hidden window so nothing flashes on screen.
func powerAction(mode string) {
	switch mode {
	case "restart":
		runHidden("shutdown", "/r", "/t", "0")
	case "shutdown":
		runHidden("shutdown", "/s", "/t", "0")
	case "lock":
		_, _, _ = pLockWorkStation.Call()
	}
}

func runHidden(name string, args ...string) {
	cmd := exec.Command(name, args...)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: windows.CREATE_NO_WINDOW}
	_ = cmd.Start()
}
