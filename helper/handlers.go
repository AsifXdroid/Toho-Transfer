package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"image"
	"image/color"
	"image/gif"
	"image/jpeg"
	"image/png"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func writeErr(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]any{"error": msg})
}

// decodeJSON tolerates unknown fields (SPEC) and empty bodies.
func decodeJSON(r *http.Request, v any) error {
	if r.Body == nil {
		return nil
	}
	data, err := io.ReadAll(io.LimitReader(r.Body, 1<<20))
	if err != nil {
		return err
	}
	if len(strings.TrimSpace(string(data))) == 0 {
		return nil
	}
	return json.Unmarshal(data, v)
}

func (s *Server) folderName() string { return filepath.Base(s.root) }

func (s *Server) handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /v1/info", s.handleInfo)
	mux.HandleFunc("POST /v1/pair", s.handlePair)
	auth := func(h http.HandlerFunc) http.HandlerFunc { return s.requireAuth(h) }
	mux.HandleFunc("GET /v1/capabilities", auth(s.handleCapabilities))
	mux.HandleFunc("GET /v1/status", auth(s.handleStatus))
	mux.HandleFunc("GET /v1/files", auth(s.handleFiles))
	mux.HandleFunc("GET /v1/files/info", auth(s.handleFileInfo))
	mux.HandleFunc("GET /v1/manifest", auth(s.handleManifest))
	mux.HandleFunc("POST /v1/uploads", auth(s.handleUploadInit))
	mux.HandleFunc("PUT /v1/uploads/{id}/chunks/{offset}", auth(s.handleUploadChunk))
	mux.HandleFunc("GET /v1/uploads/{id}", auth(s.handleUploadGet))
	mux.HandleFunc("POST /v1/uploads/{id}/complete", auth(s.handleUploadComplete))
	mux.HandleFunc("DELETE /v1/uploads/{id}", auth(s.handleUploadDelete))
	mux.HandleFunc("GET /v1/download", auth(s.handleDownload))
	mux.HandleFunc("GET /v1/thumb", auth(s.handleThumb))
	mux.HandleFunc("POST /v1/ops", auth(s.handleOps))
	mux.HandleFunc("POST /v1/ops/batch", auth(s.handleOpsBatch))
	mux.HandleFunc("GET /v1/trash", auth(s.handleTrashList))
	mux.HandleFunc("POST /v1/trash/restore", auth(s.handleTrashRestore))
	mux.HandleFunc("POST /v1/trash/empty", auth(s.handleTrashEmpty))
	mux.HandleFunc("GET /v1/devices", auth(s.handleDevices))
	mux.HandleFunc("POST /v1/devices/revoke", auth(s.handleDeviceRevoke))
	mux.HandleFunc("POST /v1/unpair", auth(s.handleUnpair))
	mux.HandleFunc("POST /v1/pairing/enable", auth(s.handlePairingEnable))
	mux.HandleFunc("GET /v1/config", auth(s.handleConfigGet))
	mux.HandleFunc("PUT /v1/config", auth(s.handleConfigPut))
	mux.HandleFunc("GET /v1/logs", auth(s.handleLogs))
	mux.HandleFunc("GET /v1/update/status", auth(s.handleUpdateStatus))
	return mux
}

type deviceCtxKey struct{}

func (s *Server) requireAuth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		token := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
		if token == r.Header.Get("Authorization") { // no Bearer prefix
			token = ""
		}
		dev := s.authenticate(strings.TrimSpace(token))
		if dev == nil {
			writeErr(w, http.StatusUnauthorized, "unauthorized")
			return
		}
		next(w, r.WithContext(context.WithValue(r.Context(), deviceCtxKey{}, dev)))
	}
}

func (s *Server) handleInfo(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	name, id := s.cfg.Name, s.cfg.HelperID
	s.mu.Unlock()
	writeJSON(w, 200, map[string]any{
		"name": name, "version": version, "api": apiVersion,
		"capabilities": capabilities, "helperId": id,
		"folderName": s.folderName(), "port": s.port,
	})
}

func (s *Server) handleCapabilities(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	name, id := s.cfg.Name, s.cfg.HelperID
	s.mu.Unlock()
	writeJSON(w, 200, map[string]any{
		"name": name, "version": version, "api": apiVersion,
		"capabilities": capabilities, "helperId": id,
		"folderName": s.folderName(), "chunkSize": chunkSize,
		"tlsFingerprint": s.fingerprint,
	})
}

