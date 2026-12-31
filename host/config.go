package main

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"math/big"
	"os"
	"path/filepath"
	"strings"
)

// Config is saved as JSON in the app's data folder.
type Config struct {
	ID       string `json:"id"`       // 9 digits, what the viewer types
	Password string `json:"password"` // checked by this PC, never by the relay
	HostKey  string `json:"host_key"` // proves to the relay that this PC owns the ID
	Name     string `json:"name"`     // shown in the viewer
	Relay    string `json:"relay,omitempty"`
	// Control lets an authenticated viewer move the mouse and type on this PC.
	// nil (field absent) means enabled — it is a core feature of the tool and the
	// viewer still needs the password. The tray menu can switch it off.
	Control *bool `json:"control,omitempty"`
	// Lang is the tray menu language: "tl" (Tagalog, default) or "en" (English).
	Lang string `json:"lang,omitempty"`
	// Hotkey is the digit sequence typed while Ctrl is held to open the window
	// (there is no tray icon). Empty means the default, "5253".
	Hotkey string `json:"hotkey,omitempty"`
	// Login is the owner's account (nil until the first paired device creates
	// it) and Sessions the devices signed in to it. See login.go.
	Login    *Login         `json:"login,omitempty"`
	Sessions []LoginSession `json:"sessions,omitempty"`
}

// ControlEnabled reports whether remote mouse/keyboard control is allowed.
func (c *Config) ControlEnabled() bool { return c.Control == nil || *c.Control }

// HotkeyOrDefault returns the open-window hotkey digits, sanitized to 2..8
// digits, defaulting to "5253".
func (c *Config) HotkeyOrDefault() string { return sanitizeHotkey(c.Hotkey) }

// sanitizeHotkey keeps only digits, caps at 8, and falls back to "5253" when
// fewer than 2 remain (too short to be a deliberate sequence).
func sanitizeHotkey(s string) string {
	var b strings.Builder
	for _, r := range s {
		if r >= '0' && r <= '9' {
			b.WriteByte(byte(r))
			if b.Len() == 8 {
				break
			}
		}
	}
	if b.Len() < 2 {
		return "5253"
	}
	return b.String()
}

// LangOrDefault returns the tray language, defaulting to Tagalog.
func (c *Config) LangOrDefault() string {
	if c.Lang == "en" {
		return "en"
	}
	return "tl"
}

func dataDir() string {
	if d := os.Getenv("TANAW_DATA"); d != "" {
		return d
	}
	base, err := os.UserConfigDir()
	if err != nil {
		base = "."
	}
	return filepath.Join(base, "TanawPC")
}

func configPath() string { return filepath.Join(dataDir(), "config.json") }

func randDigits(n int) string {
	var b strings.Builder
	for i := 0; i < n; i++ {
		d, _ := rand.Int(rand.Reader, big.NewInt(10))
		if i == 0 && d.Int64() == 0 {
			d = big.NewInt(1)
		}
		b.WriteByte(byte('0' + d.Int64()))
	}
	return b.String()
}

// No 0/O/1/l/I so it's easy to read off a screen and type on a phone.
const pwAlphabet = "abcdefghjkmnpqrstuvwxyz23456789"

func randPassword(n int) string {
	var b strings.Builder
	for i := 0; i < n; i++ {
		d, _ := rand.Int(rand.Reader, big.NewInt(int64(len(pwAlphabet))))
		b.WriteByte(pwAlphabet[d.Int64()])
	}
	return b.String()
}

func randHex(nBytes int) string {
	b := make([]byte, nBytes)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

// loadConfig reads the config, creating one on first run. created reports a new config.
func loadConfig() (cfg *Config, created bool, err error) {
	cfg = &Config{}
	data, err := os.ReadFile(configPath())
	if err == nil {
		err = json.Unmarshal(data, cfg)
	}
	if err != nil && !os.IsNotExist(err) {
		logf("config unreadable (%v), making a new one", err)
	}
	if cfg.ID == "" || cfg.Password == "" || cfg.HostKey == "" {
		created = true
		if cfg.ID == "" {
			cfg.ID = randDigits(9)
		}
		if cfg.Password == "" {
			cfg.Password = randPassword(8)
		}
		if cfg.HostKey == "" {
			cfg.HostKey = randHex(32)
		}
	}
	if cfg.Name == "" {
		cfg.Name, _ = os.Hostname()
	}
	if created {
		err = saveConfig(cfg)
	} else {
		err = nil
	}
	return cfg, created, err
}

func saveConfig(cfg *Config) error {
	if err := os.MkdirAll(dataDir(), 0o700); err != nil {
		return err
	}
	data, _ := json.MarshalIndent(cfg, "", "  ")
	tmp := configPath() + ".tmp"
	if err := os.WriteFile(tmp, data, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, configPath())
}

func (c *Config) RelayURL() string {
	r := c.Relay
	if r == "" {
		r = defaultRelay
	}
	return strings.TrimRight(r, "/")
}

// PrettyID formats 123456789 as "123 456 789".
func (c *Config) PrettyID() string {
	if len(c.ID) != 9 {
		return c.ID
	}
	return c.ID[0:3] + " " + c.ID[3:6] + " " + c.ID[6:9]
}
