//go:build windows

package main

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"syscall"

	"golang.org/x/sys/windows"
)

// The watchdog keeps the host reachable: a per-user Windows Scheduled Task
// relaunches TanawPC whenever it is not running (after a crash, a reboot, or
// even a deliberate "Close" or "End task" in Task Manager — Bench asked for it to come back on
// its own so the phone can always connect). It launches the installed copy with
// --autostart, which exits silently (no balloon) if an instance is already up,
// so running it every minute is harmless.
//
// It stays honestly controllable: a checkbox in the TanawPC window ("Keep running") turns it off,
// and uninstall removes it. Once off, it is not re-added on the next update.

const watchdogTaskName = "TanawPC Watchdog"

func watchdogOffMarker() string { return filepath.Join(dataDir(), "watchdog-off") }

// watchdogEnabled reports whether the scheduled task currently exists.
func watchdogEnabled() bool {
	cmd := exec.Command("schtasks", "/query", "/tn", watchdogTaskName)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: windows.CREATE_NO_WINDOW}
	return cmd.Run() == nil
}

func watchdogDisabledByUser() bool {
	_, err := os.Stat(watchdogOffMarker())
	return err == nil
}

// ensureWatchdog creates the task on install/startup unless the user turned it
// off. Cheap and idempotent: it does nothing when the task is already present.
func ensureWatchdog() {
	if watchdogDisabledByUser() || watchdogEnabled() {
		return
	}
	if err := installWatchdog(); err != nil {
		logf("watchdog install: %v", err)
	} else {
		logf("watchdog scheduled task installed")
	}
}

// setWatchdog is the window checkbox: on re-creates the task and clears the opt-out
// marker; off deletes the task and remembers the choice.
func setWatchdog(on bool) error {
	if on {
		_ = os.Remove(watchdogOffMarker())
		return installWatchdog()
	}
	_ = os.MkdirAll(dataDir(), 0o700)
	_ = os.WriteFile(watchdogOffMarker(), []byte("1"), 0o600)
	removeWatchdog()
	return nil
}

func installWatchdog() error {
	exe := installedExe()
	// Runs in the user's interactive session (default, no stored credentials):
	// the host needs a logged-in desktop to capture the screen anyway. At logon
	// plus every minute, with only one instance at a time.
	script := fmt.Sprintf(
		"$ErrorActionPreference='Stop'; "+
			"$a = New-ScheduledTaskAction -Execute '%s' -Argument '--autostart'; "+
			"$t1 = New-ScheduledTaskTrigger -AtLogOn; "+
			"$t2 = New-ScheduledTaskTrigger -Once -At (Get-Date) -RepetitionInterval (New-TimeSpan -Minutes 1) -RepetitionDuration (New-TimeSpan -Days 3650); "+
			"$s = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable -MultipleInstances IgnoreNew; "+
			"Register-ScheduledTask -TaskName '%s' -Action $a -Trigger $t1,$t2 -Settings $s -Force | Out-Null",
		psQuote(exe), psQuote(watchdogTaskName),
	)
	return runPowerShellHidden(script)
}

func removeWatchdog() {
	cmd := exec.Command("schtasks", "/delete", "/tn", watchdogTaskName, "/f")
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: windows.CREATE_NO_WINDOW}
	_ = cmd.Run()
}
