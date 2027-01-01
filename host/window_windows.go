//go:build windows

package main

import (
	"context"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"sync"
	"syscall"
	"unsafe"

	"github.com/atotto/clipboard"
	"golang.org/x/sys/windows"
)

// TanawPC has no tray icon. It runs quietly in the background and shows up in
// Windows Task Manager as "TanawPC" (name + logo come from the exe's version
// resource), where it can be seen and ended. Its settings live in this window,
// which opens only when the user starts TanawPC by hand (Start menu / Desktop
// shortcut). Starting it again while it is running brings this window up.
// Closing the window (X) only hides it; "Isara ang TanawPC" stops the program.
//
// The camera/mic safety indicator does not depend on this window: the
// always-on-top red badge (indicator_windows.go) is shown whenever the webcam or
// microphone is streaming.

const (
	mainClassName = "TanawPCMainWindow"

	wmClose          = 0x0010
	wmDestroy        = 0x0002
	wmCommand        = 0x0111
	wmSetFont        = 0x0030
	wmCtlColorStatic = 0x0138
	wmApp            = 0x8000
	wmAppShow        = wmApp + 1 // another TanawPC launch asks us to show the window
	wmAppRefresh     = wmApp + 2 // status / labels changed
	wmAppQuit        = wmApp + 3 // stop the program

	wsOverlapped  = 0x00000000
	wsCaption     = 0x00C00000
	wsSysMenu     = 0x00080000
	wsMinimizeBox = 0x00020000
	wsChild       = 0x40000000
	wsVisible     = 0x10000000
	wsTabStop     = 0x00010000
	wsGroup       = 0x00020000

	bsPushButton     = 0x0
	bsAutoCheckbox   = 0x3
	bsAutoRadio      = 0x9
	ssNoPrefix       = 0x80
	bmGetCheck       = 0x00F0
	bmSetCheck       = 0x00F1
	bnClicked        = 0
	swShow           = 5
	swRestore        = 9
	cwUseDefault     = 0x80000000
	colorBtnFace     = 15
	msgfltAllow      = 1
	asfwAny          = 0xFFFFFFFF
	imageIconType    = 1
	lrLoadFromFile   = 0x10
	wmSetIconMsg     = 0x0080
	wsBorder         = 0x00800000
	esNumber         = 0x2000
	clientW, clientH = 440, 496
)

var (
	pDestroyWindow     = u32.NewProc("DestroyWindow")
	pPostQuitMessage   = u32.NewProc("PostQuitMessage")
	pPostMessage       = u32.NewProc("PostMessageW")
	pSendMessage       = u32.NewProc("SendMessageW")
	pSetWindowText     = u32.NewProc("SetWindowTextW")
	pEnableWindow      = u32.NewProc("EnableWindow")
	pFindWindow        = u32.NewProc("FindWindowW")
	pSetForeground     = u32.NewProc("SetForegroundWindow")
	pAllowSetFg        = u32.NewProc("AllowSetForegroundWindow")
	pIsDialogMessage   = u32.NewProc("IsDialogMessageW")
	pChangeMsgFilterEx = u32.NewProc("ChangeWindowMessageFilterEx")
	pAdjustWindowRect  = u32.NewProc("AdjustWindowRectEx")
	pGetDpiForSystem   = u32.NewProc("GetDpiForSystem")
	pGetSysColorBrush  = u32.NewProc("GetSysColorBrush")
	pLoadImage         = u32.NewProc("LoadImageW")
	pGetWindowText     = u32.NewProc("GetWindowTextW")
)

// Control IDs.
const (
	idTitle = 100 + iota
	idStatus
	idRec
	idID
	idCopyID
	idPw
	idCopyPw
	idNewPw
	idQR
	idViewer
	idUpdate
	idControl
	idAutostart
	idWatchdog
	idAdmin
	idLangLabel
	idTl
	idEn
	idNote
	idLogs
	idHide
	idQuit
	idQRHint
	idHotkeyLabel
	idHotkeyEdit
	idHotkeySet
	idLoginLabel
	idLoginReset
)

