package main

// Laptop app page: double-clicking the helper executable starts the
// background helper AND opens this page in the default browser — no .sh,
// no terminal. The page shows the pairing code big, laptop name, ready
// status, folder + Open folder, and Stop.
//
// Security: served on 127.0.0.1 only (fixed port 47823, loopback bind —
// never reachable from LAN/phone, no firewall rule needed). The phone API
// stays HTTPS 47821 + UDP 47822 with token auth, unchanged. Actions
// (open folder / stop) need a per-run token embedded in the page, so a
// random website cannot POST to loopback and stop the helper.

import (
	"context"
	"encoding/json"
	"fmt"
	"html"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"
)

const localPagePort = 47823

func localPageURL(port int) string {
	return fmt.Sprintf("http://127.0.0.1:%d/", port)
}

// localStatus is what the page shows; refreshed by polling.
func (s *Server) localStatus() map[string]any {
	s.mu.Lock()
	name, enabled, code := s.cfg.Name, s.cfg.PairingEnabled, s.cfg.PairingCode
	devices := len(s.cfg.Devices)
	deviceNames := make([]string, 0, devices)
	for _, d := range s.cfg.Devices {
		deviceNames = append(deviceNames, d.Name)
	}
	s.mu.Unlock()
	st := map[string]any{
		"name": name, "root": s.root, "devices": devices,
		"version": version, "exe": exePath(),
		"update":         s.updateSnapshot().payload(),
		"deviceNames":    deviceNames,
		"pairingEnabled": enabled && code != "",
		"autostart":      s.autostartEnabled(),
	}
	if enabled && code != "" {
		st["code"] = formatCode(code)
	}
	return st
}

func isLoopbackRequest(r *http.Request) bool {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	ip := net.ParseIP(host)
	if ip == nil || !ip.IsLoopback() {
		return false
	}
	// DNS-rebinding guard: only our own loopback names.
	h := r.Host
	if hh, _, err := net.SplitHostPort(h); err == nil {
		h = hh
	}
	return h == "127.0.0.1" || h == "localhost" || h == "::1"
}

func (s *Server) localHandler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, 200, map[string]any{
			"app": "toho-transfer-helper", "version": version,
			"pid": os.Getpid(), "exe": exePath(),
		})
	})
	// Second launch / shortcut asks the running helper to show its
	// app window. Loopback only; showing a window is harmless.
	mux.HandleFunc("GET /show", func(w http.ResponseWriter, r *http.Request) {
		if platformShowUI() {
			writeJSON(w, 200, map[string]any{"ok": true})
		} else {
			writeJSON(w, 200, map[string]any{"ok": false})
		}
	})
	mux.HandleFunc("GET /status", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, 200, s.localStatus())
	})
	mux.HandleFunc("GET /{$}", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		fmt.Fprint(w, s.localPageHTML())
	})
	action := func(fn func()) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			if r.Header.Get("X-Toho-Token") != s.localToken || s.localToken == "" {
				writeErr(w, 403, "forbidden")
				return
			}
			writeJSON(w, 200, map[string]any{"ok": true})
			if fn != nil {
				go func() { time.Sleep(250 * time.Millisecond); fn() }()
			}
		}
	}
	// Pairing actions return the fresh status (with the new code) so the
	// page shows it immediately. Same loopback + per-run token guard.
	pairAction := func(forgetAll bool) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			if r.Header.Get("X-Toho-Token") != s.localToken || s.localToken == "" {
				writeErr(w, 403, "forbidden")
				return
			}
			s.mu.Lock()
			var err error
			if forgetAll {
				_, _, err = s.forgetDevicesLocked(func(Device) bool { return true })
			} else {
				_, err = s.reopenPairingLocked()
			}
			s.mu.Unlock()
			if err != nil {
				writeErr(w, 500, "could not open pairing")
				return
			}
			if forgetAll {
				s.logf("paired phone(s) forgotten from laptop page; fresh pairing code shown")
			} else {
				s.logf("pairing reopened from laptop page; fresh code shown")
			}
			writeJSON(w, 200, s.localStatus())
		}
	}
	// Update: check + one-button apply. Loopback + per-run token.
	// Apply downloads, verifies SHA256SUMS, swaps binary, restarts;
	// pairing/config untouched. Failure = plain error + download link.
	mux.HandleFunc("POST /update-check", func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("X-Toho-Token") != s.localToken || s.localToken == "" {
			writeErr(w, 403, "forbidden")
			return
		}
		writeJSON(w, 200, s.checkUpdate().payload())
	})
	mux.HandleFunc("POST /update-apply", func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("X-Toho-Token") != s.localToken || s.localToken == "" {
			writeErr(w, 403, "forbidden")
			return
		}
		go func() {
			if err := s.applySelfUpdate(); err != nil {
				s.updateMu.Lock()
				s.update.ApplyError = err.Error()
				s.update.Message = "Update did not finish. " + err.Error()
				s.updateMu.Unlock()
				s.logf("self-update failed: %v", err)
			}
		}()
		writeJSON(w, 200, map[string]any{"ok": true, "message": "Downloading update… Toho Transfer will restart by itself. Pairing and files stay as they are."})
	})
	mux.HandleFunc("POST /autostart-toggle", func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("X-Toho-Token") != s.localToken || s.localToken == "" {
			writeErr(w, 403, "forbidden")
			return
		}
		s.setAutostart(!s.autostartEnabled())
		writeJSON(w, 200, s.localStatus())
	})
	mux.HandleFunc("POST /pair", pairAction(false))
	mux.HandleFunc("POST /forget-phone", pairAction(true))
	mux.HandleFunc("POST /open-folder", action(func() { platformOpenFolder(s.root) }))
	mux.HandleFunc("POST /quit", action(func() {
		if s.requestQuit != nil {
			s.requestQuit()
		}
	}))
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !isLoopbackRequest(r) {
			writeErr(w, 403, "loopback only")
			return
		}
		mux.ServeHTTP(w, r)
	})
}

