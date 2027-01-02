//go:build !linux && !windows

package main

func platformKillHelper(httpsPort, localPort, pid int) {}
