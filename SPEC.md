# Phone Transfer (working name) — V1 Spec

Status: V1 local build. NOT done until Asif/friend test on real Android phone +
real Windows laptop. No GitHub push, no install on anyone's device from here.

## Settled decisions (Asif, 2027-01-01)
- Friend is not good with laptops, dislikes hassle. Asif guides him ONCE for the
  laptop install. After that, everything is done from the phone; he never needs
  to touch the laptop for transfers.
- Android phone + Windows laptop.
- V1 = earlier/simpler version: laptop helper auto-starts in background after
  Windows login. No pre-login Windows service in V1 (not architected out: the
  helper is a plain exe; a service wrapper can host it later).
- Connections, ALL THREE, app auto-detects, friend chooses nothing:
  1. same Wi-Fi, 2. phone mobile hotspot, 3. USB cable via **USB tethering**
  (explicitly NOT USB file sharing/MTP — that gives the laptop control).
  Cable preferred when several are available. App shows plain "Laptop connected".
- Phone flow: album opens inside app → select some/all photos+videos → Send →
  files land in one dedicated folder on the laptop. Later: Get from Laptop →
  select → files return to phone gallery.
- CRITICAL: mobile app can be upgraded later; the laptop helper is a COMPLETE
  pack from day one (every permission/capability future updates may need) so it
  never needs reinstall/manual-update hassle.

## Architecture
- `helper/` — Go, stdlib only, single self-contained exe (cross-compiled
  `GOOS=windows GOARCH=amd64`). Why Go: one static exe, no runtime to install
  on the friend's laptop, TLS + HTTP + UDP in stdlib, easy cross-compile.
- `android/` — Java, Android framework only (no AndroidX/third-party deps),
  minSdk 29, targetSdk 34. Lean APK, fewer breakage points.
- `helper/installer/` — `Install.bat` (double-click) → `install.ps1`,
  `Uninstall.bat` → `uninstall.ps1`. One guided pass, no separate dependencies.

## Transport & discovery
- Helper HTTPS server on TCP **47821**, UDP discovery responder on **47822**.
- Phone broadcasts `PTDISCOVER1` (global + per-interface subnet broadcast, so
  Wi-Fi, hotspot AP interface, and USB-tethering interface all get probed).
  Helper replies JSON: `{helperId, name, port, tlsFingerprint, version, api}`.
- Ranking when several replies/paths exist: USB-tethering interface
  (rndis/usb) > hotspot (ap) > Wi-Fi (wlan). Heuristic by phone interface name
  + reply source subnet; documented as heuristic, real-hardware test decides.
- TLS: self-signed cert generated at first helper run, stored beside config.
  Phone pins SHA-256 fingerprint learned at pairing (TOFU at pairing moment,
  when Asif is guiding). Custom trust manager checks fingerprint only.
- Local-network only: helper binds all interfaces but auth + firewall rule
  (program-scoped, `remoteip=localsubnet`) keep it LAN-only. No cloud, no
  internet dependency.

## Pairing & auth
- First run generates an 8-char pairing code (shown big in installer window).
  Code is valid until first successful pairing, then disabled.
- `POST /v1/pair {code, deviceName}` → `{token, helperId, folderName}`.
  Token = 32 random bytes; helper stores only its SHA-256 hash + device name.
- Multiple paired phones supported from day one. A paired phone can list
  devices, revoke a device, and mint a fresh pairing code for a new phone
  (`POST /v1/pairing/enable`) — so a future phone change needs no laptop touch.
- All other endpoints: `Authorization: Bearer <token>`. 401 otherwise.

## API (versioned `/v1`, unknown JSON fields tolerated both ways)
Handshake: `GET /v1/info` (unauthenticated minimum: name, version, api,
capabilities list, helperId) and `GET /v1/capabilities` (authenticated, full).
Old helper + new app: app must feature-check capabilities, never assume.