func (s *Server) handlePair(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Code       string `json:"code"`
		DeviceName string `json:"deviceName"`
	}
	if err := decodeJSON(r, &req); err != nil {
		writeErr(w, 400, "bad json")
		return
	}
	code := strings.ToUpper(strings.ReplaceAll(strings.TrimSpace(req.Code), "-", ""))
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.cfg.PairingEnabled || s.cfg.PairingCode == "" {
		writeErr(w, 403, "pairing disabled")
		return
	}
	if subtle.ConstantTimeCompare([]byte(code), []byte(s.cfg.PairingCode)) != 1 {
		writeErr(w, 403, "invalid pairing code")
		return
	}
	token := randomHex(32) // 32 random bytes, hex-encoded for transport
	name := strings.TrimSpace(req.DeviceName)
	if name == "" {
		name = "Phone"
	}
	dev := Device{ID: randomHex(8), Name: name, TokenHash: hashToken(token),
		CreatedUnix: time.Now().Unix(), LastSeenUnix: time.Now().Unix()}
	s.cfg.Devices = append(s.cfg.Devices, dev)
	// One-time code: disabled immediately after first successful pairing.
	s.cfg.PairingEnabled = false
	s.cfg.PairingCode = ""
	if err := s.saveConfigLocked(); err != nil {
		writeErr(w, 500, "save config failed")
		return
	}
	s.removePairingCodeFile()
	s.logf("paired device %q (%s)", name, dev.ID)
	writeJSON(w, 200, map[string]any{
		"token": token, "helperId": s.cfg.HelperID,
		"folderName": s.folderName(), "deviceId": dev.ID,
		"name": s.cfg.Name, "version": version, "api": apiVersion,
		"capabilities": capabilities, "tlsFingerprint": s.fingerprint,
	})
}

func (s *Server) handleStatus(w http.ResponseWriter, r *http.Request) {
	free, total := diskSpace(s.root)
	s.mu.Lock()
	name, id, nDev := s.cfg.Name, s.cfg.HelperID, len(s.cfg.Devices)
	s.mu.Unlock()
	writeJSON(w, 200, map[string]any{
		"name": name, "helperId": id, "version": version, "api": apiVersion,
		"folderPath": s.root, "folderName": s.folderName(),
		"freeBytes": free, "totalBytes": total,
		"uptimeSeconds": int64(time.Since(s.startedAt).Seconds()),
		"deviceCount":   nDev, "chunkSize": chunkSize,
		"capabilities": capabilities,
	})
}

func queryInt(r *http.Request, key string, def int) int {
	if v := r.URL.Query().Get(key); v != "" {
		if n, err := strconv.Atoi(v); err == nil {
			return n
		}
	}
	return def
}

func (s *Server) handleFiles(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	rel, abs, err := s.resolve(q.Get("path"))
	if err != nil {
		writeErr(w, 400, "invalid path")
		return
	}
	info, err := os.Stat(abs)
	if err != nil {
		writeErr(w, 404, "not found")
		return
	}
	if !info.IsDir() {
		writeErr(w, 400, "not a folder")
		return
	}
	var entries []fileEntry
	if search := strings.TrimSpace(q.Get("q")); search != "" {
		all, err := s.walkEntries(rel, true)
		if err != nil {
			writeErr(w, 500, err.Error())
			return
		}
		lower := strings.ToLower(search)
		for _, e := range all {
			if strings.Contains(strings.ToLower(e.Name), lower) {
				entries = append(entries, e)
			}
		}
	} else {
		dirEntries, err := os.ReadDir(abs)
		if err != nil {
			writeErr(w, 500, err.Error())
			return
		}
		for _, de := range dirEntries {
			if de.Name() == ".phonetransfer" {
				continue
			}
			fi, e := de.Info()
			if e != nil {
				continue
			}
			childRel := de.Name()
			if rel != "" {
				childRel = rel + "/" + de.Name()
			}
			entries = append(entries, entryFor(childRel, fi))
		}
	}
	if entries == nil {
		entries = []fileEntry{}
	}
	sortBy := q.Get("sort")
	if sortBy != "date" && sortBy != "size" {
		sortBy = "name"
	}
	sortEntries(entries, sortBy, q.Get("order"))
	total := len(entries)
	limit := queryInt(r, "limit", 500)
	if limit <= 0 || limit > 5000 {
		limit = 500
	}
	offset := queryInt(r, "offset", 0)
	if offset < 0 {
		offset = 0
	}
	if offset > total {
		offset = total
	}
	end := offset + limit
	if end > total {
		end = total
	}
	page := entries[offset:end]
	writeJSON(w, 200, map[string]any{
		"path": rel, "files": page, "entries": page,
		"total": total, "limit": limit, "offset": offset,
	})
}

