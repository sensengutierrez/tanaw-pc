//go:build windows

package main

import (
	"context"
	"errors"
	"runtime"
	"time"
	"unsafe"

	"github.com/go-ole/go-ole"
	"github.com/moutend/go-wca/pkg/wca"
)

// systemAudio captures what the default speakers are playing (WASAPI loopback).
func systemAudio(ctx context.Context, deliver func([]float32, int, int)) error {
	return wasapiCapture(ctx, wca.ERender, true, deliver)
}

// micAudio captures the PC's default microphone (WASAPI capture endpoint).
func micAudio(ctx context.Context, deliver func([]float32, int, int)) error {
	return wasapiCapture(ctx, wca.ECapture, false, deliver)
}

// micAvailable reports whether the PC has a default recording device, so the
// viewer only sees a working microphone toggle.
func micAvailable() bool {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	if err := ole.CoInitializeEx(0, ole.COINIT_APARTMENTTHREADED); err != nil {
		var oe *ole.OleError
		if !errors.As(err, &oe) || oe.Code() != 1 {
			return false
		}
	}
	defer ole.CoUninitialize()
	var mmde *wca.IMMDeviceEnumerator
	if err := wca.CoCreateInstance(wca.CLSID_MMDeviceEnumerator, 0, wca.CLSCTX_ALL, wca.IID_IMMDeviceEnumerator, &mmde); err != nil {
		return false
	}
	defer mmde.Release()
	var dev *wca.IMMDevice
	if err := mmde.GetDefaultAudioEndpoint(wca.ECapture, wca.EConsole, &dev); err != nil {
		return false
	}
	dev.Release()
	return true
}

// wasapiCapture is shared by the speaker-loopback and microphone paths. dataFlow
// picks the endpoint (ERender+loopback = system sound, ECapture = microphone).
func wasapiCapture(ctx context.Context, dataFlow uint32, loopback bool, deliver func([]float32, int, int)) error {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	if err := ole.CoInitializeEx(0, ole.COINIT_APARTMENTTHREADED); err != nil {
		// S_FALSE (already initialised) is fine.
		var oe *ole.OleError
		if !errors.As(err, &oe) || oe.Code() != 1 {
			return err
		}
	}
	defer ole.CoUninitialize()

	var mmde *wca.IMMDeviceEnumerator
	if err := wca.CoCreateInstance(wca.CLSID_MMDeviceEnumerator, 0, wca.CLSCTX_ALL, wca.IID_IMMDeviceEnumerator, &mmde); err != nil {
		return err
	}
	defer mmde.Release()
	var dev *wca.IMMDevice
	if err := mmde.GetDefaultAudioEndpoint(dataFlow, wca.EConsole, &dev); err != nil {
		return err
	}
	defer dev.Release()
	var ac *wca.IAudioClient
	if err := dev.Activate(wca.IID_IAudioClient, wca.CLSCTX_ALL, nil, &ac); err != nil {
		return err
	}
	defer ac.Release()

	var wfx *wca.WAVEFORMATEX
	if err := ac.GetMixFormat(&wfx); err != nil {
		return err
	}
	defer ole.CoTaskMemFree(uintptr(unsafe.Pointer(wfx)))
	rate, ch, bits := int(wfx.NSamplesPerSec), int(wfx.NChannels), int(wfx.WBitsPerSample)
	isFloat := wfx.WFormatTag == 3 /* IEEE_FLOAT */ || (wfx.WFormatTag == 0xFFFE && bits == 32)
	if !isFloat && bits != 16 {
		return errors.New("unsupported audio format")
	}

	const bufDur = 2_000_000 // 200 ms in 100-ns units
	var streamFlags uint32
	if loopback {
		streamFlags = wca.AUDCLNT_STREAMFLAGS_LOOPBACK
	}
	if err := ac.Initialize(wca.AUDCLNT_SHAREMODE_SHARED, streamFlags, bufDur, 0, wfx, nil); err != nil {
		return err
	}
	var cc *wca.IAudioCaptureClient
	if err := ac.GetService(wca.IID_IAudioCaptureClient, &cc); err != nil {
		return err
	}
	defer cc.Release()
	if err := ac.Start(); err != nil {
		return err
	}
	defer ac.Stop()
	logf("audio: capturing %d Hz, %d ch, %d-bit", rate, ch, bits)

	var conv []float32
	tick := time.NewTicker(15 * time.Millisecond)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return nil
		case <-tick.C:
		}
		for {
			var next uint32
			if err := cc.GetNextPacketSize(&next); err != nil {
				return err // device changed (e.g. headphones unplugged): caller restarts us
			}
			if next == 0 {
				break
			}
			var data *byte
			var frames, flags uint32
			var devPos, qpc uint64
			if err := cc.GetBuffer(&data, &frames, &flags, &devPos, &qpc); err != nil {
				return err
			}
			n := int(frames) * ch
			if cap(conv) < n {
				conv = make([]float32, n)
			}
			conv = conv[:n]
			switch {
			case flags&wca.AUDCLNT_BUFFERFLAGS_SILENT != 0 || data == nil:
				clear(conv)
			case isFloat:
				copy(conv, unsafe.Slice((*float32)(unsafe.Pointer(data)), n))
			default:
				for i, v := range unsafe.Slice((*int16)(unsafe.Pointer(data)), n) {
					conv[i] = float32(v) / 32768
				}
			}
			_ = cc.ReleaseBuffer(frames)
			deliver(conv, rate, ch)
		}
	}
}