type mainWindow struct {
	app  *App
	hwnd uintptr

	qrHwnd uintptr // the QR window, 0 while closed
	qrBits []byte  // QR pixels, top-down BGRA
	qrSize int     // QR side in pixels
	dpi    uintptr

	font, bold uintptr
	ctl        map[int]uintptr

	mu     sync.Mutex
	status Status
	lang   string

	unlocked   bool   // the owner signed in since the window was opened
	frontErr   string // problem shown on the login page
	resetArmed bool   // "Reset login" was clicked once; the next click does it
}

var (
	mainWinMu sync.Mutex
	mainWin   *mainWindow
)

// quitUI stops the program from any goroutine (used by auto-update and Quit).
func quitUI() {
	mainWinMu.Lock()
	w := mainWin
	mainWinMu.Unlock()
	if w != nil && w.hwnd != 0 {
		pPostMessage.Call(w.hwnd, wmAppQuit, 0, 0)
	}
}

// showExistingWindow is used by a second launch: it asks the running TanawPC to
// show its window and returns true if one was found.
func showExistingWindow() bool {
	h, _, _ := pFindWindow.Call(uintptr(unsafe.Pointer(mustUTF16(mainClassName))), 0)
	if h == 0 {
		return false
	}
	pAllowSetFg.Call(asfwAny) // we were launched by the user; let the running copy come to the front
	r, _, _ := pPostMessage.Call(h, wmAppShow, 0, 0)
	return r != 0
}

// runUI owns the (normally hidden) settings window and its message loop until
// the program is stopped. show=true opens the window right away (manual launch).
func runUI(ctx context.Context, app *App, show bool) {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	defer func() { _ = recover() }() // a UI glitch must never take the host down

	w := &mainWindow{app: app, ctl: map[int]uintptr{}, lang: app.host.lang()}
	if !w.create() {
		logf("window: could not create; running in the background only")
		<-ctx.Done()
		return
	}
	mainWinMu.Lock()
	mainWin = w
	mainWinMu.Unlock()

	app.onStatus(func(s Status) {
		w.mu.Lock()
		w.status = s
		w.mu.Unlock()
		pPostMessage.Call(w.hwnd, wmAppRefresh, 0, 0)
	})
	go func() {
		<-ctx.Done()
		pPostMessage.Call(w.hwnd, wmAppQuit, 0, 0)
	}()
	if show {
		w.show()
	}

	var m msgStruct
	for {
		r, _, _ := pGetMessage.Call(uintptr(unsafe.Pointer(&m)), 0, 0, 0)
		if int32(r) <= 0 {
			return
		}
		// Tab / Enter / Space keyboard navigation between the controls.
		if d, _, _ := pIsDialogMessage.Call(w.hwnd, uintptr(unsafe.Pointer(&m))); d != 0 {
			continue
		}
		pTranslateMsg.Call(uintptr(unsafe.Pointer(&m)))
		pDispatchMsg.Call(uintptr(unsafe.Pointer(&m)))
	}
}

func (w *mainWindow) T(tl, en string) string {
	if w.lang == "en" {
		return en
	}
	return tl
}

// px scales a 96-DPI layout value to the system DPI (the process is DPI aware).
func (w *mainWindow) px(v int) uintptr { return uintptr(v * int(w.dpi) / 96) }

