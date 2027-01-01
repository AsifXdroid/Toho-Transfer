package main

import (
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestHelperAssetName(t *testing.T) {
	if got := helperAssetName("windows", "", `C:\x\TohoTransfer-Laptop.exe`); got != "TohoTransfer-Laptop.exe" {
		t.Fatal(got)
	}
	if got := helperAssetName("linux", "/home/u/Toho.AppImage", "/tmp/mount/usr/bin/TohoTransfer-Laptop"); got != "TohoTransfer-Laptop-x86_64.AppImage" {
		t.Fatal(got)
	}
	if got := helperAssetName("linux", "", "/home/u/TohoTransfer-Laptop"); got != "TohoTransfer-Laptop" {
		t.Fatal(got)
	}
}

func TestParseSHA256SUMS(t *testing.T) {
	sums := []byte("abc  TohoTransfer-Laptop\ndef *TohoTransfer-Laptop.exe\n")
	if parseSHA256SUMS(sums, "TohoTransfer-Laptop.exe") != "def" {
		t.Fatal("parse")
	}
	if parseSHA256SUMS(sums, "missing") != "" {
		t.Fatal("missing must be empty")
	}
}

// Full apply against a fake GitHub: download, verify, swap, restart
// stub, pairing/config untouched. Bad checksum = old binary intact.
func TestApplySelfUpdate(t *testing.T) {
	e := newTestEnv(t)
	srv := e.srv
	dir := t.TempDir()
	exe := filepath.Join(dir, "TohoTransfer-Laptop")
	if err := os.WriteFile(exe, []byte("old-helper"), 0o755); err != nil {
		t.Fatal(err)
	}
	t.Setenv("APPIMAGE", exe) // currentExePath + asset selection hook
	newBin := []byte("new-helper-v9")
	sum := sha256.Sum256(newBin)
	good := hex.EncodeToString(sum[:])
	var sumsBody string
	mux := http.NewServeMux()
	mux.HandleFunc("/asset", func(w http.ResponseWriter, r *http.Request) { w.Write(newBin) })
	mux.HandleFunc("/sums", func(w http.ResponseWriter, r *http.Request) { fmt.Fprint(w, sumsBody) })
	ts := httptest.NewServer(mux)
	defer ts.Close()

	oldRestart := restartAfterUpdate
	restarted := ""
	restartAfterUpdate = func(path string) error { restarted = path; return nil }
	defer func() { restartAfterUpdate = oldRestart }()
	quit := false
	srv.requestQuit = func() { quit = true }
	cfgBefore, _ := os.ReadFile(filepath.Join(srv.dataDir, "config.json"))

	asset := helperAssetName("linux", exe, exe)
	srv.update = updateInfo{Available: true, Latest: "9.0.0", AssetName: asset,
		DownloadURL: ts.URL + "/asset", SumsURL: ts.URL + "/sums"}

	// Bad checksum: refuse, old binary intact, no restart.
	sumsBody = strings.Repeat("0", 64) + "  " + asset + "\n"
	if err := srv.applySelfUpdate(); err == nil {
		t.Fatal("bad checksum must fail")
	}
	if b, _ := os.ReadFile(exe); string(b) != "old-helper" || restarted != "" {
		t.Fatal("old helper must stay after bad checksum")
	}
	// Good checksum: swapped, backup kept, restart called, config same.
	sumsBody = good + "  " + asset + "\n"
	if err := srv.applySelfUpdate(); err != nil {
		t.Fatal(err)
	}
	if b, _ := os.ReadFile(exe); string(b) != string(newBin) {
		t.Fatal("binary not swapped")
	}
	if b, _ := os.ReadFile(exe + ".bak"); string(b) != "old-helper" {
		t.Fatal("backup missing")
	}
	if restarted != exe {
		t.Fatal("restart not called with exe path")
	}
	cfgAfter, _ := os.ReadFile(filepath.Join(srv.dataDir, "config.json"))
	if string(cfgBefore) != string(cfgAfter) {
		t.Fatal("config/pairing must be untouched by self-update")
	}
	_ = quit
}

func TestCheckUpdatePicksAsset(t *testing.T) {
	e := newTestEnv(t)
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, `{"tag_name":"v99.0.0","html_url":"https://example/r","assets":[
			{"name":"TohoTransfer-Laptop","browser_download_url":"https://example/linux"},
			{"name":"TohoTransfer-Laptop-x86_64.AppImage","browser_download_url":"https://example/appimage"},
			{"name":"TohoTransfer-Laptop.exe","browser_download_url":"https://example/win"},
			{"name":"SHA256SUMS.txt","browser_download_url":"https://example/sums"}]}`)
	}))
	defer ts.Close()
	old := githubLatestURL
	githubLatestURL = ts.URL
	defer func() { githubLatestURL = old }()
	info := e.srv.checkUpdate()
	if !info.Available || info.Latest != "99.0.0" || info.SumsURL != "https://example/sums" || info.DownloadURL == "" {
		t.Fatalf("check = %+v", info)
	}
	if e.srv.updateSnapshot().Available != true {
		t.Fatal("snapshot must carry auto-check result for page/tray")
	}
}
