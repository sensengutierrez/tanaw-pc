package main

import (
	"math"
	"sync"
	"time"
)

// micFilter removes the PC's own sound from the microphone. The viewer already
// receives the exact audio the PC is playing (the WASAPI loopback), so that
// clean digital signal is used as a reference: whatever in the mic correlates
// with the reference (the music/video the PC plays, picked up acoustically by
// the mic) is subtracted, while the person's voice — which is NOT in the
// reference — passes through.
//
// It is a short-time spectral-subtraction suppressor. Both streams are brought
// to a common 16 kHz mono clock; the reference is kept in a one-second ring with
// a wall-clock timestamp so a mic frame can look up the reference that was
// playing at the same moment (plus a small, tunable extra lag for the
// speaker→mic travel). For each 32 ms frame the reference magnitude is scaled by
// a least-squares coupling gain and subtracted from the mic magnitude, keeping
// the mic phase, with a spectral floor so the voice is never fully gated.
//
// It is pure Go (no CGO) and deterministic given its inputs, so the core is
// unit-tested in aec_test.go.

const (
	aecRate  = 16000 // internal processing rate
	aecFrame = 512    // 32 ms
	aecHop   = 256    // 16 ms, 50% overlap
	aecRefSec = 1     // reference ring length, seconds
)

type micFilter struct {
	mu sync.Mutex

	// Reference ring (system audio), 16 kHz mono.
	ref      []float32
	refHead  int   // index just past the most recently written sample
	refCount int64 // total samples ever written
	refWall  int64 // wall-clock (UnixNano) of the most recently written sample

	// Mic analysis/overlap-add state.
	in       []float32 // pending mic input at 16 kHz mono
	inWall   int64     // wall-clock of the last sample in `in`
	ola      []float32 // overlap-add accumulator (one frame long)
	win      []float64 // sqrt-Hann analysis+synthesis window

	// Residual speaker→mic travel, in seconds, added on top of the wall-clock
	// alignment. Small; exposed for tuning.
	extraLagSec float64
	// Spectral floor: the most a bin may be attenuated (0.08 ≈ -22 dB).
	floor float64

	nowFn func() time.Time // injectable clock for tests
}

func newMicFilter() *micFilter {
	f := &micFilter{
		ref:         make([]float32, aecRate*aecRefSec),
		ola:         make([]float32, aecFrame),
		win:         make([]float64, aecFrame),
		extraLagSec: 0.0,
		floor:       0.08,
		nowFn:       time.Now,
	}
	for n := range f.win {
		// sqrt-Hann: applied on both analysis and synthesis, so with 50% overlap
		// the squared window sums to 1 (constant overlap-add).
		h := 0.5 - 0.5*math.Cos(2*math.Pi*float64(n)/float64(aecFrame))
		f.win[n] = math.Sqrt(h)
	}
	return f
}

func (f *micFilter) now() int64 {
	if f.nowFn != nil {
		return f.nowFn().UnixNano()
	}
	return time.Now().UnixNano()
}

// pushRef feeds a block of system audio (the reference) in the device's native
// rate/channels. Safe to call from the system-audio goroutine.
func (f *micFilter) pushRef(s []float32, rate, ch int) {
	mono := downmixMono(s, ch)
	rs := resampleLinear(mono, rate, aecRate)
	if len(rs) == 0 {
		return
	}
	f.mu.Lock()
	for _, v := range rs {
		f.ref[f.refHead] = v
		f.refHead++
		if f.refHead == len(f.ref) {
			f.refHead = 0
		}
	}
	f.refCount += int64(len(rs))
	f.refWall = f.now()
	f.mu.Unlock()
}

