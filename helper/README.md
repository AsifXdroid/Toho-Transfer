# Toho Transfer — Laptop Helper

## Normal use (no .sh, no terminal)
Double-click / run the single executable:
- Linux: `dist/TohoTransfer-Laptop` (if double-click does nothing, once:
  `chmod +x TohoTransfer-Laptop`)
- Windows: `dist/TohoTransfer-Laptop.exe` (or the installer)

It starts the helper and opens the full Toho Transfer app window
(native window, not a browser): sidebar Home/Settings, laptop name,
ready/paired status, big pairing code when unpaired, folder, and only
the cards that need attention (firewall, update). Closing the window
keeps it running quietly; opening the app again shows the window
(never a second helper). `-quiet` starts hidden (autostart after
login). The loopback page `127.0.0.1:47823` remains only as a fallback
if no window can open. Phone API: HTTPS 47821 + UDP 47822, token auth.

## Windows restrictions — plain status
- Background/autostart: installer adds HKCU Run `-quiet`; helper runs
  after login with tray icon, no window. Settings shows whether
  autostart is on. Closing the window hides it; Stop is in Settings.
- Firewall: phone needs inbound TCP 47821 + UDP 47822 (local subnet,
  program-scoped). Home shows a Firewall card only when blocked or
  unchecked, with one "Allow in firewall" button (one Windows
  permission prompt). Linux: button copies the ufw command to run.
- SmartScreen: the exe is unsigned, so first run may show "Windows
  protected your PC" — More info -> Run anyway. Signing needs a paid
  code-signing certificate; not done yet.
- Antivirus: unsigned + self-update + firewall rule can look
  suspicious to some AV. If quarantined, allow/restore Toho Transfer
  in the AV app, then reopen it. SHA256SUMS on the release verifies
  the download.
- Sleep/power: helper asks Windows to stay awake only during active
  transfers; laptop sleep still pauses transfers until it wakes.
- Tray: click opens the app window; right-click Open / folder /
  update / Exit.
- Single instance: second launch shows the running window.
- Update: one Update button downloads, verifies SHA256SUMS, swaps the
  running exe (rename + .bak rollback), restarts; pairing untouched.

