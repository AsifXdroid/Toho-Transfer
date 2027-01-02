package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path"
	"path/filepath"
	"sort"
	"strings"
	"time"
)

var errBadPath = errors.New("invalid path")

var windowsReserved = map[string]bool{
	"CON": true, "PRN": true, "AUX": true, "NUL": true,
	"COM1": true, "COM2": true, "COM3": true, "COM4": true, "COM5": true,
	"COM6": true, "COM7": true, "COM8": true, "COM9": true,
	"LPT1": true, "LPT2": true, "LPT3": true, "LPT4": true, "LPT5": true,
	"LPT6": true, "LPT7": true, "LPT8": true, "LPT9": true,
}

func isReservedName(name string) bool {
	base := name
	if i := strings.IndexByte(base, '.'); i >= 0 {
		base = base[:i]
	}
	return windowsReserved[strings.ToUpper(base)]
}

// sanitizeName makes a single filename safe on Windows and POSIX.
// It never returns "", ".", "..", or a reserved name.
func sanitizeName(name string) string {
	name = strings.ReplaceAll(name, "\\", "/")
	if i := strings.LastIndexByte(name, '/'); i >= 0 {
		name = name[i+1:]
	}
	var b strings.Builder
	for _, r := range name {
		if r < 0x20 || strings.ContainsRune(`<>:"|?*`, r) {
			b.WriteByte('_')
		} else {
			b.WriteRune(r)
		}
	}
	out := strings.TrimRight(strings.TrimSpace(b.String()), ". ")
	if out == "" || out == "." || out == ".." {
		out = "file"
	}
	if isReservedName(out) {
		out = "_" + out
	}
	if len(out) > 200 {
		ext := filepath.Ext(out)
		out = out[:200-len(ext)] + ext
	}
	return out
}

// cleanRel validates a client-supplied relative path (slash-separated).
// Returns "" for the root itself.
func cleanRel(p string) (string, error) {
	if strings.ContainsRune(p, 0) {
		return "", errBadPath
	}
	p = strings.ReplaceAll(p, "\\", "/")
	p = strings.TrimSpace(p)
	if p == "" || p == "." || p == "/" {
		return "", nil
	}
	// Reject absolute paths (POSIX, Windows drive, UNC).
	if strings.HasPrefix(p, "/") || (len(p) >= 2 && p[1] == ':' &&
		((p[0] >= 'A' && p[0] <= 'Z') || (p[0] >= 'a' && p[0] <= 'z'))) {
		return "", errBadPath
	}
	cleaned := path.Clean(p)
	if cleaned == "." {
		return "", nil
	}
	for _, part := range strings.Split(cleaned, "/") {
		if part == ".." || part == "" {
			return "", errBadPath
		}
		if part == ".phonetransfer" {
			return "", errBadPath // metadata dir is never client-visible
		}
		if isReservedName(part) {
			return "", errBadPath
		}
	}
	return cleaned, nil
}

// resolve maps a client path to an absolute path guaranteed inside root.
// Existing components are symlink-checked so a symlink cannot escape root.
func (s *Server) resolve(p string) (rel, abs string, err error) {
	rel, err = cleanRel(p)
	if err != nil {
		return "", "", err
	}
	abs = s.root
	if rel != "" {
		abs = filepath.Join(s.root, filepath.FromSlash(rel))
	}
	// Walk up to the deepest existing ancestor and verify it stays in root.
	rootReal, rerr := filepath.EvalSymlinks(s.root)
	if rerr != nil {
		rootReal = s.root
	}
	check := abs
	for {
		real, e := filepath.EvalSymlinks(check)
		if e == nil {
			if real != rootReal && !strings.HasPrefix(real, rootReal+string(os.PathSeparator)) {
				return "", "", errBadPath
			}
			break
		}
		parent := filepath.Dir(check)
		if parent == check {
			break
		}
		check = parent
	}
	return rel, abs, nil
}

type fileEntry struct {
	Name         string `json:"name"`
	Path         string `json:"path"`
	Size         int64  `json:"size"`
	ModifiedUnix int64  `json:"modifiedUnix"`
	IsDir        bool   `json:"isDir"`
	Sha256       string `json:"sha256,omitempty"`
}

func entryFor(rel string, info fs.FileInfo) fileEntry {
	name := info.Name()
	if rel == "" {
		name = filepath.Base(rel)
	}
	return fileEntry{Name: name, Path: rel, Size: info.Size(),
		ModifiedUnix: info.ModTime().Unix(), IsDir: info.IsDir()}
}

