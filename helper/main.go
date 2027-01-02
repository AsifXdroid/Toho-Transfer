package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"flag"
	"fmt"
	"math/big"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
	"time"
)

// loadOrCreateCert generates a self-signed cert on first run and persists it
// in the data dir. Returns TLS config + SHA-256 fingerprint (hex) of the DER.
func (s *Server) loadOrCreateCert() (*tls.Config, string, error) {
	certPath := filepath.Join(s.dataDir, "cert.pem")
	keyPath := filepath.Join(s.dataDir, "key.pem")
	certPEM, err1 := os.ReadFile(certPath)
	keyPEM, err2 := os.ReadFile(keyPath)
	if err1 != nil || err2 != nil {
		// One half missing (partial delete/crash): restore the backup
		// pair instead of regenerating — a new cert changes the pinned
		// fingerprint and forces re-pairing.
		if bc, e1 := os.ReadFile(certPath + ".bak"); e1 == nil {
			if bk, e2 := os.ReadFile(keyPath + ".bak"); e2 == nil {
				certPEM, keyPEM, err1, err2 = bc, bk, nil, nil
				_ = os.WriteFile(certPath, certPEM, 0o644)
				_ = os.WriteFile(keyPath, keyPEM, 0o600)
			}
		}
	}
	if err1 != nil || err2 != nil {
		key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			return nil, "", err
		}
		serial, _ := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 128))
		tmpl := x509.Certificate{
			SerialNumber: serial,
			Subject:      pkix.Name{CommonName: "Toho Transfer Helper"},
			NotBefore:    time.Now().Add(-time.Hour),
			NotAfter:     time.Now().AddDate(20, 0, 0), // long-lived: never force reinstall
			KeyUsage:     x509.KeyUsageDigitalSignature | x509.KeyUsageKeyEncipherment,
			ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
			DNSNames:     []string{"localhost"},
			IPAddresses:  []net.IP{net.ParseIP("127.0.0.1"), net.ParseIP("::1")},
		}
		der, err := x509.CreateCertificate(rand.Reader, &tmpl, &tmpl, &key.PublicKey, key)
		if err != nil {
			return nil, "", err
		}
		keyDER, err := x509.MarshalECPrivateKey(key)
		if err != nil {
			return nil, "", err
		}
		certPEM = pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
		keyPEM = pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: keyDER})
		if err := writeFileAtomic(certPath, certPEM, 0o644); err != nil {
			return nil, "", err
		}
		if err := writeFileAtomic(keyPath, keyPEM, 0o600); err != nil {
			return nil, "", err
		}
		_ = os.WriteFile(certPath+".bak", certPEM, 0o644)
		_ = os.WriteFile(keyPath+".bak", keyPEM, 0o600)
	}
	cert, err := tls.X509KeyPair(certPEM, keyPEM)
	if err != nil {
		return nil, "", err
	}
	block, _ := pem.Decode(certPEM)
	if block == nil {
		return nil, "", fmt.Errorf("invalid cert.pem")
	}
	fp := sha256.Sum256(block.Bytes)
	return &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12},
		hex.EncodeToString(fp[:]), nil
}

func writeFileAtomic(path string, data []byte, perm os.FileMode) error {
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, data, perm); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

// ---- UDP discovery ----

const discoveryMagic = "PTDISCOVER1"

func isDiscoveryRequest(data []byte) bool {
	return strings.TrimSpace(string(data)) == discoveryMagic
}

func (s *Server) discoveryReply() []byte {
	s.mu.Lock()
	name, id := s.cfg.Name, s.cfg.HelperID
	s.mu.Unlock()
	data, _ := json.Marshal(map[string]any{
		"helperId": id, "name": name, "port": s.port,
		"tlsFingerprint": s.fingerprint, "version": version, "api": apiVersion,
	})
	return data
}

func (s *Server) serveDiscovery(ctx context.Context) {
	addr := &net.UDPAddr{Port: s.udpPort}
	conn, err := net.ListenUDP("udp", addr)
	if err != nil {
		s.logf("discovery: listen udp/%d failed: %v", s.udpPort, err)
		return
	}
	defer conn.Close()
	go func() {
		<-ctx.Done()
		conn.Close()
	}()
	s.logf("discovery listening on udp/%d", s.udpPort)
	buf := make([]byte, 2048)
	for {
		n, remote, err := conn.ReadFromUDP(buf)
		if err != nil {
			return
		}
		if isDiscoveryRequest(buf[:n]) {
			_, _ = conn.WriteToUDP(s.discoveryReply(), remote)
			s.notifyUnpairedPhone()
		}
	}
}

