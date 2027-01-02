package main

// GitHub Releases self-update for the laptop helper (Asif, 2027-01-02).
// Auto-check on start (non-blocking, silent on failure). One Update
// button on the local page / tray downloads this platform's asset,
// verifies it against the release SHA256SUMS, swaps the binary in
// place (pairing/config/cert live in the stable data dir, untouched),
// and restarts. Any failure leaves the old helper running and offers
// a plain one-click download instead.

import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"time"
)

const (
	githubOwner = "AsifXdroid"
	githubRepo  = "Toho-Transfer"
)

// Overridable in tests.
var githubLatestURL = "https://api.github.com/repos/" + githubOwner + "/" + githubRepo + "/releases/latest"
var restartAfterUpdate = spawnRestartedHelper

type githubAsset struct {
	Name string `json:"name"`
	URL  string `json:"browser_download_url"`
}

type githubRelease struct {
	TagName string        `json:"tag_name"`
	HTMLURL string        `json:"html_url"`
	Assets  []githubAsset `json:"assets"`
}

type updateInfo struct {
	Current     string
	Latest      string
	Available   bool
	AssetName   string
	DownloadURL string
	SumsURL     string
	ReleaseURL  string
	Message     string
	Applying    bool
	ApplyError  string
	Checked     bool
}

func compareVersions(a, b string) int {
	pa := strings.Split(strings.TrimPrefix(strings.TrimSpace(a), "v"), ".")
	pb := strings.Split(strings.TrimPrefix(strings.TrimSpace(b), "v"), ".")
	n := len(pa)
	if len(pb) > n {
		n = len(pb)
	}
	for i := 0; i < n; i++ {
		var va, vb int
		if i < len(pa) {
			va, _ = strconv.Atoi(leadingDigits(pa[i]))
		}
		if i < len(pb) {
			vb, _ = strconv.Atoi(leadingDigits(pb[i]))
		}
		if va != vb {
			if va < vb {
				return -1
			}
			return 1
		}
	}
	return 0
}

func leadingDigits(s string) string {
	i := 0
	for i < len(s) && s[i] >= '0' && s[i] <= '9' {
		i++
	}
	if i == 0 {
		return "0"
	}
	return s[:i]
}

// helperAssetName: the release asset matching how this helper runs.
// AppImage runs replace the .AppImage file; plain Linux binary and
// Windows exe replace themselves.
func helperAssetName(goos string, appImagePath, exePath string) string {
	if goos == "windows" {
		return "TohoTransfer-Laptop.exe"
	}
	if appImagePath != "" || strings.HasSuffix(strings.ToLower(exePath), ".appimage") {
		return "TohoTransfer-Laptop-x86_64.AppImage"
	}
	return "TohoTransfer-Laptop"
}

func currentExePath() string {
	if p := os.Getenv("APPIMAGE"); p != "" {
		return p
	}
	exe, err := os.Executable()
	if err != nil {
		return ""
	}
	if resolved, err := filepath.EvalSymlinks(exe); err == nil {
		return resolved
	}
	return exe
}

func fetchLatestRelease() (*githubRelease, error) {
	client := &http.Client{Timeout: 20 * time.Second}
	req, err := http.NewRequest(http.MethodGet, githubLatestURL, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/vnd.github+json")
	req.Header.Set("User-Agent", "TohoTransfer-Helper")
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusNotFound {
		return nil, fmt.Errorf("no-release")
	}
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("github status %d", resp.StatusCode)
	}
	var rel githubRelease
	if err := json.NewDecoder(io.LimitReader(resp.Body, 4<<20)).Decode(&rel); err != nil {
		return nil, err
	}
	return &rel, nil
}

