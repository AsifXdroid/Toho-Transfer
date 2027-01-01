package main

import (
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"io"
	"os"
	"strings"
)

// Binary swap used by GitHub self-update (github_update.go).

var errUpdateUnconfigured = errors.New("self-update disabled: no updateUrl configured")

func verifyChecksum(path, expectedHex string) bool {
	f, err := os.Open(path)
	if err != nil {
		return false
	}
	defer f.Close()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return false
	}
	return strings.EqualFold(hex.EncodeToString(h.Sum(nil)), strings.TrimSpace(expectedHex))
}

// applyUpdate swaps newPath into currentPath after checksum verification,
// keeping currentPath+".bak" for rollback. On any failure after the backup
// rename it restores the backup, so the helper is never left missing.
func applyUpdate(currentPath, newPath, expectedHex string) error {
	if !verifyChecksum(newPath, expectedHex) {
		return errors.New("update checksum mismatch; refusing to install")
	}
	backup := currentPath + ".bak"
	_ = os.Remove(backup)
	if err := os.Rename(currentPath, backup); err != nil {
		return err
	}
	if err := os.Rename(newPath, currentPath); err != nil {
		// Roll back: restore the previous binary.
		_ = os.Rename(backup, currentPath)
		return err
	}
	return nil
}

// rollbackUpdate restores currentPath+".bak" over currentPath.
func rollbackUpdate(currentPath string) error {
	backup := currentPath + ".bak"
	if _, err := os.Stat(backup); err != nil {
		return err
	}
	_ = os.Remove(currentPath)
	return os.Rename(backup, currentPath)
}

// Legacy config updateUrl hook: GitHub Releases is the channel now.
func (s *Server) checkForUpdate() error {
	s.mu.Lock()
	url := s.cfg.UpdateURL
	s.mu.Unlock()
	if strings.TrimSpace(url) == "" {
		return errUpdateUnconfigured
	}
	return errors.New("self-update channel configured but not implemented in V1 build")
}
