//go:build windows

package main

import (
	"sync"
	"sync/atomic"
	"syscall"
	"unsafe"

	"golang.org/x/sys/windows"
)

// A persistent on-screen badge shown the WHOLE time the webcam or microphone is
// streaming, so anyone sitting at the PC can see it is active — alongside the
// red tray state. This is a hard requirement: there is no hidden capture mode.

var (
	u32 = windows.NewLazySystemDLL("user32.dll")
	g32 = windows.NewLazySystemDLL("gdi32.dll")

	pRegisterClassEx = u32.NewProc("RegisterClassExW")
	pCreateWindowEx  = u32.NewProc("CreateWindowExW")
	pDefWindowProc   = u32.NewProc("DefWindowProcW")
	pShowWindow      = u32.NewProc("ShowWindow")
	pGetMessage      = u32.NewProc("GetMessageW")
	pTranslateMsg    = u32.NewProc("TranslateMessage")
	pDispatchMsg     = u32.NewProc("DispatchMessageW")
	pInvalidateRect  = u32.NewProc("InvalidateRect")
	pBeginPaint      = u32.NewProc("BeginPaint")
	pEndPaint        = u32.NewProc("EndPaint")
	pFillRect        = u32.NewProc("FillRect")
	pSetWindowPos    = u32.NewProc("SetWindowPos")
	pSetTimer        = u32.NewProc("SetTimer")
	pGetSystemMetric = u32.NewProc("GetSystemMetrics")
	pDrawText        = u32.NewProc("DrawTextW")
	pLoadCursor      = u32.NewProc("LoadCursorW")

	pCreateSolidBrush = g32.NewProc("CreateSolidBrush")
	pSetBkMode        = g32.NewProc("SetBkMode")
	pSetTextColor     = g32.NewProc("SetTextColor")
	pSelectObject     = g32.NewProc("SelectObject")
	pCreateFont       = g32.NewProc("CreateFontW")
)

const (
	wsPopup        = 0x80000000
	wsExTopmost    = 0x00000008
	wsExToolWindow = 0x00000080
	wsExNoActivate = 0x08000000
	swHide         = 0
	swShowNoAct    = 4
	wmPaint        = 0x000F
	wmTimer        = 0x0113
	hwndTopmost    = ^uintptr(0) // (HWND)-1
	swpNoMove      = 0x0002
	swpNoSize      = 0x0001
	swpNoActivate  = 0x0010
	smCXScreen     = 0
	dtCenter       = 0x1
	dtVCenter      = 0x4
	dtSingleLine   = 0x20
	transparent    = 1

	badgeW = 580
	badgeH = 46
)

var (
	badgeOnce  sync.Once
	badgeCam   atomic.Int32
	badgeMic   atomic.Int32
	badgeHwnd  uintptr
	badgeBrush uintptr
	badgeFont  uintptr
	badgeText  []uint16
	badgeShown bool
)

type wndClassEx struct {
	cbSize        uint32
	style         uint32
	lpfnWndProc   uintptr
	cbClsExtra    int32
	cbWndExtra    int32
	hInstance     windows.Handle
	hIcon         windows.Handle
	hCursor       windows.Handle
	hbrBackground windows.Handle
	lpszMenuName  *uint16
	lpszClassName *uint16
	hIconSm       windows.Handle
}

type rect struct{ left, top, right, bottom int32 }

type paintStruct struct {
	hdc         windows.Handle
	fErase      int32
	rcPaint     rect
	fRestore    int32
	fIncUpdate  int32
	rgbReserved [32]byte
}

type msgStruct struct {
	hwnd     windows.Handle
	message  uint32
	wParam   uintptr
	lParam   uintptr
	time     uint32
	pt       struct{ x, y int32 }
	lPrivate uint32
}

// setCaptureIndicator records the desired state; the badge thread (started on
// first use) picks it up on its next tick.
func setCaptureIndicator(cam, mic bool) {
	badgeCam.Store(b2i(cam))
	badgeMic.Store(b2i(mic))
	badgeOnce.Do(func() { go badgeThread() })
}

func b2i(b bool) int32 {
	if b {
		return 1
	}
	return 0
}