| Endpoint | Purpose |
|---|---|
| `GET /v1/status` | folder path/name, free/total bytes, version, uptime, device count |
| `GET /v1/files?path=&q=&sort=name\|date\|size&order=&limit=&offset=` | list/search/sort/paginate dedicated folder |
| `GET /v1/files/info?path=` | one file's info incl. sha256 if known |
| `GET /v1/manifest?path=&hash=1` | recursive manifest for future auto-backup/sync diff |
| `POST /v1/uploads` `{name,path,size,sha256,modifiedUnix}` | init/resume upload → `{uploadId,chunkSize,receivedOffsets[],duplicate,existingPath}` |
| `PUT /v1/uploads/{id}/chunks/{offset}` (+`X-Chunk-Sha256`) | one chunk (2 MiB), idempotent |
| `GET /v1/uploads/{id}` | resume state |
| `POST /v1/uploads/{id}/complete` | verify full sha256, place file, set mtime |
| `DELETE /v1/uploads/{id}` | cancel, drop partial |
| `GET /v1/download?path=` | file bytes, HTTP Range supported (resumable) |
| `GET /v1/thumb?path=&w=320` | JPEG thumbnail for images (stdlib decode); 501 for video/other |
| `POST /v1/ops` / `POST /v1/ops/batch` | delete→trash, rename, move, mkdir |
| `GET /v1/trash`, `POST /v1/trash/restore`, `POST /v1/trash/empty` | recycle area, never instant-permanent delete |
| `GET /v1/devices`, `POST /v1/devices/revoke` | paired-phone management |
| `POST /v1/pairing/enable` | mint new pairing code from an already-paired phone |
| `GET /v1/config`, `PUT /v1/config` | phone-controllable config (e.g. trash retention) |
| `GET /v1/logs?tail=200` | diagnostics export from phone |
| `GET /v1/update/status` | self-update state: **disabled/unconfigured in V1** |

Upload rules (large-video safe):
- Chunked + resumable both directions; partial uploads persist on disk
  (`.phonetransfer/uploads/`) across helper/phone restarts and disconnects.
- Full-file SHA-256 verified at complete; per-chunk hash verified on receipt.
- Duplicate detection: same size+sha256 already in folder → no re-upload,
  reported as duplicate (hash index cached in `.phonetransfer/index.json`).
- Name conflict with different content → `name (1).ext`, `(2)`… Never silently
  overwrite. Filename + original modified date preserved.
- Helper accepts **all file types**, so a later app can send documents with
  zero helper change.
- Windows sleep prevented during active transfers
  (`SetThreadExecutionState`, Windows build only; no-op stub elsewhere).

Path safety: every path is cleaned and must stay inside the dedicated root;
`..`, absolute paths, and Windows reserved names are rejected/sanitized.
`.phonetransfer/` metadata dir is excluded from listings/manifest.

## One-time install (what Asif guides his friend through, once)
1. Copy the installer folder to the laptop, double-click `Install.bat`.
2. Approve the Windows admin prompt once (needed only for the firewall rule;
   hotspot/USB-tethering networks are often "Public" in Windows, so the rule is
   program-scoped + `remoteip=localsubnet` + profile any — paired phone gets
   through on local links, internet does not).
