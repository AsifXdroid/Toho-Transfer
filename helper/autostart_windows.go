//go:build windows

package main

import "os/exec"

const runKey = `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`

func platformAutostartEntry() bool {
	return exec.Command("reg", "query", runKey, "/v", "PhoneTransferHelper").Run() == nil
}

// Ensure: create on first launch, self-heal to THIS exe, -quiet so
// login start is background only (tray icon, no window popup).
// Off: remove the entry.
func platformEnsureAutostart(on bool) {
	if !on {
		_ = exec.Command("reg", "delete", runKey, "/v", "PhoneTransferHelper", "/f").Run()
		return
	}
	exe := exePath()
	if exe == "" {
		return
	}
	_ = exec.Command("reg", "add", runKey,
		"/v", "PhoneTransferHelper", "/t", "REG_SZ",
		"/d", "\""+exe+"\" -quiet", "/f").Run()
}
