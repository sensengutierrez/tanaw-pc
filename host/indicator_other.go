//go:build !windows

package main

// setCaptureIndicator shows/updates the persistent on-screen "camera/mic is on"
// badge. It is a no-op off Windows (the product is Windows-only).
func setCaptureIndicator(cam, mic bool) {}
