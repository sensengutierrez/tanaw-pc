package main

import "image"

// clampF keeps v within [lo, hi].
func clampF(v, lo, hi float64) float64 {
	if v < lo {
		return lo
	}
	if v > hi {
		return hi
	}
	return v
}

// inputPoint maps a remote-control message's normalized x,y (each a 0..1
// fraction of the watched monitor) to an absolute pixel inside bounds. It is
// pure and stateless — every call stands on its own, so a long stream of
// move/click messages is handled identically to the first one. Returns ok=false
// when either coordinate is missing (e.g. a scroll or key message).
func inputPoint(m map[string]any, bounds image.Rectangle) (px, py int, ok bool) {
	x, okx := m["x"].(float64)
	y, oky := m["y"].(float64)
	if !okx || !oky {
		return 0, 0, false
	}
	x = clampF(x, 0, 1)
	y = clampF(y, 0, 1)
	px = bounds.Min.X + int(x*float64(bounds.Dx()))
	py = bounds.Min.Y + int(y*float64(bounds.Dy()))
	return px, py, true
}
