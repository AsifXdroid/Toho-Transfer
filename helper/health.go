package main

import (
	"fmt"
	"net"
	"sync/atomic"
	"time"
)

// Health checks shown plainly in the Windows window / local page.
// Each check: ok, plain line, plain fix. Never silent.

type healthCheck struct {
	OK   bool   `json:"ok"`
	Line string `json:"line"`
	Fix  string `json:"fix,omitempty"`
}

var lastPhoneSeenUnix atomic.Int64

func markPhoneSeen() { lastPhoneSeenUnix.Store(time.Now().Unix()) }

func hasPrivateIPv4() bool {
	ifaces, err := net.Interfaces()
	if err != nil {
		return false
	}
	for _, ifc := range ifaces {
		if ifc.Flags&net.FlagUp == 0 || ifc.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, _ := ifc.Addrs()
		for _, a := range addrs {
			ipnet, ok := a.(*net.IPNet)
			if ok && ipnet.IP.To4() != nil && ipnet.IP.IsPrivate() {
				return true
			}
		}
	}
	return false
}

func (s *Server) healthChecks() []healthCheck {
	checks := []healthCheck{}
	if hasPrivateIPv4() {
		checks = append(checks, healthCheck{true, "Connected to Wi-Fi / hotspot / cable", ""})
	} else {
		checks = append(checks, healthCheck{false, "No Wi-Fi connection found",
			"Connect this laptop to the same Wi-Fi as the phone, or turn on the phone hotspot / USB tethering."})
	}
	fwOK, fwKnown := platformFirewallAllowed()
	switch {
	case !fwKnown:
		checks = append(checks, healthCheck{true, "Firewall check not needed here", ""})
	case fwOK:
		checks = append(checks, healthCheck{true, "Windows Firewall allows Toho Transfer (private network)", ""})
	default:
		checks = append(checks, healthCheck{false, "Windows Firewall is blocking Toho Transfer",
			"Tap Allow in Toho Transfer and approve the Windows prompt. Private network only."})
	}
	s.mu.Lock()
	var last int64
	for _, d := range s.cfg.Devices {
		if d.LastSeenUnix > last {
			last = d.LastSeenUnix
		}
	}
	paired := len(s.cfg.Devices)
	s.mu.Unlock()
	if seen := lastPhoneSeenUnix.Load(); seen > last {
		last = seen
	}
	switch {
	case last > 0 && time.Since(time.Unix(last, 0)) < 10*time.Minute:
		checks = append(checks, healthCheck{true, "Phone seen recently", ""})
	case paired > 0:
		checks = append(checks, healthCheck{false, "Paired phone not seen yet",
			"Open Toho Transfer on the phone, on the same Wi-Fi / hotspot / cable."})
	default:
		checks = append(checks, healthCheck{false, "No phone paired yet",
			"Type the pairing code in the phone app, only once."})
	}
	return checks
}

func (s *Server) healthText() string {
	out := ""
	for _, c := range s.healthChecks() {
		mark := "✓"
		if !c.OK {
			mark = "!"
		}
		out += fmt.Sprintf("%s %s\n", mark, c.Line)
		if c.Fix != "" {
			out += "   " + c.Fix + "\n"
		}
	}
	return out
}
