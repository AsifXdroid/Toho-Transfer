//go:build !windows

package main

func platformFirewallAllowed() (bool, bool) { return true, false }
func platformAllowFirewall() bool           { return false }
func platformAutoStartEnabled() bool        { return false }
func platformSetAutoStart(bool) bool        { return false }
func platformShowWindow(*Server) bool       { return false }
