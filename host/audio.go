package main

import (
	"context"
	"encoding/binary"
	"math"
	"time"
)

// Audio: whatever the PC is playing (WASAPI loopback on Windows) is mixed to
// the requested channel count, decimated to about the requested rate, and sent
// as 8-bit µ-law. That is ~24-96 KB/s, light enough for mobile data, and the
// viewer decodes it with a few lines of JavaScript (no codec library needed).
//
// Packet: [2][u8 channels][u32 sampleRate][µ-law samples, interleaved]

type AudioSettings struct {
	On       bool
	Rate     int // wanted sample rate, e.g. 16000, 24000, 48000
	Channels int // 1 or 2
}

func defaultAudio() AudioSettings { return AudioSettings{On: true, Rate: 24000, Channels: 2} }

// The PC microphone is off until the viewer turns it on, and is mono to keep it light.
func defaultMic() AudioSettings { return AudioSettings{On: false, Rate: 24000, Channels: 1} }

// audioSource delivers interleaved float32 samples in [-1,1] at the device rate.
type audioSource func(ctx context.Context, deliver func(samples []float32, rate, channels int)) error

// runAudio captures until ctx is done, sending packets of about 60 ms.
// typ is the binary packet type: 2 for system sound, 4 for the PC microphone.
func runAudio(ctx context.Context, src audioSource, want AudioSettings, typ byte, send func([]byte) error) error {
	var out []byte
	var acc [2]float32
	accN := 0
	flush := func(ch, rate int) error {
		if len(out) <= 6 {
			return nil
		}
		pkt := out
		pkt[1] = byte(ch)
		binary.BigEndian.PutUint32(pkt[2:], uint32(rate))
		out = nil
		return send(pkt)
	}
	return src(ctx, func(s []float32, rate, inCh int) {
		if inCh < 1 {
			return
		}
		outCh := want.Channels
		if outCh != 1 {
			outCh = 2
		}
		// Integer decimation factor: 48000 -> 24000 is 2, 44100 -> 22050 is 2.
		k := int(math.Round(float64(rate) / float64(want.Rate)))
		if k < 1 {
			k = 1
		}
		outRate := rate / k
		frames := len(s) / inCh
		for f := 0; f < frames; f++ {
			l := s[f*inCh]
			r := l
			if inCh > 1 {
				r = s[f*inCh+1]
			}
			if outCh == 1 {
				acc[0] += (l + r) / 2
			} else {
				acc[0] += l
				acc[1] += r
			}
			accN++
			if accN < k {
				continue
			}
			if out == nil {
				out = make([]byte, 6, 6+outRate*outCh/10)
				out[0] = typ
			}
			for c := 0; c < outCh; c++ {
				out = append(out, linearToMulaw(acc[c]/float32(accN)))
				acc[c] = 0
			}
			accN = 0
			if len(out)-6 >= outRate*outCh*60/1000 {
				if err := flush(outCh, outRate); err != nil {
					return
				}
			}
		}
	})
}

// linearToMulaw encodes one sample (G.711 µ-law).
func linearToMulaw(x float32) byte {
	const bias, clip = 0x84, 32635
	v := int(x * 32767)
	sign := 0
	if v < 0 {
		v = -v
		sign = 0x80
	}
	if v > clip {
		v = clip
	}
	v += bias
	exp := 7
	for mask := 0x4000; v&mask == 0 && exp > 0; mask >>= 1 {
		exp--
	}
	mant := (v >> (exp + 3)) & 0x0F
	return ^byte(sign | exp<<4 | mant)
}

// fakeAudio plays a soft 440 Hz beep every second, for testing without a sound card.
func fakeAudio(ctx context.Context, deliver func([]float32, int, int)) error {
	const rate = 48000
	t := time.NewTicker(20 * time.Millisecond)
	defer t.Stop()
	n := 0
	buf := make([]float32, rate/50*2)
	for {
		select {
		case <-ctx.Done():
			return nil
		case <-t.C:
		}
		for i := 0; i < rate/50; i++ {
			v := float32(0)
			if (n/rate)%2 == 0 && n%rate < rate/4 {
				v = 0.3 * float32(math.Sin(2*math.Pi*440*float64(n)/rate))
			}
			buf[2*i], buf[2*i+1] = v, v
			n++
		}
		deliver(buf, rate, 2)
	}
}
