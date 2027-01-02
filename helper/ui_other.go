//go:build !windows && !linux

package main

import "time"

func sleepMS(ms int)                            { time.Sleep(time.Duration(ms) * time.Millisecond) }
func platformUIRefresh()                        {}
func platformShowUI() bool                      { return false }
func platformStartUI(s *Server, show bool) bool { return false }
func platformCopyText(s string) error {
	return errNoClipboard
}