func (s *Server) handleFileInfo(w http.ResponseWriter, r *http.Request) {
	rel, abs, err := s.resolve(r.URL.Query().Get("path"))
	if err != nil || rel == "" {
		writeErr(w, 400, "invalid path")
		return
	}
	info, err := os.Stat(abs)
	if err != nil {
		writeErr(w, 404, "not found")
		return
	}
	e := entryFor(rel, info)
	if !info.IsDir() {
		idx := s.loadIndex()
		if r.URL.Query().Get("hash") == "1" {
			e.Sha256 = s.hashFor(rel, abs, info, idx)
			s.saveIndex(idx)
		} else {
			e.Sha256 = s.cachedHash(rel, info, idx)
		}
	}
	writeJSON(w, 200, e)
}

func (s *Server) handleManifest(w http.ResponseWriter, r *http.Request) {
	rel := r.URL.Query().Get("path")
	entries, err := s.walkEntries(rel, false)
	if err != nil {
		if errors.Is(err, errBadPath) {
			writeErr(w, 400, "invalid path")
		} else {
			writeErr(w, 500, err.Error())
		}
		return
	}
	if r.URL.Query().Get("hash") == "1" {
		idx := s.loadIndex()
		for i := range entries {
			_, abs, e := s.resolve(entries[i].Path)
			if e != nil {
				continue
			}
			if info, e := os.Stat(abs); e == nil {
				entries[i].Sha256 = s.hashFor(entries[i].Path, abs, info, idx)
			}
		}
		s.saveIndex(idx)
	}
	sort.Slice(entries, func(i, j int) bool { return entries[i].Path < entries[j].Path })
	writeJSON(w, 200, map[string]any{
		"path": rel, "files": entries, "entries": entries, "total": len(entries),
	})
}

// ---- uploads ----

func (s *Server) handleUploadInit(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name         string `json:"name"`
		Path         string `json:"path"`
		Size         int64  `json:"size"`
		Sha256       string `json:"sha256"`
		ModifiedUnix int64  `json:"modifiedUnix"`
		Force        bool   `json:"force"` // send anyway even if duplicate exists
	}
	if err := decodeJSON(r, &req); err != nil {
		writeErr(w, 400, "bad json")
		return
	}
	if req.Size < 0 {
		writeErr(w, 400, "invalid size")
		return
	}
	destRel, _, err := s.resolve(req.Path)
	if err != nil {
		writeErr(w, 400, "invalid path")
		return
	}
	meta := uploadMeta{
		Name: sanitizeName(req.Name), Path: destRel, Size: req.Size,
		Sha256:       strings.ToLower(strings.TrimSpace(req.Sha256)),
		ModifiedUnix: req.ModifiedUnix, CreatedUnix: time.Now().Unix(), Force: req.Force,
	}
	if existing, ok := s.findDuplicate(meta.Size, meta.Sha256); ok && !req.Force {
		writeJSON(w, 200, map[string]any{
			"uploadId": "", "chunkSize": chunkSize, "receivedOffsets": []int64{},
			"duplicate": true, "existingPath": existing,
		})
		return
	}
	meta.ID = deterministicUploadID(meta)
	if prev, err := s.loadUploadMeta(meta.ID); err == nil {
		meta.CreatedUnix = prev.CreatedUnix // resume: keep original
	}
	if err := s.saveUploadMeta(meta); err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	writeJSON(w, 200, map[string]any{
		"uploadId": meta.ID, "chunkSize": chunkSize,
		"receivedOffsets": s.receivedOffsets(meta.ID),
		"duplicate":       false, "existingPath": "",
		"name": meta.Name, "path": meta.Path, "size": meta.Size,
	})
}

