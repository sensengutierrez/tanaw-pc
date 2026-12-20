//go:build windows

package main

import (
	"context"
	"fmt"
	"image"
	"runtime"
	"syscall"
	"unsafe"

	ole "github.com/go-ole/go-ole"
	"golang.org/x/sys/windows"
)

// Webcam capture via Media Foundation, called entirely through COM vtables so
// the host stays CGO-free (it is cross-compiled for Windows on Linux). We ask
// the Source Reader for RGB32 with its video processor enabled, so whatever the
// camera's native format is (NV12, YUY2, MJPG…) we always get plain RGB back.

var (
	mfplat      = windows.NewLazySystemDLL("mfplat.dll")
	mf          = windows.NewLazySystemDLL("mf.dll")
	mfreadwrite = windows.NewLazySystemDLL("mfreadwrite.dll")

	procMFStartup                     = mfplat.NewProc("MFStartup")
	procMFShutdown                    = mfplat.NewProc("MFShutdown")
	procMFCreateAttributes            = mfplat.NewProc("MFCreateAttributes")
	procMFCreateMediaType             = mfplat.NewProc("MFCreateMediaType")
	procMFEnumDeviceSources           = mf.NewProc("MFEnumDeviceSources")
	procMFCreateSourceReaderFromMedia = mfreadwrite.NewProc("MFCreateSourceReaderFromMediaSource")
	procCoTaskMemFree                 = windows.NewLazySystemDLL("ole32.dll").NewProc("CoTaskMemFree")
)

// Media Foundation GUIDs.
var (
	mfDevsourceAttrSourceType = ole.NewGUID("{C60AC5FE-252A-478F-A0EF-BC8FA5F7CAD3}")
	mfDevsourceVidcap         = ole.NewGUID("{8AC3587A-4AE7-42D8-99E0-0A6013EEF90F}")
	mfEnableVideoProcessing   = ole.NewGUID("{FB394F3D-CCF1-42EE-BBB3-F9B845D5681D}")
	// MF_SOURCE_READER_ENABLE_ADVANCED_VIDEO_PROCESSING: decoder + colour
	// converter chain (handles MJPG/NV12 webcams the legacy flag can reject).
	mfEnableAdvancedVideoProc = ole.NewGUID("{0F81DA2C-B537-4672-A8B2-A681B17307A3}")
	mfMTMajorType             = ole.NewGUID("{48EBA18E-F8C9-4687-BF11-0A74C9F96A8F}")
	mfMTSubtype               = ole.NewGUID("{F7E34C9A-42E8-4714-B74B-CB29D72C35E5}")
	mfMTFrameSize             = ole.NewGUID("{1652C33D-D6B2-4012-B834-72030849A37D}")
	mfMTDefaultStride         = ole.NewGUID("{644B4E48-1E02-4516-B0EB-C01CA9D49AC6}")
	mfMediaTypeVideo          = ole.NewGUID("{73646976-0000-0010-8000-00AA00389B71}")
	mfVideoFormatRGB32        = ole.NewGUID("{00000016-0000-0010-8000-00AA00389B71}")
	iidIMFMediaSource         = ole.NewGUID("{279A808D-AEC7-40C8-9C6B-A6B492C78A66}")
)

const (
	mfVersion         = 0x00020070 // (MF_SDK_VERSION<<16)|MF_API_VERSION
	mfStartupNoSocket = 0x1
	firstVideoStream  = 0xFFFFFFFC // MF_SOURCE_READER_FIRST_VIDEO_STREAM
	ptrSize           = unsafe.Sizeof(uintptr(0))
)

// vcall invokes COM method `slot` (0-based vtable index) on interface `obj`.
func vcall(obj uintptr, slot uintptr, a ...uintptr) uintptr {
	vtbl := *(*uintptr)(unsafe.Pointer(obj))
	fn := *(*uintptr)(unsafe.Pointer(vtbl + slot*ptrSize))
	r, _, _ := syscall.SyscallN(fn, append([]uintptr{obj}, a...)...)
	return r
}

func release(obj uintptr) {
	if obj != 0 {
		vcall(obj, 2) // IUnknown::Release
	}
}

