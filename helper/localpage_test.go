package main

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func localReq(srv *Server, method, path, remote, host, token string) *httptest.ResponseRecorder {
	req := httptest.NewRequest(method, "http://127.0.0.1:47823"+path, nil)
	req.RemoteAddr = remote
	req.Host = host
	if token != "" {
		req.Header.Set("X-Toho-Token", token)
	}
	rec := httptest.NewRecorder()
	srv.localHandler().ServeHTTP(rec, req)
	return rec
}

func TestLocalPage(t *testing.T) {
	env := newTestEnv(t)
	srv := env.srv
	srv.localToken = "test-token"
	code := formatCode(srv.cfg.PairingCode)
	if srv.cfg.PairingCode == "" {
		t.Fatal("expected pairing code on first run")
	}

	// Page from loopback: logo, name, ready, big grouped code, folder.
	rec := localReq(srv, "GET", "/", "127.0.0.1:5000", "127.0.0.1:47823", "")
	body := rec.Body.String()
	if rec.Code != 200 {
		t.Fatalf("page status %d", rec.Code)
	}
	for _, want := range []string{"Toho Transfer", "Laptop ready", code, "#4ADE80", "Open folder", "Stop Toho Transfer", srv.root} {
		if !strings.Contains(body, want) {
			t.Errorf("page missing %q", want)
		}
	}

	// Status JSON carries the grouped code.
	rec = localReq(srv, "GET", "/status", "127.0.0.1:5000", "127.0.0.1:47823", "")
	if rec.Code != 200 || !strings.Contains(rec.Body.String(), code) {
		t.Errorf("status = %d %s", rec.Code, rec.Body.String())
	}

	// Non-loopback and DNS-rebinding hosts are refused: code never on LAN.
	if rec := localReq(srv, "GET", "/", "192.168.1.50:5000", "127.0.0.1:47823", ""); rec.Code != 403 {
		t.Errorf("LAN request status = %d, want 403", rec.Code)
	}
	if rec := localReq(srv, "GET", "/", "127.0.0.1:5000", "evil.example:47823", ""); rec.Code != 403 {
		t.Errorf("rebinding host status = %d, want 403", rec.Code)
	}

	// Actions need the per-run token (a random website cannot stop us).
	quit := false
	srv.requestQuit = func() { quit = true }
	if rec := localReq(srv, "POST", "/quit", "127.0.0.1:5000", "127.0.0.1:47823", ""); rec.Code != 403 {
		t.Errorf("quit without token = %d, want 403", rec.Code)
	}
	if rec := localReq(srv, "POST", "/quit", "127.0.0.1:5000", "127.0.0.1:47823", "test-token"); rec.Code != http.StatusOK {
		t.Errorf("quit with token = %d, want 200", rec.Code)
	}
	// quit fires after a short delay; just ensure handler accepted it.
	_ = quit
}