func (s *Server) handleUploadChunk(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	offset, err := strconv.ParseInt(r.PathValue("offset"), 10, 64)
	if err != nil || offset < 0 {
		writeErr(w, 400, "invalid offset")
		return
	}
	meta, err := s.loadUploadMeta(id)
	if err != nil {
		writeErr(w, 404, "upload not found")
		return
	}
	if meta.Size == 0 || offset >= meta.Size || offset%chunkSize != 0 {
		writeErr(w, 400, "offset out of range")
		return
	}
	s.sleep.acquire()
	defer s.sleep.release()
	want := expectedChunkLen(meta.Size, offset)
	data, err := io.ReadAll(io.LimitReader(r.Body, chunkSize+1))
	if err != nil {
		writeErr(w, 400, "read chunk failed")
		return
	}
	if int64(len(data)) != want {
		writeErr(w, 400, "chunk length mismatch")
		return
	}
	sum := sha256.Sum256(data)
	if hdr := strings.TrimSpace(r.Header.Get("X-Chunk-Sha256")); hdr != "" &&
		!strings.EqualFold(hex.EncodeToString(sum[:]), hdr) {
		writeErr(w, 400, "chunk sha256 mismatch")
		return
	}
	dst := chunkPath(s.uploadDir(id), offset)
	tmp := dst + ".tmp"
	if err := os.WriteFile(tmp, data, 0o644); err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	if err := os.Rename(tmp, dst); err != nil { // idempotent re-send overwrites
		writeErr(w, 500, err.Error())
		return
	}
	// No receivedOffsets here: scanning the chunk dir on every chunk
	// is O(n^2) on a large video and the client does not use it.
	writeJSON(w, 200, map[string]any{
		"uploadId": id, "offset": offset, "received": len(data),
	})
}

func (s *Server) uploadState(meta uploadMeta) map[string]any {
	return map[string]any{
		"uploadId": meta.ID, "name": meta.Name, "path": meta.Path,
		"size": meta.Size, "sha256": meta.Sha256,
		"modifiedUnix": meta.ModifiedUnix, "chunkSize": chunkSize,
		"receivedOffsets": s.receivedOffsets(meta.ID),
		"duplicate":       false, "existingPath": "",
	}
}

func (s *Server) handleUploadGet(w http.ResponseWriter, r *http.Request) {
	meta, err := s.loadUploadMeta(r.PathValue("id"))
	if err != nil {
		writeErr(w, 404, "upload not found")
		return
	}
	writeJSON(w, 200, s.uploadState(meta))
}

func (s *Server) handleUploadComplete(w http.ResponseWriter, r *http.Request) {
	meta, err := s.loadUploadMeta(r.PathValue("id"))
	if err != nil {
		writeErr(w, 404, "upload not found")
		return
	}
	s.sleep.acquire()
	defer s.sleep.release()
	finalRel, duplicate, err := s.completeUpload(meta)
	if err != nil {
		writeErr(w, 409, err.Error())
		return
	}
	s.logf("upload complete: %s (duplicate=%v)", finalRel, duplicate)
	writeJSON(w, 200, map[string]any{
		"uploadId": meta.ID, "path": finalRel, "name": filepath.Base(finalRel),
		"size": meta.Size, "duplicate": duplicate, "existingPath": finalRel,
		"complete": true,
	})
}

func (s *Server) handleUploadDelete(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if !validUploadID(id) {
		writeErr(w, 400, "invalid upload id")
		return
	}
	_ = os.RemoveAll(s.uploadDir(id))
	writeJSON(w, 200, map[string]any{"uploadId": id, "cancelled": true})
}

// ---- download / thumb ----

func (s *Server) handleDownload(w http.ResponseWriter, r *http.Request) {
	rel, abs, err := s.resolve(r.URL.Query().Get("path"))
	if err != nil || rel == "" {
		writeErr(w, 400, "invalid path")
		return
	}
	info, err := os.Stat(abs)
	if err != nil || info.IsDir() {
		writeErr(w, 404, "not found")
		return
	}
	f, err := os.Open(abs)
	if err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	defer f.Close()
	s.sleep.acquire()
	defer s.sleep.release()
	// Inline (not attachment): the same endpoint serves resumable download
	// AND streaming preview (watch/view on the phone without saving first).
	// ServeContent provides HTTP Range: 206 + Content-Range, seek anywhere,
	// suffix/open ranges, If-Range — the player asks only for bytes it needs.
	w.Header().Set("Content-Disposition", "inline; filename=\""+filepath.Base(abs)+"\"")
	w.Header().Set("Accept-Ranges", "bytes")
	if ct := streamContentType(abs); ct != "" {
		w.Header().Set("Content-Type", ct)
	}
	http.ServeContent(w, r, filepath.Base(abs), info.ModTime(), f)
}

