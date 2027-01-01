package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

type uploadMeta struct {
	ID           string `json:"uploadId"`
	Name         string `json:"name"` // sanitized final filename
	Path         string `json:"path"` // destination folder rel ("" = root)
	Size         int64  `json:"size"`
	Sha256       string `json:"sha256"`
	ModifiedUnix int64  `json:"modifiedUnix"`
	CreatedUnix  int64  `json:"createdUnix"`
	Force        bool   `json:"force,omitempty"` // user chose "send anyway" for a duplicate
}

func (s *Server) uploadDir(id string) string {
	return filepath.Join(s.metaDir, "uploads", id)
}

func validUploadID(id string) bool {
	if len(id) < 8 || len(id) > 64 {
		return false
	}
	for _, r := range id {
		if !(r >= 'a' && r <= 'z' || r >= '0' && r <= '9' || r == '-') {
			return false
		}
	}
	return true
}

// deterministicUploadID makes re-init of the same file resume the same upload.
func deterministicUploadID(meta uploadMeta) string {
	h := sha256.Sum256([]byte(strings.Join([]string{
		meta.Path, meta.Name, strconv.FormatInt(meta.Size, 10),
		strings.ToLower(meta.Sha256), strconv.FormatInt(meta.ModifiedUnix, 10),
		strconv.FormatBool(meta.Force),
	}, "|")))
	return hex.EncodeToString(h[:])[:32]
}

func (s *Server) saveUploadMeta(meta uploadMeta) error {
	dir := s.uploadDir(meta.ID)
	if err := os.MkdirAll(filepath.Join(dir, "chunks"), 0o755); err != nil {
		return err
	}
	data, _ := json.MarshalIndent(meta, "", "  ")
	tmp := filepath.Join(dir, "meta.json.tmp")
	if err := os.WriteFile(tmp, data, 0o644); err != nil {
		return err
	}
	return os.Rename(tmp, filepath.Join(dir, "meta.json"))
}

func (s *Server) loadUploadMeta(id string) (uploadMeta, error) {
	var meta uploadMeta
	if !validUploadID(id) {
		return meta, os.ErrNotExist
	}
	data, err := os.ReadFile(filepath.Join(s.uploadDir(id), "meta.json"))
	if err != nil {
		return meta, err
	}
	err = json.Unmarshal(data, &meta)
	return meta, err
}

func chunkPath(dir string, offset int64) string {
	return filepath.Join(dir, "chunks", strconv.FormatInt(offset, 10)+".bin")
}

func (s *Server) receivedOffsets(id string) []int64 {
	offsets := []int64{}
	entries, err := os.ReadDir(filepath.Join(s.uploadDir(id), "chunks"))
	if err != nil {
		return offsets
	}
	for _, e := range entries {
		name := strings.TrimSuffix(e.Name(), ".bin")
		if off, err := strconv.ParseInt(name, 10, 64); err == nil && strings.HasSuffix(e.Name(), ".bin") {
			offsets = append(offsets, off)
		}
	}
	sort.Slice(offsets, func(i, j int) bool { return offsets[i] < offsets[j] })
	return offsets
}

func expectedChunkLen(size, offset int64) int64 {
	if offset >= size {
		return 0
	}
	if size-offset < chunkSize {
		return size - offset
	}
	return chunkSize
}

// completeUpload assembles chunks, verifies the full hash, places the file
// (conflict-renaming, never overwriting), preserves mtime, updates index.
// Returns final rel path, or duplicate rel path if identical content exists.
func (s *Server) completeUpload(meta uploadMeta) (finalRel string, duplicate bool, err error) {
	// Duplicate check first: identical content already present.
	if existing, ok := s.findDuplicate(meta.Size, strings.ToLower(meta.Sha256)); ok && !meta.Force {
		_ = os.RemoveAll(s.uploadDir(meta.ID))
		return existing, true, nil
	}
	offsets := s.receivedOffsets(meta.ID)
	present := map[int64]bool{}
	for _, o := range offsets {
		present[o] = true
	}
	for off := int64(0); off < meta.Size; off += chunkSize {
		if !present[off] {
			return "", false, fmt.Errorf("missing chunk at offset %d", off)
		}
	}
	_, destDirAbs, err := s.resolve(meta.Path)
	if err != nil {
		return "", false, err
	}
	if err := os.MkdirAll(destDirAbs, 0o755); err != nil {
		return "", false, err
	}
	tmp, err := os.CreateTemp(destDirAbs, ".pt-upload-*")
	if err != nil {
		return "", false, err
	}
	tmpName := tmp.Name()
	defer os.Remove(tmpName)
	h := sha256.New()
	w := io.MultiWriter(tmp, h)
	var written int64
	for off := int64(0); off < meta.Size; off += chunkSize {
		f, err := os.Open(chunkPath(s.uploadDir(meta.ID), off))
		if err != nil {
			tmp.Close()
			return "", false, err
		}
		n, err := io.CopyBuffer(w, f, make([]byte, 256<<10))
		f.Close()
		if err != nil {
			tmp.Close()
			return "", false, err
		}
		if n != expectedChunkLen(meta.Size, off) {
			tmp.Close()
			return "", false, fmt.Errorf("chunk at offset %d has wrong length %d", off, n)
		}
		written += n
	}
	if err := tmp.Sync(); err != nil { // once, at complete: durability
		tmp.Close()
		return "", false, err
	}
	if err := tmp.Close(); err != nil {
		return "", false, err
	}
	if written != meta.Size {
		return "", false, fmt.Errorf("size mismatch: got %d want %d", written, meta.Size)
	}
	sum := hex.EncodeToString(h.Sum(nil))
	if meta.Sha256 != "" && !strings.EqualFold(sum, meta.Sha256) {
		return "", false, fmt.Errorf("sha256 mismatch: got %s want %s", sum, meta.Sha256)
	}
	finalAbs := conflictFreePath(destDirAbs, meta.Name)
	if err := os.Rename(tmpName, finalAbs); err != nil {
		return "", false, err
	}
	if meta.ModifiedUnix > 0 {
		mt := time.Unix(meta.ModifiedUnix, 0)
		_ = os.Chtimes(finalAbs, mt, mt)
	}
	rel, _ := filepath.Rel(s.root, finalAbs)
	finalRel = filepath.ToSlash(rel)
	if info, e := os.Stat(finalAbs); e == nil {
		idx := s.loadIndex()
		idx[finalRel] = indexEntry{Size: info.Size(), ModifiedUnix: info.ModTime().Unix(), Sha256: sum}
		s.saveIndex(idx)
	}
	_ = os.RemoveAll(s.uploadDir(meta.ID))
	return finalRel, false, nil
}
