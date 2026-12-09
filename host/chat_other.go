//go:build !windows

package main

// showChatMessage is a no-op off Windows (the host only runs on Windows).
func showChatMessage(msg string) {}