func (w *mainWindow) create() bool {
	w.dpi = 96
	if pGetDpiForSystem.Find() == nil {
		if d, _, _ := pGetDpiForSystem.Call(); d != 0 {
			w.dpi = d
		}
	}
	cursor, _, _ := pLoadCursor.Call(0, 32512 /* IDC_ARROW */)
	bg, _, _ := pGetSysColorBrush.Call(colorBtnFace)
	icon := loadAppIcon(32)
	wc := wndClassEx{
		cbSize:        uint32(unsafe.Sizeof(wndClassEx{})),
		lpfnWndProc:   syscall.NewCallback(w.proc),
		hCursor:       windows.Handle(cursor),
		hbrBackground: windows.Handle(bg),
		hIcon:         windows.Handle(icon),
		hIconSm:       windows.Handle(loadAppIcon(16)),
		lpszClassName: mustUTF16(mainClassName),
	}
	if r, _, _ := pRegisterClassEx.Call(uintptr(unsafe.Pointer(&wc))); r == 0 {
		return false
	}
	style := uintptr(wsOverlapped | wsCaption | wsSysMenu | wsMinimizeBox)
	rc := rect{0, 0, int32(w.px(clientW)), int32(w.px(clientH))}
	pAdjustWindowRect.Call(uintptr(unsafe.Pointer(&rc)), style, 0, 0)
	hwnd, _, _ := pCreateWindowEx.Call(0,
		uintptr(unsafe.Pointer(mustUTF16(mainClassName))),
		uintptr(unsafe.Pointer(mustUTF16("TanawPC"))),
		style, cwUseDefault, cwUseDefault,
		uintptr(rc.right-rc.left), uintptr(rc.bottom-rc.top), 0, 0, 0, 0)
	if hwnd == 0 {
		return false
	}
	w.hwnd = hwnd
	// Let a non-elevated launch reach an elevated (admin) copy of TanawPC.
	if pChangeMsgFilterEx.Find() == nil {
		pChangeMsgFilterEx.Call(hwnd, wmAppShow, msgfltAllow, 0)
	}

	fontPx := int(w.px(15))
	w.font, _, _ = pCreateFont.Call(^uintptr(fontPx-1), 0, 0, 0, 400, 0, 0, 0, 1, 0, 0, 5 /* CLEARTYPE */, 0,
		uintptr(unsafe.Pointer(mustUTF16("Segoe UI"))))
	boldPx := int(w.px(22))
	w.bold, _, _ = pCreateFont.Call(^uintptr(boldPx-1), 0, 0, 0, 700, 0, 0, 0, 1, 0, 0, 5, 0,
		uintptr(unsafe.Pointer(mustUTF16("Segoe UI"))))

	st := func(id, x, y, cw, ch int) { w.add("STATIC", id, ssNoPrefix, x, y, cw, ch) }
	btn := func(id, x, y, cw int) { w.add("BUTTON", id, bsPushButton|wsTabStop, x, y, cw, 28) }
	chk := func(id, y int) { w.add("BUTTON", id, bsAutoCheckbox|wsTabStop, 16, y, 408, 24) }

	st(idTitle, 16, 12, 408, 30)
	st(idStatus, 16, 46, 408, 20)
	st(idRec, 16, 68, 408, 20)
	w.createFront()
	// PC ID + password are not shown here: they appear under the QR code
	// in the QR window (Bench's request).
	btn(idQR, 16, 96, 408)
	btn(idViewer, 16, 132, 200)
	btn(idUpdate, 224, 132, 200)
	chk(idControl, 176)
	chk(idAutostart, 202)
	chk(idWatchdog, 228)
	btn(idAdmin, 16, 260, 408)
	st(idLangLabel, 16, 302, 120, 22)
	w.add("BUTTON", idTl, bsAutoRadio|wsTabStop|wsGroup, 140, 300, 110, 24)
	w.add("BUTTON", idEn, bsAutoRadio, 256, 300, 110, 24)
	st(idHotkeyLabel, 16, 336, 240, 22)
	w.add("EDIT", idHotkeyEdit, wsTabStop|wsBorder|esNumber, 258, 332, 80, 24)
	btn(idHotkeySet, 346, 332, 78)
	st(idLoginLabel, 16, 372, 236, 22)
	btn(idLoginReset, 258, 368, 166)
	st(idNote, 16, 400, 408, 54)
	btn(idLogs, 16, 456, 130)
	btn(idHide, 154, 456, 120)
	btn(idQuit, 282, 456, 142)

	pSendMessage.Call(w.ctl[idTitle], wmSetFont, w.bold, 1)
	w.setCheck(idControl, w.app.host.controlEnabled())
	w.setCheck(idAutostart, autostartEnabled())
	w.setCheck(idWatchdog, watchdogEnabled())
	w.setCheck(idTl, w.lang != "en")
	w.setCheck(idEn, w.lang == "en")
	w.setText(idHotkeyEdit, w.app.cfg.HotkeyOrDefault())
	w.applyPage()
	// Global "open the window" hotkey: Ctrl + the digit sequence.
	setHotkeySeq(w.hwnd, w.app.cfg.HotkeyOrDefault())
	w.refresh()
	return true
}

func (w *mainWindow) add(class string, id int, style uintptr, x, y, cw, ch int) {
	w.addTo(w.hwnd, class, id, style, x, y, cw, ch)
}

