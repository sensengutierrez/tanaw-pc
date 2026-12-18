//go:build !windows

package main

import "image"

// applyInput is a no-op off Windows (the host only runs on Windows).
func applyInput(m map[string]any, bounds image.Rectangle) {}

// releaseHeldKeys is a no-op off Windows.
func releaseHeldKeys() {}

// inputTarget is unknown off Windows.
func inputTarget() (fg string, block string) { return "", "" }

// isElevated is always false off Windows.
func isElevated() bool { return false }
