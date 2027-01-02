//go:build linux

package main

import (
	"fmt"
	"os/exec"
	"strings"
)

func platformCheckFirewall(s *Server) firewallInfo {
	out, err := exec.Command("ufw", "status").CombinedOutput()
	if err != nil {
		if strings.Contains(strings.ToLower(string(out)), "permission") ||
			strings.Contains(strings.ToLower(string(out)), "root") {
			return firewallInfo{firewallNoCheck,
				"Could not check the firewall without permission. If the phone cannot find this laptop, tap Allow in firewall."}
		}
		// No ufw: likely no host firewall blocking LAN, or nftables
		// managed elsewhere. Don't nag; guidance stays one tap away
		// only if the phone actually cannot connect (message path).
		return firewallInfo{firewallAllowed, "No ufw firewall found."}
	}
	active, allowed := parseUfwStatus(string(out))
	if !active || allowed {
		return firewallInfo{firewallAllowed, "Firewall allows Toho Transfer."}
	}
	return firewallInfo{firewallBlocked,
		"ufw may block the phone. Tap Allow in firewall to copy the command, then run it in a terminal."}
}

// platformAllowFirewall on Linux copies the exact ufw command; running
// sudo from the app would need a password prompt we cannot do cleanly.
func platformAllowFirewall(s *Server) error {
	if err := platformCopyText(ufwAllowCommand); err != nil {
		return fmt.Errorf("Run this in a terminal, then reopen Toho Transfer: %s", ufwAllowCommand)
	}
	return fmt.Errorf("Command copied. Paste it in a terminal and press Enter: %s — then reopen Toho Transfer.", ufwAllowCommand)
}