// process cleans a block of microphone audio and returns it as 16 kHz mono.
// It may return fewer samples than it was given (a fixed ~16 ms of latency);
// over time input and output stay in step.
func (f *micFilter) process(s []float32, rate, ch int) []float32 {
	mono := downmixMono(s, ch)
	ms := resampleLinear(mono, rate, aecRate)
	now := f.now()

	f.mu.Lock()
	defer f.mu.Unlock()
	f.in = append(f.in, ms...)
	f.inWall = now

	out := make([]float32, 0, len(ms))
	for len(f.in) >= aecFrame {
		// Wall-clock time of this frame's last sample.
		samplesAfter := len(f.in) - aecFrame // samples in `in` newer than the frame
		frameWall := f.inWall - int64(float64(samplesAfter)/float64(aecRate)*1e9)

		frame := f.in[:aecFrame]
		refFrame := f.refWindowAt(frameWall)
		clean := f.suppressFrame(frame, refFrame)

		// Overlap-add: first hop of `clean` is finished output.
		for i := 0; i < aecHop; i++ {
			out = append(out, f.ola[i]+clean[i])
		}
		// Shift the accumulator left by one hop and add the frame's tail.
		copy(f.ola, f.ola[aecHop:])
		for i := aecFrame - aecHop; i < aecFrame; i++ {
			f.ola[i] = 0
		}
		for i := aecHop; i < aecFrame; i++ {
			f.ola[i-aecHop] += clean[i]
		}
		f.in = f.in[aecHop:]
	}
	return out
}

// refWindowAt returns the aecFrame reference samples aligned to a mic frame
// ending at frameWall (plus the small travel lag), or zeros if unavailable.
func (f *micFilter) refWindowAt(frameWall int64) []float32 {
	out := make([]float32, aecFrame)
	if f.refCount < int64(aecFrame) {
		return out
	}
	// The reference that reaches the mic now was played `extraLagSec` ago.
	targetWall := frameWall - int64(f.extraLagSec*1e9)
	// Offset (in samples) of the window's last sample behind the newest ref sample.
	behind := int(float64(f.refWall-targetWall) / 1e9 * float64(aecRate))
	if behind < 0 {
		behind = 0
	}
	// Last sample index (absolute) we want.
	endAbs := f.refCount - 1 - int64(behind)
	startAbs := endAbs - int64(aecFrame) + 1
	if startAbs < 0 || startAbs < f.refCount-int64(len(f.ref)) {
		return out // outside the ring
	}
	for i := 0; i < aecFrame; i++ {
		abs := startAbs + int64(i)
		idx := int(abs % int64(len(f.ref)))
		if idx < 0 {
			idx += len(f.ref)
		}
		out[i] = f.ref[idx]
	}
	return out
}

// suppressFrame subtracts the reference's spectral magnitude from the mic's,
// using a least-squares coupling gain, and returns the windowed time-domain
// frame (ready for overlap-add).
func (f *micFilter) suppressFrame(mic, ref []float32) []float32 {
	re := make([]float64, aecFrame)
	im := make([]float64, aecFrame)
	rre := make([]float64, aecFrame)
	rim := make([]float64, aecFrame)
	for i := 0; i < aecFrame; i++ {
		re[i] = float64(mic[i]) * f.win[i]
		rre[i] = float64(ref[i]) * f.win[i]
	}
	fftRadix2(re, im, false)
	fftRadix2(rre, rim, false)

	half := aecFrame/2 + 1
	xm := make([]float64, half)
	rm := make([]float64, half)
	var sxr, srr float64
	for k := 0; k < half; k++ {
		xm[k] = math.Hypot(re[k], im[k])
		rm[k] = math.Hypot(rre[k], rim[k])
		sxr += xm[k] * rm[k]
		srr += rm[k] * rm[k]
	}
	// Least-squares magnitude coupling g = <|X||R|>/<|R|^2>, bounded.
	g := 0.0
	if srr > 1e-9 {
		g = sxr / srr
	}
	if g < 0 {
		g = 0
	} else if g > 4 {
		g = 4
	}

	// Apply a real gain per bin (keeps phase), mirror to the upper half.
	for k := 0; k < half; k++ {
		gain := f.floor
		if xm[k] > 1e-9 {
			gain = (xm[k] - g*rm[k]) / xm[k]
		}
		if gain < f.floor {
			gain = f.floor
		} else if gain > 1 {
			gain = 1
		}
		re[k] *= gain
		im[k] *= gain
		if k > 0 && k < aecFrame-k {
			m := aecFrame - k
			re[m] *= gain
			im[m] *= gain
		}
	}
	fftRadix2(re, im, true)
	out := make([]float32, aecFrame)
	for i := 0; i < aecFrame; i++ {
		out[i] = float32(re[i] * f.win[i])
	}
	return out
}

