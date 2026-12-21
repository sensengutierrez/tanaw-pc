//go:build windows

package main

import (
	"syscall"
	"unsafe"

	qrcode "github.com/skip2/go-qrcode"
	"golang.org/x/sys/windows"
)

// The QR window: the connect QR code with the PC ID and password under it
// (copy buttons + new password). This is the only place the ID and password
// are shown on the PC. Opened from "Ipakita ang QR code" in the main window.

const (
	qrClassName  = "TanawPCQRWindow"
	qrPx         = 260 // QR side, 96-DPI units
	qrClientW    = 300
	qrClientH    = 458
	dibRGBColors = 0
	srcCopy      = 0x00CC0020
)

var (
	pStretchDIBits = g32.NewProc("StretchDIBits")
	qrClassDone    bool
)

type bitmapInfoHeader struct {
	biSize          uint32
	biWidth         int32
	biHeight        int32
	biPlanes        uint16
	biBitCount      uint16
	biCompression   uint32
	biSizeImage     uint32
	biXPelsPerMeter int32
	biYPelsPerMeter int32
	biClrUsed       uint32
	biClrImportant  uint32
}

// qrPixels renders the connect QR as top-down BGRA bytes of size×size.
func qrPixels(cfg Config, size int) ([]byte, error) {
	q, err := qrcode.New(connectURL(cfg), qrcode.Medium)
	if err != nil {
		return nil, err
	}
	q.BackgroundColor = white
	q.ForegroundColor = brandBlue
	img := q.Image(size)
	b := img.Bounds()
	out := make([]byte, size*size*4)
	for y := 0; y < size; y++ {
		for x := 0; x < size; x++ {
			r, g, bl, _ := img.At(b.Min.X+x, b.Min.Y+y).RGBA()
			i := (y*size + x) * 4
			out[i], out[i+1], out[i+2], out[i+3] = byte(bl>>8), byte(g>>8), byte(r>>8), 255
		}
	}
	return out, nil
}

func (w *mainWindow) updateQR() {
	size := int(w.px(qrPx))
	bits, err := qrPixels(w.app.host.config(), size)
	if err != nil {
		logf("qr: %v", err)
		return
	}
	w.qrBits, w.qrSize = bits, size
	if w.qrHwnd != 0 {
		pInvalidateRect.Call(w.qrHwnd, 0, 0)
	}
}

func (w *mainWindow) showQR() {
	if w.qrHwnd != 0 {
		pShowWindow.Call(w.qrHwnd, swRestore)
		pSetForeground.Call(w.qrHwnd)
		return
	}
	if !qrClassDone {
		cursor, _, _ := pLoadCursor.Call(0, 32512)
		bg, _, _ := pGetSysColorBrush.Call(colorBtnFace)
		wc := wndClassEx{
			cbSize:        uint32(unsafe.Sizeof(wndClassEx{})),
			lpfnWndProc:   syscall.NewCallback(w.qrProc),
			hCursor:       windows.Handle(cursor),
			hbrBackground: windows.Handle(bg),
			hIcon:         windows.Handle(loadAppIcon(32)),
			hIconSm:       windows.Handle(loadAppIcon(16)),
			lpszClassName: mustUTF16(qrClassName),
		}
		if r, _, _ := pRegisterClassEx.Call(uintptr(unsafe.Pointer(&wc))); r == 0 {
			return
		}
		qrClassDone = true
	}
	w.updateQR()
	style := uintptr(wsOverlapped | wsCaption | wsSysMenu | wsMinimizeBox)
	rc := rect{0, 0, int32(w.px(qrClientW)), int32(w.px(qrClientH))}
	pAdjustWindowRect.Call(uintptr(unsafe.Pointer(&rc)), style, 0, 0)
	h, _, _ := pCreateWindowEx.Call(0,
		uintptr(unsafe.Pointer(mustUTF16(qrClassName))),
		uintptr(unsafe.Pointer(mustUTF16("TanawPC QR"))),
		style, cwUseDefault, cwUseDefault,
		uintptr(rc.right-rc.left), uintptr(rc.bottom-rc.top), 0, 0, 0, 0)
	if h == 0 {
		return
	}
	w.qrHwnd = h
	st := func(id, x, y, cw, ch int) { w.addTo(h, "STATIC", id, ssNoPrefix, x, y, cw, ch) }
	btn := func(id, x, y, cw int) { w.addTo(h, "BUTTON", id, bsPushButton|wsTabStop, x, y, cw, 28) }
	// Under the QR: hint, then PC ID and password with copy buttons.
	st(idQRHint, 20, 284, 260, 20)
	st(idID, 20, 316, 170, 22)
	btn(idCopyID, 196, 312, 84)
	st(idPw, 20, 350, 170, 22)
	btn(idCopyPw, 196, 346, 84)
	btn(idNewPw, 20, 390, 260)
	w.refresh()
	pShowWindow.Call(h, swShow)
	pSetForeground.Call(h)
}

func (w *mainWindow) qrProc(hwnd, message, wParam, lParam uintptr) uintptr {
	switch message {
	case wmPaint:
		var ps paintStruct
		hdc, _, _ := pBeginPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
		if hdc != 0 && w.qrSize > 0 {
			n := w.qrSize
			bi := bitmapInfoHeader{
				biSize: uint32(unsafe.Sizeof(bitmapInfoHeader{})), biWidth: int32(n),
				biHeight: -int32(n), biPlanes: 1, biBitCount: 32,
			}
			x, y := w.px(20), w.px(16)
			pStretchDIBits.Call(hdc, x, y, uintptr(n), uintptr(n), 0, 0, uintptr(n), uintptr(n),
				uintptr(unsafe.Pointer(&w.qrBits[0])), uintptr(unsafe.Pointer(&bi)), dibRGBColors, srcCopy)
		}
		pEndPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
		return 0
	case wmCommand:
		if (wParam>>16)&0xFFFF == bnClicked {
			w.onClick(int(wParam & 0xFFFF))
			return 0
		}
	case wmClose:
		pDestroyWindow.Call(hwnd)
		return 0
	case wmDestroy:
		// The ID/password controls lived in this window; forget them.
		for _, id := range []int{idQRHint, idID, idCopyID, idPw, idCopyPw, idNewPw} {
			delete(w.ctl, id)
		}
		w.qrHwnd = 0
		return 0
	}
	r, _, _ := pDefWindowProc.Call(hwnd, message, wParam, lParam)
	return r
}
