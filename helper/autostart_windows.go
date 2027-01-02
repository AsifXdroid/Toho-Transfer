//go:build windows

package main

import "os/exec"

func platformAutostartStatus() string {
	out, err := exec.Command("reg", "query",
		`HKCU\Software\Microsoft\Windows\CurrentVersion\Run`, "/v", "PhoneTransferHelper").Output()
	if err == nil && len(out) > 0 {
		return "Starts by itself after login."
	}
	return "Does not start by itself yet — run the installer once, or open Toho Transfer after login."
}

// Self-heal: if the Run entry exists, point it at THIS exe.
func platformHealAutostart() {
	exe := exePath()
	if exe == "" {
		return
	}
	if exec.Command("reg", "query", `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`,
		"/v", "PhoneTransferHelper").Run() != nil {
		return
	}
	_ = exec.Command("reg", "add", `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`,
		"/v", "PhoneTransferHelper", "/t", "REG_SZ",
		"/d", "\""+exe+"\" -quiet", "/f").Run()
}