func (s *Server) checkUpdate() updateInfo {
	info := updateInfo{Current: version, Checked: true}
	rel, err := fetchLatestRelease()
	if err != nil {
		if err.Error() == "no-release" {
			info.Message = "No release is published on GitHub yet."
		} else {
			info.Message = "Could not check for updates. Check the internet connection, then try again."
		}
		s.setUpdateInfo(info)
		return info
	}
	info.Latest = strings.TrimPrefix(strings.TrimSpace(rel.TagName), "v")
	info.ReleaseURL = rel.HTMLURL
	info.AssetName = helperAssetName(runtime.GOOS, os.Getenv("APPIMAGE"), currentExePath())
	for _, a := range rel.Assets {
		if a.Name == info.AssetName {
			info.DownloadURL = a.URL
		}
		if a.Name == "SHA256SUMS.txt" || a.Name == "SHA256SUMS" {
			info.SumsURL = a.URL
		}
	}
	info.Available = info.Latest != "" && compareVersions(info.Latest, version) > 0 && info.DownloadURL != ""
	if info.Available {
		info.Message = "Update available: " + info.Latest + " (you have " + version + "). Pairing and files stay as they are."
	} else {
		info.Message = "You are up to date (" + version + ")."
	}
	s.setUpdateInfo(info)
	return info
}

func (s *Server) setUpdateInfo(info updateInfo) {
	s.updateMu.Lock()
	applying := s.update.Applying
	s.update = info
	s.update.Applying = applying
	s.updateMu.Unlock()
}

func (s *Server) updateSnapshot() updateInfo {
	s.updateMu.Lock()
	defer s.updateMu.Unlock()
	return s.update
}

// autoCheckUpdate: once on start, background, silent on failure —
// the result just appears on the local page / tray when ready.
func (s *Server) autoCheckUpdate() {
	time.Sleep(2 * time.Second)
	info := s.checkUpdate()
	if info.Available {
		s.logf("update available: %s (current %s)", info.Latest, version)
		platformNotify("Toho Transfer update", "Version "+info.Latest+" is ready. Open Toho Transfer and tap Update.")
	}
}

func (info updateInfo) payload() map[string]any {
	return map[string]any{
		"current": info.Current, "latest": info.Latest,
		"updateAvailable": info.Available, "message": info.Message,
		"releaseUrl": info.ReleaseURL, "downloadUrl": info.DownloadURL,
		"applying": info.Applying, "applyError": info.ApplyError,
		"checked": info.Checked,
	}
}

// parseSHA256SUMS returns the expected hash for name, or "".
func parseSHA256SUMS(data []byte, name string) string {
	for _, line := range strings.Split(string(data), "\n") {
		fields := strings.Fields(line)
		if len(fields) >= 2 && strings.TrimPrefix(fields[1], "*") == name {
			return strings.ToLower(fields[0])
		}
	}
	return ""
}

func downloadTo(url, dest string) error {
	client := &http.Client{Timeout: 5 * time.Minute}
	req, err := http.NewRequest(http.MethodGet, url, nil)
	if err != nil {
		return err
	}
	req.Header.Set("User-Agent", "TohoTransfer-Helper")
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("download status %d", resp.StatusCode)
	}
	f, err := os.OpenFile(dest, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o755)
	if err != nil {
		return err
	}
	h := sha256.New()
	_, copyErr := io.Copy(io.MultiWriter(f, h), io.LimitReader(resp.Body, 512<<20))
	closeErr := f.Close()
	if copyErr != nil {
		return copyErr
	}
	return closeErr
}

func fetchText(url string) ([]byte, error) {
	client := &http.Client{Timeout: 30 * time.Second}
	req, err := http.NewRequest(http.MethodGet, url, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "TohoTransfer-Helper")
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("status %d", resp.StatusCode)
	}
	return io.ReadAll(io.LimitReader(resp.Body, 1<<20))
}

