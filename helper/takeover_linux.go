//go:build linux

package main

import (
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
)

// Kill only processes whose cmdline names Toho Transfer (never self).
func platformKillHelper(httpsPort, localPort, pid int) {
	self := os.Getpid()
	kill := func(p int) {
		if p > 1 && p != self {
			_ = syscall.Kill(p, syscall.SIGTERM)
		}
	}
	if pid > 1 {
		kill(pid)
	}
	entries, _ := os.ReadDir("/proc")
	for _, e := range entries {
		p, err := strconv.Atoi(e.Name())
		if err != nil || p == self {
			continue
		}
		// Exe basename only: a shell whose cmdline merely mentions
		// the path must never be killed.
		exe, err := os.Readlink(filepath.Join("/proc", e.Name(), "exe"))
		if err != nil {
			continue
		}
		s := strings.ToLower(filepath.Base(exe))
		if strings.Contains(s, "tohotransfer") || strings.Contains(s, "toho-transfer") {
			kill(p)
		}
	}
}