## Binaries (`dist/`)
- `TohoTransfer-Laptop` — Linux amd64 app executable (Asif's test today)
- `TohoTransfer-Laptop.exe` — Windows amd64 app executable (friend later)
- `helper-linux-amd64` / `helper-linux` / `PhoneTransferHelper.exe` — copies of the same builds (installer/e2e compat)

## Test on Linux (Asif's laptop, real phone)

```sh
cd helper
./run-linux.sh                 # root folder defaults to ~/PhoneTransfer
# or explicitly:
./dist/helper-linux-amd64 -root ~/PhoneTransfer
```

- First run prints a big **PAIRING CODE** in the terminal and writes it to
  `~/PhoneTransfer/.phonetransfer/pairing-code.txt`. Type it in the phone app.
  The code is disabled after the first successful pairing and the file is deleted.
- Check the current code/state any time (helper not running needed):
  `./dist/helper-linux-amd64 -root ~/PhoneTransfer -show-pairing-code`
- Firewall: if `ufw` is enabled on the laptop, allow the two ports:
  `sudo ufw allow 47821/tcp` and `sudo ufw allow 47822/udp`.
  (Check with `sudo ufw status`; if inactive, nothing to do.)
- Stop with Ctrl-C. Re-running reuses config/cert/devices in
  `~/PhoneTransfer/.phonetransfer/` — already-paired phones keep working.

Phone test steps (each should show plain "Laptop connected" in the app):
1. **Same Wi-Fi:** phone + laptop on same Wi-Fi → open app → pair (first time)
   → select photos → Send → files appear in `~/PhoneTransfer`.
2. **Phone hotspot:** turn on phone hotspot, connect laptop to it → open app →
   should find the laptop with no choices → Send + Get from Laptop.
3. **USB tethering:** cable phone↔laptop, enable *USB tethering* on the phone
   (not file transfer/MTP) → open app → should prefer the cable path → Send a
   large video, unplug mid-transfer, reconnect → upload should resume, not restart.

## Run (any OS)

```
PhoneTransferHelper.exe -root "%USERPROFILE%\PhoneTransfer"
helper-linux-amd64      -root ~/PhoneTransfer
```

Flags:
- `-root` dedicated transfer folder (default `~/PhoneTransfer`)
- `-data` config/cert/state dir (default `<root>/.phonetransfer` — chosen so
  config, cert, logs, uploads, trash, and index live together inside the
  dedicated folder and survive program reinstall/uninstall)
- `-addr` bind address (default all interfaces), `-port` HTTPS port (47821),
  `-udp-port` discovery port (47822) — overrides mainly for tests
- `-show-pairing-code` print current pairing code / disabled state, exit
- `-version`

## Data layout

```
<root>/                              dedicated folder (phone-visible files)
  .phonetransfer/                    metadata, never listed in API/manifest
    config.json                      root, port, devices (token SHA-256 only),
                                     pairing state, trashRetentionDays (30),
                                     updateUrl ("" = self-update disabled),
                                     helperId, name
    cert.pem / key.pem               self-signed TLS cert (generated first run,
                                     persisted; phone pins its SHA-256 fingerprint)
    pairing-code.txt                 only while pairing is enabled
    helper.log (+ .1)                rotating-ish log, ~1 MiB rotation
    index.json                       cached size+sha256 index (dedupe/manifest)
    uploads/<id>/meta.json + chunks/ resumable partial uploads
    trash/<id>/meta.json + payload   deleted files (restore/empty via API)
```
If `-data` is set elsewhere, `config.json`/cert/log/pairing-code go there;
`uploads/`, `trash/`, `index.json` always stay in `<root>/.phonetransfer/`.

## API notes / choices where SPEC was ambiguous
- Token: 32 random bytes, hex-encoded for transport; only SHA-256 hash stored.
- Pairing code: 8 chars, unambiguous alphabet (no I/L/O/0/1), one-time;
  a paired phone mints new codes via `POST /v1/pairing/enable`.
- Upload ID is deterministic (hash of path+name+size+sha256+mtime), so
  re-init of the same file resumes the same partial upload.
- Ops accept field aliases (`dest`/`destination`/`to`/`newPath`,
  `newName`/`name`); batch accepts `{"ops":[...]}` or a bare array.
  List responses include both `files` and `entries` keys. Unknown JSON
  fields are tolerated everywhere.
- `PUT /v1/config` allows `trashRetentionDays` and `name` only;
  `updateUrl` is deliberately **not** phone-settable in V1 (safer default).
- Reserved Windows names (`CON`, `PRN`, …) are sanitized with a `_` prefix
  on create/upload; `..`, absolute paths, `.phonetransfer`, and symlink
  escapes are rejected. Name conflicts rename to `name (1).ext`, never overwrite.
- Thumbnails: jpeg/png/gif decode → scaled JPEG; anything else → 501.
- Sleep prevention: refcounted during chunk upload/download/complete;
  Windows uses `SetThreadExecutionState`, Linux/other is a no-op stub.
  (Per-thread API + Go threads: worst case PC stays awake until helper exit —
  see `sleep_windows.go` comment.)
- Self-update: checksum-verify + backup/rollback rename code present and
  unit-tested, but unreachable while `updateUrl` is empty;
  `GET /v1/update/status` reports `enabled:false, configured:false`.

## Windows installer (`installer/`)
`Install.bat` → `install.ps1`: copies exe to `%LOCALAPPDATA%\PhoneTransfer\`,
creates `%USERPROFILE%\PhoneTransfer\`, HKCU Run autostart, firewall rules
(program-scoped, `remoteip=localsubnet`, profile any, TCP 47821 + UDP 47822)
with **one** elevation prompt (only that step elevates), starts helper hidden,
shows pairing code big. Idempotent/re-run safe. `Uninstall.bat` removes
program + autostart + firewall rules, **keeps** the transfer folder and files.
For distribution, place `PhoneTransferHelper.exe` beside `Install.bat`
(the script also finds `..\dist\PhoneTransferHelper.exe` in the dev layout).

## What was tested (this Linux box)
`go test ./...` — 11 tests, all pass (see final report for exact output):
auth required (401), pairing flow + code disabled after use + hash-only
storage + phone-minted code + revoke, chunked upload resume (partial →
re-init `receivedOffsets` → complete, hash + mtime verified), duplicate
detection, name-conflict rename, download Range (206), path-traversal
rejection + reserved-name sanitize, ops delete→trash→restore + batch
mkdir/rename/move + trash empty, files list/search/sort/pagination,
manifest with hashes, JPEG thumbnail + 501 for non-image, status/config/
logs/update-status, discovery request/reply encode-decode, update checksum
+ rollback helpers, real TLS smoke + cert persistence.
Windows target also `go vet`-clean under `GOOS=windows`.

## NOT verified — still needs real Windows
These cannot be tested on this Linux box and are **not** claimed working:
1. `installer/install.ps1` / `uninstall.ps1` end-to-end (copy, elevation
   prompt flow, pairing-code display, re-run idempotence on Windows).
2. HKCU Run autostart actually starting the helper after Windows login.
3. Firewall rules incl. **Public-profile** hotspot / USB-tethering networks
   (`profile=any` + `remoteip=localsubnet` behaviour on real Windows).
4. Sleep prevention (`SetThreadExecutionState`) during a real transfer.
5. Tray icon — there is none in V1 (helper is a hidden background process);
   nothing to verify unless one is added later.
6. Hotspot/USB-tethering interface classification + cable-preference ranking
   (phone-side heuristic; needs real phone + laptop, Linux test covers the
   helper side of all three link types).
7. Windows disk-space call (`GetDiskFreeSpaceExW`) — compiles/vets, unrun.

Core helper logic has no Windows-only assumptions: platform code is isolated
in `disk_*.go` / `sleep_*.go` build-tagged files; everything else is portable
Go stdlib and is what the Linux tests exercise.
