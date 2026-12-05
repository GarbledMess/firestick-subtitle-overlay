# Setup: signing key, install, permissions

Everything here can be done from a phone. Commands marked **HA** go in Home Assistant →
Developer Tools → Actions → `androidtv.adb_command`, entity `media_player.bedroom_fire_tv`.
Put **only the command** in the Command box (one command per run), and read the result in the
action response.

> Package name: `uk.garbledmess.subtitleoverlay`. If you change it, change `namespace` and
> `applicationId` in `app/build.gradle.kts`, move the Kotlin package folder, and use the new
> name in every command below.

---

## 0. Check the Fire OS version (HA)

```
getprop ro.build.version.sdk; getprop ro.build.version.release
```

| SDK | Android | Fire OS |
|-----|---------|---------|
| 25  | 7.1     | Fire OS 6 |
| 28  | 9       | Fire OS 7 |
| 30  | 11      | Fire OS 8 |

The app has `minSdk = 26`, so Fire OS 7 and 8 work; Fire OS 6 (API 25) does not. Tell Claude the result so
`minSdk` can be raised and the permission commands checked against that version.

---

## 1. Create the release signing key (one-off)

Android only installs an **update** over an existing app if both are signed with the same key.
So the key is created once, stored as GitHub repository secrets, and reused by every release.
**Keep a backup of `release.p12` and its password.** If you lose it, the next version can only
be installed after uninstalling the old one (and re-granting the permissions).

You need a Linux shell with `openssl` and `base64`. From a phone, the easiest is a
**GitHub Codespace** on this repo (github.com → repo → Code → Codespaces → Create). The Home
Assistant "Terminal & SSH" add-on probably works too, but I haven't checked that it ships
`openssl`.

```sh
PASS='choose-a-long-password'
openssl req -x509 -newkey rsa:4096 -nodes -days 10000 \
  -subj "/CN=Subtitle Overlay" -keyout key.pem -out cert.pem
openssl pkcs12 -export -name subtitleoverlay -inkey key.pem -in cert.pem \
  -out release.p12 -passout "pass:$PASS"
rm key.pem cert.pem
base64 -w0 release.p12 > release.p12.b64
```

Add these **repository secrets** (repo → Settings → Secrets and variables → Actions →
New repository secret):

| Secret | Value |
|---|---|
| `SIGNING_KEYSTORE_BASE64` | contents of `release.p12.b64` (one long line) |
| `SIGNING_STORE_PASSWORD` | the password you chose |
| `SIGNING_KEY_ALIAS` | `subtitleoverlay` |

(`SIGNING_KEY_PASSWORD` is optional. For a `.p12` file it's the same as the store password.)

If `gh` is logged in on that shell with admin rights on the repo, this avoids copy-pasting the
long string:

```sh
gh secret set SIGNING_KEYSTORE_BASE64 < release.p12.b64
gh secret set SIGNING_STORE_PASSWORD --body "$PASS"
gh secret set SIGNING_KEY_ALIAS --body subtitleoverlay
```

Then copy `release.p12` somewhere safe (password manager attachment, NAS) and delete it from
the Codespace.

---

## 2. How releases happen

`.github/workflows/build.yml`:

- **Every push and PR** builds a debug APK (a check that it compiles; the APK is kept as a
  workflow artifact).
- **Every push to `main`** reads `versionName` from `app/build.gradle.kts`. If there's no
  GitHub Release `v<versionName>` yet, it builds a signed release APK and publishes one with
  the APK attached as `subtitle-overlay.apk`. So: **bump `versionCode` and `versionName` in
  every PR**, and merging it publishes the release.

The newest release is always at this fixed URL:

```
https://github.com/GarbledMess/firestick-subtitle-overlay/releases/latest/download/subtitle-overlay.apk
```

---

## 3. Install on the Stick with Downloader

1. On the Stick: Settings → My Fire TV → Developer options → **Install unknown apps** →
   turn on **Downloader**. (The exact menu wording may differ on your Fire OS version.)
2. Open **Downloader**, enter the URL above, and choose **Install** when it finishes downloading.
3. Updates: repeat step 2. Because the key is the same, it installs over the old version and
   keeps the granted permissions.

The app appears under "Your Apps & Channels" as **Subtitle Overlay**.

---

## 4. Grant the two permissions (automatic)

The app needs two special permissions: drawing over other apps, and reading video apps'
playback position. Fire OS has no settings screen for either, so the app grants them itself
through the Stick's own ADB, the same "ADB debugging" that Home Assistant uses.

1. Make sure Settings → My Fire TV → Developer options → **ADB debugging** is on. It already is
   if Home Assistant can talk to the Stick.
2. Open **Subtitle Overlay** from Your Apps & Channels.
3. The TV asks **"Allow USB debugging?"** for a new key. Tick **Always allow from this
   computer** and press **OK**. This happens once.
4. The app screen should then show both permissions as ✔ granted.

If it doesn't work, press **Grant permissions automatically** on the TV or on the phone page
to try again. The message on screen says what failed. This approach hasn't been tested on
Fire OS yet. As a fallback, the manual commands are below.

### Manual fallback (HA `adb_command`)

**a) Draw over other apps (the overlay):**

