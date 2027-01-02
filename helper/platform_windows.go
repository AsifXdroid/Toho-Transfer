//go:build windows

package main

import (
	"os"
	"os/exec"
	"strings"
	"syscall"
	"unsafe"
)

// Firewall: private profile only, never public. Program rule covers
// TCP 47821 + UDP 47822 for this exe only.
const firewallRuleName = "Toho Transfer"

func platformFirewallAllowed() (allowed, known bool) {
	out, err := exec.Command("netsh", "advfirewall", "firewall", "show", "rule",
		"name="+firewallRuleName).CombinedOutput()
	if err != nil {
		return false, true
	}
	text := strings.ToLower(string(out))
	return strings.Contains(text, "enabled:") && strings.Contains(text, "yes") &&
		strings.Contains(text, "private"), true
}

// platformAllowFirewall asks Windows (one admin prompt) to add the
// private-only rule. Returns false if the prompt was declined.
func platformAllowFirewall() bool {
	exe, err := os.Executable()
	if err != nil {
		return false
	}
	params := "advfirewall firewall add rule name=\"" + firewallRuleName +
		"\" dir=in action=allow program=\"" + exe + "\" profile=private enable=yes"
	ret, _, _ := shell32.NewProc("ShellExecuteW").Call(0,
		uintptr(unsafe.Pointer(utf16("runas"))),
		uintptr(unsafe.Pointer(utf16("netsh.exe"))),
		uintptr(unsafe.Pointer(utf16(params))),
		0, 0) // SW_HIDE
	return ret > 32
}

const runKeyPath = `Software\Microsoft\Windows\CurrentVersion\Run`
const runValueName = "TohoTransfer"

func platformAutoStartEnabled() bool {
	out, err := exec.Command("reg", "query", `HKCU\`+runKeyPath, "/v", runValueName).CombinedOutput()
	return err == nil && strings.Contains(string(out), runValueName)
}

func platformSetAutoStart(on bool) bool {
	if !on {
		return exec.Command("reg", "delete", `HKCU\`+runKeyPath, "/v", runValueName, "/f").Run() == nil
	}
	exe, err := os.Executable()
	if err != nil {
		return false
	}
	return exec.Command("reg", "add", `HKCU\`+runKeyPath, "/v", runValueName,
		"/t", "REG_SZ", "/d", `"`+exe+`" -quiet`, "/f").Run() == nil
}

var _ = syscall.UTF16PtrFromString