func badgeThread() {
	// This goroutine owns the window and its message loop for the whole process.
	// It never returns; we don't UnlockOSThread.
	defer func() { _ = recover() }() // never let a UI glitch crash the host

	instance := windows.Handle(0)
	className, _ := windows.UTF16PtrFromString("TanawPCBadge")
	cursor, _, _ := pLoadCursor.Call(0, 32512 /* IDC_ARROW */)
	badgeBrush, _, _ = pCreateSolidBrush.Call(0x002626DC) // COLORREF 0x00BBGGRR = brandRed
	badgeFont, _, _ = pCreateFont.Call(
		^uintptr(21), 0, 0, 0, 700 /* bold */, 0, 0, 0, 1 /* DEFAULT_CHARSET */, 0, 0, 0, 0,
		uintptr(unsafe.Pointer(mustUTF16("Segoe UI"))),
	)

	wc := wndClassEx{
		cbSize:        uint32(unsafe.Sizeof(wndClassEx{})),
		lpfnWndProc:   syscall.NewCallback(badgeWndProc),
		hInstance:     instance,
		hCursor:       windows.Handle(cursor),
		hbrBackground: windows.Handle(badgeBrush),
		lpszClassName: className,
	}
	if r, _, _ := pRegisterClassEx.Call(uintptr(unsafe.Pointer(&wc))); r == 0 {
		return
	}

	sx, _, _ := pGetSystemMetric.Call(smCXScreen)
	x := (int32(sx) - badgeW) / 2
	hwnd, _, _ := pCreateWindowEx.Call(
		wsExTopmost|wsExToolWindow|wsExNoActivate,
		uintptr(unsafe.Pointer(className)),
		uintptr(unsafe.Pointer(mustUTF16("TanawPC"))),
		wsPopup,
		uintptr(x), 8, badgeW, badgeH,
		0, 0, uintptr(instance), 0,
	)
	if hwnd == 0 {
		return
	}
	badgeHwnd = hwnd
	pSetTimer.Call(hwnd, 1, 200, 0)

	var m msgStruct
	for {
		r, _, _ := pGetMessage.Call(uintptr(unsafe.Pointer(&m)), 0, 0, 0)
		if int32(r) <= 0 {
			return
		}
		pTranslateMsg.Call(uintptr(unsafe.Pointer(&m)))
		pDispatchMsg.Call(uintptr(unsafe.Pointer(&m)))
	}
}

func badgeWndProc(hwnd uintptr, message uintptr, wParam, lParam uintptr) uintptr {
	switch message {
	case wmTimer:
		refreshBadge(hwnd)
		return 0
	case wmPaint:
		paintBadge(hwnd)
		return 0
	}
	r, _, _ := pDefWindowProc.Call(hwnd, message, wParam, lParam)
	return r
}

// refreshBadge shows/hides the window and updates its text when the capture
// state changes, and keeps it pinned on top.
func refreshBadge(hwnd uintptr) {
	cam := badgeCam.Load() == 1
	mic := badgeMic.Load() == 1
	want := cam || mic
	var text string
	switch {
	case cam && mic:
		text = "●  TanawPC: NAKIKITA ANG CAMERA at NARIRINIG ANG MIC mo ngayon"
	case cam:
		text = "●  TanawPC: NAKIKITA ANG CAMERA mo ngayon"
	case mic:
		text = "●  TanawPC: NARIRINIG ANG MIC mo ngayon"
	}
	if want != badgeShown {
		badgeShown = want
		if want {
			pSetWindowPos.Call(hwnd, hwndTopmost, 0, 0, 0, 0, swpNoMove|swpNoSize|swpNoActivate)
			pShowWindow.Call(hwnd, swShowNoAct)
		} else {
			pShowWindow.Call(hwnd, swHide)
		}
	}
	if want {
		// Re-assert topmost so nothing covers the indicator, and repaint the text.
		pSetWindowPos.Call(hwnd, hwndTopmost, 0, 0, 0, 0, swpNoMove|swpNoSize|swpNoActivate)
		badgeText = mustUTF16Slice(text)
		pInvalidateRect.Call(hwnd, 0, 1)
	}
}

func paintBadge(hwnd uintptr) {
	var ps paintStruct
	hdc, _, _ := pBeginPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
	if hdc == 0 {
		return
	}
	full := rect{0, 0, badgeW, badgeH}
	pFillRect.Call(hdc, uintptr(unsafe.Pointer(&full)), badgeBrush)
	pSetBkMode.Call(hdc, transparent)
	pSetTextColor.Call(hdc, 0x00FFFFFF) // white
	if badgeFont != 0 {
		pSelectObject.Call(hdc, badgeFont)
	}
	if len(badgeText) > 0 {
		r := rect{0, 0, badgeW, badgeH}
		pDrawText.Call(hdc, uintptr(unsafe.Pointer(&badgeText[0])), ^uintptr(0),
			uintptr(unsafe.Pointer(&r)), dtCenter|dtVCenter|dtSingleLine)
	}
	pEndPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
}

func mustUTF16(s string) *uint16 {
	p, _ := windows.UTF16PtrFromString(s)
	return p
}

func mustUTF16Slice(s string) []uint16 {
	u, _ := windows.UTF16FromString(s)
	return u
}
