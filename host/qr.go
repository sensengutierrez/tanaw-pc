package main

import (
	"os"
	"path/filepath"

	qrcode "github.com/skip2/go-qrcode"
)

// connectURL builds the viewer link that pre-fills the ID and password, so the
// phone connects with one scan. The id/pw live in the URL fragment (after #),
// which browsers never send to the server, so the relay never sees them.
func connectURL(cfg Config) string {
	return cfg.RelayURL() + "/#c=" + cfg.ID + "." + cfg.Password
}

// writeQRPNG renders the connect QR to a PNG file and returns its path.
func writeQRPNG(cfg Config) (string, error) {
	q, err := qrcode.New(connectURL(cfg), qrcode.Medium)
	if err != nil {
		return "", err
	}
	q.BackgroundColor = white
	q.ForegroundColor = brandBlue
	path := filepath.Join(os.TempDir(), "TanawPC-QR.png")
	if err := q.WriteFile(512, path); err != nil {
		return "", err
	}
	return path, nil
}
