# Udemy TV WebView APK

Minimal Android TV & Amazon Fire Stick WebView app for Udemy Business (`https://roku.udemy.com/organization/home/` and `https://www.udemy.com/organization/global-login/`), built and unit-tested entirely inside Docker.

## Features

- **Android TV + Old Fire Stick support**: Targets `minSdk 21` (Fire OS 5+ / Android 5.0+) through Android 14 (`targetSdk 34`), with both `LAUNCHER` and `LEANBACK_LAUNCHER` entry points.
- **TV Remote (D-Pad) Virtual Cursor**:
  - `Up / Down / Left / Right`: Move cursor smoothly (auto-scrolls page or course sidebar when reaching top/bottom edges; cursor auto-hides after 6 seconds during video playback).
  - `OK / Center`: Click / tap element (triggers TV on-screen keyboard on text inputs).
  - `Back`: Exits fullscreen video, goes back in history, or double-press Back to exit.
  - `Menu` button (or click top-right **Menu** pill): Opens **Udemy TV Controls** to toggle fullscreen video, jump between Roku Home and Global Login, toggle Scripts Blocker, toggle viewport fit/zoom, toggle TV Safe Margin, check/install GitHub Release updates, or reload (always uses cursor navigation, desktop Chrome User-Agent, and hidden page footer).
  - Media remote keys (`Play/Pause`, `Play`, `Pause`, `Fast Forward`, `Rewind`): Control `<video>` playback directly.
- **Fast Loading & Cleanup**:
  - Network-level blocking (`RequestBlocker`) drops analytics, tracking pixels, session replay, ads, chat widgets, and cookie-consent scripts before download.
  - ES5 DOM cleanup (`PageCleanupScript`) removes/collapses `<footer>`, cookie modals, and promo bars on Udemy pages while leaving SSO login flows (`Okta`, `Microsoft`, `Google`, `Cloudflare`) and Widevine DRM playback intact.

## Build & Test (Docker Only)

No local JDK, Android SDK, or Gradle installation is required:

```bash
chmod +x build-in-docker.sh
./build-in-docker.sh
```

Output APK: `dist/udemy-tv.apk`

## CI/CD & Automated GitHub Releases

- **Continuous Integration** ([.github/workflows/ci.yml](.github/workflows/ci.yml)): Runs on every push/PR to `main` (and via `workflow_dispatch`) to execute `testDebugUnitTest`, `lintVitalRelease`, `assembleRelease`, `apksigner verify`, and `aapt2 dump badging`, uploading the APK and test results as workflow artifacts.
- **Manual Build & Release** ([.github/workflows/release.yml](.github/workflows/release.yml)): Triggered manually (`workflow_dispatch`) from the `main` branch (`Actions` → **Build and Release** → **Run workflow**):
  - Queries existing GitHub Releases via [.github/scripts/next_version.py](.github/scripts/next_version.py) to compute the next semantic version (`patch`, `minor`, `major`, or `custom`) and monotonic `versionCode` (`MAJOR * 10000 + MINOR * 100 + PATCH`). Starting from zero releases, `patch` defaults to `v1.0.0` (`versionCode` `10000`).
  - Runs all unit tests, lint, and release APK build with `-PappVersionName` / `-PappVersionCode`, verifies the APK signature and embedded version metadata, and publishes the GitHub Release with `udemy-tv-vX.Y.Z.apk`, `udemy-tv.apk`, `checksums.txt`, and auto-generated release notes.
  - Optional repository secrets for consistent production signing across releases: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` (falls back to debug signing when unset).

## Sideloading to Fire Stick / Android TV

1. Enable **Apps from Unknown Sources** / **Install unknown apps** (and **ADB Debugging** if installing over network) in TV settings.
2. Either:
   - Download `udemy-tv.apk` from [GitHub Releases](../../releases) or copy `dist/udemy-tv.apk` via USB / Downloader app / local HTTP file transfer onto the TV and install, **or**
   - From a machine with `adb`: `adb connect <TV_IP>:5555 && adb install -r dist/udemy-tv.apk`
