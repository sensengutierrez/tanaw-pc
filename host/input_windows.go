//go:build windows

package main

import (
	"image"
	"sync"
	"time"
	"unicode/utf16"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	inUser32            = windows.NewLazySystemDLL("user32.dll")
	pSendInput          = inUser32.NewProc("SendInput")
	pGetSystemMetricsIn = inUser32.NewProc("GetSystemMetrics")
	pVkKeyScanW         = inUser32.NewProc("VkKeyScanW")
	pMapVirtualKeyW     = inUser32.NewProc("MapVirtualKeyW")
)

const (
	inputMouse    = 0
	inputKeyboard = 1

	meMove        = 0x0001
	meLeftDown    = 0x0002
	meLeftUp      = 0x0004
	meRightDown   = 0x0008
	meRightUp     = 0x0010
	meMiddleDown  = 0x0020
	meMiddleUp    = 0x0040
	meWheel       = 0x0800
	meHWheel      = 0x1000
	meAbsolute    = 0x8000
	meVirtualDesk = 0x4000

	keKeyUp    = 0x0002
	keExtended = 0x0001
	keScanCode = 0x0008
	keUnicode  = 0x0004

	smXVirtualScreen  = 76
	smYVirtualScreen  = 77
	smCXVirtualScreen = 78
	smCYVirtualScreen = 79
)

// rawInput mirrors Win32 INPUT. The union payload is [4]uint64 so the struct is
// 8-byte aligned (the keyboard/mouse structs end in a pointer-sized field) and
// its total size matches INPUT (40 bytes on amd64) for the SendInput cbSize.
type rawInput struct {
	typ  uint32
	_    uint32
	data [4]uint64
}

type mouseInput struct {
	dx, dy      int32
	mouseData   uint32
	dwFlags     uint32
	time        uint32
	dwExtraInfo uintptr
}

type keybdInput struct {
	wVk         uint16
	wScan       uint16
	dwFlags     uint32
	time        uint32
	dwExtraInfo uintptr
}

func sysMetric(i uintptr) int32 {
	r, _, _ := pGetSystemMetricsIn.Call(i)
	return int32(r)
}

func sendInputs(ins []rawInput) {
	if len(ins) == 0 {
		return
	}
	pSendInput.Call(uintptr(len(ins)), uintptr(unsafe.Pointer(&ins[0])), unsafe.Sizeof(ins[0]))
}

func mouseEvent(flags uint32, dx, dy int32, data uint32) rawInput {
	var in rawInput
	in.typ = inputMouse
	mi := (*mouseInput)(unsafe.Pointer(&in.data[0]))
	mi.dx, mi.dy, mi.mouseData, mi.dwFlags = dx, dy, data, flags
	return in
}

func keyEventVK(vk uint16, up bool) rawInput {
	return keyEvent(vk, up, false)
}

// extendedVK are keys that live on the "extended" part of the keyboard; their
// scan codes need KEYEVENTF_EXTENDEDKEY or games read them as numpad keys.
var extendedVK = map[uint16]bool{
	0x21: true, 0x22: true, 0x23: true, 0x24: true, // pgup pgdn end home
	0x25: true, 0x26: true, 0x27: true, 0x28: true, // arrows
	0x2D: true, 0x2E: true, 0x5B: true, 0x5C: true, 0x5D: true, // ins del win apps
	0x6F: true, 0x90: true, 0x2C: true, // numpad / numlock prtscr
}

// keyEvent builds a key press/release that carries both the virtual-key and
// its hardware scan code. Many games (DirectInput / raw input) read only the
// scan code, so a VK-only event never reaches them. With scanOnly the event is
// sent as a pure scan-code key (KEYEVENTF_SCANCODE), the way a real keyboard
// does — used for the game pad's held keys.
func keyEvent(vk uint16, up, scanOnly bool) rawInput {
	var in rawInput
	in.typ = inputKeyboard
	ki := (*keybdInput)(unsafe.Pointer(&in.data[0]))
	ki.wVk = vk
	sc, _, _ := pMapVirtualKeyW.Call(uintptr(vk), 0) // MAPVK_VK_TO_VSC
	ki.wScan = uint16(sc)
	var fl uint32
	if extendedVK[vk] {
		fl |= keExtended
	}
	if scanOnly && sc != 0 {
		fl |= keScanCode
		ki.wVk = 0
	}
	if up {
		fl |= keKeyUp
	}
	ki.dwFlags = fl
	return in
}

