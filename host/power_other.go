//go:build !windows

package main

// powerAction is a no-op off Windows so the host compiles and tests on Linux CI.
func powerAction(mode string) {}
