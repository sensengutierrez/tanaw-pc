//go:build !windows

package main

// Non-Windows stubs, so the host can be built and tested on Linux
// (go run . --headless). The real product is Windows-only.

import (
	"context"
	"errors"
	"os/exec"
)

func isConsole() bool                                   { return true }
func prepareCapture()                                   {}
func cursorPos() (int, int, bool)                       { return 0, 0, false }
func singleInstance(waitForRelease bool) (func(), bool) { return func() {}, true }
func releaseSingleInstance()                            {}
func installIfNeeded() (bool, error)                    { return false, nil }
func setAutostart(on bool) error                        { return nil }
func detach(cmd *exec.Cmd)                              {}
func quitUI()                                           {}
func showExistingWindow() bool                          { return false }
func runUI(ctx context.Context, app *App, show bool) {
	<-ctx.Done()
}

func systemAudio(ctx context.Context, deliver func([]float32, int, int)) error {
	return errors.New("system audio capture is Windows-only")
}

func micAudio(ctx context.Context, deliver func([]float32, int, int)) error {
	return errors.New("microphone capture is Windows-only")
}

func micAvailable() bool { return false }
