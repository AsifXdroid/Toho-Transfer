package main

// Autostart (Asif): ensure entry on first launch, self-heal path,
// quiet background start (-quiet, no window popup). Settings toggle
// is the one control; turning it off is remembered (config) and the
// entry is removed, never silently recreated.

func (s *Server) autostartEnabled() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.cfg.Autostart == nil || *s.cfg.Autostart
}

func (s *Server) ensureAutostart() {
	platformEnsureAutostart(s.autostartEnabled())
}

func (s *Server) setAutostart(on bool) {
	s.mu.Lock()
	s.cfg.Autostart = &on
	_ = s.saveConfigLocked()
	s.mu.Unlock()
	platformEnsureAutostart(on)
	s.logf("autostart %v", on)
}

func autostartStatusWords(on bool) string {
	if on {
		return "Start when laptop starts: On — opens quietly in the background after login."
	}
	return "Start when laptop starts: Off — open Toho Transfer yourself after login."
}
