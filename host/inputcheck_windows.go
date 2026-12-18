//go:build windows

package main

import (
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	pGetForegroundWindow      = inUser32.NewProc("GetForegroundWindow")
	pGetWindowThreadProcessId = inUser32.NewProc("GetWindowThreadProcessId")
	pOpenInputDesktop         = inUser32.NewProc("OpenInputDesktop")
	pCloseDesktop             = inUser32.NewProc("CloseDesktop")
	pGetUserObjectInformation = inUser32.NewProc("GetUserObjectInformationW")
)

// inputTarget describes where remote keys/clicks land right now, so the phone
// can tell the user when they can't reach the game:
//   - fg: title of the window that has keyboard focus (keys go only there)
//   - block: "locked" when the PC is on the lock / sign-in screen, "admin" when
//     the focused app runs as administrator but TanawPC does not (Windows then
//     silently drops our input), or "" when input should get through.
func inputTarget() (fg string, block string) {
	if inputDesktopLocked() {
		return "", "locked"
	}
	hwnd, _, _ := pGetForegroundWindow.Call()
	if hwnd == 0 {
		return "", ""
	}
	buf := make([]uint16, 256)
	n, _, _ := pGetWindowTextW.Call(hwnd, uintptr(unsafe.Pointer(&buf[0])), uintptr(len(buf)))
	fg = windows.UTF16ToString(buf[:n])
	if !isElevated() && windowElevated(hwnd) {
		block = "admin"
	}
	return fg, block
}

// inputDesktopLocked reports whether the active input desktop is not the normal
// user desktop (lock screen, sign-in, UAC prompt). Input sent then never
// reaches the user's apps.
func inputDesktopLocked() bool {
	const desktopReadObjects = 0x0001
	d, _, _ := pOpenInputDesktop.Call(0, 0, desktopReadObjects)
	if d == 0 {
		return true // the secure desktop refuses to open for us
	}
	defer pCloseDesktop.Call(d)
	buf := make([]uint16, 64)
	var need uint32
	r, _, _ := pGetUserObjectInformation.Call(d, 2 /* UOI_NAME */, uintptr(unsafe.Pointer(&buf[0])),
		uintptr(len(buf)*2), uintptr(unsafe.Pointer(&need)))
	if r == 0 {
		return false
	}
	return windows.UTF16ToString(buf) != "Default"
}

// windowElevated guesses whether the window's process runs elevated. If we
// can't even read its token, it is elevated or protected: either way a normal
// TanawPC can't send it input.
func windowElevated(hwnd uintptr) bool {
	var pid uint32
	pGetWindowThreadProcessId.Call(hwnd, uintptr(unsafe.Pointer(&pid)))
	if pid == 0 {
		return false
	}
	h, err := windows.OpenProcess(windows.PROCESS_QUERY_LIMITED_INFORMATION, false, pid)
	if err != nil {
		return true
	}
	defer windows.CloseHandle(h)
	var tok windows.Token
	if err := windows.OpenProcessToken(h, windows.TOKEN_QUERY, &tok); err != nil {
		return true
	}
	defer tok.Close()
	return tok.IsElevated()
}