func main() {
	var (
		rootFlag    = flag.String("root", "", "dedicated transfer folder (default ~/PhoneTransfer)")
		dataFlag    = flag.String("data", "", "config/cert/state dir (default stable per-user dir)")
		addrFlag    = flag.String("addr", "", "bind address (default all interfaces)")
		portFlag    = flag.Int("port", 47821, "HTTPS TCP port")
		udpPortFlag = flag.Int("udp-port", 47822, "UDP discovery port")
		showPairing = flag.Bool("show-pairing-code", false, "show pairing code/status window and exit")
		showCode    = flag.Bool("show-code", false, "alias of -show-pairing-code (shortcut/tray entry)")
		quietFlag   = flag.Bool("quiet", false, "run quietly, do not open the local page (autostart)")
		localPort   = flag.Int("local-port", localPagePort, "loopback-only local page port")
		versionFlag = flag.Bool("version", false, "print version and exit")
		restartFlag = flag.Bool("restart-after-update", false, "internal: wait for old helper to exit, then start")
	)
	flag.Parse()
	if !*versionFlag {
		platformHideOwnConsole() // double-click: app window only, no terminal
	}
	if *restartFlag {
		// Self-update restart: old helper still holds the ports.
		// Wait (max 30s) until they free, then start normally.
		for i := 0; i < 100; i++ {
			ln, err := net.Listen("tcp", fmt.Sprintf(":%d", *portFlag))
			if err == nil {
				ln.Close()
				break
			}
			time.Sleep(300 * time.Millisecond)
		}
	}
	if *versionFlag {
		fmt.Printf("Toho Transfer Helper %s (api %d)\n", version, apiVersion)
		return
	}
	dataDir := *dataFlag
	if dataDir == "" {
		dataDir = defaultDataDir()
	}
	// Newer launch replaces an older running helper automatically.
	takeoverIfOlder(*localPort, *portFlag, dataDir)
	srv, firstRun, err := loadOrCreateServer(*rootFlag, *dataFlag, *portFlag, *udpPortFlag)
	if err != nil {
		fmt.Fprintln(os.Stderr, "error:", err)
		os.Exit(1)
	}
	if *showPairing || *showCode {
		// Shortcut / second launch: if a helper is already running, show
		// its app window — never a second helper. If none is running,
		// fall through and start one; it opens the window itself.
		if localPageRunning(*localPort) {
			requestShowWindow(*localPort)
			return
		}
	}
	tlsCfg, fingerprint, err := srv.loadOrCreateCert()
	if err != nil {
		fmt.Fprintln(os.Stderr, "cert error:", err)
		os.Exit(1)
	}
	srv.fingerprint = fingerprint
	srv.cleanupExpiredTrash()

	srv.logf("helper %s starting: root=%s data=%s https=%d udp=%d fingerprint=%s",
		version, srv.root, srv.dataDir, srv.port, srv.udpPort, fingerprint)

	// Single instance: if the port is taken, a helper is already running
	// quietly — show its code/status instead of failing or duplicating.
	listener, err := net.Listen("tcp", net.JoinHostPort(*addrFlag, fmt.Sprint(srv.port)))
	if err != nil && takeoverIfOlder(*localPort, *portFlag, dataDir) {
		listener, err = net.Listen("tcp", net.JoinHostPort(*addrFlag, fmt.Sprint(srv.port)))
	}
	if err != nil {
		// Same/newer already running (single instance): show its window.
		requestShowWindow(*localPort)
		return
	}
	srv.ensureAutostart() // first launch creates it; self-heals path
	platformFolderIcon(srv.root) // folder logo in Explorer/File Manager

	if firstRun || srv.cfg.PairingEnabled {
		fmt.Println("==================================================")
		fmt.Println("  Toho Transfer Helper")
		fmt.Printf("  Folder: %s\n", srv.root)
		if srv.cfg.PairingEnabled {
			fmt.Printf("  PAIRING CODE: %s\n", formatCode(srv.cfg.PairingCode))
			fmt.Println("  Type this code in the phone app — only once.")
			fmt.Println("  After pairing, the phone connects by itself.")
		}
		fmt.Println("==================================================")
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	srv.requestQuit = stop
	go srv.serveDiscovery(ctx)
	platformStartTray(srv)
	// The laptop app page (loopback only). Double-click / normal launch
	// opens it in the browser; -quiet (autostart) stays silent, and the
	// tray/shortcut/second launch reopens it.
	srv.serveLocalPage(ctx, *localPort)
	go srv.autoCheckUpdate() // non-blocking; result in window/tray
	srv.refreshFirewall()
	// Full app window (not a browser). -quiet (autostart after login)
	// starts hidden in the background; tray/shortcut/second launch
	// shows it. Browser page is only a fallback if no window opens.
	if !platformStartUI(srv, !*quietFlag) && !*quietFlag {
		srv.logf("app window unavailable; opening local page fallback")
		if !platformOpenBrowser(localPageURL(*localPort)) {
			fmt.Printf("Open this page to see the pairing code: %s\n", localPageURL(*localPort))
		}
	}

	httpSrv := &http.Server{
		Addr:              net.JoinHostPort(*addrFlag, fmt.Sprint(srv.port)),
		Handler:           srv.handler(),
		TLSConfig:         tlsCfg,
		ReadHeaderTimeout: 30 * time.Second,
		// No Read/Write timeout: large video transfers must not be cut off.
	}
	go func() {
		<-ctx.Done()
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		_ = httpSrv.Shutdown(shutdownCtx)
	}()
	// Cert/key already in TLSConfig; empty file args.
	if err := httpSrv.ServeTLS(listener, "", ""); err != nil && err != http.ErrServerClosed {
		fmt.Fprintln(os.Stderr, "server error:", err)
		os.Exit(1)
	}
	srv.logf("helper stopped")
}