func hr(r uintptr, what string) error {
	if int32(r) < 0 {
		return fmt.Errorf("%s: hresult 0x%08x", what, uint32(r))
	}
	return nil
}

// openCamera starts Media Foundation and returns a ready Source Reader for the
// default webcam, delivering RGB32, plus the frame width/height and byte stride
// (stride<0 means the image is stored bottom-up). The caller must call cleanup.
func openCamera() (reader uintptr, w, h, stride int, cleanup func(), err error) {
	reader, w, h, stride, cleanup, err = openCameraWith(mfEnableAdvancedVideoProc)
	if err == nil {
		return
	}
	logf("camera: advanced video processing failed (%v), trying the basic converter", err)
	return openCameraWith(mfEnableVideoProcessing)
}

func openCameraWith(procAttr *ole.GUID) (reader uintptr, w, h, stride int, cleanup func(), err error) {
	if e := procMFStartup.Find(); e != nil {
		return 0, 0, 0, 0, nil, fmt.Errorf("Media Foundation not available: %w", e)
	}
	if r, _, _ := procMFStartup.Call(uintptr(mfVersion), uintptr(mfStartupNoSocket)); int32(r) < 0 {
		return 0, 0, 0, 0, nil, hr(r, "MFStartup")
	}
	startedMF := true
	done := func() {
		if startedMF {
			procMFShutdown.Call()
			startedMF = false
		}
	}

	// Attributes selecting video-capture devices.
	var attrs uintptr
	if r, _, _ := procMFCreateAttributes.Call(uintptr(unsafe.Pointer(&attrs)), 1); int32(r) < 0 {
		done()
		return 0, 0, 0, 0, nil, hr(r, "MFCreateAttributes")
	}
	// IMFAttributes::SetGUID (slot 24)
	vcall(attrs, 24, uintptr(unsafe.Pointer(mfDevsourceAttrSourceType)), uintptr(unsafe.Pointer(mfDevsourceVidcap)))

	var devices uintptr // IMFActivate**
	var count uint32
	r, _, _ := procMFEnumDeviceSources.Call(attrs, uintptr(unsafe.Pointer(&devices)), uintptr(unsafe.Pointer(&count)))
	release(attrs)
	if int32(r) < 0 {
		done()
		return 0, 0, 0, 0, nil, hr(r, "MFEnumDeviceSources")
	}
	if count == 0 {
		if devices != 0 {
			procCoTaskMemFree.Call(devices)
		}
		done()
		return 0, 0, 0, 0, nil, fmt.Errorf("walang nakitang webcam sa PC")
	}
	// Activate the first camera; release the rest.
	var source uintptr
	activate := *(*uintptr)(unsafe.Pointer(devices))
	actErr := hr(vcall(activate, 33, uintptr(unsafe.Pointer(iidIMFMediaSource)), uintptr(unsafe.Pointer(&source))), "ActivateObject")
	for i := uint32(0); i < count; i++ {
		release(*(*uintptr)(unsafe.Pointer(devices + uintptr(i)*ptrSize)))
	}
	procCoTaskMemFree.Call(devices)
	if actErr != nil {
		done()
		return 0, 0, 0, 0, nil, actErr
	}

	// Reader attributes: enable the video processor so we can demand RGB32.
	var rattrs uintptr
	procMFCreateAttributes.Call(uintptr(unsafe.Pointer(&rattrs)), 1)
	vcall(rattrs, 21, uintptr(unsafe.Pointer(procAttr)), 1) // SetUINT32 (slot 21)

	var rd uintptr
	rr, _, _ := procMFCreateSourceReaderFromMedia.Call(source, rattrs, uintptr(unsafe.Pointer(&rd)))
	release(rattrs)
	if int32(rr) < 0 {
		vcall(source, 12) // IMFMediaSource::Shutdown (slot 12)
		release(source)
		done()
		return 0, 0, 0, 0, nil, hr(rr, "MFCreateSourceReaderFromMediaSource")
	}

	// Ask for RGB32 output on the first video stream.
	var mt uintptr
	procMFCreateMediaType.Call(uintptr(unsafe.Pointer(&mt)))
	vcall(mt, 24, uintptr(unsafe.Pointer(mfMTMajorType)), uintptr(unsafe.Pointer(mfMediaTypeVideo)))
	vcall(mt, 24, uintptr(unsafe.Pointer(mfMTSubtype)), uintptr(unsafe.Pointer(mfVideoFormatRGB32)))
	// IMFSourceReader::SetCurrentMediaType (slot 7): (streamIndex, reserved=NULL, mediaType)
	setErr := hr(vcall(rd, 7, uintptr(uint32(firstVideoStream)), 0, mt), "SetCurrentMediaType(RGB32)")
	release(mt)
	cleanup = func() {
		release(rd)
		vcall(source, 12) // Shutdown
		release(source)
		done()
	}
	if setErr != nil {
		cleanup()
		return 0, 0, 0, 0, nil, setErr
	}
	// IMFSourceReader::SetStreamSelection (slot 4)
	vcall(rd, 4, uintptr(uint32(firstVideoStream)), 1)

	// Read back the negotiated frame size and stride.
	var cur uintptr
	if e := hr(vcall(rd, 6, uintptr(uint32(firstVideoStream)), uintptr(unsafe.Pointer(&cur))), "GetCurrentMediaType"); e != nil {
		cleanup()
		return 0, 0, 0, 0, nil, e
	}
	var frameSize uint64
	vcall(cur, 8, uintptr(unsafe.Pointer(mfMTFrameSize)), uintptr(unsafe.Pointer(&frameSize))) // GetUINT64 (slot 8)
	w = int(frameSize >> 32)
	h = int(frameSize & 0xFFFFFFFF)
	var strideU uint32
	// GetUINT32 (slot 7); MF stores stride as a signed int32.
	vcall(cur, 7, uintptr(unsafe.Pointer(mfMTDefaultStride)), uintptr(unsafe.Pointer(&strideU)))
	stride = int(int32(strideU))
	release(cur)
	if w <= 0 || h <= 0 {
		cleanup()
		return 0, 0, 0, 0, nil, fmt.Errorf("webcam frame size unknown")
	}
	if stride == 0 {
		stride = w * 4
	}
	return rd, w, h, stride, cleanup, nil
}