```
appops set uk.garbledmess.subtitleoverlay SYSTEM_ALERT_WINDOW allow
```

Verify (should say `allow`):

```
appops get uk.garbledmess.subtitleoverlay SYSTEM_ALERT_WINDOW
```

**b) Read video apps' playback position.** Android only gives this to apps with an enabled
"notification listener", so the app has an empty one:

```
cmd notification allow_listener uk.garbledmess.subtitleoverlay/uk.garbledmess.subtitleoverlay.MediaListenerService
```

Verify (should print the component name):

```
settings get secure enabled_notification_listeners
```

If `cmd notification allow_listener` reports an unknown command (possible on older Fire OS),
run the verify command first, then set the list to the old value plus ours, separated by `:`.
Don't drop the existing entries:

```
settings put secure enabled_notification_listeners <old value>:uk.garbledmess.subtitleoverlay/uk.garbledmess.subtitleoverlay.MediaListenerService
```

**c) Start it:**

```
am start -n uk.garbledmess.subtitleoverlay/.MainActivity
```

For about 8 seconds a small box in the top-right corner shows *"Subtitle Overlay 0.x.x · http://<stick-ip>:8765"*
(the version and the control page address). The app screen also shows both permissions as granted.

---

## 5. Phone control page

Open `http://<stick-ip>:8765` on your phone (same Wi-Fi). The app screen and the notification
show the address. Or ask the Stick (HA):

```
ip -4 addr show wlan0 | grep inet
```

---

## 6. Online subtitle sources (optional)

Uploading files and pasting links work with no accounts at all. Searching online needs a
free key from at least one of these sources. Enter it on the phone page under
**Settings & online sources**. Keys stay on the Stick.

| Source | What you need | Notes |
|---|---|---|
| **OpenSubtitles.com** | An account, then create an API key under "API consumers" in your opensubtitles.com account (I haven't checked the exact menu path). Also enter the username and password on the phone page. | Downloads count against a daily limit. As far as I can tell, free accounts get more than anonymous API-key use (not verified). The page shows how many downloads are left. |
| **SubDL** | An account on subdl.com, then the API key from your account page. | Downloads are zips (handled). The field names the app reads from SubDL's results come from its API page and community clients, not from a live test. |

**Automatic mode:** in Settings, "When a new episode starts without subtitles" can search and
wait for you to pick, or load the best match by itself. This uses the app's now-playing title. It
is **not known yet what each app puts in that title** (show name? episode name? S/E numbers?).
Check *Diagnostics → Episode key* on the phone page after starting an episode, and send it to me
if the search box is pre-filled badly.

---

## 7. Which apps work

The app works with any video app that publishes an Android **MediaSession** with a playback
position. It follows whatever is playing, ignoring music apps (Spotify, Alexa, Amazon Music) by
default. Or pick one app under **Video app** on the phone page.

| App | Status |
|---|---|
| Prime Video (`com.amazon.firebat`) | **Checked**: publishes a session with position (5 Dec 2026). |
| Netflix, Disney+, YouTube, Plex, Kodi, VLC, Jellyfin, BBC iPlayer, etc. | **Not checked.** Most Android TV players publish a session so remotes, Alexa and HDMI-CEC can control them, but some report no position (`position=-1`) or only update rarely. |

To check an app, play something in it and run (HA):

```
dumpsys media_session | grep -E "package=|state=PlaybackState"
```

You want a `state=3` line with a sensible `position=` for that app's package. The phone page's
**Video app** card shows the same thing live. If an app shows no position, subtitles can't be synced
to it.

---

## 8. What to test

| Question | How to check |
|---|---|
| Is the overlay drawn over DRM video? | Turn on *Appearance → Show playback clock*, or load subtitles. They should appear over the video. |
| Do pause, seek, skip intro and next episode update promptly (per app)? | *Diagnostics → Playback state changes* gets a row for each one. "Jump" is about 0 s for a pause and large for a seek. |
| Is metadata (title, duration) exposed? | Title under the clock, and *Diagnostics → Metadata keys*. |
| Do uploads and parsing work? | Upload a few formats (.srt, .ass, a .zip). The library row shows the format and line count. |
| Is the sync right? | Tap a line on the phone when you hear it. Check later in the episode that it's still in sync; if it drifts, try a speed correction. |
| Does auto-load work? | Load a subtitle, play another episode, then return. It should load again by itself. |
| Does the service survive? | Leave it overnight and check the page still answers. |

Useful HA commands for debugging:

```
logcat -d -s OverlayService MediaWatcher ApiServer OverlayWindow SubtitleEngine | tail -n 20
```

```
dumpsys media_session | grep -E "package=|state=PlaybackState"
```

---

## Uninstall

```
pm uninstall uk.garbledmess.subtitleoverlay
```
