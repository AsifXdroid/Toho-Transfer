# Phone Transfer — Android app (V1, working name)

Phone side of the phone-to-laptop transfer app. Contract: `../SPEC.md`
(HTTPS 47821, UDP discovery 47822, pairing code, chunked resumable API,
cable > hotspot > Wi-Fi ranking). Package `com.asif.phonetransfer`
(working), label "Phone Transfer", minSdk 29, target/compileSdk 34,
Java, **Android framework only — no AndroidX, no third-party deps**.

**Status: APK built and signature-verified locally. NOT tested on a real
phone or against a real helper. Nothing pushed, nothing installed.**
Not done until Asif/friend test on real Android phone + real laptop.

## What the app does

- Home: plain status ("Laptop connected ✓" / "Laptop not found" + link type
  and free space), huge **Send to Laptop** / **Get from Laptop** buttons.
- First time: 8-char pairing code entry. Discovery (UDP broadcast
  `PTDISCOVER1` to 255.255.255.255 + every interface subnet broadcast,
  ~2 s collect) finds the helper; replies ranked USB-tethering
  (rndis/usb interface) > hotspot (ap) > Wi-Fi (wlan) by matching the
  reply source subnet to phone interfaces (192.168.42.x / 192.168.43.x
  as tiebreak heuristic). TLS certificate SHA-256 fingerprint is learned
  at pairing (TOFU, guided setup) and pinned on every later connection;
  a changed fingerprint blocks transfers with a plain explanation.
  Token/helperId/fingerprint stored in private SharedPreferences.
- Send: album grid from MediaStore (images + videos, newest first,
  thumbnails via `loadThumbnail`), tap to select, Select All, big Send.
  Per file: SHA-256 → `POST /v1/uploads` (duplicate = already on laptop,
  skipped) → 2 MiB chunks `PUT .../chunks/{offset}` with
  `X-Chunk-Sha256`, skipping `receivedOffsets` (resume), 3 retries per
  chunk → `POST .../complete` (helper verifies full hash). Name conflict
  result shown in plain words ("Saved on laptop as …").
- **After a successful send:** a tiny **folded** strip at the bottom —
  just "Sent ✓ ⌄". Quiet, non-blocking, auto-dismisses in ~7 s.
  Ignoring it keeps everything on the phone (keep-by-default; nothing
  ever auto-deletes). Only a deliberate tap expands it to reveal
  "Delete from phone", offered **only for items the laptop confirmed**
  (complete/hash-verified or duplicate-confirmed — never failed/partial).
  Deleting uses `MediaStore.createDeleteRequest` (API 30+, system
  confirmation dialog; API 29 falls back to delete +
  `RecoverableSecurityException` flow). Never silent.
- Get: `GET /v1/files` list (tolerant parsing of envelope/field names),
  image thumbnails via `GET /v1/thumb`, placeholder for video/other,
  select, Download → Range-resume into a cache temp file → saved to
  gallery via MediaStore (`Pictures/PhoneTransfer`,
  `Movies/PhoneTransfer`, other types `Download/PhoneTransfer`,
  `IS_PENDING` while writing). Folders on the laptop are counted and
  noted but not browsable in V1.
- Transfers run in a foreground service (`dataSync` type) with a
  progress notification + Cancel action; progress bar + count + Cancel
  in-app too. Cancel leaves partials resumable on both sides.

## Permissions (explained in-app in plain words before asking)

