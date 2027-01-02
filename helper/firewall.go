package main

// Firewall detection + one-button allow. The phone reaches the helper
// on TCP 47821 + UDP 47822; if the laptop firewall blocks those, pairing
// looks broken. The app window shows this plainly and offers one button.

import "strings"

// parseNetshRules: netsh advfirewall firewall show rule name=all output.
// Allowed when an enabled inbound allow rule covers our program or ports.
func parseNetshRules(out, exePath string) bool {
	var enabled, inbound, allow, ours bool
	flush := func() bool { return enabled && inbound && allow && ours }
	for _, line := range strings.Split(out, "\n") {
		l := strings.TrimSpace(line)
		low := strings.ToLower(l)
		if strings.HasPrefix(low, "rule name:") {
			if flush() {
				return true
			}
			enabled, inbound, allow, ours = false, false, false, false
			if strings.Contains(low, "toho") || strings.Contains(low, "phonetransfer") {
				ours = true
			}
			continue
		}
		switch {
		case strings.HasPrefix(low, "enabled:"):
			enabled = strings.Contains(low, "yes")
		case strings.HasPrefix(low, "direction:"):
			inbound = strings.Contains(low, "in")
		case strings.HasPrefix(low, "action:"):
			allow = strings.Contains(low, "allow")
		case strings.HasPrefix(low, "program:"):
			if exePath != "" && strings.Contains(low, strings.ToLower(exePath)) {
				ours = true
			}
		case strings.HasPrefix(low, "localport:"):
			if strings.Contains(low, "47821") || strings.Contains(low, "47822") {
				ours = true
			}
		}
	}
	return flush()
}

// parseUfwStatus: `ufw status` output.
func parseUfwStatus(out string) (active, allowed bool) {
	low := strings.ToLower(out)
	if strings.Contains(low, "status: inactive") {
		return false, true // firewall off: nothing blocks the phone
	}
	if !strings.Contains(low, "status: active") {
		return false, false
	}
	active = true
	tcp := strings.Contains(low, "47821")
	udp := strings.Contains(low, "47822")
	return active, tcp && udp
}

const ufwAllowCommand = "sudo ufw allow 47821/tcp && sudo ufw allow 47822/udp"
