//go:build !windows

package main

import (
	"context"
	"errors"
	"image"
)

func cameraAvailable() bool { return false }

func captureCamera(ctx context.Context, deliver func(*image.RGBA)) error {
	return errors.New("webcam capture is Windows-only")
}
