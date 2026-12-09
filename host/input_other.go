//go:build !windows

package main

import "image"

// applyInput is a no-op off Windows (the host only runs on Windows).
func applyInput(m map[string]any, bounds image.Rectangle) {}
