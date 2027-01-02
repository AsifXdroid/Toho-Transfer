//go:build windows

package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"strings"
)

// Transfer folder shows the Toho logo in Explorer: hidden
// toho-transfer.ico + desktop.ini pointing at it, folder marked
// system so Explorer honours desktop.ini. Self-heals on start;
// never overwrites a desktop.ini the user wrote themselves
// (only ours, recognised by the marker comment).
func platformFolderIcon(root string) {
	ico := filepath.Join(root, "toho-transfer.ico")
	ini := filepath.Join(root, "desktop.ini")
	if data, err := os.ReadFile(ini); err == nil &&
		!strings.Contains(string(data), "Toho Transfer") {
		return // user's own desktop.ini — leave it alone
	}
	_ = os.WriteFile(ico, iconICO, 0o644)
	content := "[.ShellClassInfo]\r\n" +
		"IconResource=toho-transfer.ico,0\r\n" +
		"InfoTip=Toho Transfer — files from the phone land here\r\n" +
		"; Toho Transfer folder icon (safe to delete; recreated on start)\r\n"
	_ = os.WriteFile(ini, []byte(content), 0o644)
	// Hidden+system on the two files, system on the folder itself
	// (Explorer only reads desktop.ini for system/read-only folders).
	_ = exec.Command("attrib", "+h", "+s", ico).Run()
	_ = exec.Command("attrib", "+h", "+s", ini).Run()
	_ = exec.Command("attrib", "+s", root).Run()
}
