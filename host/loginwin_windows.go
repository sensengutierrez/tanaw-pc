//go:build windows

package main

import (
	"errors"
	"time"
)

// The front page of the TanawPC window: the owner's login (or "create a login"
// the first time) before the QR code, PC password and settings are shown.
// Hiding or closing the window locks it again.
//
// What someone sitting at this PC needs is never behind the login: the status
// and red camera/mic lines, the switches for remote control, auto-start and
// keep-running, resetting a forgotten login, and closing TanawPC.

const (
	idOK         = 1 // Enter key, via IsDialogMessage
	esPassword   = 0x20
	esAutoHScrol = 0x80
	emLimitText  = 0x00C5
)

const (
	idFrontTitle = 200 + iota
	idFrontHint
	idUserLabel
	idUser
	idPassLabel
	idPass
	idPass2Label
	idPass2
	idFrontGo
	idFrontErr
)

var (
	pMoveWindow = u32.NewProc("MoveWindow")
	pSetFocus   = u32.NewProc("SetFocus")
)

// Controls that exist only on one of the two pages.
var (
	frontOnly    = []int{idFrontTitle, idFrontHint, idUserLabel, idUser, idPassLabel, idPass, idFrontGo, idFrontErr}
	settingsOnly = []int{idQR, idViewer, idUpdate, idAdmin, idHotkeyLabel, idHotkeyEdit, idHotkeySet, idLoginLabel, idNote, idLogs}
)

func (w *mainWindow) createFront() {
	edit := func(id, y int, style uintptr, limit uintptr) {
		w.add("EDIT", id, wsTabStop|wsBorder|esAutoHScrol|style, 160, y, 264, 26)
		pSendMessage.Call(w.ctl[id], emLimitText, limit, 0)
	}
	st := func(id, x, y, cw, ch int) { w.add("STATIC", id, ssNoPrefix, x, y, cw, ch) }
	st(idFrontTitle, 16, 94, 408, 30)
	st(idFrontHint, 16, 126, 408, 40)
	st(idUserLabel, 16, 174, 140, 22)
	edit(idUser, 170, 0, 32)
	st(idPassLabel, 16, 206, 140, 22)
	edit(idPass, 202, esPassword, loginMaxPass)
	st(idPass2Label, 16, 238, 140, 22)
	edit(idPass2, 234, esPassword, loginMaxPass)
	w.add("BUTTON", idFrontGo, bsPushButton|wsTabStop, 160, 266, 264, 28)
	st(idFrontErr, 16, 298, 408, 20)
	pSendMessage.Call(w.ctl[idFrontTitle], wmSetFont, w.bold, 1)
}

func (w *mainWindow) place(id, x, y, cw, ch int) {
	pMoveWindow.Call(w.ctl[id], w.px(x), w.px(y), w.px(cw), w.px(ch), 1)
}

func (w *mainWindow) visible(id int, on bool) {
	cmd := uintptr(swHide)
	if on {
		cmd = swShow
	}
	pShowWindow.Call(w.ctl[id], cmd)
}

// applyPage shows the login page or, once signed in, the settings page.
func (w *mainWindow) applyPage() {
	setup := !w.app.host.hasLogin()
	for _, id := range frontOnly {
		w.visible(id, !w.unlocked)
	}
	w.visible(idPass2Label, !w.unlocked && setup)
	w.visible(idPass2, !w.unlocked && setup)
	for _, id := range settingsOnly {
		w.visible(id, w.unlocked)
	}
	// Shared controls sit lower on the login page.
	if w.unlocked {
		w.place(idControl, 16, 176, 408, 24)
		w.place(idAutostart, 16, 202, 408, 24)
		w.place(idWatchdog, 16, 228, 408, 24)
		w.place(idLangLabel, 16, 302, 120, 22)
		w.place(idTl, 140, 300, 110, 24)
		w.place(idEn, 256, 300, 110, 24)
		w.place(idLoginReset, 258, 368, 166, 28)
	} else {
		w.place(idControl, 16, 320, 408, 24)
		w.place(idAutostart, 16, 344, 408, 24)
		w.place(idWatchdog, 16, 368, 408, 24)
		w.place(idLangLabel, 16, 396, 120, 22)
		w.place(idTl, 140, 394, 110, 24)
		w.place(idEn, 256, 394, 110, 24)
		w.place(idLoginReset, 16, 422, 408, 28)
	}
	// Nothing to reset before the first login exists.
	w.visible(idLoginReset, w.unlocked || !setup)
	pInvalidateRect.Call(w.hwnd, 0, 1)
}

