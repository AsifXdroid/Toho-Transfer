# Helper build progress
- [x] SPEC.md read; design chosen (stdlib Go, data dir default `<root>/.phonetransfer`)
- [x] Core server + full API (HTTPS 47821, UDP discovery 47822, pairing/auth,
      uploads/downloads/thumbs/ops/trash/devices/config/logs/update-status)
- [x] Installer scripts (Install/Uninstall .bat + .ps1, idempotent, one elevation)
- [x] Tests: 11/11 pass (`go test ./...`), vet clean linux + windows targets
- [x] Cross-compile: dist/PhoneTransferHelper.exe, dist/helper-linux-amd64,
      dist/helper-linux (static, CGO_ENABLED=0)
- [x] Linux testing: run-linux.sh + README "Test on Linux" section;
      live smoke of Linux binary (pair/upload/complete/status over HTTPS)
- [x] README incl. exact real-Windows verification list
- Note: /tmp filled during first cross-compile (512M tmpfs); Go cache moved
  to ~/.cache-pt — rebuilds should set GOCACHE/GOPATH/TMPDIR there or similar.
- Note: live UDP discovery send was blocked by this sandbox's network policy
  (listener started fine; request/reply encode-decode is unit-tested).
