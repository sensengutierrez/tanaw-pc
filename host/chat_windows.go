//go:build windows

package main

import (
	"sync"
	"syscall"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

// A small always-on-top popup shown on the PC when the person remoting it sends
// a chat message. Bench asked for this on purpose: it is a visible message to
// whoever is at the PC, not a hidden channel.

const (
	smCYScreen   = 1
	dtWordBreak  = 0x10
	dtNoPrefix   = 0x800
	wmLButtonDn  = 0x0201
	chatW        = 460
	chatH        = 150
	chatHideSecs = 10
)

var (
	chatOnce     sync.Once
	chatHwnd     uintptr
	chatBrush    uintptr
	chatFont     uintptr
	chatMu       sync.Mutex
	chatText     string
	chatDeadline time.Time
	chatShown    bool
	chatDraw     []uint16
)

// showChatMessage displays msg on the PC. Safe to call from any goroutine.
func showChatMessage(msg string) {
	msg = sanitizeChat(msg)
	if msg == "" {
		return
	}
	chatMu.Lock()
	chatText = "Mensahe mula sa phone:\n" + msg
	chatDeadline = time.Now().Add(chatHideSecs * time.Second)
	chatMu.Unlock()
	chatOnce.Do(func() { go chatThread() })
}

// sanitizeChat trims control characters (except newline) and caps the length so
// a malformed message can't break the popup.
func sanitizeChat(s string) string {
	if len(s) > 500 {
		s = s[:500]
	}
	out := make([]rune, 0, len(s))
	for _, r := range s {
		if r == '\n' || r == '\t' || r >= 0x20 {
			out = append(out, r)
		}
	}
	return string(out)
}

func chatThread() {
	defer func() { _ = recover() }()

	instance := windows.Handle(0)
	className, _ := windows.UTF16PtrFromString("TanawPCChat")
	cursor, _, _ := pLoadCursor.Call(0, 32512 /* IDC_ARROW */)
	chatBrush, _, _ = pCreateSolidBrush.Call(0x00EB6325) // BGR of brandBlue (37,99,235)
	chatFont, _, _ = pCreateFont.Call(
		^uintptr(19), 0, 0, 0, 600, 0, 0, 0, 1, 0, 0, 0, 0,
		uintptr(unsafe.Pointer(mustUTF16("Segoe UI"))),
	)

	wc := wndClassEx{
		cbSize:        uint32(unsafe.Sizeof(wndClassEx{})),
		lpfnWndProc:   syscall.NewCallback(chatWndProc),
		hInstance:     instance,
		hCursor:       windows.Handle(cursor),
		hbrBackground: windows.Handle(chatBrush),
		lpszClassName: className,
	}
	if r, _, _ := pRegisterClassEx.Call(uintptr(unsafe.Pointer(&wc))); r == 0 {
		return
	}

	sx, _, _ := pGetSystemMetric.Call(smCXScreen)
	sy, _, _ := pGetSystemMetric.Call(smCYScreen)
	x := int32(sx) - chatW - 24
	y := int32(sy) - chatH - 64
	hwnd, _, _ := pCreateWindowEx.Call(
		wsExTopmost|wsExToolWindow|wsExNoActivate,
		uintptr(unsafe.Pointer(className)),
		uintptr(unsafe.Pointer(mustUTF16("TanawPC"))),
		wsPopup,
		uintptr(x), uintptr(y), chatW, chatH,
		0, 0, uintptr(instance), 0,
	)
	if hwnd == 0 {
		return
	}
	chatHwnd = hwnd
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

func chatWndProc(hwnd uintptr, message uintptr, wParam, lParam uintptr) uintptr {
	switch message {
	case wmTimer:
		refreshChat(hwnd)
		return 0
	case wmPaint:
		paintChat(hwnd)
		return 0
	case wmLButtonDn:
		// Click to dismiss.
		chatMu.Lock()
		chatDeadline = time.Time{}
		chatMu.Unlock()
		pShowWindow.Call(hwnd, swHide)
		chatShown = false
		return 0
	}
	r, _, _ := pDefWindowProc.Call(hwnd, message, wParam, lParam)
	return r
}

func refreshChat(hwnd uintptr) {
	chatMu.Lock()
	text := chatText
	deadline := chatDeadline
	chatMu.Unlock()
	want := text != "" && time.Now().Before(deadline)
	if want != chatShown {
		chatShown = want
		if want {
			pSetWindowPos.Call(hwnd, hwndTopmost, 0, 0, 0, 0, swpNoMove|swpNoSize|swpNoActivate)
			pShowWindow.Call(hwnd, swShowNoAct)
		} else {
			pShowWindow.Call(hwnd, swHide)
		}
	}
	if want {
		pSetWindowPos.Call(hwnd, hwndTopmost, 0, 0, 0, 0, swpNoMove|swpNoSize|swpNoActivate)
		chatDraw = mustUTF16Slice(text)
		pInvalidateRect.Call(hwnd, 0, 1)
	}
}

func paintChat(hwnd uintptr) {
	var ps paintStruct
	hdc, _, _ := pBeginPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
	if hdc == 0 {
		return
	}
	full := rect{0, 0, chatW, chatH}
	pFillRect.Call(hdc, uintptr(unsafe.Pointer(&full)), chatBrush)
	pSetBkMode.Call(hdc, transparent)
	pSetTextColor.Call(hdc, 0x00FFFFFF)
	if chatFont != 0 {
		pSelectObject.Call(hdc, chatFont)
	}
	if len(chatDraw) > 0 {
		r := rect{16, 14, chatW - 16, chatH - 14}
		pDrawText.Call(hdc, uintptr(unsafe.Pointer(&chatDraw[0])), ^uintptr(0),
			uintptr(unsafe.Pointer(&r)), dtWordBreak|dtNoPrefix)
	}
	pEndPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
}
