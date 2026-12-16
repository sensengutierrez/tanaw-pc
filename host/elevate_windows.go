//go:build windows

package main

import (
	"os"

	"golang.org/x/sys/windows"
)

// isElevated reports whether this process is running with administrator rights.
// Windows blocks synthetic input (SendInput) from a normal process to a window
// that is itself elevated ("Run as administrator"): the mouse won't even move
// over it. Running TanawPC elevated lets remote control reach those apps.
func isElevated() bool {
	return windows.GetCurrentProcessToken().IsElevated()
}

// relaunchAsAdmin starts a new copy of TanawPC elevated, via the UAC "runas"
// verb (one consent prompt). The caller then exits so the elevated copy can take
// over the single-instance lock. The new copy carries --relaunch-admin so it
// waits briefly for the old copy's lock to clear.
func relaunchAsAdmin() error {
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	verb, _ := windows.UTF16PtrFromString("runas")
	file, _ := windows.UTF16PtrFromString(exe)
	args, _ := windows.UTF16PtrFromString("--autostart --relaunch-admin")
	return windows.ShellExecute(0, verb, file, args, nil, windows.SW_SHOWNORMAL)
}
