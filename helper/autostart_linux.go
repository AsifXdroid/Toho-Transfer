//go:build linux

package main

import (
	"os"
	"path/filepath"
	"strings"
)

func autostartDesktopPath() string {
	home, _ := os.UserHomeDir()
	return filepath.Join(home, ".config/autostart/toho-transfer.desktop")
}

func platformAutostartEntry() bool {
	_, err := os.Stat(autostartDesktopPath())
	return err == nil
}

// Ensure: create on first launch, self-heal Exec to THIS exe
// (AppImage path when running as AppImage), -quiet background start.
// Off: remove our entry (legacy PhoneTransfer.desktop too).
func platformEnsureAutostart(on bool) {
	home, _ := os.UserHomeDir()
	legacy := filepath.Join(home, ".config/autostart/PhoneTransfer.desktop")
	if !on {
		_ = os.Remove(autostartDesktopPath())
		_ = os.Remove(legacy)
		return
	}
	exe := exePath()
	if exe == "" {
		return
	}
	_ = os.Remove(legacy) // one entry only, ours
	dir := filepath.Dir(autostartDesktopPath())
	if os.MkdirAll(dir, 0o755) != nil {
		return
	}
	// Quote Exec path for spaces (desktop-entry spec).
	execLine := exe
	if strings.ContainsAny(exe, " \t") {
		execLine = "\"" + strings.ReplaceAll(exe, "\"", "\\\"") + "\""
	}
	content := "[Desktop Entry]\n" +
		"Type=Application\n" +
		"Name=Toho Transfer\n" +
		"Comment=Phone to laptop transfer, quietly in the background\n" +
		"Exec=" + execLine + " -quiet\n" +
		"Icon=toho-transfer\n" +
		"Terminal=false\n" +
		"X-GNOME-Autostart-enabled=true\n"
	_ = os.WriteFile(autostartDesktopPath(), []byte(content), 0o644)
}