func (w *mainWindow) addTo(parent uintptr, class string, id int, style uintptr, x, y, cw, ch int) {
	h, _, _ := pCreateWindowEx.Call(0,
		uintptr(unsafe.Pointer(mustUTF16(class))), uintptr(unsafe.Pointer(mustUTF16(""))),
		wsChild|wsVisible|style,
		w.px(x), w.px(y), w.px(cw), w.px(ch),
		parent, uintptr(id), 0, 0)
	if h != 0 {
		pSendMessage.Call(h, wmSetFont, w.font, 1)
	}
	w.ctl[id] = h
}

func (w *mainWindow) setText(id int, s string) {
	if h := w.ctl[id]; h != 0 {
		pSetWindowText.Call(h, uintptr(unsafe.Pointer(mustUTF16(s))))
	}
}

func (w *mainWindow) getText(id int) string {
	h := w.ctl[id]
	if h == 0 {
		return ""
	}
	buf := make([]uint16, 300)
	n, _, _ := pGetWindowText.Call(h, uintptr(unsafe.Pointer(&buf[0])), uintptr(len(buf)))
	return windows.UTF16ToString(buf[:n])
}

func (w *mainWindow) setCheck(id int, on bool) {
	pSendMessage.Call(w.ctl[id], bmSetCheck, uintptr(b2i(on)), 0)
}

func (w *mainWindow) checked(id int) bool {
	r, _, _ := pSendMessage.Call(w.ctl[id], bmGetCheck, 0, 0)
	return r == 1
}

func (w *mainWindow) enable(id int, on bool) {
	pEnableWindow.Call(w.ctl[id], uintptr(b2i(on)))
}

func (w *mainWindow) show() {
	pShowWindow.Call(w.hwnd, swRestore)
	pShowWindow.Call(w.hwnd, swShow)
	pSetForeground.Call(w.hwnd)
	w.applyPage() // a login may have been created or reset since
	w.refresh()
	if !w.unlocked {
		pSetFocus.Call(w.ctl[idUser])
	}
}

