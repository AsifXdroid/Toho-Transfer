package main

import (
	"fmt"
	"strings"
	"time"
)

// Pairing-code discoverability (complete-pack spirit): the helper runs
// quietly, so the code must be findable without a terminal — installer
// final screen, tray icon menu, Start-menu/desktop shortcut (relaunch with
// -show-code, single-instance safe), and pairing-code.txt fallback.

// formatCode groups the 8-char code for reading aloud/typing: XXXX-XXXX.
// The phone accepts it with or without the hyphen (non-alphanumerics are
// stripped while typing/pasting). Pairing is ONE TIME: after that the
// phone holds a token and never asks again.
func formatCode(code string) string {
	if len(code) == 8 {
		return code[:4] + "-" + code[4:]
	}
	return code
}

func (s *Server) statusText() string {
	s.mu.Lock()
	name, enabled, code := s.cfg.Name, s.cfg.PairingEnabled, s.cfg.PairingCode
	devices := len(s.cfg.Devices)
	s.mu.Unlock()
	var b strings.Builder
	fmt.Fprintf(&b, "Toho Transfer\n\nLaptop: %s\nFolder: %s\n", name, s.root)
	if enabled && code != "" {
		fmt.Fprintf(&b, "\nPAIRING CODE\n\n        %s\n\nType this code in the phone app — only once.\nAfter pairing, the phone connects by itself and never asks again.\n", formatCode(code))
	} else if devices > 0 {
		b.WriteString("\nAlready paired. No code needed.\n" +
			"A new phone can get a code from the paired phone app.\n")
	} else {
		b.WriteString("\nPairing is not enabled right now.\n")
	}
	b.WriteString("\nThe helper runs quietly in the background.\n" +
		"Files from the phone land in the folder above.")
	return b.String()
}

var lastUnpairedNotify time.Time

// Called when a phone discovers us while pairing is still open: nudge the
// laptop user toward the code (tray balloon on Windows, log elsewhere).
func (s *Server) notifyUnpairedPhone() {
	s.mu.Lock()
	enabled := s.cfg.PairingEnabled && s.cfg.PairingCode != ""
	s.mu.Unlock()
	if !enabled {
		return
	}
	if time.Since(lastUnpairedNotify) < 5*time.Minute {
		return
	}
	lastUnpairedNotify = time.Now()
	platformNotify("Toho Transfer",
		"A phone is looking for this laptop. Click the Toho Transfer tray icon to see the pairing code.")
}
