package main

// Takeover (v1.3.28): deleting/replacing the old file does not kill the
// old running helper, and the old single-instance logic just showed the
// OLD window — install looked like it did nothing. Now a newer launch
// asks the older helper to quit (local token file in the data dir),
// falls back to killing the matching listener process (legacy helpers
// that never wrote a token), waits for the ports, then starts itself.

import (
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"
)

func exePath() string {
	if v := os.Getenv("APPIMAGE"); v != "" {
		return v
	}
	p, err := os.Executable()
	if err != nil {
		return ""
	}
	if abs, err := filepath.Abs(p); err == nil {
		return abs
	}
	return p
}

type runningInfo struct {
	Version string `json:"version"`
	PID     int    `json:"pid"`
	Exe     string `json:"exe"`
	Legacy  bool   `json:"-"`
}

func probeRunning(localPort int) (runningInfo, bool) {
	client := &http.Client{Timeout: 700 * time.Millisecond}
	resp, err := client.Get(localPageURL(localPort) + "healthz")
	if err != nil {
		return runningInfo{}, false
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(io.LimitReader(resp.Body, 4096))
	if resp.StatusCode != 200 || !strings.Contains(string(body), "toho-transfer-helper") {
		return runningInfo{}, false
	}
	var info runningInfo
	if json.Unmarshal(body, &info) != nil || info.Version == "" {
		info.Legacy = true // pre-1.3.28: plain-text healthz, no version
	}
	return info, true
}

func portsFree(httpsPort, localPort int) bool {
	for _, p := range []int{httpsPort, localPort} {
		ln, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", p))
		if err != nil {
			return false
		}
		ln.Close()
	}
	return true
}

// takeoverIfOlder returns true when an older helper was running and has
// been stopped (ports free), so this process should start normally.
// Returns false when nothing older is running.
func takeoverIfOlder(localPort, httpsPort int, dataDir string) bool {
	info, running := probeRunning(localPort)
	if !running {
		return false
	}
	if !info.Legacy && compareVersions(info.Version, version) >= 0 {
		return false // same or newer: show its window, don't fight it
	}
	// 1) Polite quit with the shared local token (1.3.28+ writes it).
	if dataDir != "" {
		if tok, err := os.ReadFile(filepath.Join(dataDir, "local-token")); err == nil && len(tok) > 0 {
			req, _ := http.NewRequest("POST", localPageURL(localPort)+"quit", nil)
			req.Header.Set("X-Toho-Token", strings.TrimSpace(string(tok)))
			client := &http.Client{Timeout: time.Second}
			if resp, err := client.Do(req); err == nil {
				resp.Body.Close()
			}
		}
	}
	for i := 0; i < 20 && !portsFree(httpsPort, localPort); i++ {
		time.Sleep(150 * time.Millisecond)
	}
	if portsFree(httpsPort, localPort) {
		return true
	}
	// 2) Legacy helper (no token / quit refused): kill the matching
	// listener process by name+port, never anything else.
	platformKillHelper(httpsPort, localPort, info.PID)
	for i := 0; i < 40 && !portsFree(httpsPort, localPort); i++ {
		time.Sleep(150 * time.Millisecond)
	}
	return portsFree(httpsPort, localPort)
}