// held tracks keys the viewer is holding down (game pad), so they can all be
// released if the viewer leaves or the link drops mid-press — otherwise the
// game character would keep walking forever.
var (
	heldMu sync.Mutex
	held   = map[uint16]bool{}
)

// releaseHeldKeys lets go of every key still held by a viewer.
func releaseHeldKeys() {
	heldMu.Lock()
	var ins []rawInput
	for vk := range held {
		ins = append(ins, keyEvent(vk, true, true))
	}
	held = map[uint16]bool{}
	heldMu.Unlock()
	sendInputs(ins)
}

func keyEventUnicode(u uint16, up bool) rawInput {
	var in rawInput
	in.typ = inputKeyboard
	ki := (*keybdInput)(unsafe.Pointer(&in.data[0]))
	ki.wScan = u
	ki.dwFlags = keUnicode
	if up {
		ki.dwFlags |= keKeyUp
	}
	return in
}

// absXY maps a screen pixel to the 0..65535 range SendInput wants for an
// absolute move across the whole virtual desktop (all monitors).
func absXY(px, py int32) (int32, int32) {
	vx, vy := sysMetric(smXVirtualScreen), sysMetric(smYVirtualScreen)
	vw, vh := sysMetric(smCXVirtualScreen), sysMetric(smCYVirtualScreen)
	if vw < 2 {
		vw = 2
	}
	if vh < 2 {
		vh = 2
	}
	return (px - vx) * 65535 / (vw - 1), (py - vy) * 65535 / (vh - 1)
}

var modVK = map[string]uint16{"ctrl": 0x11, "control": 0x11, "alt": 0x12, "shift": 0x10, "win": 0x5B, "meta": 0x5B}

var namedVK = map[string]uint16{
	"enter": 0x0D, "return": 0x0D, "backspace": 0x08, "back": 0x08, "tab": 0x09,
	"escape": 0x1B, "esc": 0x1B, "space": 0x20, "delete": 0x2E, "del": 0x2E,
	"insert": 0x2D, "home": 0x24, "end": 0x23, "pageup": 0x21, "pagedown": 0x22,
	"left": 0x25, "up": 0x26, "right": 0x27, "down": 0x28,
	"printscreen": 0x2C, "prtscr": 0x2C, "capslock": 0x14, "caps": 0x14,
	"pause": 0x13, "scrolllock": 0x91, "numlock": 0x90, "menu": 0x5D, "apps": 0x5D,
	"f1": 0x70, "f2": 0x71, "f3": 0x72, "f4": 0x73, "f5": 0x74, "f6": 0x75,
	"f7": 0x76, "f8": 0x77, "f9": 0x78, "f10": 0x79, "f11": 0x7A, "f12": 0x7B,
}

// vkFor resolves a key name to a virtual-key code. Single printable characters
// go through VkKeyScanW so combos like Ctrl+C work regardless of layout.
func vkFor(k string) (uint16, bool) {
	if k == "" {
		return 0, false
	}
	if vk, ok := namedVK[k]; ok {
		return vk, true
	}
	if vk, ok := modVK[k]; ok {
		return vk, true
	}
	r := []rune(k)
	if len(r) == 1 {
		res, _, _ := pVkKeyScanW.Call(uintptr(uint16(r[0])))
		if int16(res) == -1 {
			return 0, false
		}
		return uint16(res) & 0xFF, true
	}
	return 0, false
}

// vkForChar maps a character to the virtual-key + whether Shift is needed to
// type it on the current layout. ok is false when the character needs Ctrl/Alt
// (e.g. AltGr symbols) or the layout can't produce it with one key — the caller
// then falls back to Unicode injection.
func vkForChar(r rune) (vk uint16, shift bool, ok bool) {
	res, _, _ := pVkKeyScanW.Call(uintptr(uint16(r)))
	low := int16(res)
	if low == -1 {
		return 0, false, false
	}
	state := (res >> 8) & 0xFF
	if state&0x06 != 0 { // Ctrl or Alt required — let Unicode handle it
		return 0, false, false
	}
	return uint16(res) & 0xFF, state&0x01 != 0, true
}

