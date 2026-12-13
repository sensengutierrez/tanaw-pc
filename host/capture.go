package main

import (
	"bytes"
	"encoding/binary"
	"errors"
	"hash/fnv"
	"image"
	"image/color"
	"image/jpeg"
	"math"
	"time"

	"github.com/kbinani/screenshot"
	"golang.org/x/image/draw"
)

// StreamSettings come from the viewer ("set" message).
type StreamSettings struct {
	MaxWidth int // frames are scaled down to at most this width
	Quality  int // JPEG quality 1-100
	FPS      int
	Monitor  int
}

func defaultSettings() StreamSettings {
	return StreamSettings{MaxWidth: 1280, Quality: 60, FPS: 8, Monitor: 0}
}

func (s *StreamSettings) clamp() {
	s.MaxWidth = clampInt(s.MaxWidth, 320, 3840)
	s.Quality = clampInt(s.Quality, 20, 90)
	s.FPS = clampInt(s.FPS, 1, 20)
	if s.Monitor < 0 {
		s.Monitor = 0
	}
}

func clampInt(v, lo, hi int) int {
	if v < lo {
		return lo
	}
	if v > hi {
		return hi
	}
	return v
}

var errScreenUnavailable = errors.New("screen unavailable")

// Capturer grabs one monitor and turns it into an encoded frame.
type Capturer struct {
	fake     bool
	lastHash uint64
	scaled   *image.RGBA
	start    time.Time
}

func monitorCount(fake bool) int {
	if fake {
		return 1
	}
	n := screenshot.NumActiveDisplays()
	if n < 1 {
		return 1
	}
	return n
}

// controlBounds returns the screen-pixel rectangle of the monitor the viewer is
// watching, so normalized input coordinates can be mapped back to real pixels.
func controlBounds(mon int) image.Rectangle {
	if mon < 0 || mon >= screenshot.NumActiveDisplays() {
		mon = 0
	}
	return screenshot.GetDisplayBounds(mon)
}

// Grab returns an encoded frame, or nil if the screen did not change since the last one.
func (c *Capturer) Grab(s StreamSettings, force bool) ([]byte, error) {
	var src *image.RGBA
	var bounds image.Rectangle
	var err error
	if c.fake {
		src, bounds = c.fakeScreen()
	} else {
		mon := s.Monitor
		if mon >= screenshot.NumActiveDisplays() {
			mon = 0
		}
		bounds = screenshot.GetDisplayBounds(mon)
		src, err = screenshot.CaptureRect(bounds)
		if err != nil || src == nil {
			return nil, errScreenUnavailable
		}
	}

	sw, sh := src.Bounds().Dx(), src.Bounds().Dy()
	if sw == 0 || sh == 0 {
		return nil, errScreenUnavailable
	}
	img := src
	dw, dh := sw, sh
	if sw > s.MaxWidth {
		dw = s.MaxWidth
		dh = int(math.Round(float64(sh) * float64(dw) / float64(sw)))
		if c.scaled == nil || c.scaled.Bounds().Dx() != dw || c.scaled.Bounds().Dy() != dh {
			c.scaled = image.NewRGBA(image.Rect(0, 0, dw, dh))
		}
		draw.ApproxBiLinear.Scale(c.scaled, c.scaled.Bounds(), src, src.Bounds(), draw.Src, nil)
		img = c.scaled
	}

	// Cursor position, scaled into frame coordinates (-1 when off this monitor).
	cx, cy := -1, -1
	if px, py, ok := cursorPos(); ok && !c.fake {
		if (image.Point{px, py}).In(bounds) {
			cx = (px - bounds.Min.X) * dw / sw
			cy = (py - bounds.Min.Y) * dh / sh
		}
	}

	h := hashImage(img) ^ uint64(cx)<<40 ^ uint64(cy)<<20 ^ uint64(s.Quality)
	if !force && h == c.lastHash {
		return nil, nil
	}
	c.lastHash = h

	// Paint the mouse cursor into the frame (the OS capture omits it) so the
	// viewer can see exactly where a click will land.
	if cx >= 0 && cy >= 0 {
		drawCursor(img, cx, cy)
	}

	var buf bytes.Buffer
	buf.Grow(9 + dw*dh/8)
	hdr := make([]byte, 9)
	hdr[0] = 1
	binary.BigEndian.PutUint16(hdr[1:], uint16(dw))
	binary.BigEndian.PutUint16(hdr[3:], uint16(dh))
	binary.BigEndian.PutUint16(hdr[5:], uint16(int16(cx)))
	binary.BigEndian.PutUint16(hdr[7:], uint16(int16(cy)))
	buf.Write(hdr)
	if err := jpeg.Encode(&buf, img, &jpeg.Options{Quality: s.Quality}); err != nil {
		return nil, err
	}
	return buf.Bytes(), nil
}

// hashImage samples every 7th pixel row-wise: cheap and good enough to skip identical frames.
func hashImage(img *image.RGBA) uint64 {
	f := fnv.New64a()
	p := img.Pix
	for i := 0; i < len(p); i += 4 * 7 * 3 {
		_, _ = f.Write(p[i : i+3])
	}
	return f.Sum64()
}

// fakeScreen is a moving test pattern for running without a real display (TANAW_FAKE_SCREEN=1).
func (c *Capturer) fakeScreen() (*image.RGBA, image.Rectangle) {
	if c.start.IsZero() {
		c.start = time.Now()
	}
	r := image.Rect(0, 0, 1600, 900)
	img := image.NewRGBA(r)
	t := time.Since(c.start).Seconds()
	for y := 0; y < r.Dy(); y++ {
		for x := 0; x < r.Dx(); x++ {
			img.SetRGBA(x, y, color.RGBA{uint8(x / 7), uint8(y / 4), 120, 255})
		}
	}
	bx := int(t*200) % (r.Dx() - 200)
	draw.Draw(img, image.Rect(bx, 350, bx+200, 550), image.NewUniform(color.RGBA{255, 220, 0, 255}), image.Point{}, draw.Src)
	return img, r
}