// streamContentType: explicit media types so phone players accept the
// stream (Go's mime table misses .mkv/.m4a/.heic on some systems).
// "" = let ServeContent sniff/derive as before.
func streamContentType(path string) string {
	switch strings.ToLower(filepath.Ext(path)) {
	case ".mp4", ".m4v":
		return "video/mp4"
	case ".mov":
		return "video/quicktime"
	case ".mkv":
		return "video/x-matroska"
	case ".webm":
		return "video/webm"
	case ".avi":
		return "video/x-msvideo"
	case ".3gp":
		return "video/3gpp"
	case ".mp3":
		return "audio/mpeg"
	case ".m4a":
		return "audio/mp4"
	case ".aac":
		return "audio/aac"
	case ".ogg", ".opus":
		return "audio/ogg"
	case ".wav":
		return "audio/wav"
	case ".flac":
		return "audio/flac"
	case ".jpg", ".jpeg":
		return "image/jpeg"
	case ".png":
		return "image/png"
	case ".gif":
		return "image/gif"
	case ".webp":
		return "image/webp"
	case ".heic":
		return "image/heic"
	case ".heif":
		return "image/heif"
	}
	return ""
}

func (s *Server) handleThumb(w http.ResponseWriter, r *http.Request) {
	rel, abs, err := s.resolve(r.URL.Query().Get("path"))
	if err != nil || rel == "" {
		writeErr(w, 400, "invalid path")
		return
	}
	width := queryInt(r, "w", 768)
	if width <= 0 {
		width = 512
	}
	if width > 1600 {
		width = 1600
	}
	info, err := os.Stat(abs)
	if err != nil {
		writeErr(w, 404, "not found")
		return
	}
	// Cache encoded thumbnails: full decode+scale+encode per grid
	// cell was the helper-side Get lag. Key includes mtime+size so a
	// changed file never serves a stale thumb.
	key := rel + "|" + info.ModTime().UTC().Format("20060102150405.000000000") +
		"|" + strconv.FormatInt(info.Size(), 10) + "|" + strconv.Itoa(width) + "|v3q92" // v3: box-average+q92, old cache never reused
	// Singleflight: concurrent requests for the same uncached thumb
	// (grid bind + prefetch) share one full decode instead of N.
	for {
		s.thumbMu.Lock()
		if s.thumbCache == nil {
			s.thumbCache = map[string][]byte{}
		}
		if s.thumbFlight == nil {
			s.thumbFlight = map[string]chan struct{}{}
		}
		cached := s.thumbCache[key]
		if cached != nil {
			s.thumbMu.Unlock()
			if len(cached) == 0 { // negative cache: undecodable
				writeErr(w, 501, "thumbnail not supported for this file type")
				return
			}
			w.Header().Set("Content-Type", "image/jpeg")
			w.Header().Set("Cache-Control", "private, max-age=3600")
			_, _ = w.Write(cached)
			return
		}
		if wait, flying := s.thumbFlight[key]; flying {
			s.thumbMu.Unlock()
			<-wait // leader fills cache (or fails; then we retry as leader)
			continue
		}
		done := make(chan struct{})
		s.thumbFlight[key] = done
		s.thumbMu.Unlock()
		defer func() {
			s.thumbMu.Lock()
			delete(s.thumbFlight, key)
			s.thumbMu.Unlock()
			close(done)
		}()
		break
	}
	f, err := os.Open(abs)
	if err != nil {
		writeErr(w, 404, "not found")
		return
	}
	defer f.Close()
	// Stdlib decoders only: jpeg/png/gif. Video/other -> 501 (SPEC).
	var img image.Image
	switch strings.ToLower(filepath.Ext(abs)) {
	case ".jpg", ".jpeg":
		img, err = jpeg.Decode(f)
	case ".png":
		img, err = png.Decode(f)
	case ".gif":
		img, err = gif.Decode(f)
	default:
		s.thumbMu.Lock()
		s.thumbCache[key] = []byte{}
		s.thumbMu.Unlock()
		writeErr(w, 501, "thumbnail not supported for this file type")
		return
	}
	if err != nil {
		s.thumbMu.Lock()
		s.thumbCache[key] = []byte{}
		s.thumbMu.Unlock()
		writeErr(w, 501, "thumbnail decode failed")
		return
	}
	thumb := scaleImage(img, width)
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, thumb, &jpeg.Options{Quality: 92}); err != nil {
		writeErr(w, 500, "thumbnail encode failed")
		return
	}
	s.thumbMu.Lock()
	if len(s.thumbOrder) >= 300 {
		for _, old := range s.thumbOrder[:100] {
			delete(s.thumbCache, old)
		}
		s.thumbOrder = append([]string{}, s.thumbOrder[100:]...)
	}
	if _, exists := s.thumbCache[key]; !exists {
		s.thumbOrder = append(s.thumbOrder, key)
	}
	s.thumbCache[key] = buf.Bytes()
	s.thumbMu.Unlock()
	w.Header().Set("Content-Type", "image/jpeg")
	w.Header().Set("Cache-Control", "private, max-age=3600")
	_, _ = w.Write(buf.Bytes())
}

