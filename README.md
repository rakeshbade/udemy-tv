# Udemy TV WebView APK

Minimal Android TV & Amazon Fire Stick WebView app for Udemy Business (`https://roku.udemy.com/organization/home/` and `https://www.udemy.com/organization/global-login/`), built and unit-tested entirely inside Docker.

## Features

- **Android TV + Old Fire Stick support**: Targets `minSdk 21` (Fire OS 5+ / Android 5.0+) through Android 14 (`targetSdk 34`), with both `LAUNCHER` and `LEANBACK_LAUNCHER` entry points.
- **TV Remote (D-Pad) Virtual Cursor**:
  - `Up / Down / Left / Right`: Move cursor smoothly (auto-scrolls page or course sidebar when reaching top/bottom edges; cursor auto-hides after 6 seconds during video playback).
  - `OK / Center`: Click / tap element (triggers TV on-screen keyboard on text inputs).
  - `Back`: Exits fullscreen video, goes back in history, or double-press Back to exit.
  - `Menu` button (or click top-right **Menu** pill): Opens **Udemy TV Controls** to switch between Cursor Mode and Native D-Pad Mode, jump between Roku Home and Global Login, toggle footer/script blocking, toggle viewport fit/zoom, or reload.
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

## Sideloading to Fire Stick / Android TV

1. Enable **Apps from Unknown Sources** / **Install unknown apps** (and **ADB Debugging** if installing over network) in TV settings.
2. Either:
   - Copy `dist/udemy-tv.apk` via USB / Downloader app / local HTTP file transfer onto the TV and install, **or**
   - From a machine with `adb`: `adb connect <TV_IP>:5555 && adb install -r dist/udemy-tv.apk`
