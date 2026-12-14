//go:build windows

package main

import (
	"path/filepath"
	"sort"
	"strings"
	"syscall"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	apUser32                    = windows.NewLazySystemDLL("user32.dll")
	pEnumWindows                = apUser32.NewProc("EnumWindows")
	pIsWindowVisible            = apUser32.NewProc("IsWindowVisible")
	pGetWindowTextW             = apUser32.NewProc("GetWindowTextW")
	pGetWindowTextLengthW       = apUser32.NewProc("GetWindowTextLengthW")
	pGetWindow                  = apUser32.NewProc("GetWindow")
	pGetWindowLongW             = apUser32.NewProc("GetWindowLongW")
	pGetWindowThreadProcessIdAp = apUser32.NewProc("GetWindowThreadProcessId")
)

const (
	gwOwner          = 4
	gwlExStyle       = ^uintptr(19) // -20 as uintptr
	procTerminate    = 0x0001
	procQueryLimited = 0x1000
	maxApps          = 60
	maxTitleLen      = 120
)

// appInfo is one running application window the viewer can see and close.
type appInfo struct {
	PID   uint32 `json:"pid"`
	Title string `json:"title"`
	Proc  string `json:"proc"`
}

// listApps returns the visible top-level application windows (like the taskbar),
// one per process, with the window title and executable name.
func listApps() []appInfo {
	byPID := map[uint32]*appInfo{}
	var order []uint32

	cb := syscall.NewCallback(func(hwnd uintptr, _ uintptr) uintptr {
		if r, _, _ := pIsWindowVisible.Call(hwnd); r == 0 {
			return 1
		}
		// Skip owned popups and tool windows — keep real app windows.
		if owner, _, _ := pGetWindow.Call(hwnd, gwOwner); owner != 0 {
			return 1
		}
		if ex, _, _ := pGetWindowLongW.Call(hwnd, gwlExStyle); ex&wsExToolWindow != 0 {
			return 1
		}
		n, _, _ := pGetWindowTextLengthW.Call(hwnd)
		if n == 0 {
			return 1
		}
		buf := make([]uint16, int(n)+1)
		pGetWindowTextW.Call(hwnd, uintptr(unsafe.Pointer(&buf[0])), uintptr(len(buf)))
		title := windows.UTF16ToString(buf)
		if strings.TrimSpace(title) == "" {
			return 1
		}
		var pid uint32
		pGetWindowThreadProcessIdAp.Call(hwnd, uintptr(unsafe.Pointer(&pid)))
		if pid == 0 {
			return 1
		}
		if _, seen := byPID[pid]; !seen {
			if len([]rune(title)) > maxTitleLen {
				title = string([]rune(title)[:maxTitleLen])
			}
			byPID[pid] = &appInfo{PID: pid, Title: title, Proc: processName(pid)}
			order = append(order, pid)
		}
		return 1
	})
	pEnumWindows.Call(cb, 0)

	out := make([]appInfo, 0, len(order))
	for _, pid := range order {
		out = append(out, *byPID[pid])
	}
	// Sort by executable then title for a stable, readable list.
	sort.Slice(out, func(i, j int) bool {
		if out[i].Proc != out[j].Proc {
			return strings.ToLower(out[i].Proc) < strings.ToLower(out[j].Proc)
		}
		return out[i].Title < out[j].Title
	})
	if len(out) > maxApps {
		out = out[:maxApps]
	}
	return out
}

// processName returns the executable's base name for a PID, or "".
func processName(pid uint32) string {
	h, err := windows.OpenProcess(procQueryLimited, false, pid)
	if err != nil {
		return ""
	}
	defer windows.CloseHandle(h)
	buf := make([]uint16, windows.MAX_PATH)
	size := uint32(len(buf))
	if err := windows.QueryFullProcessImageName(h, 0, &buf[0], &size); err != nil {
		return ""
	}
	return filepath.Base(windows.UTF16ToString(buf[:size]))
}

// killApp force-terminates a process by PID.
func killApp(pid uint32) error {
	h, err := windows.OpenProcess(procTerminate, false, pid)
	if err != nil {
		return err
	}
	defer windows.CloseHandle(h)
	return windows.TerminateProcess(h, 1)
}
