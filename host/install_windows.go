//go:build windows

package main

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

const uninstallKey = `Software\Microsoft\Windows\CurrentVersion\Uninstall\TanawPC`

func iconPath() string { return filepath.Join(installDir(), "TanawPC.ico") }

func startMenuShortcut() string {
	base := os.Getenv("APPDATA")
	return filepath.Join(base, "Microsoft", "Windows", "Start Menu", "Programs", "TanawPC.lnk")
}

// The viewer shortcuts open TanawPC's own window to control ANOTHER PC.
func startMenuViewerShortcut() string {
	return filepath.Join(filepath.Dir(startMenuShortcut()), "TanawPC Viewer.lnk")
}

func desktopViewerShortcut() string {
	return filepath.Join(filepath.Dir(desktopShortcut()), "TanawPC Viewer.lnk")
}

func desktopShortcut() string {
	// USERPROFILE\Desktop is correct for the common (non-redirected) case.
	return filepath.Join(os.Getenv("USERPROFILE"), "Desktop", "TanawPC.lnk")
}

// registerInstalled makes TanawPC look like a normally-installed app: it writes
// an icon file, Start-menu and Desktop shortcuts, and an "Installed apps" entry
// (with an uninstaller). It is idempotent and cheap to skip: once the registry
// records the current version and the shortcuts exist, it does nothing.
func registerInstalled() {
	// Only meaningful once we are the installed copy.
	if !strings.EqualFold(filepath.Clean(currentExe()), filepath.Clean(installedExe())) {
		return
	}
	if alreadyRegistered() {
		return
	}
	if err := os.WriteFile(iconPath(), makeIcon(false), 0o644); err != nil {
		logf("install icon: %v", err)
	}
	if err := makeShortcuts(); err != nil {
		logf("install shortcuts: %v", err)
	}
	if err := writeUninstallKey(); err != nil {
		logf("install registry: %v", err)
	}
	logf("registered installed app (shortcuts + Installed apps)")
}