// scaleImage box-average downscale to width (never upscales).
// Nearest-neighbor (pre-v1.3.19) aliased badly: grid thumbs read
// low quality even at the right size. Area averaging each output
// pixel over its source rectangle is the cheap correct filter.
func scaleImage(src image.Image, width int) image.Image {
	b := src.Bounds()
	sw, sh := b.Dx(), b.Dy()
	if sw <= width || sw == 0 {
		return src
	}
	dw := width
	dh := sh * width / sw
	if dh < 1 {
		dh = 1
	}
	dst := image.NewRGBA(image.Rect(0, 0, dw, dh))
	for y := 0; y < dh; y++ {
		y0 := b.Min.Y + y*sh/dh
		y1 := b.Min.Y + (y+1)*sh/dh
		if y1 <= y0 {
			y1 = y0 + 1
		}
		for x := 0; x < dw; x++ {
			x0 := b.Min.X + x*sw/dw
			x1 := b.Min.X + (x+1)*sw/dw
			if x1 <= x0 {
				x1 = x0 + 1
			}
			var rSum, gSum, bSum, aSum, n uint64
			for sy := y0; sy < y1; sy++ {
				for sx := x0; sx < x1; sx++ {
					r, g, bl, a := src.At(sx, sy).RGBA()
					rSum += uint64(r)
					gSum += uint64(g)
					bSum += uint64(bl)
					aSum += uint64(a)
					n++
				}
			}
			dst.SetRGBA(x, y, color.RGBA{
				R: uint8(rSum / n >> 8),
				G: uint8(gSum / n >> 8),
				B: uint8(bSum / n >> 8),
				A: uint8(aSum / n >> 8),
			})
		}
	}
	return dst
}

// ---- ops ----

type opRequest struct {
	Op          string `json:"op"`
	Path        string `json:"path"`
	NewName     string `json:"newName"`
	Name        string `json:"name"`
	Dest        string `json:"dest"`
	Destination string `json:"destination"`
	To          string `json:"to"`
	NewPath     string `json:"newPath"`
}

func (s *Server) doOp(op opRequest) (map[string]any, int, error) {
	switch strings.ToLower(op.Op) {
	case "delete", "trash":
		rel, abs, err := s.resolve(op.Path)
		if err != nil || rel == "" {
			return nil, 400, errors.New("invalid path")
		}
		meta, err := s.moveToTrash(rel, abs)
		if err != nil {
			return nil, 404, err
		}
		return map[string]any{"op": "delete", "path": rel, "trashId": meta.ID, "ok": true}, 200, nil
	case "rename":
		rel, abs, err := s.resolve(op.Path)
		if err != nil || rel == "" {
			return nil, 400, errors.New("invalid path")
		}
		newName := op.NewName
		if newName == "" {
			newName = op.Name
		}
		if newName == "" {
			return nil, 400, errors.New("newName required")
		}
		if _, err := os.Stat(abs); err != nil {
			return nil, 404, err
		}
		target := conflictFreePath(filepath.Dir(abs), sanitizeName(newName))
		if err := os.Rename(abs, target); err != nil {
			return nil, 500, err
		}
		newRel, _ := filepath.Rel(s.root, target)
		return map[string]any{"op": "rename", "path": filepath.ToSlash(newRel), "ok": true}, 200, nil
	case "move":
		rel, abs, err := s.resolve(op.Path)
		if err != nil || rel == "" {
			return nil, 400, errors.New("invalid path")
		}
		dest := op.Dest
		if dest == "" {
			dest = op.Destination
		}
		if dest == "" {
			dest = op.To
		}
		if dest == "" {
			dest = op.NewPath
		}
		if dest == "" {
			return nil, 400, errors.New("dest required")
		}
		// dest may be a folder (move into it) or a full new path.
		destRel, destAbs, err := s.resolve(dest)
		if err != nil {
			return nil, 400, errors.New("invalid dest")
		}
		if info, e := os.Stat(abs); e != nil {
			return nil, 404, e
		} else {
			_ = info
		}
		targetDir, targetName := filepath.Dir(destAbs), filepath.Base(destAbs)
		if info, e := os.Stat(destAbs); e == nil && info.IsDir() {
			targetDir, targetName = destAbs, filepath.Base(abs)
		} else if destRel == "" {
			targetDir, targetName = s.root, filepath.Base(abs)
		}
		if err := os.MkdirAll(targetDir, 0o755); err != nil {
			return nil, 500, err
		}
		target := conflictFreePath(targetDir, sanitizeName(targetName))
		if err := os.Rename(abs, target); err != nil {
			return nil, 500, err
		}
		newRel, _ := filepath.Rel(s.root, target)
		return map[string]any{"op": "move", "path": filepath.ToSlash(newRel), "ok": true}, 200, nil
	case "mkdir":
		p := op.Path
		if p == "" {
			p = op.Name
		}
		rel, abs, err := s.resolve(p)
		if err != nil || rel == "" {
			return nil, 400, errors.New("invalid path")
		}
		// Sanitize the final component.
		abs = filepath.Join(filepath.Dir(abs), sanitizeName(filepath.Base(abs)))
		if err := os.MkdirAll(abs, 0o755); err != nil {
			return nil, 500, err
		}
		newRel, _ := filepath.Rel(s.root, abs)
		return map[string]any{"op": "mkdir", "path": filepath.ToSlash(newRel), "ok": true}, 200, nil
	default:
		return nil, 400, errors.New("unknown op")
	}
}

