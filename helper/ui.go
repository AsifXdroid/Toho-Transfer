package main

// Full app window for the laptop helper (Asif, 2027-01-02): a real
// native window, not a browser page. Same design as the mobile app —
// pure black, big plain words, white hero card, one sparing green
// (#4ADE80, the logo green), sidebar navigation.
// Options fold by state: paired shows paired actions only, unpaired
// shows the code only, firewall card only when not allowed, update
// card only when an update exists. One button per action.
//
// Rendering is a shared software framebuffer (ui_render.go) presented
// by a Win32 window on Windows and an X11 window on Linux, so both
// look identical and the release build stays CGO-free. The loopback
// page remains only as a fallback if no window can open.

import (
	"errors"
	"fmt"
	"strings"
	"sync"
	"time"
)

var errNoClipboard = errors.New("no clipboard tool")

type uiScreen int

const (
	screenHome uiScreen = iota
	screenSettings
)

type firewallState int

const (
	firewallUnknown firewallState = iota // not checked yet
	firewallAllowed
	firewallBlocked // checked: no allow rule
	firewallNoCheck // could not check (no permission/tool)
)

type firewallInfo struct {
	state  firewallState
	detail string // plain status line
}

type uiState struct {
	mu       sync.Mutex
	screen   uiScreen
	message  string // plain: what happened + what to do
	firewall firewallInfo
	fwBusy   bool
	upBusy   bool
	confirm  string // action awaiting a second tap ("forget"/"stop")
	copiedAt time.Time
}

var ui = &uiState{firewall: firewallInfo{state: firewallUnknown, detail: "Checking…"}}

func (u *uiState) setMessage(m string) {
	u.mu.Lock()
	u.message = m
	u.mu.Unlock()
	platformUIRefresh()
}

// uiSnapshot is everything one frame needs.
type uiSnapshot struct {
	name     string
	root     string
	code     string // formatted, "" when pairing closed
	devices  []string
	update   updateInfo
	screen   uiScreen
	message  string
	firewall firewallInfo
	fwBusy   bool
	upBusy   bool
	confirm  string
	copied   bool
	autostart bool
}

func (s *Server) uiSnapshot() uiSnapshot {
	s.mu.Lock()
	name, enabled, code := s.cfg.Name, s.cfg.PairingEnabled, s.cfg.PairingCode
	devices := make([]string, 0, len(s.cfg.Devices))
	for _, d := range s.cfg.Devices {
		devices = append(devices, d.Name)
	}
	s.mu.Unlock()
	ui.mu.Lock()
	defer ui.mu.Unlock()
	snap := uiSnapshot{
		name: name, root: s.root, devices: devices,
		update: s.updateSnapshot(), screen: ui.screen,
		message: ui.message, firewall: ui.firewall,
		fwBusy: ui.fwBusy, upBusy: ui.upBusy, confirm: ui.confirm,
		copied: time.Since(ui.copiedAt) < 2*time.Second,
		autostart: s.autostartEnabled(),
	}
	if enabled && code != "" {
		snap.code = formatCode(code)
	}
	return snap
}

func (snap uiSnapshot) paired() bool { return len(snap.devices) > 0 }

// ---- actions (one button each, called from window hit-testing) ----

