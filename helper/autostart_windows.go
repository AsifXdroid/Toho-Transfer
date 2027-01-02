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