func (s *Server) handleOps(w http.ResponseWriter, r *http.Request) {
	var op opRequest
	if err := decodeJSON(r, &op); err != nil {
		writeErr(w, 400, "bad json")
		return
	}
	result, status, err := s.doOp(op)
	if err != nil {
		writeErr(w, status, err.Error())
		return
	}
	writeJSON(w, 200, result)
}

func (s *Server) handleOpsBatch(w http.ResponseWriter, r *http.Request) {
	data, _ := io.ReadAll(io.LimitReader(r.Body, 1<<20))
	var ops []opRequest
	var wrapped struct {
		Ops []opRequest `json:"ops"`
	}
	if err := json.Unmarshal(data, &wrapped); err == nil && wrapped.Ops != nil {
		ops = wrapped.Ops
	} else if err := json.Unmarshal(data, &ops); err != nil {
		writeErr(w, 400, "bad json")
		return
	}
	results := []map[string]any{}
	for _, op := range ops {
		result, _, err := s.doOp(op)
		if err != nil {
			results = append(results, map[string]any{"op": op.Op, "path": op.Path, "ok": false, "error": err.Error()})
		} else {
			results = append(results, result)
		}
	}
	writeJSON(w, 200, map[string]any{"results": results})
}

// ---- trash endpoints ----

func (s *Server) handleTrashList(w http.ResponseWriter, r *http.Request) {
	s.cleanupExpiredTrash()
	items := s.listTrash()
	writeJSON(w, 200, map[string]any{"items": items, "trash": items, "total": len(items)})
}

func (s *Server) handleTrashRestore(w http.ResponseWriter, r *http.Request) {
	var req struct {
		ID      string `json:"id"`
		TrashID string `json:"trashId"`
		Path    string `json:"path"`
	}
	if err := decodeJSON(r, &req); err != nil {
		writeErr(w, 400, "bad json")
		return
	}
	id := req.ID
	if id == "" {
		id = req.TrashID
	}
	var meta *trashMeta
	for _, m := range s.listTrash() {
		mm := m
		if (id != "" && m.ID == id) || (id == "" && req.Path != "" && m.OriginalRel == req.Path) {
			meta = &mm
			break
		}
	}
	if meta == nil {
		writeErr(w, 404, "trash item not found")
		return
	}
	_, destAbs, err := s.resolve(meta.OriginalRel)
	if err != nil {
		writeErr(w, 400, "invalid original path")
		return
	}
	if err := os.MkdirAll(filepath.Dir(destAbs), 0o755); err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	target := conflictFreePath(filepath.Dir(destAbs), filepath.Base(destAbs))
	payload := filepath.Join(s.trashDir(), meta.ID, "payload")
	if err := os.Rename(payload, target); err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	_ = os.RemoveAll(filepath.Join(s.trashDir(), meta.ID))
	rel, _ := filepath.Rel(s.root, target)
	writeJSON(w, 200, map[string]any{"ok": true, "path": filepath.ToSlash(rel), "trashId": meta.ID})
}

func (s *Server) handleTrashEmpty(w http.ResponseWriter, r *http.Request) {
	items := s.listTrash()
	for _, m := range items {
		_ = os.RemoveAll(filepath.Join(s.trashDir(), m.ID))
	}
	writeJSON(w, 200, map[string]any{"ok": true, "removed": len(items)})
}

// ---- devices / pairing / config / logs / update ----