// Regression (Asif 2027-01-01): disconnect in the app left the laptop page
// saying "ALREADY PAIRED. NO CODE NEEDED" with no way to get a code.
// Phone unpair must forget + reopen pairing; page buttons always work.
func TestUnpairAndReopenPairingNoDeadEnd(t *testing.T) {
	e := newTestEnv(t)
	srv := e.srv
	srv.localToken = "test-token"
	token := e.pair(t)
	if srv.cfg.PairingEnabled {
		t.Fatal("pairing should close after first pair")
	}
	// Page while paired: buttons always present, no dead-end wording.
	rec := localReq(srv, "GET", "/", "127.0.0.1:5000", "127.0.0.1:47823", "")
	for _, want := range []string{"Pair a phone", "Forget paired phone", "Show new code"} {
		if !strings.Contains(rec.Body.String(), want) {
			t.Errorf("paired page missing %q", want)
		}
	}
	if strings.Contains(rec.Body.String(), "ALREADY PAIRED. NO CODE NEEDED") {
		t.Error("dead-end wording still on page")
	}
	// Page Pair button (token-guarded): fresh code, phone keeps working.
	if rec := localReq(srv, "POST", "/pair", "127.0.0.1:5000", "127.0.0.1:47823", ""); rec.Code != 403 {
		t.Errorf("/pair without token = %d, want 403", rec.Code)
	}
	rec = localReq(srv, "POST", "/pair", "127.0.0.1:5000", "127.0.0.1:47823", "test-token")
	if rec.Code != 200 || !srv.cfg.PairingEnabled || srv.cfg.PairingCode == "" ||
		!strings.Contains(rec.Body.String(), formatCode(srv.cfg.PairingCode)) {
		t.Fatalf("/pair = %d %s", rec.Code, rec.Body.String())
	}
	oldCode := srv.cfg.PairingCode
	if status, _, _ := e.do("GET", "/v1/status", token, nil, nil); status != 200 {
		t.Fatalf("paired phone must keep working after Show new code, got %d", status)
	}
	// Showing another code invalidates the previous unused one.
	localReq(srv, "POST", "/pair", "127.0.0.1:5000", "127.0.0.1:47823", "test-token")
	if srv.cfg.PairingCode == oldCode {
		t.Fatal("new code must differ from previous unused code")
	}
	if status, _, _ := e.do("POST", "/v1/pair", "", map[string]any{"code": oldCode}, nil); status != 403 {
		t.Fatalf("old unused code: want 403 got %d", status)
	}
	// Phone disconnects: unpair removes it and reopens pairing fresh.
	if status, _, _ := e.do("POST", "/v1/unpair", "", map[string]any{}, nil); status != 401 {
		t.Fatalf("unpair without token: want 401 got %d", status)
	}
	status, m, _ := e.do("POST", "/v1/unpair", token, map[string]any{}, nil)
	if status != 200 || m["unpaired"].(float64) != 1 {
		t.Fatalf("unpair: %d %v", status, m)
	}
	if status, _, _ := e.do("GET", "/v1/status", token, nil, nil); status != 401 {
		t.Fatalf("unpaired token: want 401 got %d", status)
	}
	if !srv.cfg.PairingEnabled || srv.cfg.PairingCode == "" || len(srv.cfg.Devices) != 0 {
		t.Fatal("after unpair: pairing must be open with fresh code, no devices")
	}
	// Re-pair with the fresh code works (the exact Asif flow).
	token = e.pair(t)
	// Laptop page Forget: removes phone, fresh code shown immediately.
	rec = localReq(srv, "POST", "/forget-phone", "127.0.0.1:5000", "127.0.0.1:47823", "test-token")
	if rec.Code != 200 || len(srv.cfg.Devices) != 0 || !srv.cfg.PairingEnabled ||
		!strings.Contains(rec.Body.String(), formatCode(srv.cfg.PairingCode)) {
		t.Fatalf("/forget-phone = %d %s", rec.Code, rec.Body.String())
	}
	if status, _, _ := e.do("GET", "/v1/status", token, nil, nil); status != 401 {
		t.Fatalf("forgotten token: want 401 got %d", status)
	}
}

// Asif's exact rule: pair once, then NEVER ask code again — pairing
// survives helper restart (and phone app close/restart/update, which keep
// the stored token). Only Disconnect/unpair ends it, on both sides.
func TestPairingPersistsAcrossHelperRestart(t *testing.T) {
	e := newTestEnv(t)
	token := e.pair(t)
	// Simulate helper restart: fresh Server over the same root+data dirs.
	srv2, first, err := loadOrCreateServer(e.root, e.srv.dataDir, 47821, 47822)
	if err != nil || first {
		t.Fatalf("restart load: first=%v err=%v", first, err)
	}
	if srv2.cfg.PairingEnabled || srv2.cfg.PairingCode != "" {
		t.Fatal("after restart pairing must stay closed — no code asked again")
	}
	if srv2.authenticate(token) == nil {
		t.Fatal("token must still work after helper restart")
	}
	if srv2.cfg.HelperID != e.srv.cfg.HelperID {
		t.Fatal("helper identity must survive restart")
	}
}

// Regression v1.3.27: renderUpdate() ran before `let upd` (TDZ
// ReferenceError) killing the whole script — every button dead.
func TestLocalPageScriptOrder(t *testing.T) {
	srv := newTestEnv(t).srv
	srv.localToken = "test-token"
	rec := localReq(srv, "GET", "/", "127.0.0.1:5000", "127.0.0.1:47823", "")
	body := rec.Body.String()
	if strings.Contains(body, "render();renderUpdate();") {
		t.Fatal("renderUpdate() called before let upd — script would die (TDZ)")
	}
	if !strings.Contains(body, "let upd=st.update||{};renderUpdate();") {
		t.Fatal("upd must be declared before first renderUpdate() call")
	}
	for _, id := range []string{`$("pair").onclick`, `$("forget").onclick`, `$("open").onclick`, `$("quit").onclick`, `$("update").onclick`} {
		if !strings.Contains(body, id) {
			t.Fatalf("missing handler %s", id)
		}
	}
}
