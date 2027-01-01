# Android app V1 — progress checkpoints

- [x] Read SPEC.md (binding: HTTPS 47821, UDP discovery 47822, pairing, chunked API, cable>hotspot>wifi)
- [x] Env check: Java 17, no SDK/Gradle. /tmp only 180MB free → SDK+Gradle in ~/.cache/pt-sdk (deviation, in README)
- [x] SDK setup: sdkmanager manifest fetch failed via proxy → direct curl zips (platform-34, build-tools 34.0.0, Gradle 8.7) unpacked to SDK layout
- [x] Project skeleton (Gradle/AGP 8.5.2, manifest, resources, adaptive icon)
- [x] Core: Prefs, Discovery (broadcast all interfaces, rank cable>hotspot>wifi), HelperClient (fingerprint-pinned TLS, full /v1 client)
- [x] UI: MainActivity (home/pairing/plain-words permissions), SendActivity (album grid), GetActivity (laptop list + thumbs)
- [x] TransferService (foreground dataSync, progress notification + cancel) + TransferEngine (chunked resumable up/down, duplicate/conflict plain words, gallery save IS_PENDING)
- [x] Post-send folded strip (Asif update): tiny "Sent ✓ ⌄", folded by default, ~7s auto-dismiss, ignore = keep; expand reveals Delete from phone for laptop-confirmed items only; MediaStore.createDeleteRequest system confirmation, never silent
- [x] Build: Gradle daemon died twice (random localhost port → approval prompt; --no-daemon set everywhere, no retry loop) → switched to manual aapt2/javac/d8/zipalign/apksigner route, scripts/build-apk-manual.sh
- [x] APK built + verified: PhoneTransfer-debug.apk 49,747 bytes, sha256 1e87a390…, apksigner verify OK, badging min29/target34
- [x] README.md + .github/workflows/build-apk.yml (ready, NOT pushed; copy to repo root .github when repo created)
- [ ] NOT done: real phone install/test, real helper end-to-end, hotspot/USB-tethering discovery ranking on hardware, Gradle build on normal machine/CI