// serveLocalPage binds 127.0.0.1:port (fixed). Returns false if the port
// is taken (another helper already serves the page — that's fine).
func (s *Server) serveLocalPage(ctx context.Context, port int) bool {
	if port <= 0 {
		return false
	}
	ln, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", port))
	if err != nil {
		s.logf("local page: 127.0.0.1:%d unavailable: %v", port, err)
		return false
	}
	s.localToken = randomHex(16)
	// Shared with the next launch so a newer version can politely
	// ask this one to quit (takeover). Data dir is per-user, 0600.
	_ = os.WriteFile(filepath.Join(s.dataDir, "local-token"), []byte(s.localToken), 0o600)
	srv := &http.Server{Handler: s.localHandler(), ReadHeaderTimeout: 10 * time.Second}
	go func() {
		<-ctx.Done()
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		_ = srv.Shutdown(shutdownCtx)
	}()
	go func() { _ = srv.Serve(ln) }()
	s.logf("local page on %s (loopback only)", localPageURL(port))
	return true
}

// localPageRunning probes whether a helper already serves the page.
func localPageRunning(port int) bool {
	client := &http.Client{Timeout: 700 * time.Millisecond}
	resp, err := client.Get(localPageURL(port) + "healthz")
	if err != nil {
		return false
	}
	defer resp.Body.Close()
	buf := make([]byte, 64)
	n, _ := resp.Body.Read(buf)
	return resp.StatusCode == 200 && strings.Contains(string(buf[:n]), "toho-transfer-helper")
}

// openLocalPage opens the running helper's page in the browser; if no
// page is serving (or no browser), falls back to the status window/print.
func openLocalPage(s *Server, port int) {
	if localPageRunning(port) && platformOpenBrowser(localPageURL(port)) {
		return
	}
	platformShowStatus(s)
}

const logoSVG = `<svg viewBox="0 0 108 108" width="72" height="72" aria-hidden="true">` +
	`<path fill="#fff" d="M23,42.7 C25.5,35.5 29.5,30.6 36,30.6 L70.5,30.6 C76.5,30.6 80.4,34.2 80.4,40.5 L80.4,55 C79.5,47.5 75,42.8 68.5,42.8 L25.5,42.8 Q23,42.8 23,42.7 Z"/>` +
	`<path fill="#fff" d="M54.1,45.6 L54.1,62.5 C54.1,69.5 48.5,74.8 43.8,77.2 Q41.8,78.2 41.8,75.5 L41.8,57.5 C41.8,50.8 47.2,45.6 54.1,45.6 Z"/>` +
	`<path fill="#4ADE80" d="M68,42.5 C76,44 80,48 80.4,54.8 L84.6,54.8 Q86.2,54.8 85,56.2 L67.8,68.6 Q64.7,70.4 64.7,66.8 L64.7,57.2 Q64.7,54.8 67.2,54.8 L68.8,54.8 C71.2,50.5 71,46.2 68,42.5 Z"/></svg>`