func (s *Server) handleDevices(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	devices := []map[string]any{}
	for _, d := range s.cfg.Devices {
		devices = append(devices, map[string]any{
			"id": d.ID, "name": d.Name, "createdUnix": d.CreatedUnix,
			"lastSeenUnix": d.LastSeenUnix,
		})
	}
	writeJSON(w, 200, map[string]any{"devices": devices, "total": len(devices)})
}

func (s *Server) handleDeviceRevoke(w http.ResponseWriter, r *http.Request) {
	var req struct {
		DeviceID string `json:"deviceId"`
		ID       string `json:"id"`
		Name     string `json:"name"`
	}
	if err := decodeJSON(r, &req); err != nil {
		writeErr(w, 400, "bad json")
		return
	}
	id := req.DeviceID
	if id == "" {
		id = req.ID
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	removed, _, err := s.forgetDevicesLocked(func(d Device) bool {
		return (id != "" && d.ID == id) || (id == "" && req.Name != "" && d.Name == req.Name)
	})
	if err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	s.logf("revoked %d device(s); pairing reopened with a fresh code", removed)
	writeJSON(w, 200, map[string]any{"ok": true, "revoked": removed, "pairingEnabled": true})
}

// handleUnpair is the phone saying "forget me": the authenticated device
// removes itself, and pairing reopens with a fresh code on the laptop page
// so the phone (or a new one) can pair again. No dead end.
func (s *Server) handleUnpair(w http.ResponseWriter, r *http.Request) {
	dev, _ := r.Context().Value(deviceCtxKey{}).(*Device)
	if dev == nil {
		writeErr(w, http.StatusUnauthorized, "unauthorized")
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	removed, _, err := s.forgetDevicesLocked(func(d Device) bool { return d.ID == dev.ID })
	if err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	s.logf("device %q unpaired itself; pairing reopened with a fresh code", dev.Name)
	writeJSON(w, 200, map[string]any{"ok": true, "unpaired": removed, "pairingEnabled": true})
}

func (s *Server) handlePairingEnable(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	code, err := s.reopenPairingLocked()
	if err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	writeJSON(w, 200, map[string]any{
		"code": code, "pairingCode": code,
		"pairingEnabled": true,
	})
}

func (s *Server) configView() map[string]any {
	s.mu.Lock()
	defer s.mu.Unlock()
	return map[string]any{
		"root": s.root, "folderPath": s.root, "folderName": s.folderName(),
		"port": s.port, "name": s.cfg.Name, "helperId": s.cfg.HelperID,
		"trashRetentionDays": s.cfg.TrashRetentionDays,
		"updateUrl":          s.cfg.UpdateURL,
		"pairingEnabled":     s.cfg.PairingEnabled,
		"deviceCount":        len(s.cfg.Devices),
		"version":            version, "api": apiVersion,
	}
}

func (s *Server) handleConfigGet(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, 200, s.configView())
}

func (s *Server) handleConfigPut(w http.ResponseWriter, r *http.Request) {
	var req struct {
		TrashRetentionDays *int    `json:"trashRetentionDays"`
		Name               *string `json:"name"`
		// updateUrl intentionally NOT settable from phone in V1 (safer default).
	}
	if err := decodeJSON(r, &req); err != nil {
		writeErr(w, 400, "bad json")
		return
	}
	s.mu.Lock()
	if req.TrashRetentionDays != nil {
		if *req.TrashRetentionDays < 0 || *req.TrashRetentionDays > 3650 {
			s.mu.Unlock()
			writeErr(w, 400, "trashRetentionDays out of range")
			return
		}
		s.cfg.TrashRetentionDays = *req.TrashRetentionDays
	}
	if req.Name != nil && strings.TrimSpace(*req.Name) != "" {
		s.cfg.Name = strings.TrimSpace(*req.Name)
	}
	err := s.saveConfigLocked()
	s.mu.Unlock()
	if err != nil {
		writeErr(w, 500, err.Error())
		return
	}
	writeJSON(w, 200, s.configView())
}

func (s *Server) handleLogs(w http.ResponseWriter, r *http.Request) {
	lines := s.logger.tail(queryInt(r, "tail", 200))
	writeJSON(w, 200, map[string]any{"lines": lines, "logs": lines, "total": len(lines)})
}

func (s *Server) handleUpdateStatus(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	url := s.cfg.UpdateURL
	s.mu.Unlock()
	configured := strings.TrimSpace(url) != ""
	writeJSON(w, 200, map[string]any{
		"enabled": false, "configured": configured, "updateUrl": url,
		"version": version,
		"message": "update check via GitHub Releases (" + githubOwner + "/" + githubRepo + "); no silent self-update",
		"repo":    githubOwner + "/" + githubRepo,
	})
}
