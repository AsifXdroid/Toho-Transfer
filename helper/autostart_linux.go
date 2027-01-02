//go:build linux

package main

import (
	"os"
	"path/filepath"
	"strings"
)

func platformAutostartStatus() string {
	home, _ := os.UserHomeDir()
	for _, p := range []string{
		filepath.Join(home, ".config/autostart/toho-transfer.desktop"),
		filepath.Join(home, ".config/autostart/PhoneTransfer.desktop"),
	} {
		if _, err := os.Stat(p); err == nil {
			return "Starts by itself after login."
		}
	}
	return "Does not start by itself yet — open Toho Transfer after login."
}

// Self-heal: existing autostart entry must point at THIS exe, not a
// deleted old copy (stale Exec restarted the old version at login).
func platformHealAutostart() {
	home, _ := os.UserHomeDir()
	exe := exePath()
	if exe == "" {
		return
	}
	for _, p := range []string{
		filepath.Join(home, ".config/autostart/toho-transfer.desktop"),
		filepath.Join(home, ".config/autostart/PhoneTransfer.desktop"),
	} {
		data, err := os.ReadFile(p)
		if err != nil {
			continue
		}
		lines := strings.Split(string(data), "\n")
		for i, ln := range lines {
			if strings.HasPrefix(ln, "Exec=") {
				lines[i] = "Exec=" + exe + " -quiet"
			}
		}
		_ = os.WriteFile(p, []byte(strings.Join(lines, "\n")), 0o644)
	}
}
