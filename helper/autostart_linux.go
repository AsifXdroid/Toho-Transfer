//go:build linux

package main

import (
	"os"
	"path/filepath"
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
