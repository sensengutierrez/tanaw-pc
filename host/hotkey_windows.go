//go:build windows

package main

import (
	"sync"
	"sync/atomic"
	"syscall"
	"unsafe"

	"golang.org/x/sys/windows"
)

// A global "open the window" hotkey. Because TanawPC has no tray icon, the user
// can bring its window back from anywhere by holding Ctrl and typing a short
// digit sequence (default 5253). We watch the keyboard with a low-level hook
// and look only at whether Ctrl is down and which digit was pressed: we match
// the configured sequence and open the window, and keep nothing else. It is not
// a key logger — no keystroke is stored, written or sent; a non-digit simply
// resets the match.
//
// A low-level keyboard hook delivers its callbacks on the thread that set it,
// so it must be installed from the thread that runs the window's message loop
// (runUI). We never swallow a key (always pass it on with CallNextHookEx).

const (
	whKeyboardLL = 13
	wmKeyDown    = 0x0100
	wmSysKeyDown = 0x0104
	wmKeyUp      = 0x0101
	wmSysKeyUp   = 0x0105
	vkControl    = 0x11
	vkLControl   = 0xA2
	vkRControl   = 0xA3
)

var (
	pSetWindowsHookEx   = u32.NewProc("SetWindowsHookExW")
	pCallNextHookEx     = u32.NewProc("CallNextHookEx")
	pUnhookWindowsHookE = u32.NewProc("UnhookWindowsHookEx")
	pGetModuleHandleW   = windows.NewLazySystemDLL("kernel32.dll").NewProc("GetModuleHandleW")

	hookHandle uintptr
	hookTarget uintptr      // window to PostMessage(wmAppShow) when matched
	hookSeq    atomic.Value // the target digit sequence, e.g. "5253"
	hookCtrl   bool         // Ctrl currently held (tracked from the hook)
	hookTyped  string       // digits typed so far while Ctrl held
	hookOnce   sync.Once
)

type kbdLLHookStruct struct {
	vkCode      uint32
	scanCode    uint32
	flags       uint32
	time        uint32
	dwExtraInfo uintptr
}

// setHotkeySeq arms (or re-arms) the Ctrl+digits sequence. Installs the hook on
// first use. Called from the window's message-loop thread.
func setHotkeySeq(target uintptr, seq string) {
	hookTarget = target
	hookSeq.Store(sanitizeHotkey(seq))
	hookTyped = ""
	hookOnce.Do(func() {
		mod, _, _ := pGetModuleHandleW.Call(0)
		h, _, _ := pSetWindowsHookEx.Call(whKeyboardLL,
			syscall.NewCallback(keyboardHook), mod, 0)
		if h == 0 {
			logf("hotkey: could not install keyboard hook; Ctrl+digits won't open the window")
			return
		}
		hookHandle = h
	})
}

func keyboardHook(nCode int32, wParam, lParam uintptr) uintptr {
	if nCode >= 0 {
		k := (*kbdLLHookStruct)(unsafe.Pointer(lParam))
		switch wParam {
		case wmKeyDown, wmSysKeyDown:
			onHotkeyKeyDown(k.vkCode)
		case wmKeyUp, wmSysKeyUp:
			if k.vkCode == vkControl || k.vkCode == vkLControl || k.vkCode == vkRControl {
				hookCtrl = false
				hookTyped = ""
			}
		}
	}
	r, _, _ := pCallNextHookEx.Call(0, uintptr(nCode), wParam, lParam)
	return r
}

func onHotkeyKeyDown(vk uint32) {
	if vk == vkControl || vk == vkLControl || vk == vkRControl {
		hookCtrl = true
		return
	}
	if !hookCtrl {
		hookTyped = ""
		return
	}
	if vk < '0' || vk > '9' { // not a digit: the sequence breaks
		hookTyped = ""
		return
	}
	seq, _ := hookSeq.Load().(string)
	if seq == "" {
		return
	}
	hookTyped += string(rune(vk))
	if len(hookTyped) > len(seq) {
		hookTyped = hookTyped[len(hookTyped)-len(seq):]
	}
	if hookTyped == seq {
		hookTyped = ""
		if hookTarget != 0 {
			pPostMessage.Call(hookTarget, wmAppShow, 0, 0)
		}
	}
}