| Permission | Why |
|---|---|
| `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO` (API 33+) / `READ_EXTERNAL_STORAGE` (≤32) | Show the album so the user can pick what to send. Nothing sent without tapping Send. |
| `POST_NOTIFICATIONS` (33+) | Transfer progress while outside the app. |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` | Keep a big transfer alive in the background. |
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | Talk to the laptop helper on the local network only. No cloud, no account. |

Denial is handled with plain words + a Settings shortcut; the app never
crashes or loops asking.

## Build

### Normal machine / GitHub Actions (preferred)
Needs JDK 17 + Android SDK (`platforms;android-34`, `build-tools;34.0.0`):

```sh
cd android
./gradlew assembleDebug --no-daemon
# APK: app/build/outputs/apk/debug/app-debug.apk
```

`org.gradle.daemon=false` is set in `gradle.properties` on purpose
(Gradle's daemon uses a random localhost port, which means repeated
approval prompts in Asif's sandbox). AGP 8.5.2, Gradle wrapper 8.7.
Note: `gradlew` here is a minimal launcher script (the stock script
could not be generated in the sandbox — see below); the wrapper jar is
the genuine Gradle 8.7 one. Running `gradle wrapper` once on a normal
machine replaces the script with the stock one.

GitHub Actions: `.github/workflows/build-apk.yml` is ready but **not
pushed**. GitHub only runs workflows from the repo root, so when the
repo is created, copy it to `<repo-root>/.github/workflows/` (paths in
the file already assume repo root contains `android/`).

### Sandbox fallback (how the included APK was actually built)
Gradle's single-use daemon died twice in this sandbox (and its random
localhost port triggers approval prompts), so the APK was built with
`scripts/build-apk-manual.sh`: `aapt2` compile/link → `javac` against
`android.jar` → `d8` → `zipalign` → `apksigner` (debug key). No daemon,
no localhost service, no network. Same sources, same manifest/resources
(a temp manifest copy gets the `package` attribute aapt2 needs; AGP
injects it from `namespace`).

Result: `PhoneTransfer-debug.apk`, 49,747 bytes,
SHA-256 `1e87a390e4b5684a93ba7d4a088841bfa3d5243aa76fd05d361266ea2698a206`,
`apksigner verify` OK (v3 scheme), badging: package
`com.asif.phonetransfer`, versionCode 1, minSdk 29, targetSdk 34,
label "Phone Transfer", launchable `MainActivity`, exactly the
permissions in the table above. Copy also at
`app/build/outputs/apk/debug/app-debug.apk`.

## Verified vs NOT verified

Verified here:
- All Java compiles against android-34 `android.jar` (javac, UTF-8,
  source/target 11 bytecode for d8; one deprecation note in
  TransferService, harmless).
- Resources + manifest link with aapt2; APK packages, aligns, signs,
  verifies; badging/permissions as above.

NOT verified (needs real hardware / the real helper):
- **Gradle build itself** (`./gradlew assembleDebug`) — daemon blocked
  in sandbox; first run on a normal machine/CI is the check.
- Installing/launching on a real phone; album grid, thumbnails,
  permission dialogs, delete-request flow on a real device.
- Discovery + ranking on real Wi-Fi vs phone hotspot vs USB tethering
  (interface-name heuristic; OEMs name tethering interfaces differently).
- Pairing, upload/download, resume, duplicate/conflict handling against
  the real helper (built in parallel; list/status JSON parsing is
  deliberately tolerant, but field names must be confirmed end-to-end).
- Gallery save visibility, foreground-service behaviour on OEM Android
  skins, large-video transfer, notification permission denial path.

## Deviations from the task brief

1. SDK/Gradle downloaded to `~/.cache/pt-sdk`, not `/tmp` — `/tmp` had
   only 180 MB free. `sdkmanager` could not fetch its manifest through
   the proxy, so platform/build-tools zips were fetched directly with
   curl and unpacked into SDK layout.
2. APK built via the manual aapt2/javac/d8 route, not Gradle (daemon
   died twice; per instructions, no retry loop — switched route).
   Gradle project + workflow delivered for normal machines/CI.
3. `gradlew` is a minimal launcher (genuine wrapper jar + properties);
   stock script generation needs a working Gradle run.
4. Get screen does not browse subfolders in V1 (counted + noted on
   screen); dedicated folder is flat in the settled flow.
5. Post-send delete strip: expanding it restarts the ~7 s auto-dismiss
   timer so the delete/keep choice is not rushed.
6. Upload hashes the file in a separate first pass (helper needs the
   hash at init for duplicate detection), so very large videos are read
   twice from storage. Correctness first in V1.
