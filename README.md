# Toho Transfer

Send photos and videos from an Android phone to a laptop, and get files
back — all from the phone. The laptop helper runs quietly in the
background; after a one-time pairing code, the phone connects by itself.

Works over the same Wi-Fi, a phone hotspot, or a USB cable with USB
tethering. Files land in a dedicated folder on the laptop
(`PhoneTransfer` in the home folder). Movies on the laptop can also be
watched directly from the phone without downloading them first.

## Install

Download the latest release from
[GitHub Releases](https://github.com/AsifXdroid/Toho-Transfer/releases):

- **Phone:** `TohoTransfer-<version>.apk` — install it. Updating?
  Install over the old app, do not uninstall, so pairing stays.
- **Windows laptop:** `TohoTransfer-Laptop.exe` — double-click it.
  It starts in the background and opens a local page in the browser
  showing the pairing code. Allow it on the Private network if
  Windows Firewall asks.
- **Linux laptop:** `TohoTransfer-Laptop-x86_64.AppImage` (make it
  executable, then double-click) or the plain `TohoTransfer-Laptop`
  binary.

Then open the app, type the pairing code shown on the laptop — only
once. After that the phone finds the laptop by itself.

## Updates

- Phone app: Settings → **Auto-update** / **Check for updates**
  (checks GitHub Releases, downloads the APK, opens the installer —
  you confirm every install).
- Laptop helper: **Check for updates** on its local page.

## Build from source

- Android app: `android/` — framework-only Java, no third-party
  dependencies. `./gradlew assembleDebug --no-daemon`, or the manual
  daemon-free script `android/scripts/build-apk-manual.sh`
  (needs JDK 17 + Android SDK 34).
- Laptop helper: `helper/` — Go, standard library only.
  `go build .` for Linux,
  `GOOS=windows go build -o TohoTransfer-Laptop.exe .` for Windows.

Releases are built by GitHub Actions (`.github/workflows/release.yml`)
on a version tag (`v*`) or manual run: APK + Windows helper + Linux
helper/AppImage attached to the GitHub Release. The release APK is
signed with the same certificate as the installed app (keystore kept
in Actions secrets, never in git) so updates install over the top.

## Notes

- Pairing is one-time. Only **Disconnect** ends it — then the laptop
  shows a fresh code.
- Deleting from the phone after sending is optional and never
  automatic.
- The helper only serves its dedicated folder, only to the paired
  phone, over pinned TLS on the local network.
