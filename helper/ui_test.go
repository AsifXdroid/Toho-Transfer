package main

import (
	"image/png"
	"os"
	"testing"
)

func TestFirewallParsers(t *testing.T) {
	netsh := "Rule Name: Toho Transfer TCP\nEnabled: Yes\nDirection: In\nAction: Allow\nProgram: C:\\Users\\x\\TohoTransfer-Laptop.exe\nLocalPort: 47821\n"
	if !parseNetshRules(netsh, `C:\Users\x\TohoTransfer-Laptop.exe`) {
		t.Fatal("netsh allow rule not detected")
	}
	if parseNetshRules("Rule Name: Other\nEnabled: Yes\nDirection: In\nAction: Allow\nProgram: C:\\other.exe\nLocalPort: 80\n", "") {
		t.Fatal("unrelated rule counted as ours")
	}
	if active, allowed := parseUfwStatus("Status: active\n47821/tcp ALLOW Anywhere\n47822/udp ALLOW Anywhere\n"); !active || !allowed {
		t.Fatal("ufw allow not detected")
	}
	if _, allowed := parseUfwStatus("Status: inactive\n"); !allowed {
		t.Fatal("ufw inactive should not block")
	}
	if active, allowed := parseUfwStatus("Status: active\n22/tcp ALLOW Anywhere\n"); !active || allowed {
		t.Fatal("ufw active without our ports should be blocked")
	}
}

func TestRenderStatesFoldOptions(t *testing.T) {
	ids := func(snap uiSnapshot) map[string]bool {
		_, hits := renderFrame(snap, 1120, 720, 1)
		m := map[string]bool{}
		for _, h := range hits {
			if m[h.id] {
				t.Fatalf("duplicate button %q", h.id)
			}
			m[h.id] = true
		}
		return m
	}
	unpaired := ids(uiSnapshot{name: "x11", root: "/home/x/PhoneTransfer", code: "ABCD-EFGH",
		firewall: firewallInfo{firewallAllowed, ""}})
	if !unpaired["copy"] || unpaired["pair"] || unpaired["firewall"] || unpaired["update"] {
		t.Fatalf("unpaired folding wrong: %v", unpaired)
	}
	// Paired phone = firewall clearly not blocking it: card folds away
	// even when the check says blocked/unknown (v1.3.28, Asif screenshot).
	paired := ids(uiSnapshot{name: "x11", root: "/home/x/PhoneTransfer", devices: []string{"Phone"},
		firewall: firewallInfo{firewallBlocked, "blocked"}})
	if paired["copy"] || !paired["pair"] || paired["firewall"] || !paired["open-folder"] {
		t.Fatalf("paired folding wrong: %v", paired)
	}
	blockedUnpaired := ids(uiSnapshot{name: "x11", root: "/r", code: "ABCD-EFGH",
		firewall: firewallInfo{firewallBlocked, "blocked"}})
	if !blockedUnpaired["firewall"] {
		t.Fatalf("blocked+unpaired must show firewall card: %v", blockedUnpaired)
	}
	noCheck := ids(uiSnapshot{name: "x11", root: "/r", code: "ABCD-EFGH",
		firewall: firewallInfo{firewallNoCheck, "unknown"}})
	if noCheck["firewall"] {
		t.Fatalf("unknown firewall must not show scary card: %v", noCheck)
	}
	settings := ids(uiSnapshot{name: "x11", root: "/r", devices: []string{"Phone"}, screen: screenSettings})
	if !settings["forget"] || !settings["stop"] || !settings["check-update"] {
		t.Fatalf("settings actions missing: %v", settings)
	}
}

// Design QA: TOHO_UI_PNG=/tmp/ui.png go test -run TestRenderPNG
func TestRenderPNG(t *testing.T) {
	path := os.Getenv("TOHO_UI_PNG")
	if path == "" {
		t.Skip("set TOHO_UI_PNG")
	}
	snap := uiSnapshot{name: "x11", root: "/home/asif/PhoneTransfer", code: "ABCD-EFGH",
		firewall: firewallInfo{firewallBlocked, "ufw may block the phone. Tap Allow in firewall to copy the command, then run it in a terminal."}}
	if os.Getenv("TOHO_UI_STATE") == "paired" {
		snap.code = ""
		snap.devices = []string{"Asif Phone"}
		snap.firewall = firewallInfo{firewallAllowed, ""}
		snap.update = updateInfo{Available: true, Latest: "1.3.27"}
	}
	if os.Getenv("TOHO_UI_STATE") == "settings" {
		snap.screen = screenSettings
		snap.devices = []string{"Asif Phone"}
	}
	img, _ := renderFrame(snap, 1120, 720, 1)
	f, err := os.Create(path)
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	if err := png.Encode(f, img); err != nil {
		t.Fatal(err)
	}
}