// ---- hash index cache (.phonetransfer/index.json) ----

type indexEntry struct {
	Size         int64  `json:"size"`
	ModifiedUnix int64  `json:"modifiedUnix"`
	Sha256       string `json:"sha256"`
}

func (s *Server) loadIndex() map[string]indexEntry {
	idx := map[string]indexEntry{}
	data, err := os.ReadFile(filepath.Join(s.metaDir, "index.json"))
	if err == nil {
		_ = json.Unmarshal(data, &idx)
	}
	return idx
}

func (s *Server) saveIndex(idx map[string]indexEntry) {
	data, err := json.Marshal(idx)
	if err != nil {
		return
	}
	tmp := filepath.Join(s.metaDir, "index.json.tmp")
	if os.WriteFile(tmp, data, 0o644) == nil {
		_ = os.Rename(tmp, filepath.Join(s.metaDir, "index.json"))
	}
}

func hashFile(abs string) (string, error) {
	f, err := os.Open(abs)
	if err != nil {
		return "", err
	}
	defer f.Close()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

// hashFor returns the file's sha256, using/updating the cached index.
func (s *Server) hashFor(rel, abs string, info fs.FileInfo, idx map[string]indexEntry) string {
	if e, ok := idx[rel]; ok && e.Size == info.Size() && e.ModifiedUnix == info.ModTime().Unix() && e.Sha256 != "" {
		return e.Sha256
	}
	sum, err := hashFile(abs)
	if err != nil {
		return ""
	}
	idx[rel] = indexEntry{Size: info.Size(), ModifiedUnix: info.ModTime().Unix(), Sha256: sum}
	return sum
}

func (s *Server) cachedHash(rel string, info fs.FileInfo, idx map[string]indexEntry) string {
	if e, ok := idx[rel]; ok && e.Size == info.Size() && e.ModifiedUnix == info.ModTime().Unix() {
		return e.Sha256
	}
	return ""
}

// findDuplicate returns the rel path of an existing file with same size+hash.
func (s *Server) findDuplicate(size int64, sha string) (string, bool) {
	if sha == "" {
		return "", false
	}
	idx := s.loadIndex()
	changed := false
	found := ""
	_ = filepath.WalkDir(s.root, func(p string, d fs.DirEntry, err error) error {
		if err != nil || found != "" {
			return err
		}
		if d.IsDir() {
			if d.Name() == ".phonetransfer" && p != s.root {
				return filepath.SkipDir
			}
			return nil
		}
		info, e := d.Info()
		if e != nil || info.Size() != size {
			return nil
		}
		rel, _ := filepath.Rel(s.root, p)
		rel = filepath.ToSlash(rel)
		before := idx[rel].Sha256
		if s.hashFor(rel, p, info, idx) == sha {
			found = rel
		}
		if idx[rel].Sha256 != before {
			changed = true
		}
		return nil
	})
	if changed {
		s.saveIndex(idx)
	}
	return found, found != ""
}

// walkEntries recursively collects entries under rel (excluding metadata).
func (s *Server) walkEntries(rel string, includeDirs bool) ([]fileEntry, error) {
	_, abs, err := s.resolve(rel)
	if err != nil {
		return nil, err
	}
	var out []fileEntry
	err = filepath.WalkDir(abs, func(p string, d fs.DirEntry, err error) error {
		if err != nil {
			return nil // skip unreadable entries rather than failing all
		}
		if p == abs {
			return nil
		}
		if d.IsDir() && d.Name() == ".phonetransfer" {
			return filepath.SkipDir
		}
		// Folder-logo files are ours, never shown on the phone.
		if !d.IsDir() {
			if dir := filepath.Dir(p); dir == s.root {
				switch d.Name() {
				case "desktop.ini", "toho-transfer.ico",
					".directory", ".toho-transfer.png":
					return nil
				}
			}
		}
		if d.IsDir() && !includeDirs {
			return nil
		}
		info, e := d.Info()
		if e != nil {
			return nil
		}
		r, _ := filepath.Rel(s.root, p)
		out = append(out, entryFor(filepath.ToSlash(r), info))
		return nil
	})
	if out == nil {
		out = []fileEntry{}
	}
	return out, err
}

func sortEntries(entries []fileEntry, sortBy, order string) {
	less := func(i, j int) bool {
		a, b := entries[i], entries[j]
		if a.IsDir != b.IsDir {
			return a.IsDir // folders first
		}
		switch sortBy {
		case "date":
			if a.ModifiedUnix != b.ModifiedUnix {
				return a.ModifiedUnix < b.ModifiedUnix
			}
		case "size":
			if a.Size != b.Size {
				return a.Size < b.Size
			}
		}
		return strings.ToLower(a.Name) < strings.ToLower(b.Name)
	}
	sort.SliceStable(entries, less)
	if order == "desc" {
		// Reverse within dir/file groups to keep folders first.
		for _, isDir := range []bool{true, false} {
			var idxs []int
			for i, e := range entries {
				if e.IsDir == isDir {
					idxs = append(idxs, i)
				}
			}
			for l, r := 0, len(idxs)-1; l < r; l, r = l+1, r-1 {
				entries[idxs[l]], entries[idxs[r]] = entries[idxs[r]], entries[idxs[l]]
			}
		}
	}
}

// conflictFreePath returns abs path for dir/name, renaming "name (1).ext"
// etc. if taken. Never overwrites.
func conflictFreePath(dir, name string) string {
	candidate := filepath.Join(dir, name)
	if _, err := os.Stat(candidate); os.IsNotExist(err) {
		return candidate
	}
	ext := filepath.Ext(name)
	base := strings.TrimSuffix(name, ext)
	for i := 1; ; i++ {
		candidate = filepath.Join(dir, fmt.Sprintf("%s (%d)%s", base, i, ext))
		if _, err := os.Stat(candidate); os.IsNotExist(err) {
			return candidate
		}
	}
}

// ---- trash ----

type trashMeta struct {
	ID          string `json:"id"`
	OriginalRel string `json:"originalPath"`
	Name        string `json:"name"`
	Size        int64  `json:"size"`
	IsDir       bool   `json:"isDir"`
	DeletedUnix int64  `json:"deletedUnix"`
}

func (s *Server) trashDir() string { return filepath.Join(s.metaDir, "trash") }

func (s *Server) moveToTrash(rel, abs string) (trashMeta, error) {
	info, err := os.Stat(abs)
	if err != nil {
		return trashMeta{}, err
	}
	id := fmt.Sprintf("%d-%s", time.Now().UnixNano(), randomHex(4))
	dir := filepath.Join(s.trashDir(), id)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return trashMeta{}, err
	}
	meta := trashMeta{ID: id, OriginalRel: rel, Name: filepath.Base(abs),
		Size: info.Size(), IsDir: info.IsDir(), DeletedUnix: time.Now().Unix()}
	if err := os.Rename(abs, filepath.Join(dir, "payload")); err != nil {
		_ = os.RemoveAll(dir)
		return trashMeta{}, err
	}
	data, _ := json.MarshalIndent(meta, "", "  ")
	if err := os.WriteFile(filepath.Join(dir, "meta.json"), data, 0o644); err != nil {
		return trashMeta{}, err
	}
	// Drop stale index entries for the removed path.
	idx := s.loadIndex()
	changed := false
	for k := range idx {
		if k == rel || strings.HasPrefix(k, rel+"/") {
			delete(idx, k)
			changed = true
		}
	}
	if changed {
		s.saveIndex(idx)
	}
	return meta, nil
}

func (s *Server) listTrash() []trashMeta {
	out := []trashMeta{}
	dirs, err := os.ReadDir(s.trashDir())
	if err != nil {
		return out
	}
	for _, d := range dirs {
		if !d.IsDir() {
			continue
		}
		data, err := os.ReadFile(filepath.Join(s.trashDir(), d.Name(), "meta.json"))
		if err != nil {
			continue
		}
		var m trashMeta
		if json.Unmarshal(data, &m) == nil {
			out = append(out, m)
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].DeletedUnix > out[j].DeletedUnix })
	return out
}

func (s *Server) cleanupExpiredTrash() {
	s.mu.Lock()
	days := s.cfg.TrashRetentionDays
	s.mu.Unlock()
	if days <= 0 {
		return // 0 = keep forever
	}
	cutoff := time.Now().AddDate(0, 0, -days).Unix()
	for _, m := range s.listTrash() {
		if m.DeletedUnix < cutoff {
			_ = os.RemoveAll(filepath.Join(s.trashDir(), m.ID))
		}
	}
}
