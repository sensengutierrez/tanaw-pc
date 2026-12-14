//go:build !windows

package main

// appInfo is one running application window the viewer can see and close.
// Mirrors the Windows definition so the rest of the package compiles on Linux
// (CI runs go test / go vet on a non-windows build).
type appInfo struct {
	PID   uint32 `json:"pid"`
	Title string `json:"title"`
	Proc  string `json:"proc"`
}

// listApps returns nothing off Windows; the task manager is Windows-only.
func listApps() []appInfo { return nil }

// killApp is a no-op off Windows.
func killApp(pid uint32) error { return nil }
