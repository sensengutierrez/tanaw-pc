// TanawPC host: runs on the Windows PC, keeps a connection to the relay, and
// streams the screen to a phone that knows this PC's ID and password.
package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"log"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
)

// Set at build time with -ldflags "-X main.version=... -X main.defaultRelay=... -X main.updateRepo=...".
var (
	version      = "0.0.0-dev"
	defaultRelay = ""
	updateRepo   = "sensengutierrez/tanaw-pc"
)

var logger = log.New(os.Stderr, "", log.LstdFlags)

func logf(format string, args ...any) { logger.Printf(format, args...) }

func setupLog() {
	_ = os.MkdirAll(dataDir(), 0o700)
	p := filepath.Join(dataDir(), "log.txt")
	if fi, err := os.Stat(p); err == nil && fi.Size() > 1<<20 {
		_ = os.Rename(p, p+".1")
	}
	f, err := os.OpenFile(p, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600)
	if err != nil {
		return
	}
	var w io.Writer = f
	if isConsole() {
		w = io.MultiWriter(f, os.Stderr)
	}
	logger.SetOutput(w)
}

func main() {
	headless := flag.Bool("headless", false, "no window, log only (for testing)")
	relay := flag.String("relay", "", "relay URL override, e.g. https://tanaw-relay.example.workers.dev")
	noInstall := flag.Bool("no-install", false, "run from here without copying to the install folder")
	uninstall := flag.Bool("uninstall", false, "remove auto-start and quit")
	showVersion := flag.Bool("version", false, "print version")
	flag.Bool("updated", false, "set after an auto-update restart")
	autostart := flag.Bool("autostart", false, "set when Windows starts us at login")
	relaunchAdmin := flag.Bool("relaunch-admin", false, "set when restarted elevated from the settings window")
	viewer := flag.Bool("viewer", false, "open the viewer window to watch/control another PC")
	flag.Parse()

	if *showVersion {
		fmt.Println(version)
		return
	}
	setupLog()

	// Viewer mode: TanawPC's own window for watching/controlling ANOTHER PC
	// (PC-to-PC). Started by --viewer, the "TanawPC Viewer" shortcut, the tray,
	// or by running the standalone TanawViewer.exe. It never installs or starts
	// the host, so a PC that only controls others needs nothing else.
	if *viewer || isViewerExe() {
		logf("TanawPC Viewer %s starting", version)
		url := viewerStartURL(*relay)
		if !runViewerWindow(url) {
			logf("viewer: WebView2 not available, opening the browser instead")
			openURL(url)
		}
		return
	}
	logf("TanawPC %s starting (%s)", version, currentExe())

	if *uninstall {
		// Remove auto-start, shortcuts, the Installed-apps entry, then hand file
		// deletion to a detached cleaner (it can't delete our own folder while we run).
		uninstallCleanup()
		return
	}

	// First run from Downloads etc: copy to the install folder, enable
	// auto-start, start the installed copy and quit.
	if !*noInstall && !*headless {
		if done, err := installIfNeeded(); err != nil {
			logf("install: %v (running from here instead)", err)
		} else if done {
			return
		}
	}

	release, ok := singleInstance(*relaunchAdmin)
	if !ok {
		logf("another TanawPC is already running")
		// Launched by hand (Start menu / Desktop shortcut) while already running:
		// bring up the running copy's settings window instead of looking dead.
		// The watchdog and login start use --autostart and stay silent.
		if !*autostart {
			showExistingWindow()
		}
		return
	}
	defer release()
	prepareCapture()
	cleanupOldExe()
	// Make TanawPC a normally-installed app: shortcuts + Windows "Installed apps"
	// entry with an uninstaller. Idempotent; skips once registered for this version.
	if !*headless {
		registerInstalled()
		// Keep TanawPC reachable: a scheduled task relaunches it if it ever stops.
		ensureWatchdog()
	}

	cfg, created, err := loadConfig()
	if err != nil {
		logf("config: %v", err)
	}
	if *relay != "" {
		cfg.Relay = *relay
	}
	if cfg.RelayURL() == "" {
		logf("no relay URL: set \"relay\" in %s", configPath())
	}

	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt)
	defer cancel()

	app := &App{cfg: cfg, cancel: cancel}
	app.host = NewHost(cfg, os.Getenv("TANAW_FAKE_SCREEN") == "1", app.setStatus)
	go app.host.Run(ctx)
	go updateLoop(ctx, app.applyUpdate)

	if created {
		logf("first run: ID %s", cfg.PrettyID())
	}

	if *headless {
		logf("headless: ID %s password %s relay %s", cfg.PrettyID(), cfg.Password, cfg.RelayURL())
		<-ctx.Done()
		return
	}
	// No tray icon: TanawPC runs in the background and is seen/ended in Task
	// Manager as "TanawPC". The settings window opens only on a manual launch
	// (or right after "Run as Administrator"), never by itself at login.
	updated := flagSet("updated")
	runUI(ctx, app, (!*autostart && !updated) || *relaunchAdmin) // blocks until closed
}

// isViewerExe: the release also ships this same program as TanawViewer.exe,
// which always opens as the viewer.
func isViewerExe() bool {
	return strings.Contains(strings.ToLower(filepath.Base(currentExe())), "viewer")
}

// viewerStartURL is the relay's viewer page (it asks for the other PC's ID and
// password, and remembers them).
func viewerStartURL(override string) string {
	// Read (never create) the host config: a viewer-only PC has none.
	cfg := &Config{Relay: override}
	if override == "" {
		if data, err := os.ReadFile(configPath()); err == nil {
			_ = json.Unmarshal(data, cfg)
		}
	}
	r := cfg.RelayURL()
	return strings.TrimRight(r, "/") + "/"
}

// flagSet reports whether a boolean flag was given on the command line.
func flagSet(name string) bool {
	set := false
	flag.Visit(func(f *flag.Flag) {
		if f.Name == name {
			set = true
		}
	})
	return set
}
