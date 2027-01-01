//go:build !windows

package main

import (
	"fmt"
	"os/exec"
	"runtime"
)

// Non-Windows: the local page is the app window; terminal print is the
// fallback if no browser can be opened. No tray.
func platformShowStatus(s *Server) {
	fmt.Println(s.statusText())
}

func platformStartTray(s *Server) {}

func platformNotify(title, text string) {
	fmt.Println(title + ": " + text)
}

func openWithDefault(target string) bool {
	var cmd *exec.Cmd
	switch runtime.GOOS {
	case "darwin":
		cmd = exec.Command("open", target)
	default: // linux
		cmd = exec.Command("xdg-open", target)
	}
	if err := cmd.Start(); err != nil {
		return false
	}
	go func() { _ = cmd.Wait() }()
	return true
}

func platformOpenBrowser(url string) bool { return openWithDefault(url) }

func platformOpenFolder(path string) { openWithDefault(path) }