func (s *Server) localPageHTML() string {
	st := s.localStatus()
	name := html.EscapeString(st["name"].(string))
	root := html.EscapeString(s.root)
	// No dead end: the pairing buttons are ALWAYS on the page, paired or
	// not. "Pair a phone" shows a fresh code at once; "Forget paired
	// phone" disconnects the old phone and shows a fresh code.
	code, _ := st["code"].(string)
	codeBlock := `<p class="label" id="codeLabel"></p>` +
		`<div class="code" id="code">` + html.EscapeString(code) + `</div>` +
		`<p class="paired" id="pairedNote"></p>` +
		`<div class="row"><button class="primary" id="pair">Pair a phone</button>` +
		`<button class="ghost" id="copy">Copy code</button>` +
		`<button class="stop" id="forget">Forget paired phone</button></div>`
	statusJSON, _ := json.Marshal(st)
	return `<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Toho Transfer</title><style>
*{box-sizing:border-box}body{margin:0;background:#000;color:#fff;
font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;
min-height:100vh;display:flex;align-items:center;justify-content:center;padding:24px}
main{width:100%;max-width:520px}
.logo{margin-bottom:8px}h1{font-size:34px;font-weight:600;letter-spacing:-.5px;margin:0 0 6px}
.ready{font-size:17px;margin:0 0 36px}.dot{display:inline-block;width:10px;height:10px;
border-radius:50%;background:#4ADE80;margin-right:9px}
.label{font-size:13px;letter-spacing:1.2px;text-transform:uppercase;color:#9a9a9a;margin:0 0 10px}
.code{font-size:56px;font-weight:600;letter-spacing:4px;font-variant-numeric:tabular-nums;
margin:0 0 14px;word-break:break-all}
.folder{margin:36px 0 0;padding-top:24px;border-top:1px solid #262626}
.path{font-size:16px;color:#d8d8d8;word-break:break-all;margin:0 0 16px}
.row{display:flex;gap:12px;flex-wrap:wrap;margin-top:16px}
button{font:inherit;font-size:16px;font-weight:600;border-radius:999px;
padding:14px 26px;cursor:pointer;border:1px solid #333}
.primary{background:#fff;color:#000;border-color:#fff}
.ghost{background:rgba(255,255,255,.08);color:#fff}
.stop{background:transparent;color:#fff}
.note{color:#9a9a9a;font-size:14px;line-height:1.5;margin-top:28px}
.paired{color:#d8d8d8;font-size:15px;line-height:1.5;margin:0 0 4px}
button:disabled{opacity:.45;cursor:default}
.ver{position:fixed;right:16px;bottom:12px;color:#9a9a9a;font-size:13px}
</style></head><body><main>
<div class="logo">` + logoSVG + `</div>
<h1>Toho Transfer</h1>
<p class="ready"><span class="dot"></span><span id="ready">Laptop ready — ` + name + `</span></p>
` + codeBlock + `
<div class="folder"><p class="label">Files from the phone land here</p>
<p class="path">` + root + `</p>
<div class="row"><button class="primary" id="open">Open folder</button>
<button class="stop" id="quit">Stop Toho Transfer</button></div>
<div class="row"><button class="ghost" id="autostart">Start when laptop starts: On</button></div>
<div class="row"><button class="ghost" id="update">Check for updates</button></div>
<div id="updateBarWrap" style="display:none;margin-top:14px"><div style="height:6px;border-radius:999px;background:#2a2a2a;overflow:hidden"><div id="updateBar" style="height:100%;width:0%;background:#4ADE80;border-radius:999px;transition:width .3s"></div></div></div>
<p class="paired" id="updateNote" style="margin-top:12px"></p></div>
<p class="note">Keep this laptop on and connected to the same Wi-Fi, phone hotspot, or USB tethering. You can close this page — Toho Transfer keeps running quietly. Open the app again any time to see this page.</p>
</main><div class="ver">v` + version + `</div><script>
const token="` + s.localToken + `";let st=` + string(statusJSON) + `;
const $=id=>document.getElementById(id);
function render(){const paired=st.devices>0;
if(st.code){$("code").textContent=st.code;$("code").style.display="";
$("copy").style.display="";$("codeLabel").textContent="Pairing code — type in the phone app, only once";
$("pair").textContent="Show new code";}
else{$("code").style.display="none";$("copy").style.display="none";
$("codeLabel").textContent=paired?"A phone is paired":"No phone paired yet";
$("pair").textContent="Pair a phone";}
$("forget").disabled=!paired;
$("autostart").textContent="Start when laptop starts: "+(st.autostart?"On":"Off");
$("pairedNote").textContent=paired?
"Paired: "+(st.deviceNames||[]).join(", ")+". Showing a code does not disconnect it — it keeps working until you tap Forget paired phone, or it disconnects in the app.":
"Tap Pair a phone and type the code in the app. Only once — after that the phone connects by itself.";}
async function poll(){try{const r=await fetch("/status");if(r.ok){st=await r.json();render();if(st.update){upd=st.update;renderUpdate();}}}catch(e){}}
setInterval(poll,1000);render(); // 1s: update % stays live
$("copy").onclick=async()=>{try{await navigator.clipboard.writeText(st.code||"");
$("copy").textContent="Copied";setTimeout(()=>$("copy").textContent="Copy code",1500);}catch(e){}};
async function act(p){await fetch(p,{method:"POST",headers:{"X-Toho-Token":token}});}
async function pairAct(p){try{const r=await fetch(p,{method:"POST",headers:{"X-Toho-Token":token}});
if(r.ok){st=await r.json();render();}}catch(e){}}
$("pair").onclick=()=>pairAct("/pair");
let upd=st.update||{};renderUpdate();
function stageWords(){const p=(upd.percent>=0?upd.percent:0);
if(upd.stage==="downloading")return upd.percent>=0?("Downloading update… "+p+"%"):"Downloading update…";
if(upd.stage==="verifying")return "Checking the download… 100%";
if(upd.stage==="installing")return "Installing update… 100%";
if(upd.stage==="restarting")return "Restarting Toho Transfer… 100%";
if(upd.stage==="failed")return p>0?("Stopped at "+p+"% — tap Try update again."):"Stopped — tap Try update again.";
return "Updating…";}
function renderUpdate(){const b=$("update");
const showBar=upd.applying||upd.stage==="failed";
$("updateBarWrap").style.display=showBar?"":"none";
if(showBar)$("updateBar").style.width=Math.max(0,Math.min(100,upd.percent||0))+"%";
if(upd.applying){b.disabled=true;b.textContent="Updating…";
$("updateNote").textContent=stageWords()+" Pairing and files stay as they are.";return;}
b.disabled=false;
if(upd.stage==="failed"){b.textContent="Try update again";b.className="primary";
$("updateNote").textContent=stageWords()+(upd.applyError?" "+upd.applyError:"");return;}
if(upd.updateAvailable){b.textContent="Update to "+upd.latest;b.className="primary";}
else{b.textContent="Check for updates";b.className="ghost";}
let t=upd.message||"";
$("updateNote").textContent=t;
if(upd.applyError&&(upd.downloadUrl||upd.releaseUrl)){$("updateNote").appendChild(document.createTextNode(" "));
const a=document.createElement("a");a.href=upd.downloadUrl||upd.releaseUrl;
a.textContent="Download update yourself";a.style.color="#4ADE80";$("updateNote").appendChild(a);}}
$("update").onclick=async()=>{const b=$("update");b.disabled=true;
if(upd.updateAvailable){$("updateNote").textContent="Downloading update…";
try{await fetch("/update-apply",{method:"POST",headers:{"X-Toho-Token":token}});upd.applying=true;renderUpdate();}
catch(e){$("updateNote").textContent="Update did not start. Check the internet connection, then tap Update again.";b.disabled=false;}
return;}
$("updateNote").textContent="Checking…";
try{const r=await fetch("/update-check",{method:"POST",headers:{"X-Toho-Token":token}});
upd=await r.json();renderUpdate();}
catch(e){$("updateNote").textContent="Could not check for updates. Check the internet connection, then try again.";b.disabled=false;}};
$("autostart").onclick=async()=>{try{const r=await fetch("/autostart-toggle",{method:"POST",headers:{"X-Toho-Token":token}});if(r.ok){st=await r.json();render();}}catch(e){}};
$("forget").onclick=()=>{if(confirm("Forget the paired phone? It will need a new code to connect again. Files stay on this laptop."))pairAct("/forget-phone");};
$("open").onclick=()=>act("/open-folder");
$("quit").onclick=async()=>{await act("/quit");
document.querySelector("main").innerHTML="<h1>Toho Transfer stopped</h1><p class='note'>Open the Toho Transfer app again when you need it.</p>";};
</script></body></html>`
}

// requestShowWindow: second launch -> running helper shows its window;
// falls back to the local page if the window cannot open.
func requestShowWindow(port int) {
	client := &http.Client{Timeout: 900 * time.Millisecond}
	resp, err := client.Get(localPageURL(port) + "show")
	if err == nil {
		defer resp.Body.Close()
		var body struct {
			OK bool `json:"ok"`
		}
		if json.NewDecoder(resp.Body).Decode(&body) == nil && body.OK {
			return
		}
	}
	platformOpenBrowser(localPageURL(port))
}
