//go:build !windows && !linux

package main

func platformAutostartStatus() string { return "" }

func platformHealAutostart() {}
