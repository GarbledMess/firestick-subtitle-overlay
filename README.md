# Fire TV Subtitle Overlay

A sideloaded Android app for the Amazon Fire TV Stick that draws external subtitles on top of
**Prime Video** (`com.amazon.firebat`), synced to Prime's playback position via its Android
MediaSession. You control it from your phone through a small web page the app serves on the
local network. Local-first: no cloud, no accounts.

## Features (v0.2.0)

- **Subtitles over Prime Video**, synced to Prime's playback position. Pause, seek and skip are followed via Prime's MediaSession.
- **All common formats:** SRT, WebVTT, ASS/SSA, MicroDVD and SubViewer `.sub`, YouTube SBV, SAMI `.smi`, TTML/DFXP, MPL2. Also `.zip`/`.gz` archives, including season packs, where the right episode is picked automatically.
- **Encoding detection:** UTF-8, UTF-16 (with or without BOM), and a Windows code-page fallback chosen from the subtitle language. You can override it per file.
- **Phone control page** at `http://<stick-ip>:8765`:
  - upload a file, paste a link, or search online
  - offset buttons (±0.5 s, ±5 s, exact value)
  - **tap a line when you hear it** to sync
  - speed correction for 25/24/23.976 fps mismatches
  - text size, position, outline or background box, colour, and a hearing-impaired filter
- **Remembers** the offset per file and the subtitle used for each Prime episode, and loads it again automatically.
- **Online search** (optional) via OpenSubtitles.com and SubDL, matched to what Prime is playing. The app can search automatically when a new episode starts and either wait for you to pick a result or load the best match.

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
| Overlay windows (non-focusable, non-touchable) | `OverlayWindow.kt`, `OutlineTextView.kt` |
| Phone web server and JSON API | `ApiServer.kt`, `assets/index.html` |
| Subtitle parsing, encoding, archives | `subtitle/` |
| Loaded track, offset, auto-load and auto-search | `SubtitleEngine.kt` |
| Stored subtitles and per-episode memory | `Library.kt` |
| OpenSubtitles and SubDL clients | `SubtitleSearch.kt` |
| Settings | `Settings.kt` |
| Status screen on the TV | `MainActivity.kt` |
| Start on boot and after updates | `BootReceiver.kt` |

The live position is `position + (elapsedRealtime − lastPositionUpdateTime) × speed`, because
Prime only updates PlaybackState when the state changes. The subtitle time is
`(live position − offset) × speed correction`, and the cue is found with a binary search.

## Versioning

Bump `versionCode` and `versionName` in `app/build.gradle.kts` on every PR. Merging to `main`
publishes GitHub Release `v<versionName>` with a signed APK.
