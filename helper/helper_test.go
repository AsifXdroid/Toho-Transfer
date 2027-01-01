package main

import (
	"bytes"
	"crypto/sha256"
	"crypto/tls"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"image"
	"image/color"
	"image/jpeg"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

type testEnv struct {
	srv   *Server
	ts    *httptest.Server
	token string
	root  string
}

func newTestEnv(t *testing.T) *testEnv {
	t.Helper()
	dir := t.TempDir()
	root := filepath.Join(dir, "PhoneTransfer")
	srv, first, err := loadOrCreateServer(root, filepath.Join(dir, "data"), 47821, 47822)
	if err != nil || !first {
		t.Fatalf("loadOrCreateServer: first=%v err=%v", first, err)
	}
	ts := httptest.NewServer(srv.handler())
	t.Cleanup(ts.Close)
	return &testEnv{srv: srv, ts: ts, root: root}
}

func (e *testEnv) do(method, path, token string, body any, headers map[string]string) (int, map[string]any, []byte) {
	var rdr io.Reader
	if body != nil {
		switch b := body.(type) {
		case []byte:
			rdr = bytes.NewReader(b)
		default:
			data, _ := json.Marshal(b)
			rdr = bytes.NewReader(data)
		}
	}
	req, _ := http.NewRequest(method, e.ts.URL+path, rdr)
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		panic(err)
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	var m map[string]any
	_ = json.Unmarshal(data, &m)
	return resp.StatusCode, m, data
}

// doFull is do() plus response headers (streaming checks need them).
func (e *testEnv) doFull(method, path, token string, headers map[string]string) (int, http.Header, []byte) {
	req, _ := http.NewRequest(method, e.ts.URL+path, nil)
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		panic(err)
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, resp.Header, data
}

func (e *testEnv) pair(t *testing.T) string {
	t.Helper()
	code := e.srv.cfg.PairingCode
	status, m, _ := e.do("POST", "/v1/pair", "", map[string]any{
		"code": code, "deviceName": "TestPhone", "unknownField": 123,
	}, nil)
	if status != 200 {
		t.Fatalf("pair status %d: %v", status, m)
	}
	e.token, _ = m["token"].(string)
	if e.token == "" {
		t.Fatal("empty token")
	}
	return e.token
}

func shaHex(b []byte) string {
	h := sha256.Sum256(b)
	return hex.EncodeToString(h[:])
}

func TestAuthRequiredAndInfoOpen(t *testing.T) {
	e := newTestEnv(t)
	if status, m, _ := e.do("GET", "/v1/info", "", nil, nil); status != 200 || m["helperId"] == "" {
		t.Fatalf("info: %d %v", status, m)
	}
	for _, p := range []string{"/v1/status", "/v1/files", "/v1/capabilities", "/v1/devices"} {
		if status, _, _ := e.do("GET", p, "", nil, nil); status != 401 {
			t.Fatalf("%s without token: want 401 got %d", p, status)
		}
		if status, _, _ := e.do("GET", p, "wrong-token", nil, nil); status != 401 {
			t.Fatalf("%s wrong token: want 401 got %d", p, status)
		}
	}
}

func TestPairingFlowCodeDisabledAfterUse(t *testing.T) {
	e := newTestEnv(t)
	code := e.srv.cfg.PairingCode
	if len(code) != 8 {
		t.Fatalf("pairing code len %d", len(code))
	}
	if status, _, _ := e.do("POST", "/v1/pair", "", map[string]any{"code": "WRONGXXX"}, nil); status != 403 {
		t.Fatalf("wrong code: want 403 got %d", status)
	}
	token := e.pair(t)
	// Code disabled after first pair: reuse must fail.
	if status, _, _ := e.do("POST", "/v1/pair", "", map[string]any{"code": code}, nil); status != 403 {
		t.Fatalf("code reuse: want 403 got %d", status)
	}
	if _, err := os.Stat(filepath.Join(e.root, ".phonetransfer", "pairing-code.txt")); !os.IsNotExist(err) {
		t.Fatal("pairing-code.txt should be deleted after pairing")
	}
	// Only hash stored, never plaintext token.
	cfgData, _ := os.ReadFile(filepath.Join(e.srv.dataDir, "config.json"))
	if strings.Contains(string(cfgData), token) {
		t.Fatal("plaintext token in config")
	}
	if !strings.Contains(string(cfgData), hashToken(token)) {
		t.Fatal("token hash missing in config")
	}
	// Phone-minted code enables a second device; revoke works.
	status, m, _ := e.do("POST", "/v1/pairing/enable", token, map[string]any{}, nil)
	if status != 200 || m["code"] == "" {
		t.Fatalf("pairing/enable: %d %v", status, m)
	}
	status, m2, _ := e.do("POST", "/v1/pair", "", map[string]any{"code": m["code"], "deviceName": "Phone2"}, nil)
	if status != 200 {
		t.Fatalf("second pair: %d %v", status, m2)
	}
	token2 := m2["token"].(string)
	if status, _, _ := e.do("GET", "/v1/status", token2, nil, nil); status != 200 {
		t.Fatalf("token2 status %d", status)
	}
	_, devs, _ := e.do("GET", "/v1/devices", token, nil, nil)
	if devs["total"].(float64) != 2 {
		t.Fatalf("devices total %v", devs["total"])
	}
	e.do("POST", "/v1/devices/revoke", token, map[string]any{"deviceId": m2["deviceId"]}, nil)
	if status, _, _ := e.do("GET", "/v1/status", token2, nil, nil); status != 401 {
		t.Fatalf("revoked token: want 401 got %d", status)
	}
}

// uploadAll drives init+chunks+complete; returns complete response.
func (e *testEnv) uploadAll(t *testing.T, name string, data []byte, modified int64) map[string]any {
	t.Helper()
	status, init, _ := e.do("POST", "/v1/uploads", e.token, map[string]any{
		"name": name, "path": "", "size": len(data),
		"sha256": shaHex(data), "modifiedUnix": modified,
	}, nil)
	if status != 200 {
		t.Fatalf("upload init %d %v", status, init)
	}
	if init["duplicate"] == true {
		return init
	}
	id := init["uploadId"].(string)
	for off := 0; off < len(data); off += chunkSize {
		end := off + chunkSize
		if end > len(data) {
			end = len(data)
		}
		chunk := data[off:end]
		status, m, _ := e.do("PUT", fmt.Sprintf("/v1/uploads/%s/chunks/%d", id, off),
			e.token, chunk, map[string]string{"X-Chunk-Sha256": shaHex(chunk)})
		if status != 200 {
			t.Fatalf("chunk %d: %d %v", off, status, m)
		}
	}
	status, done, _ := e.do("POST", "/v1/uploads/"+id+"/complete", e.token, map[string]any{}, nil)
	if status != 200 {
		t.Fatalf("complete %d %v", status, done)
	}
	return done
}

func TestUploadChunkResume(t *testing.T) {
	e := newTestEnv(t)
	e.pair(t)
	data := bytes.Repeat([]byte("abcdefgh"), chunkSize/4) // 4 MiB = 2 chunks
	modified := time.Now().Add(-24 * time.Hour).Unix()
	initBody := map[string]any{"name": "video.mp4", "path": "", "size": len(data),
		"sha256": shaHex(data), "modifiedUnix": modified}
	_, init, _ := e.do("POST", "/v1/uploads", e.token, initBody, nil)
	id := init["uploadId"].(string)
	// Send only chunk 0, then "disconnect" and re-init: must resume.
	chunk0 := data[:chunkSize]
	if status, _, _ := e.do("PUT", fmt.Sprintf("/v1/uploads/%s/chunks/0", id), e.token,
		chunk0, map[string]string{"X-Chunk-Sha256": shaHex(chunk0)}); status != 200 {
		t.Fatalf("chunk0 status %d", status)
	}
	// Bad chunk hash rejected.
	if status, _, _ := e.do("PUT", fmt.Sprintf("/v1/uploads/%s/chunks/%d", id, chunkSize),
		e.token, data[chunkSize:], map[string]string{"X-Chunk-Sha256": shaHex([]byte("x"))}); status != 400 {
		t.Fatalf("bad chunk hash: want 400 got %d", status)
	}
	_, init2, _ := e.do("POST", "/v1/uploads", e.token, initBody, nil)
	if init2["uploadId"] != id {
		t.Fatalf("re-init id changed: %v vs %v", init2["uploadId"], id)
	}
	offsets := init2["receivedOffsets"].([]any)
	if len(offsets) != 1 || offsets[0].(float64) != 0 {
		t.Fatalf("receivedOffsets %v", offsets)
	}
	// Complete too early -> 409.
	if status, _, _ := e.do("POST", "/v1/uploads/"+id+"/complete", e.token, map[string]any{}, nil); status != 409 {
		t.Fatalf("early complete: want 409 got %d", status)
	}
	chunk1 := data[chunkSize:]
	e.do("PUT", fmt.Sprintf("/v1/uploads/%s/chunks/%d", id, chunkSize), e.token,
		chunk1, map[string]string{"X-Chunk-Sha256": shaHex(chunk1)})
	status, done, _ := e.do("POST", "/v1/uploads/"+id+"/complete", e.token, map[string]any{}, nil)
	if status != 200 || done["path"] != "video.mp4" {
		t.Fatalf("complete %d %v", status, done)
	}
	got, err := os.ReadFile(filepath.Join(e.root, "video.mp4"))
	if err != nil || !bytes.Equal(got, data) {
		t.Fatalf("file content mismatch err=%v", err)
	}
	info, _ := os.Stat(filepath.Join(e.root, "video.mp4"))
	if info.ModTime().Unix() != modified {
		t.Fatalf("mtime not preserved: %d want %d", info.ModTime().Unix(), modified)
	}
}

func TestDuplicateDetectionAndNameConflict(t *testing.T) {
	e := newTestEnv(t)
	e.pair(t)
	data := []byte("hello photo bytes")
	done := e.uploadAll(t, "IMG_1.jpg", data, 1700000000)
	if done["path"] != "IMG_1.jpg" {
		t.Fatalf("first upload path %v", done)
	}
	// Same content again -> duplicate at init, no re-upload.
	_, init, _ := e.do("POST", "/v1/uploads", e.token, map[string]any{
		"name": "IMG_1.jpg", "size": len(data), "sha256": shaHex(data), "modifiedUnix": 1700000000,
	}, nil)
	if init["duplicate"] != true || init["existingPath"] != "IMG_1.jpg" {
		t.Fatalf("duplicate not detected: %v", init)
	}
	// Same name, different content -> renamed, never overwrite.
	other := []byte("different bytes!!")
	done2 := e.uploadAll(t, "IMG_1.jpg", other, 1700000001)
	if done2["path"] != "IMG_1 (1).jpg" {
		t.Fatalf("conflict rename: %v", done2)
	}
	orig, _ := os.ReadFile(filepath.Join(e.root, "IMG_1.jpg"))
	if !bytes.Equal(orig, data) {
		t.Fatal("original overwritten")
	}
}

func TestDownloadRange(t *testing.T) {
	e := newTestEnv(t)
	e.pair(t)
	data := []byte("0123456789abcdef")
	e.uploadAll(t, "a.txt", data, 1700000000)
	status, _, body := e.do("GET", "/v1/download?path=a.txt", e.token, nil,
		map[string]string{"Range": "bytes=4-7"})
	if status != 206 || string(body) != "4567" {
		t.Fatalf("range: %d %q", status, body)
	}
	status, _, body = e.do("GET", "/v1/download?path=a.txt", e.token, nil, nil)
	if status != 200 || !bytes.Equal(body, data) {
		t.Fatalf("full download: %d %q", status, body)
	}
}

// Streaming preview: player seeks into the middle of a movie — helper must
// answer 206 with the exact slice, Content-Range, Accept-Ranges, media type.
func TestStreamRangeSeek(t *testing.T) {
	e := newTestEnv(t)
	e.pair(t)
	data := make([]byte, 100000)
	for i := range data {
		data[i] = byte(i % 251)
	}
	e.uploadAll(t, "movie.mp4", data, 1700000000)

	// Seek to the middle, open-ended (what MediaPlayer does).
	status, hdr, body := e.doFull("GET", "/v1/download?path=movie.mp4", e.token,
		map[string]string{"Range": "bytes=50000-"})
	if status != 206 || !bytes.Equal(body, data[50000:]) {
		t.Fatalf("mid seek: %d len=%d", status, len(body))
	}
	if hdr.Get("Content-Range") != "bytes 50000-99999/100000" {
		t.Fatalf("content-range: %q", hdr.Get("Content-Range"))
	}
	if hdr.Get("Accept-Ranges") != "bytes" {
		t.Fatalf("accept-ranges: %q", hdr.Get("Accept-Ranges"))
	}
	if hdr.Get("Content-Type") != "video/mp4" {
		t.Fatalf("content-type: %q", hdr.Get("Content-Type"))
	}
	if !strings.HasPrefix(hdr.Get("Content-Disposition"), "inline") {
		t.Fatalf("disposition: %q", hdr.Get("Content-Disposition"))
	}
	// Bounded + suffix ranges (player probing the tail for moov atom).
	status, _, body = e.doFull("GET", "/v1/download?path=movie.mp4", e.token,
		map[string]string{"Range": "bytes=1000-1999"})
	if status != 206 || !bytes.Equal(body, data[1000:2000]) {
		t.Fatalf("bounded range: %d len=%d", status, len(body))
	}
	status, _, body = e.doFull("GET", "/v1/download?path=movie.mp4", e.token,
		map[string]string{"Range": "bytes=-500"})
	if status != 206 || !bytes.Equal(body, data[99500:]) {
		t.Fatalf("suffix range: %d len=%d", status, len(body))
	}
	// No token = no stream.
	status, _, _ = e.doFull("GET", "/v1/download?path=movie.mp4", "",
		map[string]string{"Range": "bytes=0-99"})
	if status != 401 {
		t.Fatalf("unauth stream: %d", status)
	}
}

func TestPathTraversalRejected(t *testing.T) {
	e := newTestEnv(t)
	e.pair(t)
	for _, p := range []string{"../secret", "..%2Fsecret", "/etc/passwd",
		".phonetransfer/config.json", "sub/../../secret", "C:\\Windows\\x"} {
		status, _, _ := e.do("GET", "/v1/download?path="+p, e.token, nil, nil)
		if status == 200 {
			t.Fatalf("traversal %q allowed", p)
		}
	}
	if status, _, _ := e.do("POST", "/v1/ops", e.token,
		map[string]any{"op": "delete", "path": "../x"}, nil); status == 200 {
		t.Fatal("delete traversal allowed")
	}
	// Reserved Windows name sanitized on upload.
	done := e.uploadAll(t, "CON.txt", []byte("x"), 1700000000)
	if done["path"] != "_CON.txt" {
		t.Fatalf("reserved name: %v", done)
	}
}

func TestOpsDeleteTrashRestoreAndBatch(t *testing.T) {
	e := newTestEnv(t)
	e.pair(t)
	e.uploadAll(t, "keep.txt", []byte("keep"), 1700000000)
	e.uploadAll(t, "gone.txt", []byte("gone"), 1700000000)
	status, m, _ := e.do("POST", "/v1/ops", e.token,
		map[string]any{"op": "delete", "path": "gone.txt"}, nil)
	if status != 200 || m["trashId"] == "" {
		t.Fatalf("delete: %d %v", status, m)
	}
	if _, err := os.Stat(filepath.Join(e.root, "gone.txt")); !os.IsNotExist(err) {
		t.Fatal("file still in root after delete")
	}
	_, trash, _ := e.do("GET", "/v1/trash", e.token, nil, nil)
	if trash["total"].(float64) != 1 {
		t.Fatalf("trash total %v", trash)
	}
	status, m, _ = e.do("POST", "/v1/trash/restore", e.token,
		map[string]any{"trashId": m["trashId"]}, nil)
	// note: m was overwritten by trash list check above? No—m still delete resp until here.
	if status != 200 {
		t.Fatalf("restore %d %v", status, m)
	}
	if data, err := os.ReadFile(filepath.Join(e.root, "gone.txt")); err != nil || string(data) != "gone" {
		t.Fatalf("restored content %q err=%v", data, err)
	}
	// Batch: mkdir + rename + move.
	_, batch, _ := e.do("POST", "/v1/ops/batch", e.token, map[string]any{"ops": []any{
		map[string]any{"op": "mkdir", "path": "album"},
		map[string]any{"op": "rename", "path": "keep.txt", "newName": "kept.txt"},
		map[string]any{"op": "move", "path": "kept.txt", "dest": "album"},
	}}, nil)
	results := batch["results"].([]any)
	for i, r := range results {
		if r.(map[string]any)["ok"] != true {
			t.Fatalf("batch op %d failed: %v", i, r)
		}
	}
	if _, err := os.Stat(filepath.Join(e.root, "album", "kept.txt")); err != nil {
		t.Fatal("moved file missing")
	}
	// Trash empty.
	e.do("POST", "/v1/ops", e.token, map[string]any{"op": "delete", "path": "gone.txt"}, nil)
	_, emptied, _ := e.do("POST", "/v1/trash/empty", e.token, map[string]any{}, nil)
	if emptied["removed"].(float64) != 1 {
		t.Fatalf("trash empty %v", emptied)
	}
}

func TestFilesListSearchManifestThumb(t *testing.T) {
	e := newTestEnv(t)
	e.pair(t)
	e.uploadAll(t, "b.txt", []byte("bb"), 1700000100)
	e.uploadAll(t, "a.txt", []byte("a"), 1700000000)
	// Real JPEG for thumbnail.
	img := image.NewRGBA(image.Rect(0, 0, 640, 480))
	for y := 0; y < 480; y++ {
		for x := 0; x < 640; x++ {
			img.Set(x, y, color.RGBA{200, 100, 50, 255})
		}
	}
	var buf bytes.Buffer
	_ = jpeg.Encode(&buf, img, nil)
	e.uploadAll(t, "pic.jpg", buf.Bytes(), 1700000200)

	_, list, _ := e.do("GET", "/v1/files?sort=name&order=asc", e.token, nil, nil)
	files := list["files"].([]any)
	if len(files) != 3 || files[0].(map[string]any)["name"] != "a.txt" {
		t.Fatalf("list sort: %v", list)
	}
	_, page, _ := e.do("GET", "/v1/files?limit=1&offset=1&sort=name", e.token, nil, nil)
	if page["total"].(float64) != 3 || len(page["files"].([]any)) != 1 {
		t.Fatalf("pagination: %v", page)
	}
	_, search, _ := e.do("GET", "/v1/files?q=PIC", e.token, nil, nil)
	if search["total"].(float64) != 1 {
		t.Fatalf("search: %v", search)
	}
	_, manifest, _ := e.do("GET", "/v1/manifest?hash=1", e.token, nil, nil)
	if manifest["total"].(float64) != 3 {
		t.Fatalf("manifest: %v", manifest)
	}
	for _, f := range manifest["files"].([]any) {
		if f.(map[string]any)["sha256"] == "" || f.(map[string]any)["sha256"] == nil {
			t.Fatalf("manifest hash missing: %v", f)
		}
		if strings.Contains(f.(map[string]any)["path"].(string), ".phonetransfer") {
			t.Fatal("metadata leaked into manifest")
		}
	}
	status, _, body := e.do("GET", "/v1/thumb?path=pic.jpg&w=320", e.token, nil, nil)
	if status != 200 {
		t.Fatalf("thumb status %d", status)
	}
	thumb, err := jpeg.Decode(bytes.NewReader(body))
	if err != nil || thumb.Bounds().Dx() != 320 {
		t.Fatalf("thumb decode err=%v bounds=%v", err, thumb.Bounds())
	}
	if status, _, _ := e.do("GET", "/v1/thumb?path=a.txt", e.token, nil, nil); status != 501 {
		t.Fatalf("thumb non-image: want 501 got %d", status)
	}
	// Status/config/logs/update endpoints.
	_, st, _ := e.do("GET", "/v1/status", e.token, nil, nil)
	if st["folderName"] != "PhoneTransfer" || st["totalBytes"].(float64) <= 0 {
		t.Fatalf("status: %v", st)
	}
	e.do("PUT", "/v1/config", e.token, map[string]any{"trashRetentionDays": 7, "junk": true}, nil)
	_, cfg, _ := e.do("GET", "/v1/config", e.token, nil, nil)
	if cfg["trashRetentionDays"].(float64) != 7 {
		t.Fatalf("config: %v", cfg)
	}
	_, upd, _ := e.do("GET", "/v1/update/status", e.token, nil, nil)
	if upd["enabled"] != false || upd["configured"] != false {
		t.Fatalf("update status: %v", upd)
	}
	if status, logs, _ := e.do("GET", "/v1/logs?tail=10", e.token, nil, nil); status != 200 || logs["lines"] == nil {
		t.Fatalf("logs: %d %v", status, logs)
	}
}

func TestDiscoveryEncodeDecode(t *testing.T) {
	e := newTestEnv(t)
	if !isDiscoveryRequest([]byte("PTDISCOVER1")) || !isDiscoveryRequest([]byte("PTDISCOVER1\n")) {
		t.Fatal("discovery request not recognised")
	}
	if isDiscoveryRequest([]byte("HELLO")) {
		t.Fatal("junk recognised as discovery")
	}
	e.srv.fingerprint = "abc123"
	var reply map[string]any
	if err := json.Unmarshal(e.srv.discoveryReply(), &reply); err != nil {
		t.Fatal(err)
	}
	for _, k := range []string{"helperId", "name", "port", "tlsFingerprint", "version", "api"} {
		if reply[k] == nil {
			t.Fatalf("discovery reply missing %s: %v", k, reply)
		}
	}
	if reply["port"].(float64) != 47821 {
		t.Fatalf("discovery port %v", reply["port"])
	}
}

func TestUpdateChecksumAndRollback(t *testing.T) {
	dir := t.TempDir()
	current := filepath.Join(dir, "helper.exe")
	newBin := filepath.Join(dir, "helper-new.exe")
	os.WriteFile(current, []byte("old-binary"), 0o755)
	os.WriteFile(newBin, []byte("new-binary"), 0o755)
	if !verifyChecksum(newBin, shaHex([]byte("new-binary"))) {
		t.Fatal("checksum verify failed")
	}
	if verifyChecksum(newBin, shaHex([]byte("other"))) {
		t.Fatal("bad checksum accepted")
	}
	// Checksum mismatch must not touch current.
	if err := applyUpdate(current, newBin, shaHex([]byte("other"))); err == nil {
		t.Fatal("applyUpdate with bad checksum succeeded")
	}
	if data, _ := os.ReadFile(current); string(data) != "old-binary" {
		t.Fatal("current modified on checksum failure")
	}
	// Good update swaps and keeps .bak; rollback restores.
	if err := applyUpdate(current, newBin, shaHex([]byte("new-binary"))); err != nil {
		t.Fatal(err)
	}
	if data, _ := os.ReadFile(current); string(data) != "new-binary" {
		t.Fatal("update not applied")
	}
	if err := rollbackUpdate(current); err != nil {
		t.Fatal(err)
	}
	if data, _ := os.ReadFile(current); string(data) != "old-binary" {
		t.Fatal("rollback failed")
	}
	// Disabled while updateUrl empty.
	e := newTestEnv(t)
	if err := e.srv.checkForUpdate(); err != errUpdateUnconfigured {
		t.Fatalf("checkForUpdate: %v", err)
	}
}

func TestTLSSmokeAndCertPersist(t *testing.T) {
	e := newTestEnv(t)
	tlsCfg, fp1, err := e.srv.loadOrCreateCert()
	if err != nil || fp1 == "" {
		t.Fatalf("cert: fp=%q err=%v", fp1, err)
	}
	_, fp2, err := e.srv.loadOrCreateCert()
	if err != nil || fp1 != fp2 {
		t.Fatal("cert not persisted/stable")
	}
	ts := httptest.NewUnstartedServer(e.srv.handler())
	ts.TLS = tlsCfg
	ts.StartTLS()
	defer ts.Close()
	client := &http.Client{Transport: &http.Transport{
		TLSClientConfig: &tls.Config{InsecureSkipVerify: true}, // pinning is phone-side; smoke only
	}}
	resp, err := client.Get(ts.URL + "/v1/info")
	if err != nil || resp.StatusCode != 200 {
		t.Fatalf("tls smoke: resp=%v err=%v", resp, err)
	}
	resp.Body.Close()
}

// Identity must survive a different -root and a recreated transfer folder:
// pairing code is entered only once, ever.
func TestIdentitySurvivesRootChange(t *testing.T) {
	dir := t.TempDir()
	data := filepath.Join(dir, "data")
	s1, first, err := loadOrCreateServer(filepath.Join(dir, "root1"), data, 47821, 47822)
	if err != nil || !first {
		t.Fatalf("first run: first=%v err=%v", first, err)
	}
	s2, first2, err := loadOrCreateServer(filepath.Join(dir, "root2"), data, 47821, 47822)
	if err != nil || first2 {
		t.Fatalf("second root: first=%v err=%v", first2, err)
	}
	if s1.cfg.HelperID != s2.cfg.HelperID {
		t.Fatalf("helper identity changed across roots: %s vs %s",
			s1.cfg.HelperID, s2.cfg.HelperID)
	}
}

// Legacy state in <root>/.phonetransfer migrates into the stable data dir.
func TestLegacyStateMigration(t *testing.T) {
	dir := t.TempDir()
	root := filepath.Join(dir, "PhoneTransfer")
	legacyData := filepath.Join(root, ".phonetransfer")
	s1, _, err := loadOrCreateServer(root, legacyData, 47821, 47822)
	if err != nil {
		t.Fatal(err)
	}
	stable := filepath.Join(dir, "stable")
	s2, first, err := loadOrCreateServer(root, stable, 47821, 47822)
	if err != nil {
		t.Fatal(err)
	}
	if first || s2.cfg.HelperID != s1.cfg.HelperID {
		t.Fatalf("legacy identity not migrated: first=%v %s vs %s",
			first, s2.cfg.HelperID, s1.cfg.HelperID)
	}
}