// downmixMono averages interleaved channels to mono.
func downmixMono(s []float32, ch int) []float32 {
	if ch <= 1 {
		return s
	}
	n := len(s) / ch
	out := make([]float32, n)
	for i := 0; i < n; i++ {
		var sum float32
		for c := 0; c < ch; c++ {
			sum += s[i*ch+c]
		}
		out[i] = sum / float32(ch)
	}
	return out
}

// resampleLinear converts mono samples from srcRate to dstRate by linear
// interpolation. For heavy downsampling it first box-averages to tame aliasing.
func resampleLinear(x []float32, srcRate, dstRate int) []float32 {
	if len(x) == 0 || srcRate <= 0 || dstRate <= 0 {
		return nil
	}
	if srcRate == dstRate {
		out := make([]float32, len(x))
		copy(out, x)
		return out
	}
	src := x
	if srcRate > dstRate*2 {
		// Light anti-alias before downsampling a lot.
		k := srcRate / dstRate
		n := len(x) / k
		avg := make([]float32, n)
		for i := 0; i < n; i++ {
			var s float32
			for j := 0; j < k; j++ {
				s += x[i*k+j]
			}
			avg[i] = s / float32(k)
		}
		src = avg
		srcRate = srcRate / k
	}
	ratio := float64(srcRate) / float64(dstRate)
	n := int(float64(len(src)) / ratio)
	out := make([]float32, n)
	for i := 0; i < n; i++ {
		p := float64(i) * ratio
		j := int(p)
		frac := float32(p - float64(j))
		if j+1 < len(src) {
			out[i] = src[j]*(1-frac) + src[j+1]*frac
		} else {
			out[i] = src[len(src)-1]
		}
	}
	return out
}

// fftRadix2 does an in-place radix-2 FFT (inverse when inv), len must be a
// power of two. The inverse scales by 1/N.
func fftRadix2(re, im []float64, inv bool) {
	n := len(re)
	// Bit-reversal permutation.
	for i, j := 1, 0; i < n; i++ {
		bit := n >> 1
		for ; j&bit != 0; bit >>= 1 {
			j ^= bit
		}
		j ^= bit
		if i < j {
			re[i], re[j] = re[j], re[i]
			im[i], im[j] = im[j], im[i]
		}
	}
	for length := 2; length <= n; length <<= 1 {
		ang := 2 * math.Pi / float64(length)
		if !inv {
			ang = -ang
		}
		wr, wi := math.Cos(ang), math.Sin(ang)
		for i := 0; i < n; i += length {
			cwr, cwi := 1.0, 0.0
			for k := 0; k < length/2; k++ {
				ur, ui := re[i+k], im[i+k]
				vr := re[i+k+length/2]*cwr - im[i+k+length/2]*cwi
				vi := re[i+k+length/2]*cwi + im[i+k+length/2]*cwr
				re[i+k], im[i+k] = ur+vr, ui+vi
				re[i+k+length/2], im[i+k+length/2] = ur-vr, ui-vi
				cwr, cwi = cwr*wr-cwi*wi, cwr*wi+cwi*wr
			}
		}
	}
	if inv {
		for i := range re {
			re[i] /= float64(n)
			im[i] /= float64(n)
		}
	}
}