func (s *Server) uiAction(id string) {
	switch id {
	case "nav-settings":
		ui.mu.Lock()
		ui.screen = screenSettings
		ui.confirm = ""
		ui.mu.Unlock()
	case "nav-home":
		ui.mu.Lock()
		ui.screen = screenHome
		ui.confirm = ""
		ui.mu.Unlock()
	case "pair": // show a fresh code (paired phone keeps working)
		s.mu.Lock()
		_, err := s.reopenPairingLocked()
		s.mu.Unlock()
		if err != nil {
			ui.setMessage("Could not make a pairing code. Close and open Toho Transfer, then try again.")
			return
		}
		ui.setMessage("")
	case "copy":
		snap := s.uiSnapshot()
		if snap.code == "" {
			return
		}
		if err := platformCopyText(strings.ReplaceAll(snap.code, "-", "")); err != nil {
			ui.setMessage("Could not copy the code. Type it in the phone app instead — it is shown above.")
			return
		}
		ui.mu.Lock()
		ui.copiedAt = time.Now()
		ui.message = ""
		ui.mu.Unlock()
	case "open-folder":
		platformOpenFolder(s.root)
	case "firewall":
		go s.uiAllowFirewall()
	case "update":
		go s.uiUpdate()
	case "check-update":
		go func() {
			ui.mu.Lock()
			ui.upBusy = true
			ui.mu.Unlock()
			platformUIRefresh()
			info := s.checkUpdate()
			ui.mu.Lock()
			ui.upBusy = false
			ui.mu.Unlock()
			if info.Available {
				ui.mu.Lock()
				ui.screen = screenHome
				ui.mu.Unlock()
				ui.setMessage("")
			} else {
				ui.setMessage(info.Message)
			}
		}()
	case "autostart-toggle":
		on := !s.autostartEnabled()
		s.setAutostart(on)
		if on {
			ui.setMessage("Toho Transfer will start quietly when the laptop starts.")
		} else {
			ui.setMessage("Toho Transfer will not start by itself. Open it after login.")
		}
	case "forget":
		if !ui.confirmTap("forget") {
			ui.setMessage("Forget the paired phone? It will need a new code. Tap Forget again to confirm.")
			return
		}
		s.mu.Lock()
		_, _, err := s.forgetDevicesLocked(func(Device) bool { return true })
		s.mu.Unlock()
		if err != nil {
			ui.setMessage("Could not forget the phone. Close and open Toho Transfer, then try again.")
			return
		}
		ui.mu.Lock()
		ui.screen = screenHome
		ui.mu.Unlock()
		ui.setMessage("Phone forgotten. Type the new code in the phone app to pair again.")
	case "stop":
		if !ui.confirmTap("stop") {
			ui.setMessage("Stop Toho Transfer? The phone cannot connect until you open it again. Tap Stop again to confirm.")
			return
		}
		if s.requestQuit != nil {
			s.requestQuit()
		}
	}
	platformUIRefresh()
}

func (u *uiState) confirmTap(id string) bool {
	u.mu.Lock()
	defer u.mu.Unlock()
	if u.confirm == id {
		u.confirm = ""
		return true
	}
	u.confirm = id
	return false
}

func (s *Server) uiUpdate() {
	ui.mu.Lock()
	if ui.upBusy {
		ui.mu.Unlock()
		return
	}
	ui.upBusy = true
	ui.mu.Unlock()
	platformUIRefresh()
	defer func() {
		ui.mu.Lock()
		ui.upBusy = false
		ui.mu.Unlock()
		platformUIRefresh()
	}()
	if err := s.applySelfUpdate(); err != nil {
		ui.setMessage(fmt.Sprintf("Update did not finish. %s", plainUpdateError(err)))
		return
	}
	ui.setMessage("Updated. Toho Transfer is restarting — pairing and files stay as they are.")
}

// updateStageWords: plain stage + % for the progress bar (Asif:
// download percentage + install stage, visible until restart/retry).
func updateStageWords(u updateInfo) string {
	switch u.Stage {
	case "downloading":
		if u.Percent >= 0 {
			return fmt.Sprintf("Downloading update… %d%%", u.Percent)
		}
		return "Downloading update…"
	case "verifying":
		return "Checking the download… 100%"
	case "installing":
		return "Installing update… 100%"
	case "restarting":
		return "Restarting Toho Transfer… 100%"
	case "failed":
		if u.Percent > 0 {
			return fmt.Sprintf("Stopped at %d%% — tap Try update again.", u.Percent)
		}
		return "Stopped — tap Try update again."
	}
	return "Updating…"
}

func plainUpdateError(err error) string {
	m := err.Error()
	switch {
	case strings.Contains(m, "no update available"):
		return "You are already up to date."
	case strings.Contains(m, "download"):
		return "The download failed. Check the internet connection, then tap Update again."
	case strings.Contains(m, "SHA256SUMS") || strings.Contains(m, "checksum"):
		return "The download could not be verified, so nothing was changed. Tap Update again."
	default:
		return m
	}
}

func (s *Server) uiAllowFirewall() {
	ui.mu.Lock()
	if ui.fwBusy {
		ui.mu.Unlock()
		return
	}
	ui.fwBusy = true
	ui.mu.Unlock()
	platformUIRefresh()
	err := platformAllowFirewall(s)
	ui.mu.Lock()
	ui.fwBusy = false
	ui.mu.Unlock()
	if err != nil {
		ui.setMessage(err.Error())
	} else {
		ui.setMessage("")
	}
	s.refreshFirewall()
}

// refreshFirewall checks in the background; the card folds away when
// the firewall already allows Toho Transfer.
func (s *Server) refreshFirewall() {
	go func() {
		info := platformCheckFirewall(s)
		ui.mu.Lock()
		ui.firewall = info
		ui.mu.Unlock()
		platformUIRefresh()
	}()
}
