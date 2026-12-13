package main

import (
	"image"
	"image/color"
)

// Arrow outline with the hotspot (click point) at the tip (0,0). The screen
// capture does not include the mouse cursor, so we draw a clear pointer here —
// every viewer (phone or PC) then sees exactly where a click will land.
var cursorShape = [][2]float64{
	{0, 0}, {0, 16}, {4, 12}, {7, 19}, {10, 18}, {6, 11}, {12, 11},
}

// drawCursor paints a white, black-outlined arrow onto img with its tip at
// (cx, cy), in img pixels. It is a no-op when the point is off-image.
func drawCursor(img *image.RGBA, cx, cy int) {
	if cx < 0 || cy < 0 {
		return
	}
	const scale = 1.6 // a bit larger than a real cursor so it reads on a phone
	pts := make([]image.Point, len(cursorShape))
	for i, p := range cursorShape {
		pts[i] = image.Point{cx + int(p[0]*scale), cy + int(p[1]*scale)}
	}
	white := color.RGBA{255, 255, 255, 255}
	black := color.RGBA{0, 0, 0, 255}
	fillPolygon(img, pts, white)
	// Outline so it stays visible over light and dark areas.
	for i := 0; i < len(pts); i++ {
		drawLine(img, pts[i], pts[(i+1)%len(pts)], black)
	}
}

// fillPolygon fills a simple polygon by scanlines.
func fillPolygon(img *image.RGBA, pts []image.Point, col color.RGBA) {
	minY, maxY := pts[0].Y, pts[0].Y
	for _, p := range pts {
		if p.Y < minY {
			minY = p.Y
		}
		if p.Y > maxY {
			maxY = p.Y
		}
	}
	b := img.Bounds()
	if minY < b.Min.Y {
		minY = b.Min.Y
	}
	if maxY >= b.Max.Y {
		maxY = b.Max.Y - 1
	}
	for y := minY; y <= maxY; y++ {
		var xs []float64
		n := len(pts)
		for i := 0; i < n; i++ {
			a, c := pts[i], pts[(i+1)%n]
			if (a.Y <= y && c.Y > y) || (c.Y <= y && a.Y > y) {
				t := float64(y-a.Y) / float64(c.Y-a.Y)
				xs = append(xs, float64(a.X)+t*float64(c.X-a.X))
			}
		}
		if len(xs) < 2 {
			continue
		}
		// Sort the (usually two) crossings and fill between pairs.
		for i := 0; i < len(xs); i++ {
			for j := i + 1; j < len(xs); j++ {
				if xs[j] < xs[i] {
					xs[i], xs[j] = xs[j], xs[i]
				}
			}
		}
		for i := 0; i+1 < len(xs); i += 2 {
			x0, x1 := int(xs[i]), int(xs[i+1])
			if x0 < b.Min.X {
				x0 = b.Min.X
			}
			if x1 >= b.Max.X {
				x1 = b.Max.X - 1
			}
			for x := x0; x <= x1; x++ {
				img.SetRGBA(x, y, col)
			}
		}
	}
}

// drawLine draws a 1px line (Bresenham) clipped to the image.
func drawLine(img *image.RGBA, a, b image.Point, col color.RGBA) {
	dx := abs(b.X - a.X)
	dy := -abs(b.Y - a.Y)
	sx := 1
	if a.X > b.X {
		sx = -1
	}
	sy := 1
	if a.Y > b.Y {
		sy = -1
	}
	err := dx + dy
	x, y := a.X, a.Y
	bnd := img.Bounds()
	for {
		if (image.Point{x, y}).In(bnd) {
			img.SetRGBA(x, y, col)
		}
		if x == b.X && y == b.Y {
			break
		}
		e2 := 2 * err
		if e2 >= dy {
			err += dy
			x += sx
		}
		if e2 <= dx {
			err += dx
			y += sy
		}
	}
}

func abs(v int) int {
	if v < 0 {
		return -v
	}
	return v
}