func alreadyRegistered() bool {
	k, err := registry.OpenKey(registry.CURRENT_USER, uninstallKey, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	v, _, err := k.GetStringValue("DisplayVersion")
	if err != nil || v != version {
		return false
	}
	if _, err := os.Stat(startMenuShortcut()); err != nil {
		return false
	}
	for _, p := range []string{desktopShortcut(), startMenuViewerShortcut(), desktopViewerShortcut()} {
		if _, err := os.Stat(p); err != nil {
			return false
		}
	}
	return true
}

// makeShortcuts creates the two .lnk files via WScript.Shell (PowerShell), run
// with no visible window. WScript.Shell.CreateShortcut is present on every
// supported Windows, so this needs no COM plumbing of our own.
func makeShortcuts() error {
	exe := installedExe()
	ico := iconPath()
	dir := installDir()
	var b strings.Builder
	b.WriteString("$w = New-Object -ComObject WScript.Shell; ")
	for _, l := range []struct{ lnk, args, desc string }{
		{startMenuShortcut(), "", "TanawPC"},
		{desktopShortcut(), "", "TanawPC"},
		{startMenuViewerShortcut(), "--viewer", "TanawPC Viewer - kontrolin ang ibang PC"},
		{desktopViewerShortcut(), "--viewer", "TanawPC Viewer - kontrolin ang ibang PC"},
	} {
		_ = os.MkdirAll(filepath.Dir(l.lnk), 0o755)
		fmt.Fprintf(&b,
			"$s = $w.CreateShortcut('%s'); $s.TargetPath = '%s'; $s.Arguments = '%s'; $s.WorkingDirectory = '%s'; $s.IconLocation = '%s'; $s.Description = '%s'; $s.Save(); ",
			psQuote(l.lnk), psQuote(exe), psQuote(l.args), psQuote(dir), psQuote(ico), psQuote(l.desc),
		)
	}
	return runPowerShellHidden(b.String())
}

func removeShortcuts() {
	_ = os.Remove(startMenuShortcut())
	_ = os.Remove(desktopShortcut())
	_ = os.Remove(startMenuViewerShortcut())
	_ = os.Remove(desktopViewerShortcut())
}

func writeUninstallKey() error {
	k, _, err := registry.CreateKey(registry.CURRENT_USER, uninstallKey, registry.SET_VALUE)
	if err != nil {
		return err
	}
	defer k.Close()
	exe := installedExe()
	_ = k.SetStringValue("DisplayName", "TanawPC")
	_ = k.SetStringValue("DisplayVersion", version)
	_ = k.SetStringValue("Publisher", "Bench")
	_ = k.SetStringValue("DisplayIcon", iconPath())
	_ = k.SetStringValue("InstallLocation", installDir())
	_ = k.SetStringValue("UninstallString", `"`+exe+`" --uninstall`)
	_ = k.SetStringValue("QuietUninstallString", `"`+exe+`" --uninstall`)
	_ = k.SetDWordValue("NoModify", 1)
	_ = k.SetDWordValue("NoRepair", 1)
	if fi, err := os.Stat(exe); err == nil {
		_ = k.SetDWordValue("EstimatedSize", uint32(fi.Size()/1024)) // KB
	}
	return nil
}

func removeUninstallKey() {
	_ = registry.DeleteKey(registry.CURRENT_USER, uninstallKey)
}

// uninstallCleanup removes everything registerInstalled created, then hands the
// file deletion to a detached cmd (it can't delete the install folder while this
// exe runs from it): the cmd waits, kills any running TanawPC, and removes the
// install and data folders.
func uninstallCleanup() {
	removeWatchdog() // stop it relaunching us mid-uninstall
	removeShortcuts()
	removeUninstallKey()
	_ = setAutostart(false)

	inst := installDir()
	data := dataDir()
	// taskkill by image name would also target this process; exclude our PID.
	script := fmt.Sprintf(
		`timeout /t 1 /nobreak >nul & taskkill /F /IM TanawPC.exe /FI "PID ne %d" >nul 2>&1 & timeout /t 1 /nobreak >nul & rmdir /s /q "%s" & rmdir /s /q "%s"`,
		os.Getpid(), inst, data,
	)
	cmd := exec.Command("cmd", "/c", script)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: windows.CREATE_NO_WINDOW | 0x00000008 /* DETACHED_PROCESS */}
	_ = cmd.Start()
}

// showRunningBalloon pops a tray balloon when the user launches TanawPC (e.g.
// from the new shortcut) while it is already running, so they learn it lives in
// the system tray rather than wondering why "nothing happened". It uses a throw-
// away NotifyIcon via PowerShell and runs detached so it never blocks startup.
func showRunningBalloon() {
	ico := iconPath()
	iconExpr := "[System.Drawing.SystemIcons]::Information"
	if _, err := os.Stat(ico); err == nil {
		iconExpr = fmt.Sprintf("(New-Object System.Drawing.Icon('%s'))", psQuote(ico))
	}
	title := "TanawPC"
	msg := "Tumatakbo na ang TanawPC — nasa system tray (i-klik ang ^ sa kanan-baba). / TanawPC is already running in the system tray."
	script := fmt.Sprintf(
		"Add-Type -AssemblyName System.Windows.Forms; Add-Type -AssemblyName System.Drawing; "+
			"$n = New-Object System.Windows.Forms.NotifyIcon; $n.Icon = %s; $n.Visible = $true; "+
			"$n.ShowBalloonTip(5000, '%s', '%s', [System.Windows.Forms.ToolTipIcon]::Info); "+
			"Start-Sleep -Seconds 6; $n.Dispose()",
		iconExpr, psQuote(title), psQuote(msg),
	)
	cmd := exec.Command("powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", script)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: windows.CREATE_NO_WINDOW | 0x00000008 /* DETACHED_PROCESS */}
	_ = cmd.Start()
}

func runPowerShellHidden(script string) error {
	cmd := exec.Command("powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", script)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: windows.CREATE_NO_WINDOW}
	return cmd.Run()
}

// psQuote escapes a string for a PowerShell single-quoted literal.
func psQuote(s string) string { return strings.ReplaceAll(s, "'", "''") }
