# Setup: signing key, install, permissions

Everything here can be done from a phone. Commands marked **HA** go in Home Assistant →
Developer Tools → Actions → `androidtv.adb_command`, entity `media_player.fire_tv` (use your own Fire TV's entity).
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

The app has `minSdk = 25`, so any of these will install. Tell Claude the result so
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

## 4. Grant the two permissions (one-time)

The app needs two special permissions: drawing over other apps, and reading video apps'
playback position. Fire OS has no settings screen for either (the per-app Permissions page
doesn't list them on current Sticks). Since Fire OS 8.1.0.3 / 7.6.6.9, Amazon also blocks apps
from using ADB on their own device, so the app can't grant them itself
([AFTVnews](https://aftvnews.com/amazon-blocks-long-running-fire-tv-capability-breaking-popular-apps-with-no-warning-and-giving-developers-the-runaround)).
They need **one ADB command from another device on the same network**. Any of the options
below works. The app's TV screen and the phone page show the exact commands for your Stick,
with Copy buttons on the phone.

First, on the TV: **Settings → My Fire TV → Developer options → ADB debugging → On**.
The first time another device connects, the TV asks "Allow USB debugging?". Tick *Always allow*
and press OK.

### Option A: a computer (Windows, Mac or Linux)

1. Install Google's [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools)
   (a zip; unzip it and open a terminal in that folder. On Mac, `brew install android-platform-tools`
   also works).
2. Run, using the Stick's IP from the app's screen (on Windows use `.\adb` in PowerShell, or `adb` in Command Prompt):

```
adb connect <stick-ip>:5555
adb shell "appops set uk.garbledmess.subtitleoverlay SYSTEM_ALERT_WINDOW allow; appops set uk.garbledmess.subtitleoverlay REQUEST_INSTALL_PACKAGES allow; cmd notification allow_listener uk.garbledmess.subtitleoverlay/uk.garbledmess.subtitleoverlay.MediaListenerService; am start -n uk.garbledmess.subtitleoverlay/.MainActivity"
```

### Option B: an Android phone

Install an ADB client app from the Play Store, connect it to `<stick-ip>` port 5555, open its
shell and paste:

```
appops set uk.garbledmess.subtitleoverlay SYSTEM_ALERT_WINDOW allow; appops set uk.garbledmess.subtitleoverlay REQUEST_INSTALL_PACKAGES allow; cmd notification allow_listener uk.garbledmess.subtitleoverlay/uk.garbledmess.subtitleoverlay.MediaListenerService; am start -n uk.garbledmess.subtitleoverlay/.MainActivity
```

Apps that do this include *Remote ADB Shell* and *Bugjaeger* (not tested with this app yet).
iPhones have fewer options; using a computer is simplest there.

### Option C: Home Assistant

If HA's Android TV integration is set up for the Stick, run the same line through
Developer tools → Actions → `androidtv.adb_command` (put only the line in the Command box). For a
one-tap button, add this to `scripts.yaml` (change the entity):

```yaml
subtitle_overlay_setup:
  alias: Subtitle Overlay setup
  icon: mdi:subtitles
  sequence:
    - action: androidtv.adb_command
      target:
        entity_id: media_player.fire_tv
      data:
        command: >-
          appops set uk.garbledmess.subtitleoverlay SYSTEM_ALERT_WINDOW allow;
          appops set uk.garbledmess.subtitleoverlay REQUEST_INSTALL_PACKAGES allow;
          cmd notification allow_listener uk.garbledmess.subtitleoverlay/uk.garbledmess.subtitleoverlay.MediaListenerService;
          am start -n uk.garbledmess.subtitleoverlay/.MainActivity
```

### Afterwards

The app reopens and should show both permissions as granted. The grants **survive app updates**.
You only need this again after an uninstall, or when switching to a new signing key. You can
turn ADB debugging off again afterwards.

To check by hand: `appops get uk.garbledmess.subtitleoverlay SYSTEM_ALERT_WINDOW` should say
`allow`, and `settings get secure enabled_notification_listeners` should include the app.
On older Fire OS without `cmd notification`, append the component to the existing value instead:
`settings put secure enabled_notification_listeners <old value>:uk.garbledmess.subtitleoverlay/uk.garbledmess.subtitleoverlay.MediaListenerService`.

---

## 4b. Updating

Once installed, press **Update** on the phone page (it appears when a new release is out) or
**Check for updates** on the app's TV screen. The app downloads the new APK from GitHub and
Android asks you to confirm with **Install** on the TV. Settings, subtitles and permissions are kept.

The first time, Android may first open a page asking you to allow Subtitle Overlay to install
apps. Turn it on, go back and press Update again. (The setup command above already allows it.)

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
