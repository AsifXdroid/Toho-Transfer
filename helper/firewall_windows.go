//go:build windows

package main

import (
	"fmt"
	"os/exec"
	"strings"
	"syscall"
	"unsafe"
)

func platformCheckFirewall(s *Server) firewallInfo {
	out, err := exec.Command("netsh", "advfirewall", "firewall", "show", "rule", "name=all").Output()
	if err != nil {
		return firewallInfo{firewallNoCheck,
			"Could not check the firewall. If the phone cannot find this laptop, tap Allow in firewall."}
	}
	if parseNetshRules(string(out), currentExePath()) {
		return firewallInfo{firewallAllowed, "Firewall allows Toho Transfer."}
	}
	return firewallInfo{firewallBlocked,
		"The firewall may block the phone. Tap Allow in firewall — Windows will ask once."}
}

// platformAllowFirewall adds program-scoped inbound rules (TCP 47821,
// UDP 47822, local subnet only — same as the installer) through one
// elevated netsh run, so Windows shows a single permission prompt.
func platformAllowFirewall(s *Server) error {
	exe := currentExePath()
	if exe == "" {
		return fmt.Errorf("Could not find the Toho Transfer file. Reopen Toho Transfer, then tap Allow in firewall again.")
	}
	script := strings.Join([]string{
		`netsh advfirewall firewall delete rule name="Toho Transfer TCP" | Out-Null`,
		`netsh advfirewall firewall delete rule name="Toho Transfer UDP" | Out-Null`,
		fmt.Sprintf(`netsh advfirewall firewall add rule name="Toho Transfer TCP" dir=in action=allow program="%s" protocol=TCP localport=47821 remoteip=localsubnet profile=any`, exe),
		fmt.Sprintf(`netsh advfirewall firewall add rule name="Toho Transfer UDP" dir=in action=allow program="%s" protocol=UDP localport=47822 remoteip=localsubnet profile=any`, exe),
	}, "; ")
	// ShellExecuteW runas = the Windows permission prompt.
	ret, _, _ := procShellExecuteW.Call(0,
		uintptr(unsafe.Pointer(utf16("runas"))),
		uintptr(unsafe.Pointer(utf16("powershell.exe"))),
		uintptr(unsafe.Pointer(utf16("-NoProfile -ExecutionPolicy Bypass -Command "+script))),
		0, 0) // SW_HIDE
	if ret <= 32 {
		return fmt.Errorf("Windows permission was not given, so the firewall is unchanged. Tap Allow in firewall and choose Yes when Windows asks.")
	}
	// Elevation runs async; give netsh a moment, then re-check.
	for i := 0; i < 20; i++ {
		if platformCheckFirewall(s).state == firewallAllowed {
			return nil
		}
		sleepMS(500)
	}
	return fmt.Errorf("The firewall rule is still not there. Tap Allow in firewall and choose Yes when Windows asks, or allow Toho Transfer in Windows Defender Firewall settings.")
}

var _ = syscall.UTF16PtrFromString
