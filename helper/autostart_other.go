//go:build !windows && !linux

package main

func platformAutostartEntry() bool   { return false }
func platformEnsureAutostart(bool)   {}
