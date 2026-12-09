package main

import (
	"bytes"
	"encoding/binary"
	"image"
	"image/color"
	"image/png"
	"math"
)

// Brand colours, shared by the icon and the QR code.
var (
	brandBlue = color.RGBA{37, 99, 235, 255}
	brandRed  = color.RGBA{220, 38, 38, 255}
	white     = color.RGBA{255, 255, 255, 255}
)

// makeIcon draws the tray icon (an eye) and wraps the PNG in an .ico container.
// watching=true paints it red so it is obvious someone is viewing the screen.
func makeIcon(watching bool) []byte {
	const n = 32
	bg := brandBlue
	if watching {
		bg = brandRed
	}
	img := image.NewRGBA(image.Rect(0, 0, n, n))
	for y := 0; y < n; y++ {
		for x := 0; x < n; x++ {
			fx, fy := float64(x)+0.5-n/2, float64(y)+0.5-n/2
			// rounded square
			dx, dy := math.Max(math.Abs(fx)-10, 0), math.Max(math.Abs(fy)-10, 0)
			if math.Hypot(dx, dy) > 6 {
				continue
			}
			c := bg
			// eye: intersection of two circles -> almond shape
			if math.Hypot(fx, fy-14) < 20 && math.Hypot(fx, fy+14) < 20 {
				c = white
				// iris
				if math.Hypot(fx, fy) < 6.3 {
					c = brandBlue
					// pupil as a 'play' triangle pointing right
					t := (fx + 4) / 7
					if fx >= -4 && fx <= 3 && math.Abs(fy) <= 4*(1-t) {
						c = white
					}
				}
			}
			// remote/live signal dot, top-right
			if math.Hypot(fx-8, fy+8) < 2.2 {
				c = white
			}
			img.SetRGBA(x, y, c)
		}
	}
	var p bytes.Buffer
	_ = png.Encode(&p, img)

	var ico bytes.Buffer
	w := func(v any) { _ = binary.Write(&ico, binary.LittleEndian, v) }
	w(uint16(0))     // reserved
	w(uint16(1))     // type: icon
	w(uint16(1))     // count
	ico.WriteByte(n) // width
	ico.WriteByte(n) // height
	ico.WriteByte(0) // palette
	ico.WriteByte(0) // reserved
	w(uint16(1))     // planes
	w(uint16(32))    // bpp
	w(uint32(p.Len()))
	w(uint32(6 + 16))
	ico.Write(p.Bytes())
	return ico.Bytes()
}
