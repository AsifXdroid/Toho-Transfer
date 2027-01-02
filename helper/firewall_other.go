//go:build !windows && !linux

package main

func platformCheckFirewall(s *Server) firewallInfo {
	return firewallInfo{firewallAllowed, ""}
}

func platformAllowFirewall(s *Server) error { return nil }
