package main

import (
	"bytes"
	"context"
	"encoding/binary"
	"image"
	"image/color"
	"image/jpeg"
	"math"
	"strings"
	"time"

	"golang.org/x/image/draw"
)

// The webcam is a consented, clearly-indicated extra view: it only runs while a
// viewer has turned it on, and whenever it (or the mic) is running the PC shows
// a persistent on-screen badge and a red tray state. See indicator_windows.go.
//
// Packet: [3][u16 width][u16 height] + JPEG. Big-endian, like the screen frame
// but without a cursor.

type CamSettings struct {
	On       bool
	MaxWidth int
	Quality  int
	FPS      int
}

func defaultCam() CamSettings { return CamSettings{On: false, MaxWidth: 640, Quality: 50, FPS: 10} }

func (c *CamSettings) clamp() {
	c.MaxWidth = clampInt(c.MaxWidth, 160, 1280)
	c.Quality = clampInt(c.Quality, 20, 85)
	c.FPS = clampInt(c.FPS, 1, 20)
}

// cameraSource delivers raw webcam frames as RGBA until ctx is done.
type cameraSource func(ctx context.Context, deliver func(frame *image.RGBA)) error

// runCamera captures webcam frames, scales each down to the requested width,
// encodes it as JPEG and sends it as a type-3 packet, capped at the wanted FPS.
func runCamera(ctx context.Context, src cameraSource, getWant func() CamSettings, send func([]byte) error) error {
	var scaled *image.RGBA
	var last time.Time
	sendErr := error(nil)
	err := src(ctx, func(frame *image.RGBA) {
		if sendErr != nil || frame == nil {
			return
		}
		want := getWant()
		if min := time.Second / time.Duration(want.FPS); time.Since(last) < min {
			return // drop this frame to respect the FPS cap
		}
		last = time.Now()

		sw, sh := frame.Bounds().Dx(), frame.Bounds().Dy()
		if sw == 0 || sh == 0 {
			return
		}
		img := frame
		dw, dh := sw, sh
		if sw > want.MaxWidth {
			dw = want.MaxWidth
			dh = int(math.Round(float64(sh) * float64(dw) / float64(sw)))
			if scaled == nil || scaled.Bounds().Dx() != dw || scaled.Bounds().Dy() != dh {
				scaled = image.NewRGBA(image.Rect(0, 0, dw, dh))
			}
			draw.ApproxBiLinear.Scale(scaled, scaled.Bounds(), frame, frame.Bounds(), draw.Src, nil)
			img = scaled
		}

		var buf bytes.Buffer
		buf.Grow(5 + dw*dh/8)
		hdr := make([]byte, 5)
		hdr[0] = 3
		binary.BigEndian.PutUint16(hdr[1:], uint16(dw))
		binary.BigEndian.PutUint16(hdr[3:], uint16(dh))
		buf.Write(hdr)
		if jpeg.Encode(&buf, img, &jpeg.Options{Quality: want.Quality}) != nil {
			return
		}
		if e := send(buf.Bytes()); e != nil {
			sendErr = e
		}
	})
	if err != nil {
		return err
	}
	return sendErr
}

// fakeCamera draws a moving test pattern, for running the camera path without a
// real webcam (TANAW_FAKE_SCREEN=1), e.g. on Linux.
func fakeCamera(ctx context.Context, deliver func(*image.RGBA)) error {
	const w, h = 640, 480
	start := time.Now()
	t := time.NewTicker(66 * time.Millisecond) // ~15 fps
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return nil
		case <-t.C:
		}
		img := image.NewRGBA(image.Rect(0, 0, w, h))
		el := time.Since(start).Seconds()
		for y := 0; y < h; y++ {
			for x := 0; x < w; x++ {
				img.SetRGBA(x, y, color.RGBA{uint8(x/3 + int(el*40)), uint8(y / 2), 90, 255})
			}
		}
		cx := w/2 + int(150*math.Cos(el*2))
		cy := h/2 + int(100*math.Sin(el*2))
		draw.Draw(img, image.Rect(cx-30, cy-30, cx+30, cy+30), image.NewUniform(color.RGBA{255, 230, 0, 255}), image.Point{}, draw.Src)
		deliver(img)
	}
}

// cameraErrorText turns a webcam open/read error into a short, actionable
// Tagalog note for the viewer.
func cameraErrorText(err error) string {
	e := strings.ToLower(err.Error())
	switch {
	case strings.Contains(e, "0x80070005"):
		return "Ayaw ibigay ng Windows ang camera. Sa PC: Settings › Privacy & security › Camera › i-on ang \"Camera access\" at \"Let desktop apps access your camera\"."
	case strings.Contains(e, "0xc00d3704"), strings.Contains(e, "0xc00d3e85"), strings.Contains(e, "0x800700aa"), strings.Contains(e, "0x80070020"):
		return "Ginagamit ng ibang app ang camera ng PC (hal. Zoom, Messenger, Camera app). Isara muna iyon, tapos i-on ulit ang Camera."
	case strings.Contains(e, "walang nakitang webcam"):
		return "Walang nakitang webcam sa PC. Tingnan kung nakasaksak o naka-enable ito sa Device Manager."
	}
	return "Hindi mabuksan ang camera ng PC: " + err.Error()
}
