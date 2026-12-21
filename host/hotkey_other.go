//go:build !windows

package main

// The open-window hotkey is Windows-only.
func setHotkeySeq(target uintptr, seq string) {}
