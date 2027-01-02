//go:build linux

package main

import (
	"os"
	"path/filepath"
	"strings"
)

// Transfer folder shows the Toho logo in Dolphin/Nautilus:
// .directory with Icon= pointing at a hidden logo PNG in the folder.
// Self-heals on start; never overwrites a user's own .directory
// (only ours, recognised by the marker comment).
func platformFolderIcon(root string) {
	png := filepath.Join(root, ".toho-transfer.png")
	dirFile := filepath.Join(root, ".directory")
	if data, err := os.ReadFile(dirFile); err == nil &&
		!strings.Contains(string(data), "Toho Transfer") {
		return // user's own .directory — leave it alone
	}
	_ = os.WriteFile(png, iconPNG, 0o644)
	content := "[Desktop Entry]\n" +
		"Icon=" + png + "\n" +
		"Name=PhoneTransfer\n" +
		"Comment=Toho Transfer — files from the phone land here\n" +
		"# Toho Transfer folder icon (safe to delete; recreated on start)\n"
	_ = os.WriteFile(dirFile, []byte(content), 0o644)
}
