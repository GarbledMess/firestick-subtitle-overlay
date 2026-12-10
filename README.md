# Fire TV Subtitle Overlay

A sideloaded Android app for the Amazon Fire TV Stick that draws external subtitles on top of
**any video app that publishes an Android MediaSession** (Prime Video confirmed; others need
checking), synced to that app's playback position. You control it from your phone through a small web page the app serves on the
local network. Local-first: no cloud, no accounts.

## Features (v0.8.0)

- **Subtitles over any video app** with a MediaSession, synced to its playback position. It follows whichever app is playing (music apps are ignored by default) and stays with it through pauses, or only the app you pick on the phone page.
- **All common formats, and many uncommon ones:** SRT, WebVTT, ASS/SSA, MicroDVD, SubViewer and MPSub `.sub`, YouTube SBV, SAMI `.smi`, TTML/DFXP/IMSC, MPL2, Scenarist SCC (CEA-608 closed captions: pop-on, roll-up, paint-on, colours, positions), EBU STL (binary broadcast subtitles), Spruce STL, YouTube timed text (srv1/srv2/srv3, json3), LRC lyrics (including word timing), RealText, QuickTime text and TMPlayer, plus picture subtitles: Blu-ray PGS `.sup` and DVD VobSub (`.idx` + `.sub`, uploaded together in a zip). Also `.zip`/`.gz` archives, including season packs, where the right episode is picked automatically.
- **Shows subtitles the way the file styles them:** colours per speaker, positions anywhere on screen, two people talking at once shown as separate lines, fonts, sizes, outlines, shadows, boxes and backgrounds, bold/italic/underline/strike, fades, moves, rotation, clipping, karaoke and `\t` animations (ASS/SSA), WebVTT `STYLE`/`REGION`/voices/classes/ruby/timed words, TTML/IMSC styles and regions (including image subtitles), SAMI CSS classes, MicroDVD colour codes. A phone-page switch turns it back to plain text, and another gives each named speaker its own colour when the file doesn't.
- **Encoding detection:** UTF-8, UTF-16 (with or without BOM), and a Windows code-page fallback chosen from the subtitle language. You can override it per file.
- **Phone control page** at `http://<stick-ip>:8765`:
  - upload a file, paste a link, or search online
  - offset buttons (earlier or later by 0.1, 1 or 5 s, or an exact value)
  - **tap a line when you hear it** to sync; tap another one 5+ minutes later and it works out the speed correction too
  - speed correction for 25/24/23.976 fps mismatches
  - text size, position, outline or background box, colour, and a hearing-impaired filter
- **Remembers** the offset per file and the subtitle used for each episode in each app, and loads it again automatically.
- **Online search** (optional) via OpenSubtitles.com and SubDL, matched to what's playing. The app can search automatically when a new episode starts and either wait for you to pick a result or load the best match. Picking prefers releases from the same streaming service (AMZN for Prime Video, NF for Netflix...), trusted uploaders and good ratings; machine-translated files are used only when nothing else exists; and among equally good matches it downloads a few and keeps the one that actually uses colours, positions and speaker styles.

## Install

1. Install the APK below with the **Downloader** app on the Fire TV.
2. Grant its two permissions once with a single ADB command from a computer, an Android phone
   ADB app, or Home Assistant. Fire OS doesn't let apps grant these themselves. The app's screen
   shows the exact command, and [docs/SETUP.md](docs/SETUP.md#4-grant-the-two-permissions-one-time)
   walks through each option.
3. Open the address it shows on your phone.

Details, the signing key setup and manual fallbacks are in **[docs/SETUP.md](docs/SETUP.md)**.

Latest APK: <https://github.com/GarbledMess/firestick-subtitle-overlay/releases/latest/download/subtitle-overlay.apk>


## Security and privacy

- The phone page has **no password**. Anyone on the same network can use it, so only run the
  app on a network you trust (home Wi-Fi, not a hotel or shared network). Web pages on other
  sites can't control it: it refuses cross-site requests and requests that don't come by IP
  address or a local name.
- OpenSubtitles and SubDL keys and your OpenSubtitles password stay on the Stick, in the app's
  private storage. The phone page never sends them back, and they're only sent to those
  services over HTTPS.
- To show Prime Video's title, the app looks up the video's id on primevideo.com / amazon.com.
- Updates only come from this repository's GitHub Releases, and Android only installs an update
  signed with the same key as the installed app.
## How it works

| Piece | File |
|---|---|
| Foreground service that hosts everything | `OverlayService.kt` |
| Watches all MediaSessions, follows the playing one, mirrors PlaybackState and metadata | `MediaWatcher.kt` |
| Empty notification listener (needed for MediaSession access) | `MediaListenerService.kt` |
| Overlay windows (non-focusable, non-touchable) | `OverlayWindow.kt`, `OutlineTextView.kt` |
| Phone web server and JSON API | `ApiServer.kt`, `assets/index.html` |
| Subtitle parsing, encoding, archives | `subtitle/` |
| Loaded track, offset, auto-load and auto-search | `SubtitleEngine.kt` |
| Stored subtitles and per-episode memory | `Library.kt` |
| OpenSubtitles and SubDL clients | `SubtitleSearch.kt` |
| Settings | `Settings.kt` |
| Status screen on the TV | `MainActivity.kt` |
| Permission checks and the setup command | `SelfGrant.kt` |
| Start on boot and after updates | `BootReceiver.kt` |

The live position is `position + (elapsedRealtime − lastPositionUpdateTime) × speed`, because
apps only update PlaybackState when the state changes. The subtitle time is
`(live position − offset) × speed correction`, and the cue is found with a binary search.

## Versioning

Bump `versionCode` and `versionName` in `app/build.gradle.kts` on every PR. Merging to `main`
publishes GitHub Release `v<versionName>` with a signed APK.
