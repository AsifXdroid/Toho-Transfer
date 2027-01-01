package main

import (
	"fmt"
	"os"
	"strings"
	"sync"
	"time"
)

// fileLogger appends to helper.log, rotating to helper.log.1 at ~1 MiB.
type fileLogger struct {
	mu   sync.Mutex
	path string
}

func newFileLogger(path string) *fileLogger { return &fileLogger{path: path} }

func (l *fileLogger) log(msg string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if info, err := os.Stat(l.path); err == nil && info.Size() > 1<<20 {
		_ = os.Rename(l.path, l.path+".1")
	}
	f, err := os.OpenFile(l.path, os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0o644)
	if err != nil {
		return
	}
	defer f.Close()
	fmt.Fprintf(f, "%s %s\n", time.Now().Format(time.RFC3339), msg)
}

func (l *fileLogger) tail(n int) []string {
	if n <= 0 {
		n = 200
	}
	if n > 2000 {
		n = 2000
	}
	data, err := os.ReadFile(l.path)
	if err != nil {
		return []string{}
	}
	lines := strings.Split(strings.TrimRight(string(data), "\n"), "\n")
	if len(lines) == 1 && lines[0] == "" {
		return []string{}
	}
	if len(lines) > n {
		lines = lines[len(lines)-n:]
	}
	return lines
}
