package main

import "testing"

func TestNewerVersion(t *testing.T) {
	cases := []struct {
		tag, cur string
		want     bool
	}{
		{"v0.2.0", "0.1.0", true},
		{"v0.1.0", "0.1.0", false},
		{"v0.1.10", "0.1.9", true},
		{"v1.0.0", "0.9.9", true},
		{"v0.1.0", "0.2.0", false},
		{"v0.1.0", "0.0.0-dev", true},
	}
	for _, c := range cases {
		if got := newerVersion(c.tag, c.cur); got != c.want {
			t.Errorf("newerVersion(%q,%q)=%v want %v", c.tag, c.cur, got, c.want)
		}
	}
}

// Decode the way the viewer does and check the round trip is close.
func TestMulawRoundTrip(t *testing.T) {
	dec := func(b byte) float32 {
		u := ^b
		sign, exp, mant := u&0x80, (u>>4)&7, u&0x0f
		v := ((int(mant) << 3) + 0x84) << exp
		v -= 0x84
		if sign != 0 {
			v = -v
		}
		return float32(v) / 32768
	}
	for _, x := range []float32{0, 0.001, -0.001, 0.1, -0.1, 0.5, -0.5, 0.99, -0.99} {
		got := dec(linearToMulaw(x))
		tol := float32(0.002) + 0.04*abs32(x)
		if abs32(got-x) > tol {
			t.Errorf("mulaw(%v) -> %v", x, got)
		}
	}
}

func abs32(x float32) float32 {
	if x < 0 {
		return -x
	}
	return x
}