func applyInput(m map[string]any, bounds image.Rectangle) {
	a, _ := m["a"].(string)
	fx := func(k string) (float64, bool) { v, ok := m[k].(float64); return v, ok }
	pt := func() (int32, int32, bool) {
		px, py, ok := inputPoint(m, bounds)
		return int32(px), int32(py), ok
	}
	// absPt turns the message's 0..1 point into the 0..65535 virtual-desktop
	// coordinate SendInput wants.
	absPt := func() (int32, int32, bool) {
		if px, py, ok := pt(); ok {
			ax, ay := absXY(px, py)
			return ax, ay, true
		}
		return 0, 0, false
	}
	const moveAbs = meMove | meAbsolute | meVirtualDesk
	switch a {
	case "move":
		if ax, ay, ok := absPt(); ok {
			sendInputs([]rawInput{mouseEvent(moveAbs, ax, ay, 0)})
		}
	case "down", "up", "click", "double":
		// Every button event carries the absolute position with MOVE|ABSOLUTE, so
		// Windows positions the cursor AND presses atomically — the earlier design
		// moved in one SendInput then pressed with dx=dy=0 in another, which on the
		// real PC left the click landing at a stale spot or being dropped (cursor
		// moved but nothing clicked). Press and release go in separate SendInput
		// calls so they get distinct timestamps, and a short gap lets the target
		// app register a real click.
		ax, ay, ok := absPt()
		if !ok {
			return
		}
		dn, up := meLeftDown, meLeftUp
		switch s, _ := m["b"].(string); s {
		case "right":
			dn, up = meRightDown, meRightUp
		case "middle":
			dn, up = meMiddleDown, meMiddleUp
		}
		press := func() { sendInputs([]rawInput{mouseEvent(moveAbs|uint32(dn), ax, ay, 0)}) }
		release := func() { sendInputs([]rawInput{mouseEvent(moveAbs|uint32(up), ax, ay, 0)}) }
		switch a {
		case "down":
			press()
		case "up":
			release()
		case "click":
			press()
			time.Sleep(20 * time.Millisecond)
			release()
		case "double":
			press()
			time.Sleep(20 * time.Millisecond)
			release()
			time.Sleep(40 * time.Millisecond)
			press()
			time.Sleep(20 * time.Millisecond)
			release()
		}
	case "scroll":
		var ins []rawInput
		if dy, ok := fx("dy"); ok && dy != 0 {
			ins = append(ins, mouseEvent(meWheel, 0, 0, uint32(int32(dy))))
		}
		if dx, ok := fx("dx"); ok && dx != 0 {
			ins = append(ins, mouseEvent(meHWheel, 0, 0, uint32(int32(dx))))
		}
		sendInputs(ins)
	case "text":
		s, _ := m["s"].(string)
		var ins []rawInput
		for _, r := range s {
			// Prefer a real keypress (VK, with Shift when the layout needs it): games
			// and many apps accept a keypress but ignore synthetic Unicode input, which
			// is why typing used to "not appear". Fall back to Unicode for anything the
			// current layout can't produce with a single (optionally shifted) key.
			if vk, shift, ok := vkForChar(r); ok {
				if shift {
					ins = append(ins, keyEventVK(0x10, false)) // Shift down
				}
				ins = append(ins, keyEventVK(vk, false), keyEventVK(vk, true))
				if shift {
					ins = append(ins, keyEventVK(0x10, true)) // Shift up
				}
			} else {
				for _, u := range utf16.Encode([]rune{r}) {
					ins = append(ins, keyEventUnicode(u, false), keyEventUnicode(u, true))
				}
			}
			if len(ins) >= 180 { // flush in chunks for long text
				sendInputs(ins)
				ins = ins[:0]
			}
		}
		sendInputs(ins)
	case "key":
		k, _ := m["k"].(string)
		vk, ok := vkFor(k)
		if !ok {
			return
		}
		if d, has := m["down"].(bool); has {
			// Explicit press or release, e.g. holding a modifier or a game
			// pad key. "game" sends it as a real scan-code key for games.
			game, _ := m["game"].(bool)
			heldMu.Lock()
			if d {
				held[vk] = true
			} else {
				delete(held, vk)
			}
			heldMu.Unlock()
			sendInputs([]rawInput{keyEvent(vk, !d, game)})
			return
		}
		// Tap: press any modifiers, tap the key, release modifiers in reverse.
		var mods []uint16
		if list, ok := m["mods"].([]any); ok {
			for _, it := range list {
				if name, ok := it.(string); ok {
					if mvk, ok := modVK[name]; ok {
						mods = append(mods, mvk)
					}
				}
			}
		}
		var ins []rawInput
		for _, mvk := range mods {
			ins = append(ins, keyEventVK(mvk, false))
		}
		ins = append(ins, keyEventVK(vk, false), keyEventVK(vk, true))
		for i := len(mods) - 1; i >= 0; i-- {
			ins = append(ins, keyEventVK(mods[i], true))
		}
		sendInputs(ins)
	}
}