// applySelfUpdate downloads, verifies, swaps, restarts. On any error
// the running helper is untouched and the caller shows the fallback.
func (s *Server) applySelfUpdate() (err error) {
	s.updateMu.Lock()
	if s.update.Applying {
		s.updateMu.Unlock()
		return fmt.Errorf("update already running")
	}
	s.update.Applying = true
	s.update.ApplyError = ""
	s.updateMu.Unlock()
	defer func() {
		s.updateMu.Lock()
		s.update.Applying = false
		if err != nil {
			// Always surface why, on the card/status — never silent.
			s.update.ApplyError = err.Error()
		}
		s.updateMu.Unlock()
		if err != nil {
			s.logf("self-update failed: %v", err)
		}
	}()

	info := s.updateSnapshot()
	if !info.Available || info.DownloadURL == "" {
		info = s.checkUpdate()
		if !info.Available {
			return fmt.Errorf("no update available")
		}
	}
	if info.SumsURL == "" {
		return fmt.Errorf("release has no SHA256SUMS; refusing unverified update")
	}
	var sums []byte
	sums, err = fetchText(info.SumsURL)
	if err != nil {
		return fmt.Errorf("could not download SHA256SUMS: %w", err)
	}
	expected := parseSHA256SUMS(sums, info.AssetName)
	if expected == "" {
		return fmt.Errorf("SHA256SUMS has no entry for %s", info.AssetName)
	}
	exe := currentExePath()
	if exe == "" {
		return fmt.Errorf("could not find this helper's file")
	}
	dir := filepath.Dir(exe)
	tmp := filepath.Join(dir, ".toho-update-"+randomHex(4)+".tmp")
	if err = downloadTo(info.DownloadURL, tmp); err != nil {
		_ = os.Remove(tmp)
		return fmt.Errorf("download failed: %w", err)
	}
	if !verifyChecksum(tmp, expected) {
		_ = os.Remove(tmp)
		return fmt.Errorf("downloaded file did not match SHA256SUMS; nothing was changed")
	}
	_ = os.Chmod(tmp, 0o755)
	// Swap only the binary. Config, pairing, cert: stable data dir.
	if err = applyUpdate(exe, tmp, expected); err != nil {
		_ = os.Remove(tmp)
		return fmt.Errorf("could not replace the helper file (%v). Move Toho Transfer to a folder you can write to, or download the update and replace it yourself", err)
	}
	s.logf("updated helper binary to %s; restarting (pairing/config untouched)", info.Latest)
	if err = restartAfterUpdate(exe); err != nil {
		return fmt.Errorf("updated, but restart failed (%v). Close and open Toho Transfer again", err)
	}
	if s.requestQuit != nil {
		go func() { time.Sleep(400 * time.Millisecond); s.requestQuit() }()
	}
	return nil
}

// spawnRestartedHelper starts the new binary; it waits for our ports
// to free (hidden flag) so single-instance logic doesn't kill it.
func spawnRestartedHelper(exe string) error {
	args := []string{"-restart-after-update"}
	for _, a := range os.Args[1:] {
		// Drop -quiet too: after an update the window should show,
		// so the user sees the new version instead of silence.
		if a != "-restart-after-update" && a != "-show-code" && a != "-show-pairing-code" && a != "-quiet" {
			args = append(args, a)
		}
	}
	cmd := exec.Command(exe, args...)
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	detachProcess(cmd)
	return cmd.Start()
}

// trayUpdateAction: one tray Update item. Checks first if needed,
// applies when available, balloons the plain result either way.
func (s *Server) trayUpdateAction() {
	info := s.updateSnapshot()
	if !info.Available {
		info = s.checkUpdate()
	}
	if !info.Available {
		platformNotify("Toho Transfer", info.Message)
		return
	}
	platformNotify("Toho Transfer update", "Downloading "+info.Latest+"… Toho Transfer will restart by itself.")
	if err := s.applySelfUpdate(); err != nil {
		s.updateMu.Lock()
		s.update.ApplyError = err.Error()
		s.updateMu.Unlock()
		platformNotify("Update did not finish", err.Error()+" Open Toho Transfer to download it yourself.")
	}
}