3. Installer: copies helper to `%LOCALAPPDATA%\PhoneTransfer\`, creates
   dedicated folder `%USERPROFILE%\PhoneTransfer\`, adds auto-start on login
   (HKCU Run key), adds firewall rules (TCP 47821 + UDP 47822), starts helper,
   shows the pairing code big on screen.
4. On the phone: open app, allow permissions (explained in plain words),
   tap Pair, type the code. Done — window can be closed, never needed again.
Uninstaller removes program, auto-start, and firewall rules; keeps the
dedicated folder and its files by default.

## Security model
- Paired-phone only (bearer token, hashed at rest), TLS with pinned cert,
  LAN-only firewall scope, one dedicated folder sandbox, delete = trash.
- Pairing code: one-time, disabled after first pair; new codes only from an
  already-paired phone (or re-running installer, which Asif would guide).
- Known V1 risks (documented, not hidden): TOFU fingerprint at pairing (an
  attacker already on the LAN during the guided pairing minute could race —
  mitigated by Asif guiding and code being one-time); token in app private
  storage (not Keystore-wrapped in V1); self-update path present but disabled
  until Asif picks a channel — no update URL is invented.

## Future-proofing checklist → implementation
- [x] Versioned API + capabilities handshake, unknown fields tolerated
- [x] Discovery across Wi-Fi / hotspot / USB-tethering interfaces
- [x] Pairing, token auth, multi-phone, revoke, phone-minted pairing codes
- [x] Chunked resumable up/down, hashes, dedupe, conflict rename, mtime keep
- [x] List/search/sort/pagination, file info, image thumbnails, free space
- [x] Batch ops, trash delete, rename, move, subfolders
- [x] All file types accepted
- [x] Manifest/diff endpoint for future auto-backup/sync
- [x] Config/status/diagnostics from phone
- [x] One installer: folder, auto-start, firewall, pairing display, uninstall
- [x] Silent self-update code path (checksum-verified, rollback-safe), disabled
- [x] TLS + pinning; sleep prevention during transfer; resume after reconnect

## Android app V1
- Dead simple: huge buttons, album grid (photos+videos), select some/all,
  Send to Laptop, Get from Laptop (thumbnails), progress + cancel, plain
  connected/not-connected words, one-time pairing code entry.
- Permissions explained upfront in plain language: media, notifications,
  foreground service during transfer.
- Delete-after-send (settled by Asif 2027-01-01, incl. fold refinement):
  keep-by-default. After a successful send, a tiny quiet strip "Sent ✓"
  appears FOLDED/collapsed by default with a small expand affordance. It does
  not seek attention, does not block, auto-dismisses; ignoring it keeps
  everything. Only a deliberate tap to expand reveals "Delete from phone"
  for the verified-sent items. Offered only for items verified received by
  the laptop (hash-confirmed / duplicate-confirmed), never failed/partial.
  Deletion via proper Android media-delete flow
  (`MediaStore.createDeleteRequest`, system confirmation); never silent.
- Working name only: "Phone Transfer". Asif picks final name later.

## Testing on Asif's Linux laptop (2027-01-01)
- Helper core is cross-platform (Go stdlib); a Linux amd64 build is provided
  so Asif can run real phone<->laptop tests (Wi-Fi / hotspot / USB tethering)
  on his own Linux laptop. He does NOT need Windows as main OS for this.
- Linux test: run `helper-linux-amd64 -root ~/PhoneTransfer` (pairing code
  prints in terminal); if ufw is on: `sudo ufw allow 47821/tcp`,
  `sudo ufw allow 47822/udp`. Install APK on phone, pair with code, test
  Send/Get on each connection type.
- Parts that still need a REAL Windows check later (VM or friend's laptop,
  guided): installer (Install.bat/install.ps1), HKCU auto-start on login,
  Windows Firewall rule incl. Public-profile hotspot/USB-tethering networks,
  sleep prevention during transfer, uninstaller. Everything else (protocol,
  pairing, transfer, resume, discovery logic) is testable on Linux.

## v1.2 additions (2027-01-01, Asif)
- App name: **Toho Transfer** (package id unchanged; folder still
  `~/PhoneTransfer` / `%USERPROFILE%\PhoneTransfer` — rename decision
  pending Asif, never auto-renamed).
- Pause/Resume + highlighted Cancel; instant UI settle on Cancel/Pause,
  in-flight requests aborted, cleanup async. Background transfer with
  queue + floating pill; selecting/managing while running.
- Full file independence from phone: browse/create/rename/delete folders,
  rename/move/delete-to-trash files, search, sort, choose send destination
  (remembered). No forced auto-sort; default one-tap path unchanged.
- Errors: plain what-happened + what-is-safe + concrete action buttons,
  never raw exceptions/IPs/ports; auto-rediscover + retry/resume with
  backoff on connection failure; technical detail behind "Details".
- Upload init gains backward-compatible `force` (duplicate "Send anyway"
  places another copy, conflict-renamed). Old helpers ignore the field.
- Pairing code discoverability: grouped `XXXX-XXXX`, installer final
  screen, Windows tray icon (click/menu: show code, open folder, exit),
  Start-menu + Desktop "Toho Transfer" shortcut (`-show-code`,
  single-instance safe), pairing-code.txt fallback, tray balloon when an
  unpaired phone discovers the laptop. Pairing is one time only; token
  persists across app updates/restarts and helper restarts.
- Disconnect ends pairing on BOTH sides (Asif rule, 2027-01-01): phone
  Disconnect calls authenticated `POST /v1/unpair`; laptop forgets that
  phone and reopens pairing with a fresh code. Laptop unreachable: phone
  disconnects locally anyway + plain note. Laptop page always shows
  "Pair a phone" / "Show new code" and "Forget paired phone" buttons
  (loopback + per-run token) — no "already paired, no code" dead end.
  Showing a new code invalidates the old unused code but does not
  disconnect a paired phone; only forget/unpair/revoke does.

## Streaming preview (added 2027-01-01, local only, not built)
- Tap a photo/video/audio in Get = watch/view/listen streaming from the
  laptop, nothing saved to the phone first. Picking/save/move/delete
  unchanged (long-press > Select / Select all, then taps toggle).
- Transport: existing `GET /v1/download?path=` with HTTP Range (206,
  seek, inline, explicit media types; capability `stream-preview`).
  Phone player talks to an in-app loopback proxy (127.0.0.1, ephemeral
  port, random token path, one file only) which forwards Range over
  pinned TLS + bearer token — token never reaches the player/other apps.
- If our player cannot decode it (codec, e.g. some MKV): plain sheet
  offers "Open with another app" (ACTION_VIEW chooser, loopback URL +
  MIME; MX Player/VLC stream directly) or Save to phone. A foreground
  service keeps that proxy alive with a tap-to-stop notification.
- External player is NOT in every file menu (Asif correction): default
  internal-first, external only on playback failure (or for files our
  app cannot open at all, e.g. documents). Setting "Always open videos
  in another app", default OFF, persisted; ON = videos always external.
- Position remembered per file on the phone; leaving pauses.

## Laptop app page + v1.3 preview (2027-01-01, Asif)
- Helper is an app, not a script: double-click/run the single executable
  (`TohoTransfer-Laptop` Linux, `TohoTransfer-Laptop.exe` Windows) → starts
  background helper AND opens a local page in the default browser: logo,
  "Laptop ready" + laptop name, big grouped pairing code `XXXX-XXXX` with
  Copy (when pairing is open; "Already paired" after), folder path +
  Open folder, Stop button. No .sh, no terminal in normal flow
  (run-linux.sh kept only as fallback).
- Page security: fixed loopback-only port **47823** bound to 127.0.0.1 —
  never reachable from LAN/phone, no firewall rule needed. Host-header
  (DNS-rebinding) guard; Open folder/Stop need a per-run token embedded
  in the page. Phone API unchanged: HTTPS 47821 + UDP 47822, token auth,
  pairing once. (47821 itself is HTTPS with a pinned self-signed cert, so
  a browser page there would show a certificate warning — hence the
  separate fixed loopback port.)
- `-quiet` = run silently without opening the page (Windows autostart
  after login; tray/shortcut/second launch reopens the page). Second
  launch / `-show-code` while running just opens the page, never a
  second helper; if none is running it starts one and opens the page.
- Android v1.3 (versionCode 4) preview APK: all local work since v1.2 —
  repetition removed, pairing persistence, colour rule, Asif's logo,
  animated splash, small top-left logo, calm animations, streaming +
  "Always open videos in another app" setting (default off).