// refresh re-applies every label in the current language plus the live status.
func (w *mainWindow) refresh() {
	w.mu.Lock()
	s := w.status
	w.mu.Unlock()
	T := w.T
	cfg := w.app.host.config()

	w.setText(idTitle, "TanawPC "+version)
	var line string
	switch {
	case s.Connected && s.Viewers > 0:
		line = fmt.Sprintf(T("● May nanonood ngayon (%d)", "● Someone is watching (%d)"), s.Viewers)
	case s.Connected:
		line = T("● Online, walang nanonood", "● Online, nobody watching")
	default:
		line = "Offline"
		if s.Err != "" {
			line += ": " + s.Err
		}
		if len(line) > 70 {
			line = line[:70] + "…"
		}
	}
	w.setText(idStatus, line)
	switch {
	case s.CamOn && s.MicOn:
		w.setText(idRec, T("🔴 Nakikita ang CAMERA at naririnig ang MIC", "🔴 CAMERA is visible and MIC is heard"))
	case s.CamOn:
		w.setText(idRec, T("🔴 Nakikita ang CAMERA mo ngayon", "🔴 Your CAMERA is visible now"))
	case s.MicOn:
		w.setText(idRec, T("🔴 Naririnig ang MIC mo ngayon", "🔴 Your MIC is heard now"))
	default:
		w.setText(idRec, "")
	}
	title := "TanawPC"
	if s.Connected && s.Viewers > 0 {
		title = T("TanawPC — may nanonood", "TanawPC — being watched")
	}
	pSetWindowText.Call(w.hwnd, uintptr(unsafe.Pointer(mustUTF16(title))))

	w.setText(idID, "PC ID:  "+w.app.cfg.PrettyID())
	w.setText(idQRHint, T("I-scan sa TanawPC app sa phone", "Scan with the TanawPC phone app"))
	w.setText(idCopyID, T("Kopyahin", "Copy"))
	w.setText(idPw, "Password:  "+cfg.Password)
	w.setText(idCopyPw, T("Kopyahin", "Copy"))
	w.setText(idNewPw, T("Bagong password", "New password"))
	w.setText(idQR, T("Ipakita ang QR code", "Show QR code"))
	w.setText(idViewer, T("🖥 Kontrolin ang ibang PC", "🖥 Control another PC"))
	w.setText(idUpdate, T("Mag-check ng update", "Check for updates"))
	w.setText(idControl, T("Payagan ang remote control (mouse/keyboard)", "Allow remote control (mouse/keyboard)"))
	w.setText(idAutostart, T("Kusang magbukas pag nag-login", "Start automatically on login"))
	w.setText(idWatchdog, T("Panatilihing bukas (auto-restart kapag na-sara)", "Keep running (restart if closed)"))
	if isElevated() {
		w.setText(idAdmin, T("✓ Tumatakbo bilang Administrator", "✓ Running as Administrator"))
		w.enable(idAdmin, false)
	} else {
		w.setText(idAdmin, T("I-run bilang Administrator (para sa admin apps)", "Run as Administrator (for admin apps)"))
		w.enable(idAdmin, true)
	}
	w.setText(idLangLabel, T("Wika:", "Language:"))
	w.setText(idTl, "Tagalog")
	w.setText(idEn, "English")
	w.setText(idNote, T(
		"Walang tray icon. Buksan ang window kahit saan: pindutin ang Ctrl at i-type ang sequence sa itaas. Makikita/mapapatay sa Task Manager bilang \"TanawPC\". Ang X ay itinatago lang ito.",
		"No tray icon. Open the window from anywhere: hold Ctrl and type the sequence above. See/end it in Task Manager as \"TanawPC\". The X only hides this window."))
	w.setText(idHotkeyLabel, T("Pindutin ang Ctrl + i-type ang:", "Hold Ctrl and type:"))
	w.setText(idHotkeySet, T("I-set", "Set"))
	if cfg.Login != nil {
		w.setText(idLoginLabel, "Login:  "+cfg.Login.User)
	} else {
		w.setText(idLoginLabel, T("Login: wala pa (gawin sa phone)", "Login: none yet (create on phone)"))
	}
	w.enable(idLoginReset, cfg.Login != nil)
	w.refreshFront()
	if w.resetArmed {
		w.setText(idLoginReset, T("Sigurado? I-click ulit", "Sure? Click again"))
	} else if !w.unlocked {
		w.setText(idLoginReset, T("Nakalimutan? I-reset ang login (ila-log out ang lahat)", "Forgot it? Reset the login (signs everyone out)"))
	} else {
		w.setText(idLoginReset, T("I-reset ang login", "Reset login"))
	}
	w.setText(idLogs, T("Folder ng log", "Log folder"))
	w.setText(idHide, T("Itago", "Hide"))
	if w.checked(idWatchdog) {
		w.setText(idQuit, T("Isara (babalik)", "Close (restarts)"))
	} else {
		w.setText(idQuit, T("Isara ang TanawPC", "Close TanawPC"))
	}
}

func (w *mainWindow) proc(hwnd, message, wParam, lParam uintptr) uintptr {
	switch message {
	case wmClose:
		w.hide() // X hides; the host keeps running
		return 0
	case wmDestroy:
		pPostQuitMessage.Call(0)
		return 0
	case wmAppShow:
		w.show()
		return 0
	case wmAppRefresh:
		w.refresh()
		return 0
	case wmAppQuit:
		pDestroyWindow.Call(hwnd)
		return 0
	case wmCtlColorStatic:
		// The camera/mic line is red, like the on-screen badge.
		if lParam == w.ctl[idRec] || lParam == w.ctl[idFrontErr] {
			pSetTextColor.Call(wParam, 0x002626DC)
			pSetBkMode.Call(wParam, transparent)
			b, _, _ := pGetSysColorBrush.Call(colorBtnFace)
			return b
		}
	case wmCommand:
		if (wParam>>16)&0xFFFF == bnClicked {
			w.onClick(int(wParam & 0xFFFF))
			return 0
		}
	}
	r, _, _ := pDefWindowProc.Call(hwnd, message, wParam, lParam)
	return r
}

