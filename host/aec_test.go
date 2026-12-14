package main

import (
	"math"
	"math/cmplx"
	"testing"
	"time"
)

// toneEnergy measures the magnitude of frequency f (Hz) in a mono signal.
func toneEnergy(sig []float32, f float64, rate int) float64 {
	var acc complex128
	for n, s := range sig {
		ph := -2 * math.Pi * f * float64(n) / float64(rate)
		acc += complex(float64(s), 0) * cmplx.Exp(complex(0, ph))
	}
	return cmplx.Abs(acc) / float64(len(sig))
}

func sine(freq float64, n, rate int, amp float32) []float32 {
	out := make([]float32, n)
	for i := 0; i < n; i++ {
		out[i] = amp * float32(math.Sin(2*math.Pi*freq*float64(i)/float64(rate)))
	}
	return out
}

// The core guarantee: with the PC's audio available as a reference, the same
// sound bleeding into the mic is strongly suppressed while the voice (absent
// from the reference) survives.
func TestMicFilterSuppressesReferencedMusic(t *testing.T) {
	const n = aecRate // 1 second at 16 kHz
	music := sine(1000, n, aecRate, 0.7)        // what the PC plays (reference)
	voice := sine(300, n, aecRate, 0.5)         // the person talking (not in ref)
	mic := make([]float32, n)                    // mic hears attenuated music + voice
	for i := 0; i < n; i++ {
		mic[i] = 0.6*music[i] + voice[i]
	}

	f := newMicFilter()
	fixed := time.Unix(1_000_000, 0)
	f.nowFn = func() time.Time { return fixed } // deterministic wall-clock alignment

	f.pushRef(music, aecRate, 1)
	out := f.process(mic, aecRate, 1)
	if len(out) < n/2 {
		t.Fatalf("expected ~1s of output, got %d samples", len(out))
	}
	// Trim overlap-add ramp-up/down before measuring.
	trim := aecFrame
	o := out[trim : len(out)-trim]

	inMusic := toneEnergy(mic, 1000, aecRate)
	inVoice := toneEnergy(mic, 300, aecRate)
	outMusic := toneEnergy(o, 1000, aecRate)
	outVoice := toneEnergy(o, 300, aecRate)

	inRatio := inMusic / inVoice   // music-to-voice before
	outRatio := outMusic / outVoice // music-to-voice after
	t.Logf("music/voice before=%.3f after=%.3f (music %.4f->%.4f, voice %.4f->%.4f)",
		inRatio, outRatio, inMusic, outMusic, inVoice, outVoice)

	if outRatio > inRatio*0.5 {
		t.Fatalf("music not suppressed enough: ratio %.3f -> %.3f", inRatio, outRatio)
	}
	if outMusic > inMusic*0.5 {
		t.Fatalf("music energy barely dropped: %.4f -> %.4f", inMusic, outMusic)
	}
	// Voice must largely survive.
	if outVoice < inVoice*0.4 {
		t.Fatalf("voice over-suppressed: %.4f -> %.4f", inVoice, outVoice)
	}
}

// With no reference pushed, the filter must pass the mic through roughly intact
// (it must never silence a mic just because the reference is missing).
func TestMicFilterKeepsVoiceWithoutReference(t *testing.T) {
	const n = aecRate
	voice := sine(300, n, aecRate, 0.5)
	f := newMicFilter()
	fixed := time.Unix(1_000_000, 0)
	f.nowFn = func() time.Time { return fixed }
	out := f.process(voice, aecRate, 1)
	if len(out) < n/2 {
		t.Fatalf("expected output, got %d", len(out))
	}
	o := out[aecFrame : len(out)-aecFrame]
	inV := toneEnergy(voice, 300, aecRate)
	outV := toneEnergy(o, 300, aecRate)
	if outV < inV*0.7 {
		t.Fatalf("voice should pass through intact without a reference: %.4f -> %.4f", inV, outV)
	}
}

func TestFFTRoundTrip(t *testing.T) {
	n := 512
	re := make([]float64, n)
	im := make([]float64, n)
	orig := make([]float64, n)
	for i := range re {
		re[i] = math.Sin(2*math.Pi*5*float64(i)/float64(n)) + 0.3*math.Cos(2*math.Pi*20*float64(i)/float64(n))
		orig[i] = re[i]
	}
	fftRadix2(re, im, false)
	fftRadix2(re, im, true)
	for i := range re {
		if math.Abs(re[i]-orig[i]) > 1e-9 {
			t.Fatalf("round-trip mismatch at %d: %.12f vs %.12f", i, re[i], orig[i])
		}
	}
}

func TestResampleToneSurvives(t *testing.T) {
	in := sine(1000, 48000, 48000, 0.8) // 1s at 48k
	out := resampleLinear(in, 48000, 16000)
	if len(out) < 15000 || len(out) > 17000 {
		t.Fatalf("resample length off: %d", len(out))
	}
	e := toneEnergy(out[1000:len(out)-1000], 1000, 16000)
	if e < 0.2 {
		t.Fatalf("1 kHz tone lost after resample: energy %.4f", e)
	}
}