func cameraAvailable() bool {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	if err := ole.CoInitializeEx(0, ole.COINIT_MULTITHREADED); err != nil {
		if !ignorableCo(err) {
			return false
		}
	}
	defer ole.CoUninitialize()
	// Only COUNT the webcams here. Opening one (as before) fails whenever
	// another app is using it, or for formats the converter rejects, and the
	// viewer then hid the Camera button saying "no webcam". Real open errors
	// now surface when the viewer turns the camera on.
	n, err := cameraDeviceCount()
	if err != nil {
		logf("camera probe: %v", err)
		return false
	}
	logf("camera probe: %d webcam(s) found", n)
	return n > 0
}

// cameraDeviceCount lists video-capture devices without opening any.
func cameraDeviceCount() (int, error) {
	if e := procMFStartup.Find(); e != nil {
		return 0, fmt.Errorf("Media Foundation not available: %w", e)
	}
	if r, _, _ := procMFStartup.Call(uintptr(mfVersion), uintptr(mfStartupNoSocket)); int32(r) < 0 {
		return 0, hr(r, "MFStartup")
	}
	defer procMFShutdown.Call()
	var attrs uintptr
	if r, _, _ := procMFCreateAttributes.Call(uintptr(unsafe.Pointer(&attrs)), 1); int32(r) < 0 {
		return 0, hr(r, "MFCreateAttributes")
	}
	vcall(attrs, 24, uintptr(unsafe.Pointer(mfDevsourceAttrSourceType)), uintptr(unsafe.Pointer(mfDevsourceVidcap)))
	var devices uintptr
	var count uint32
	r, _, _ := procMFEnumDeviceSources.Call(attrs, uintptr(unsafe.Pointer(&devices)), uintptr(unsafe.Pointer(&count)))
	release(attrs)
	if int32(r) < 0 {
		return 0, hr(r, "MFEnumDeviceSources")
	}
	for i := uint32(0); i < count; i++ {
		release(*(*uintptr)(unsafe.Pointer(devices + uintptr(i)*ptrSize)))
	}
	if devices != 0 {
		procCoTaskMemFree.Call(devices)
	}
	return int(count), nil
}