func (w *mainWindow) onClick(id int) {
	app := w.app
	if w.resetArmed && id != idLoginReset {
		w.resetArmed = false
		w.refresh()
	}
	switch id {
	case idFrontGo, idOK:
		w.submitFront()
	case idLoginReset:
		// For a forgotten login: signs out every device; the next paired one
		// creates a new account. Two clicks, so it can't happen by accident.
		if !w.resetArmed {
			w.resetArmed = true
			w.refresh()
			return
		}
		w.resetArmed = false
		if err := app.host.ResetLogin(); err != nil {
			logf("reset login: %v", err)
		}
		w.lock() // now asks for a new login
	case idCopyID:
		_ = clipboard.WriteAll(app.cfg.ID)
		w.setText(idCopyID, w.T("✓ Nakopya", "✓ Copied"))
	case idCopyPw:
		_ = clipboard.WriteAll(app.host.config().Password)
		w.setText(idCopyPw, w.T("✓ Nakopya", "✓ Copied"))
	case idNewPw:
		pw := randPassword(8)
		if err := app.host.SetPassword(pw); err != nil {
			logf("new password: %v", err)
			return
		}
		_ = clipboard.WriteAll(pw)
		w.refresh()
		w.updateQR() // the QR carries the password, so redraw it
		w.setText(idCopyPw, w.T("✓ Nakopya", "✓ Copied"))
	case idQR:
		w.showQR()
	case idViewer:
		launchViewer()
	case idUpdate:
		w.setText(idUpdate, w.T("Nagche-check…", "Checking…"))
		go func() {
			path, tag, err := CheckForUpdate(context.Background())
			switch {
			case err != nil:
				logf("update check: %v", err)
				w.setText(idUpdate, w.T("Hindi ma-check ngayon", "Can't check now"))
			case path == "":
				w.setText(idUpdate, w.T("Pinakabago na ("+version+")", "Already newest ("+version+")"))
			default:
				w.setText(idUpdate, w.T("Nag-a-update sa "+tag+"…", "Updating to "+tag+"…"))
				app.applyUpdate(path, tag)
			}
		}()
	case idControl:
		on := w.checked(idControl)
		if err := app.host.SetControl(on); err != nil {
			logf("control toggle: %v", err)
			w.setCheck(idControl, !on)
		}
	case idAutostart:
		on := w.checked(idAutostart)
		if err := setAutostart(on); err != nil {
			logf("autostart: %v", err)
			w.setCheck(idAutostart, !on)
		}
	case idWatchdog:
		on := w.checked(idWatchdog)
		if err := setWatchdog(on); err != nil {
			logf("watchdog toggle: %v", err)
			w.setCheck(idWatchdog, !on)
		}
		w.refresh() // the Close label depends on it
	case idAdmin:
		if isElevated() {
			return
		}
		if err := relaunchAsAdmin(); err != nil {
			logf("relaunch as admin: %v", err) // UAC declined: keep running as is
			return
		}
		logf("relaunching as administrator")
		app.cancel() // runUI's ctx watcher closes the window and ends the loop
	case idTl, idEn:
		lang := "tl"
		if id == idEn {
			lang = "en"
		}
		w.lang = lang
		_ = app.host.SetLang(lang)
		w.refresh()
	case idHotkeySet:
		seq := sanitizeHotkey(w.getText(idHotkeyEdit))
		if err := app.host.SetHotkey(seq); err != nil {
			logf("hotkey: %v", err)
		}
		app.cfg.Hotkey = seq
		setHotkeySeq(w.hwnd, seq)
		w.setText(idHotkeyEdit, seq)
		w.setText(idHotkeySet, w.T("✓ Nakatakda", "✓ Set"))
	case idLogs:
		_ = exec.Command("explorer", dataDir()).Start()
	case idHide:
		w.hide()
	case idQuit:
		logf("closed from the TanawPC window")
		app.cancel()
	}
}

// loadAppIcon loads the TanawPC logo at the given size for the window/taskbar.
func loadAppIcon(size uintptr) uintptr {
	ico := filepath.Join(dataDir(), "app.ico")
	if _, err := os.Stat(ico); err != nil {
		_ = os.MkdirAll(dataDir(), 0o700)
		if os.WriteFile(ico, makeIcon(false), 0o644) != nil {
			return 0
		}
	}
	h, _, _ := pLoadImage.Call(0, uintptr(unsafe.Pointer(mustUTF16(ico))), imageIconType, size, size, lrLoadFromFile)
	return h
}
