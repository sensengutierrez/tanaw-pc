//go:build !windows

package main

// Installed-app registration (shortcuts, Installed-apps entry, uninstall cleanup,
// the already-running balloon) is Windows-only; these are no-ops elsewhere so the
// host still builds and tests on Linux CI.
func registerInstalled()  {}
func uninstallCleanup()   {}
func showRunningBalloon() {}

// Watchdog (auto-restart scheduled task) is Windows-only.
func ensureWatchdog()        {}
func watchdogEnabled() bool  { return false }
func setWatchdog(bool) error { return nil }
func removeWatchdog()        {}
