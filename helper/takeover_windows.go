//go:build windows

package main

import (
	"fmt"
	"os"
	"os/exec"
	"strconv"
	"strings"
)

// Kill only the listener PID on our ports when its image is Toho.
func platformKillHelper(httpsPort, localPort, pid int) {
	self := os.Getpid()
	kill := func(p int) {
		if p > 1 && p != self {
			_ = exec.Command("taskkill", "/PID", strconv.Itoa(p), "/F").Run()
		}
	}
	if pid > 1 {
		kill(pid)
		return
	}
	out, err := exec.Command("netstat", "-ano", "-p", "TCP").Output()
	if err != nil {
		return
	}
	for _, line := range strings.Split(string(out), "\n") {
		if !strings.Contains(line, "LISTENING") {
			continue
		}
		fields := strings.Fields(line)
		if len(fields) < 5 {
			continue
		}
		local := fields[1]
		if !strings.HasSuffix(local, fmt.Sprintf(":%d", httpsPort)) &&
			!strings.HasSuffix(local, fmt.Sprintf(":%d", localPort)) {
			continue
		}
		p, err := strconv.Atoi(fields[len(fields)-1])
		if err != nil {
			continue
		}
		img, _ := exec.Command("tasklist", "/FI", fmt.Sprintf("PID eq %d", p), "/FO", "CSV", "/NH").Output()
		if strings.Contains(strings.ToLower(string(img)), "toho") {
			kill(p)
		}
	}
}
