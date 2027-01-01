package main

// GitHub Releases update check for the laptop helper (Asif, 2027-01-01).
// Public repo, one config place. Check only: the local page shows the
// result and a download link — the helper never silently replaces
// itself from the page.

import (
	"encoding/json"
	"fmt"
	"net/http"
	"runtime"
	"strconv"
	"strings"
	"time"
)

const (
	githubOwner = "AsifXdroid"
	githubRepo  = "Toho-Transfer"
)

func githubLatestAPI() string {
	return "https://api.github.com/repos/" + githubOwner + "/" + githubRepo +
		"/releases/latest"
}

type githubRelease struct {
	TagName string `json:"tag_name"`
	HTMLURL string `json:"html_url"`
	Assets  []struct {
		Name string `json:"name"`
		URL  string `json:"browser_download_url"`
	} `json:"assets"`
}

// compareVersions: numeric dotted compare, -1/0/1.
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

// checkGitHubUpdate returns the local-page JSON payload.
func checkGitHubUpdate() (map[string]any, error) {
	client := &http.Client{Timeout: 15 * time.Second}
	req, err := http.NewRequest(http.MethodGet, githubLatestAPI(), nil)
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
		return map[string]any{
			"current": version, "updateAvailable": false,
			"message": "No release is published on GitHub yet.",
		}, nil
	}
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("github status %d", resp.StatusCode)
	}
	var rel githubRelease
	if err := json.NewDecoder(resp.Body).Decode(&rel); err != nil {
		return nil, err
	}
	latest := strings.TrimPrefix(strings.TrimSpace(rel.TagName), "v")
	available := latest != "" && compareVersions(latest, version) > 0
	// Pick this platform's helper asset for the download link.
	want := "TohoTransfer-Laptop"
	if runtime.GOOS == "windows" {
		want = "TohoTransfer-Laptop.exe"
	}
	download := ""
	for _, asset := range rel.Assets {
		if asset.Name == want {
			download = asset.URL
			break
		}
	}
	msg := "You are up to date."
	if available {
		msg = "Update available: " + latest + " (you have " + version + ")."
	}
	return map[string]any{
		"current": version, "latest": latest,
		"updateAvailable": available, "message": msg,
		"releaseUrl": rel.HTMLURL, "downloadUrl": download,
	}, nil
}
