//go:build !windows

package main

// No-op outside Windows (SPEC: Windows build only).
func setSleepPrevention(on bool) {}
