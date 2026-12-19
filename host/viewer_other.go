//go:build !windows

package main

import "fmt"

// The viewer window is Windows-only; elsewhere just print where it lives.
func runViewerWindow(url string) bool {
	fmt.Println("viewer:", url)
	return true
}

func launchViewer() {}

func openURL(u string) { fmt.Println(u) }