// refreshFront sets the login page's labels.
func (w *mainWindow) refreshFront() {
	T := w.T
	if w.app.host.hasLogin() {
		w.setText(idFrontTitle, T("Mag-login", "Log in"))
		w.setText(idFrontHint, T("Ilagay ang login ng PC na ito para makita ang QR code at mga setting.",
			"Enter this PC's login to see the QR code and settings."))
		w.setText(idFrontGo, T("Mag-login", "Log in"))
	} else {
		w.setText(idFrontTitle, T("Gumawa ng login", "Create a login"))
		w.setText(idFrontHint, T("Ito rin ang hihingin sa bawat phone o browser na titingin sa PC na ito.",
			"Every phone or browser that views this PC will be asked for it too."))
		w.setText(idFrontGo, T("Gawin ang login", "Create login"))
	}
	w.setText(idUserLabel, "Username")
	w.setText(idPassLabel, "Password")
	w.setText(idPass2Label, T("Ulitin ang password", "Repeat password"))
	w.setText(idFrontErr, w.frontError())
}

func (w *mainWindow) frontError() string {
	T := w.T
	switch w.frontErr {
	case "":
		return ""
	case "bad":
		return T("Mali ang username o password.", "Wrong username or password.")
	case "locked":
		return T("Masyadong maraming maling subok. Maghintay ng 5 minuto.", "Too many wrong attempts. Wait 5 minutes.")
	case "invalid":
		return T("Username: 3–32 na letra. Password: 8 pataas.", "Username: 3–32 characters. Password: 8 or more.")
	case "empty":
		return T("Ilagay ang username at password.", "Enter the username and password.")
	case "mismatch":
		return T("Hindi magkapareho ang password.", "The passwords don't match.")
	case "exists":
		return T("May login na ang PC na ito. Mag-login na lang.", "This PC already has a login. Please log in.")
	}
	return T("Hindi na-save ang login. Subukan ulit.", "The login could not be saved. Try again.")
}

// submitFront handles the login page's button (or Enter).
func (w *mainWindow) submitFront() {
	if w.unlocked {
		return
	}
	h := w.app.host
	user, pass := w.getText(idUser), w.getText(idPass)
	var err error
	switch {
	case user == "" || pass == "":
		err = errors.New("empty")
	case h.hasLogin():
		err = h.checkLogin(user, pass, time.Now())
	case pass != w.getText(idPass2):
		err = errors.New("mismatch")
	default:
		err = h.createLogin(user, pass)
		if err == nil {
			logf("login created at the PC")
			h.kickUnsigned()
		}
	}
	w.setText(idPass, "")
	w.setText(idPass2, "")
	if err != nil {
		w.frontErr = err.Error()
		w.applyPage() // the login may have been created from a phone meanwhile
		w.refresh()
		pSetFocus.Call(w.ctl[idPass])
		return
	}
	w.frontErr = ""
	w.unlocked = true
	w.applyPage()
	w.refresh()
	pSetFocus.Call(w.ctl[idQR])
}

// lock returns to the login page and closes the QR window.
func (w *mainWindow) lock() {
	w.unlocked, w.resetArmed, w.frontErr = false, false, ""
	w.setText(idPass, "")
	w.setText(idPass2, "")
	w.closeQR()
	w.applyPage()
	w.refresh()
}

func (w *mainWindow) hide() {
	w.closeQR() // first: it shows the pairing password
	pShowWindow.Call(w.hwnd, swHide)
	w.lock()
}

func (w *mainWindow) closeQR() {
	if w.qrHwnd != 0 {
		pDestroyWindow.Call(w.qrHwnd)
	}
}
