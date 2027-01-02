//go:build linux

package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestLinuxAutostartEnsureAndFolderIcon(t *testing.T) {
	home := t.TempDir()
	t.Setenv("HOME", home)
	platformEnsureAutostart(true)
	data, err := os.ReadFile(autostartDesktopPath())
	if err != nil {
		t.Fatal("autostart desktop file not created:", err)
	}
	if !strings.Contains(string(data), "-quiet") ||
		!strings.Contains(string(data), "Icon=toho-transfer") {
		t.Fatalf("autostart entry wrong:\n%s", data)
	}
	if !platformAutostartEntry() {
		t.Fatal("entry check")
	}
	platformEnsureAutostart(false)
	if platformAutostartEntry() {
		t.Fatal("autostart off must remove entry")
	}

	root := t.TempDir()
	platformFolderIcon(root)
	dir, err := os.ReadFile(filepath.Join(root, ".directory"))
	if err != nil || !strings.Contains(string(dir), "Icon=") {
		t.Fatalf(".directory: %v %s", err, dir)
	}
	if _, err := os.Stat(filepath.Join(root, ".toho-transfer.png")); err != nil {
		t.Fatal("folder logo png missing")
	}
	// User's own .directory is never overwritten.
	_ = os.WriteFile(filepath.Join(root, ".directory"),
		[]byte("[Desktop Entry]\nIcon=user\n"), 0o644)
	platformFolderIcon(root)
	dir, _ = os.ReadFile(filepath.Join(root, ".directory"))
	if !strings.Contains(string(dir), "Icon=user") {
		t.Fatal("user .directory overwritten")
	}
}
