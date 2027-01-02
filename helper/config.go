package main

import (
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// version is stamped by the release workflow (-ldflags -X main.version).
var version = "1.3.29"

const (
	apiVersion = 1
	chunkSize  = 2 << 20 // 2 MiB
)

var capabilities = []string{
	"info", "pairing", "multi-device", "revoke-device", "unpair", "reopen-pairing",
	"phone-minted-pairing",
	"files-list", "files-search", "files-sort", "files-pagination", "file-info",
	"manifest", "chunked-upload", "resumable-upload", "duplicate-detection",
	"range-download", "stream-preview", "image-thumbnails", "video-thumbnails-phone", "ops", "ops-batch", "trash",
	"trash-restore", "config", "logs", "status", "discovery-udp",
	"all-file-types", "mtime-preserve", "sleep-prevention", "local-page", "native-window", "firewall-status",
	// Present in code but disabled/unconfigured in V1:
	"github-update-check", "helper-self-update",
}

type Device struct {
	ID           string `json:"id"`
	Name         string `json:"name"`
	TokenHash    string `json:"tokenHash"` // SHA-256 hex only, never the token
	CreatedUnix  int64  `json:"createdUnix"`
	LastSeenUnix int64  `json:"lastSeenUnix,omitempty"`
}

type Config struct {
	Root               string   `json:"root"`
	Port               int      `json:"port"`
	Devices            []Device `json:"devices"`
	PairingCode        string   `json:"pairingCode,omitempty"`
	PairingEnabled     bool     `json:"pairingEnabled"`
	TrashRetentionDays int      `json:"trashRetentionDays"`
	UpdateURL          string   `json:"updateUrl"` // empty in V1: self-update disabled
	HelperID           string   `json:"helperId"`
	Name               string   `json:"name"`
	Autostart          *bool    `json:"autostart,omitempty"` // nil = on (default)
}

type Server struct {
	mu          sync.Mutex
	cfg         Config
	root        string // dedicated folder (absolute)
	dataDir     string // config/cert/log dir
	metaDir     string // <root>/.phonetransfer (uploads/trash/index)
	port        int
	udpPort     int
	startedAt   time.Time
	fingerprint string
	logger      *fileLogger
	sleep       *sleepGuard
	localToken  string // per-run token for local page actions
	requestQuit func() // set by main; local page Stop button
	thumbMu     sync.Mutex
	thumbCache  map[string][]byte // path|mtime|size|w -> jpeg (lag fix)
	thumbOrder  []string
	thumbFlight map[string]chan struct{} // singleflight: one decode per key
	updateMu    sync.Mutex
	update      updateInfo
}

func randomHex(n int) string {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return hex.EncodeToString(b)
}

const pairingAlphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789" // no I,L,O,0,1

func newPairingCode() string {
	b := make([]byte, 8)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	var sb strings.Builder
	for _, c := range b {
		sb.WriteByte(pairingAlphabet[int(c)%len(pairingAlphabet)])
	}
	return sb.String()
}

func hashToken(token string) string {
	h := sha256.Sum256([]byte(token))
	return hex.EncodeToString(h[:])
}

// loadOrCreateServer resolves root/data, loads or creates config, ensures dirs.
// firstRun reports whether a fresh config (and pairing code) was created.
func loadOrCreateServer(root, dataDir string, port, udpPort int) (srv *Server, firstRun bool, err error) {
	if root == "" {
		home, herr := os.UserHomeDir()
		if herr != nil {
			home = "."
		}
		root = filepath.Join(home, "PhoneTransfer")
	}
	root, err = filepath.Abs(root)
	if err != nil {
		return nil, false, err
	}
	if dataDir == "" {
		// Identity/state live in a STABLE per-user dir, never inside the
		// transfer folder: moving/deleting/recreating that folder, or
		// running the helper with a different -root, must not regenerate
		// HelperID/cert/devices and force re-pairing (code is once-only).
		dataDir = defaultDataDir()
	}
	dataDir, err = filepath.Abs(dataDir)
	if err != nil {
		return nil, false, err
	}
	metaDir := filepath.Join(root, ".phonetransfer")
	for _, d := range []string{root, dataDir, metaDir,
		filepath.Join(metaDir, "uploads"), filepath.Join(metaDir, "trash")} {
		if err := os.MkdirAll(d, 0o755); err != nil {
			return nil, false, err
		}
	}
	srv = &Server{root: root, dataDir: dataDir, metaDir: metaDir,
		port: port, udpPort: udpPort, startedAt: time.Now(), sleep: newSleepGuard()}
	srv.logger = newFileLogger(filepath.Join(dataDir, "helper.log"))
	migrateLegacyState(root, dataDir)

	cfgPath := filepath.Join(dataDir, "config.json")
	data, rerr := os.ReadFile(cfgPath)
	if rerr != nil {
		if !os.IsNotExist(rerr) {
			return nil, false, rerr
		}
		name, _ := os.Hostname()
		if name == "" {
			name = "Toho Transfer Laptop"
		}
		srv.cfg = Config{
			Root: root, Port: port, Devices: []Device{},
			PairingCode: newPairingCode(), PairingEnabled: true,
			TrashRetentionDays: 30, UpdateURL: "",
			HelperID: randomHex(16), Name: name,
		}
		firstRun = true
		if err := srv.saveConfigLocked(); err != nil {
			return nil, false, err
		}
		if err := srv.writePairingCodeFile(); err != nil {
			return nil, false, err
		}
		return srv, firstRun, nil
	}
	if err := json.Unmarshal(data, &srv.cfg); err != nil {
		// Corrupt/truncated config must not kill identity: fall back to
		// the backup written on every save.
		bak, berr := os.ReadFile(cfgPath + ".bak")
		if berr != nil || json.Unmarshal(bak, &srv.cfg) != nil {
			return nil, false, fmt.Errorf("parse config.json: %w", err)
		}
	}
	// Flags / resolved paths win over stale stored values; keep identity/devices.
	srv.cfg.Root = root
	if srv.cfg.HelperID == "" {
		srv.cfg.HelperID = randomHex(16)
	}
	if srv.cfg.Name == "" {
		srv.cfg.Name = "Toho Transfer Laptop"
	}
	if srv.cfg.Devices == nil {
		srv.cfg.Devices = []Device{}
	}
	if srv.cfg.PairingEnabled && srv.cfg.PairingCode == "" {
		srv.cfg.PairingCode = newPairingCode()
		_ = srv.writePairingCodeFile()
	}
	if err := srv.saveConfigLocked(); err != nil {
		return nil, false, err
	}
	return srv, false, nil
}

// saveConfigLocked writes config atomically. Caller holds srv.mu, except
// during construction before the server is shared.
func (s *Server) saveConfigLocked() error {
	s.cfg.Root = s.root
	s.cfg.Port = s.port
	data, err := json.MarshalIndent(s.cfg, "", "  ")
	if err != nil {
		return err
	}
	tmp := filepath.Join(s.dataDir, "config.json.tmp")
	if err := os.WriteFile(tmp, append(data, '\n'), 0o600); err != nil {
		return err
	}
	if err := os.Rename(tmp, filepath.Join(s.dataDir, "config.json")); err != nil {
		return err
	}
	// Backup for corrupt-config recovery; best effort.
	_ = os.WriteFile(filepath.Join(s.dataDir, "config.json.bak"),
		append(data, '\n'), 0o600)
	return nil
}

func (s *Server) writePairingCodeFile() error {
	// Primary in the stable data dir; mirrored into <root>/.phonetransfer
	// so the installer / run-linux.sh fallback path keeps working.
	if err := os.WriteFile(filepath.Join(s.dataDir, "pairing-code.txt"),
		[]byte(s.cfg.PairingCode+"\n"), 0o600); err != nil {
		return err
	}
	_ = os.WriteFile(filepath.Join(s.metaDir, "pairing-code.txt"),
		[]byte(s.cfg.PairingCode+"\n"), 0o600)
	return nil
}

func (s *Server) removePairingCodeFile() {
	_ = os.Remove(filepath.Join(s.dataDir, "pairing-code.txt"))
	_ = os.Remove(filepath.Join(s.metaDir, "pairing-code.txt"))
}

// reopenPairingLocked opens pairing with a FRESH code. Any previous unused
// code stops working. Already-paired phones keep working — showing a code
// never disconnects anyone; only forget/revoke/unpair removes a phone.
// Caller holds s.mu.
func (s *Server) reopenPairingLocked() (string, error) {
	s.cfg.PairingCode = newPairingCode()
	s.cfg.PairingEnabled = true
	if err := s.saveConfigLocked(); err != nil {
		return "", err
	}
	_ = s.writePairingCodeFile()
	return s.cfg.PairingCode, nil
}

// forgetDevicesLocked removes paired phones matching keep=false, then
// reopens pairing with a fresh code so there is never a dead end: whoever
// was forgotten (or a new phone) can pair again right away.
// Caller holds s.mu. Returns how many phones were removed.
func (s *Server) forgetDevicesLocked(forget func(Device) bool) (int, string, error) {
	kept := make([]Device, 0, len(s.cfg.Devices))
	removed := 0
	for _, d := range s.cfg.Devices {
		if forget(d) {
			removed++
			continue
		}
		kept = append(kept, d)
	}
	s.cfg.Devices = kept
	code, err := s.reopenPairingLocked()
	return removed, code, err
}

// defaultDataDir is the stable per-user state dir (identity, cert,
// devices): Linux ~/.config/TohoTransfer, Windows %AppData%\TohoTransfer.
// TOHO_TRANSFER_DATA overrides (tests, portable runs).
func defaultDataDir() string {
	if v := os.Getenv("TOHO_TRANSFER_DATA"); v != "" {
		return v
	}
	if cfg, err := os.UserConfigDir(); err == nil && cfg != "" {
		return filepath.Join(cfg, "TohoTransfer")
	}
	home, err := os.UserHomeDir()
	if err != nil {
		home = "."
	}
	return filepath.Join(home, ".toho-transfer")
}

// migrateLegacyState copies pre-v1.3 state from <root>/.phonetransfer into
// the stable data dir, once, never overwriting existing state. This keeps
// Asif's already-paired identity when the new helper first runs.
func migrateLegacyState(root, dataDir string) {
	legacy := filepath.Join(root, ".phonetransfer")
	if legacy == dataDir {
		return
	}
	if _, err := os.Stat(filepath.Join(dataDir, "config.json")); err == nil {
		return // stable state already exists; it wins
	}
	for _, name := range []string{"config.json", "config.json.bak",
		"cert.pem", "key.pem", "pairing-code.txt"} {
		data, err := os.ReadFile(filepath.Join(legacy, name))
		if err != nil {
			continue
		}
		perm := os.FileMode(0o600)
		if name == "cert.pem" {
			perm = 0o644
		}
		_ = os.WriteFile(filepath.Join(dataDir, name), data, perm)
	}
}

func (s *Server) logf(format string, args ...any) {
	msg := fmt.Sprintf(format, args...)
	fmt.Println(msg)
	if s.logger != nil {
		s.logger.log(msg)
	}
}

// authenticate returns the device for a bearer token, or nil.
func (s *Server) authenticate(token string) *Device {
	if token == "" {
		return nil
	}
	h := hashToken(token)
	s.mu.Lock()
	defer s.mu.Unlock()
	for i := range s.cfg.Devices {
		if subtle.ConstantTimeCompare([]byte(s.cfg.Devices[i].TokenHash), []byte(h)) == 1 {
			s.cfg.Devices[i].LastSeenUnix = time.Now().Unix()
			d := s.cfg.Devices[i]
			return &d
		}
	}
	return nil
}