// captureCamera reads webcam frames and delivers each as an *image.RGBA until
// ctx is cancelled or the camera errors (caller restarts us).
func captureCamera(ctx context.Context, deliver func(*image.RGBA)) error {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	if err := ole.CoInitializeEx(0, ole.COINIT_MULTITHREADED); err != nil {
		if !ignorableCo(err) {
			return err
		}
	}
	defer ole.CoUninitialize()

	rd, w, h, stride, cleanup, err := openCamera()
	if err != nil {
		return err
	}
	defer cleanup()
	logf("camera: streaming %dx%d (stride %d)", w, h, stride)

	bottomUp := stride < 0
	absStride := stride
	if absStride < 0 {
		absStride = -absStride
	}
	img := image.NewRGBA(image.Rect(0, 0, w, h))

	for {
		if ctx.Err() != nil {
			return nil
		}
		var actualIdx, flags uint32
		var ts int64
		var sample uintptr
		// IMFSourceReader::ReadSample (slot 9).
		if e := hr(vcall(rd, 9,
			uintptr(uint32(firstVideoStream)), 0,
			uintptr(unsafe.Pointer(&actualIdx)),
			uintptr(unsafe.Pointer(&flags)),
			uintptr(unsafe.Pointer(&ts)),
			uintptr(unsafe.Pointer(&sample)),
		), "ReadSample"); e != nil {
			return e
		}
		if flags&0x00000002 != 0 { // MF_SOURCE_READERF_ENDOFSTREAM
			release(sample)
			return fmt.Errorf("webcam stream ended")
		}
		if sample == 0 {
			continue // a gap/format change with no frame this call
		}
		// IMFSample::ConvertToContiguousBuffer (slot 41).
		var buf uintptr
		if int32(vcall(sample, 41, uintptr(unsafe.Pointer(&buf)))) < 0 || buf == 0 {
			release(sample)
			continue
		}
		var data uintptr
		var maxLen, curLen uint32
		// IMFMediaBuffer::Lock (slot 3).
		if int32(vcall(buf, 3, uintptr(unsafe.Pointer(&data)), uintptr(unsafe.Pointer(&maxLen)), uintptr(unsafe.Pointer(&curLen)))) >= 0 && data != 0 {
			src := unsafe.Slice((*byte)(unsafe.Pointer(data)), int(curLen))
			rgb32ToRGBA(src, img, w, h, absStride, bottomUp)
			vcall(buf, 4) // Unlock
			deliver(img)
		}
		release(buf)
		release(sample)
	}
}

// rgb32ToRGBA copies a Media Foundation RGB32 (memory order B,G,R,X) buffer into
// an RGBA image, flipping vertically when the source is bottom-up.
func rgb32ToRGBA(src []byte, img *image.RGBA, w, h, stride int, bottomUp bool) {
	for y := 0; y < h; y++ {
		srcY := y
		if bottomUp {
			srcY = h - 1 - y
		}
		so := srcY * stride
		if so+w*4 > len(src) {
			break
		}
		do := y * img.Stride
		row := src[so : so+w*4]
		out := img.Pix[do : do+w*4]
		for x := 0; x < w; x++ {
			b, g, r := row[x*4], row[x*4+1], row[x*4+2]
			out[x*4] = r
			out[x*4+1] = g
			out[x*4+2] = b
			out[x*4+3] = 255
		}
	}
}

// ignorableCo reports whether a CoInitializeEx error is the harmless
// "already initialised" (S_FALSE / RPC_E_CHANGED_MODE) case.
func ignorableCo(err error) bool {
	if e, ok := err.(*ole.OleError); ok {
		code := e.Code()
		return code == 0x00000001 /* S_FALSE */ || code == 0x80010106 /* RPC_E_CHANGED_MODE */
	}
	return false
}
