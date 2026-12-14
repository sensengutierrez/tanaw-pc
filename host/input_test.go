package main

import (
	"image"
	"testing"
)

// A move/click at the centre of the monitor lands at its centre pixel.
func TestInputPointCentre(t *testing.T) {
	b := image.Rect(0, 0, 1920, 1080)
	px, py, ok := inputPoint(map[string]any{"x": 0.5, "y": 0.5}, b)
	if !ok {
		t.Fatal("expected ok")
	}
	if px != 960 || py != 540 {
		t.Fatalf("centre = (%d,%d), want (960,540)", px, py)
	}
}

// Coordinates past the edges clamp to the monitor, and an offset monitor
// (second screen) is honoured via bounds.Min.
func TestInputPointClampAndOffset(t *testing.T) {
	b := image.Rect(1920, 0, 1920+1280, 720) // a second monitor to the right
	px, py, ok := inputPoint(map[string]any{"x": -0.5, "y": 2.0}, b)
	if !ok {
		t.Fatal("expected ok")
	}
	if px != 1920 {
		t.Fatalf("x clamp = %d, want 1920 (left edge of the monitor)", px)
	}
	if py != 720 {
		t.Fatalf("y clamp = %d, want 720 (bottom edge)", py)
	}
}

// A message without x/y (scroll, key, text) is not a point.
func TestInputPointNoCoords(t *testing.T) {
	if _, _, ok := inputPoint(map[string]any{"dy": 120.0}, image.Rect(0, 0, 100, 100)); ok {
		t.Fatal("scroll message should not yield a point")
	}
}

// The regression guard for Bench's "remotes once then freezes" report: feeding a
// long, uninterrupted stream of move messages (as a one-finger cursor-drag does)
// must decode every one, independently and identically — the 500th move maps
// exactly like the 1st. Any hidden per-call state would show up as a mismatch.
func TestManyMovesAreStateless(t *testing.T) {
	b := image.Rect(100, 200, 100+1600, 200+900)
	const n = 500
	for i := 0; i < n; i++ {
		x := float64(i) / float64(n-1) // sweep left→right across the screen
		y := float64(n-1-i) / float64(n-1)
		px, py, ok := inputPoint(map[string]any{"x": x, "y": y}, b)
		if !ok {
			t.Fatalf("move %d: not ok", i)
		}
		wantX := b.Min.X + int(x*float64(b.Dx()))
		wantY := b.Min.Y + int(y*float64(b.Dy()))
		if px != wantX || py != wantY {
			t.Fatalf("move %d: got (%d,%d), want (%d,%d)", i, px, py, wantX, wantY)
		}
	}
	// And a move back to the exact first point decodes to the exact first pixel,
	// proving nothing drifted over the stream.
	px0, py0, _ := inputPoint(map[string]any{"x": 0.0, "y": 1.0}, b)
	if px0 != b.Min.X || py0 != b.Min.Y+b.Dy() {
		t.Fatalf("replayed first point = (%d,%d), want (%d,%d)", px0, py0, b.Min.X, b.Min.Y+b.Dy())
	}
}
