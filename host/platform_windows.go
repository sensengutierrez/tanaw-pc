//go:build windows

package main

import (
	"context"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"time"
	"unsafe"

	"fyne.io/systray"
	"github.com/atotto/clipboard"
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

func quitTray() { systray.Quit() }

func runTray(ctx context.Context, app *App) {
	iconIdle, iconWatch := makeIcon(false), makeIcon(true)
	systray.Run(func() {
		systray.SetIcon(iconIdle)
		systray.SetTooltip("TanawPC")

		// Tray language ("tl" default / "en"); every label goes through T so the
		// Settings → Language submenu can switch the whole menu live.
		curLang := app.host.lang()
		T := func(tl, en string) string {
			if curLang == "en" {
				return en
			}
			return tl
		}

		title := systray.AddMenuItem("TanawPC "+version, "")
		title.Disable()
		status := systray.AddMenuItem("", "")
		status.Disable()
		recState := systray.AddMenuItem("", "")
		recState.Disable()
		recState.Hide()
		systray.AddSeparator()
		idItem := systray.AddMenuItem("", "")
		pwItem := systray.AddMenuItem("", "")
		newPw := systray.AddMenuItem("", "")
		systray.AddSeparator()
		showQR := systray.AddMenuItem("", "")
		openViewer := systray.AddMenuItem("", "")
		checkUpd := systray.AddMenuItem("", "")
		// Settings submenu: language + the on/off options.
		settings := systray.AddMenuItem("", "")
		langTl := settings.AddSubMenuItemCheckbox("Tagalog", "", curLang == "tl")
		langEn := settings.AddSubMenuItemCheckbox("English", "", curLang == "en")
		controlItem := settings.AddSubMenuItemCheckbox("", "", app.host.controlEnabled())
		adminItem := settings.AddSubMenuItem("", "")
		autoItem := settings.AddSubMenuItemCheckbox("", "", autostartEnabled())
		watchdogItem := settings.AddSubMenuItemCheckbox("", "", watchdogEnabled())
		openLogs := systray.AddMenuItem("", "")
		systray.AddSeparator()
		quit := systray.AddMenuItem("", "")

		var lastStatus Status
		renderStatus := func(s Status) {
			// Persistent, visible "camera/mic on" state in the tray, alongside the
			// on-screen badge, whenever the webcam or microphone is streaming.
			switch {
			case s.CamOn && s.MicOn:
				recState.SetTitle(T("🔴 Nakikita ang CAMERA at naririnig ang MIC", "🔴 CAMERA is visible and MIC is heard"))
				recState.Show()
			case s.CamOn:
				recState.SetTitle(T("🔴 Nakikita ang CAMERA mo ngayon", "🔴 Your CAMERA is visible now"))
				recState.Show()
			case s.MicOn:
				recState.SetTitle(T("🔴 Naririnig ang MIC mo ngayon", "🔴 Your MIC is heard now"))
				recState.Show()
			default:
				recState.Hide()
			}
			switch {
			case s.Connected && s.Viewers > 0:
				status.SetTitle(fmt.Sprintf(T("● May nanonood ngayon (%d)", "● Someone is watching (%d)"), s.Viewers))
				systray.SetIcon(iconWatch)
				if s.CamOn || s.MicOn {
					systray.SetTooltip("TanawPC: may nanonood — camera/mic ON")
				} else {
					systray.SetTooltip("TanawPC: may nanonood ng screen")
				}
			case s.Connected:
				status.SetTitle(T("● Online, walang nanonood", "● Online, nobody watching"))
				systray.SetIcon(iconIdle)
				systray.SetTooltip("TanawPC: online")
			default:
				msg := T("Offline", "Offline")
				if s.Err != "" {
					msg += ": " + s.Err
				}
				if len(msg) > 80 {
					msg = msg[:80] + "…"
				}
				status.SetTitle(msg)
				systray.SetIcon(iconIdle)
				systray.SetTooltip("TanawPC: offline")
			}
		}

		// Apply (or re-apply) every static label in the current language.
		applyLang := func() {
			idItem.SetTitle("PC ID: " + app.cfg.PrettyID() + T("   (i-click para kopyahin)", "   (click to copy)"))
			pwItem.SetTitle("Password: " + app.host.config().Password + T("   (i-click para kopyahin)", "   (click to copy)"))
			newPw.SetTitle(T("Gumawa ng bagong password", "Make a new password"))
			newPw.SetTooltip(T("Lahat ng phone ay kailangang mag-type ulit ng password", "Every phone must type the password again"))
			showQR.SetTitle(T("Ipakita ang QR code (i-scan sa phone)", "Show QR code (scan on phone)"))
			openViewer.SetTitle(T("🖥 Buksan ang TanawPC Viewer (kontrolin ang ibang PC)", "🖥 Open TanawPC Viewer (control another PC)"))
			checkUpd.SetTitle(T("Mag-check ng update", "Check for updates"))
			settings.SetTitle(T("⚙ Mga setting", "⚙ Settings"))
			controlItem.SetTitle(T("Payagan ang remote control (mouse/keyboard)", "Allow remote control (mouse/keyboard)"))
			controlItem.SetTooltip(T("Puwedeng kontrolin ng naka-connect na phone ang mouse at keyboard ng PC na ito", "A connected phone can control this PC's mouse and keyboard"))
			// Admin mode: needed to remote-control apps that run "as administrator";
			// Windows blocks input from a normal process to an elevated window.
			if isElevated() {
				adminItem.SetTitle(T("✓ Tumatakbo bilang Administrator", "✓ Running as Administrator"))
				adminItem.SetTooltip(T("Kaya nang i-control ang mga app na naka-admin", "Can control apps that run as administrator"))
				adminItem.Disable()
			} else {
				adminItem.SetTitle(T("I-run bilang Administrator (para sa admin apps)", "Run as Administrator (for admin apps)"))
				adminItem.SetTooltip(T("Kailangan para kontrolin ang app na naka-'Run as administrator'. May isang beses na UAC prompt.", "Needed to control apps that run as administrator. Shows one UAC prompt."))
				adminItem.Enable()
			}
			autoItem.SetTitle(T("Kusang magbukas pag nag-login", "Start automatically on login"))
			watchdogItem.SetTitle(T("Panatilihing bukas (auto-restart)", "Keep running (auto-restart)"))
			watchdogItem.SetTooltip(T("Kusang bubuksan ulit ang TanawPC kapag na-sara o na-crash, para laging kaya mo itong ma-access sa phone. I-uncheck para tunay na mapatay.", "Automatically restarts TanawPC if it is closed or crashes, so your phone can always reach it. Uncheck to let it stay closed."))
			openLogs.SetTitle(T("Buksan ang folder ng log", "Open the log folder"))
			if watchdogEnabled() {
				quit.SetTitle(T("Isara (babalik — i-off muna ang auto-restart para tuluyan)", "Close (will restart — turn off auto-restart first to stop fully)"))
			} else {
				quit.SetTitle(T("Isara ang TanawPC", "Close TanawPC"))
			}
			renderStatus(lastStatus)
		}
		applyLang()

		app.onStatus(func(s Status) { lastStatus = s; renderStatus(s) })

		go func() {
			for {
				select {
				case <-ctx.Done():
					systray.Quit()
					return
				case <-idItem.ClickedCh:
					_ = clipboard.WriteAll(app.cfg.ID)
				case <-pwItem.ClickedCh:
					_ = clipboard.WriteAll(app.host.config().Password)
				case <-newPw.ClickedCh:
					pw := randPassword(8)
					if err := app.host.SetPassword(pw); err != nil {
						logf("new password: %v", err)
						continue
					}
					pwItem.SetTitle("Password: " + pw + T("   (i-click para kopyahin)", "   (click to copy)"))
					_ = clipboard.WriteAll(pw)
				case <-showQR.ClickedCh:
					if path, err := writeQRPNG(app.host.config()); err != nil {
						logf("qr: %v", err)
					} else {
						_ = exec.Command("explorer", path).Start()
					}
				case <-openViewer.ClickedCh:
					launchViewer()
				case <-checkUpd.ClickedCh:
					checkUpd.SetTitle(T("Nagche-check ng update…", "Checking for updates…"))
					go func() {
						path, tag, err := CheckForUpdate(ctx)
						switch {
						case err != nil:
							logf("update check: %v", err)
							checkUpd.SetTitle(T("Mag-check ng update (hindi ma-check ngayon)", "Check for updates (can't check now)"))
						case path == "":
							checkUpd.SetTitle(T("Mag-check ng update (pinakabago na: "+version+")", "Check for updates (already newest: "+version+")"))
						default:
							checkUpd.SetTitle(T("Nag-a-update sa "+tag+"…", "Updating to "+tag+"…"))
							app.applyUpdate(path, tag)
						}
					}()
				case <-langTl.ClickedCh:
					curLang = "tl"
					langTl.Check()
					langEn.Uncheck()
					_ = app.host.SetLang("tl")
					applyLang()
				case <-langEn.ClickedCh:
					curLang = "en"
					langEn.Check()
					langTl.Uncheck()
					_ = app.host.SetLang("en")
					applyLang()
				case <-controlItem.ClickedCh:
					on := !controlItem.Checked()
					if err := app.host.SetControl(on); err != nil {
						logf("control toggle: %v", err)
						continue
					}
					if on {
						controlItem.Check()
					} else {
						controlItem.Uncheck()
					}
				case <-adminItem.ClickedCh:
					if isElevated() {
						continue // already elevated; nothing to do
					}
					if err := relaunchAsAdmin(); err != nil {
						// User declined UAC, or it failed: stay running as normal.
						logf("relaunch as admin: %v", err)
						continue
					}
					// The elevated copy is starting; drop our lock and exit so it
					// can take over.
					logf("relaunching as administrator")
					app.cancel()
					systray.Quit()
					return
				case <-autoItem.ClickedCh:
					on := !autoItem.Checked()
					if err := setAutostart(on); err != nil {
						logf("autostart: %v", err)
						continue
					}
					if on {
						autoItem.Check()
					} else {
						autoItem.Uncheck()
					}
				case <-watchdogItem.ClickedCh:
					on := !watchdogItem.Checked()
					if err := setWatchdog(on); err != nil {
						logf("watchdog toggle: %v", err)
						continue
					}
					if on {
						watchdogItem.Check()
					} else {
						watchdogItem.Uncheck()
					}
					applyLang() // the Close label depends on the watchdog state
				case <-openLogs.ClickedCh:
					_ = exec.Command("explorer", dataDir()).Start()
				case <-quit.ClickedCh:
					app.cancel()
					systray.Quit()
					return
				}
			}
		}()
	}, func() {})
}
