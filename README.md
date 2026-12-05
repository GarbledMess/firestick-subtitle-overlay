# Fire TV Subtitle Overlay

A sideloaded Android app for the Amazon Fire TV Stick that draws external subtitles on top of
**Prime Video** (`com.amazon.firebat`), synced to Prime's playback position via its Android
MediaSession. You control it from your phone through a small web page the app serves on the
local network. Local-first: no cloud, no accounts.

## Status

**v0.1.0, first milestone.** No subtitles yet. The overlay shows Prime's live playback position
(e.g. `12:34.5 ▶`), and the phone page at `http://<stick-ip>:8765` shows the same status
plus a log of every playback-state change. This is for checking that:

- the overlay draws on top of DRM video,
- Prime reports pause, seek, skip-intro and next-episode promptly,
- the background service survives.

Next: SRT upload from the phone, offset controls, styling.

## Install

See **[docs/SETUP.md](docs/SETUP.md)** for the signing key, install with Downloader, and the
`adb` commands (run through Home Assistant) that grant the two permissions.

Latest APK: <https://github.com/GarbledMess/firestick-subtitle-overlay/releases/latest/download/subtitle-overlay.apk>

## How it works

| Piece | File |
|---|---|
| Foreground service that hosts everything | `OverlayService.kt` |
| Finds Prime's MediaSession, mirrors PlaybackState and metadata | `MediaWatcher.kt` |
| Empty notification listener (needed for MediaSession access) | `MediaListenerService.kt` |
| Overlay window (non-focusable, non-touchable) | `OverlayWindow.kt` |
| Phone web server and JSON API | `StatusServer.kt`, `assets/index.html` |
| Status screen on the TV | `MainActivity.kt` |
| Start on boot and after updates | `BootReceiver.kt` |

The live position is `position + (elapsedRealtime − lastPositionUpdateTime) × speed`, because
Prime only updates PlaybackState when the state changes.

## Versioning

Bump `versionCode` and `versionName` in `app/build.gradle.kts` on every PR. Merging to `main`
publishes GitHub Release `v<versionName>` with a signed APK.
