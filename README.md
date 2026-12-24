# Wear OS Bridge

Use a Wear OS watch (built and tested on a Samsung Galaxy Watch4 Classic) with an iPhone, with
as much as possible of what Galaxy Wearable does on Android: notifications, calls, Apple Health,
watch faces, apps, settings and more.

<p align="center">
  <img src="docs/screenshots/watch-home.png" width="200" alt="Watch home: iPhone battery ring and link status">
  <img src="docs/screenshots/watch-launchers.png" width="200" alt="Watch home: workout, music, camera, find and settings">
  <img src="docs/screenshots/watch-workout.png" width="200" alt="Workout picker">
</p>
<p align="center">
  <img src="docs/screenshots/watch-music.png" width="200" alt="iPhone music controls">
  <img src="docs/screenshots/watch-find.png" width="200" alt="Find iPhone">
  <img src="docs/screenshots/watch-settings.png" width="200" alt="Watch app settings">
</p>

**1,697 free watch faces in 45 styles**, picked from the iPhone app and shown on the watch at once:

<p align="center">
  <img src="docs/screenshots/watch-face-rotor.png" width="200" alt="Rotor face on the watch: rotating hour scale">
  <img src="docs/screenshots/watch-face-nixie.png" width="200" alt="Nixie face on the watch: glowing digits">
  <img src="docs/screenshots/watch-face-gauge.png" width="200" alt="Gauge face on the watch">
</p>
<p align="center"><img src="docs/screenshots/face-styles.png" width="760" alt="All 45 face styles"></p>

## Download

From [Releases](../../releases):

- **`WearOSBridge-<version>.apk`**: the watch app. Install it with `adb install` (see below).
- **`WearOSBridge-<version>-unsigned.ipa`**: the iPhone app, unsigned. Sideload it with your own
  Apple ID using a tool such as Sideloadly or AltStore, or build it from source in Xcode.
  With **SideStore** or AltStore, add this source to get updates in the app:
  `https://github.com/codemastervy/galaxy-bridge/releases/latest/download/apps.json`

| | |
|---|---|
| `watch-app/` | Wear OS app (Kotlin, Jetpack Compose for Wear, Tiles, a watch face) |
| `ios-app/` | iPhone companion app (SwiftUI) |
| `WearLink/` | Swift package with the shared protocol code and its tests |

Tested on a Galaxy Watch4 Classic (SM-R890, Wear OS 5 / One UI Watch 6) with an iPhone on iOS 26.

## Features

**Calls, notifications and messages**
- iPhone notifications on the watch, with their actions; clearing on one device clears on the other
- Per-app and per-type notification filters, set from the iPhone
- Incoming calls: answer or decline on the watch, and talk through the watch speaker and mic
- Real app icons and names on iPhone notifications (looked up once on the App Store, then cached
  on the watch; no icons are bundled)
- iPhone / Android switch: one tap quiets the iPhone (no notifications, calls or music) so the
  watch can be used with an Android phone; switching back is instant, no re-pairing
- Make calls from the watch's Phone app through the iPhone; iPhone contacts copied to the watch

**Health and fitness → Apple Health**
- Heart rate, steps, active energy, distance and floors, recorded in the background
- Workouts (run, walk, cycle, hike, other) with GPS route and heart rate, saved as Apple Health workouts
- Readings are queued on the watch and deleted only after Apple Health confirms it stored them
- Workout library on the iPhone: route map coloured by pace, pace and heart-rate charts, splits per
  km or mile, heart-rate zones, laps and personal records (fastest 1 km, 5 km, 10 km; longest)
- Export a workout as GPX, or everything as a zip of GPX files plus workouts.csv and health.csv
- 30-day health archive and 7/30-day trends (steps, resting heart rate, sleep) kept in the app,
  so they work with Apple Health off
- Gym rest timer (screen and tile) with a strong buzz that fires on time with the screen off
- Interval timer on the watch: work, rest and rounds, with a different buzz for each change
- Step goal progress in Trends: days in a row, best run, this week, and steps compared with last week
- Kilometres or miles, set once in the iPhone app and used on both devices

**Watch faces**
- Face gallery: 1,697 free faces in 45 styles: analog, digital, typographic, retro (Nixie, LCD,
  split-flap), data (rings, gauges, binary, word clock), dive, pilot, compass, chronograph and
  more, each in its own colours. Tap one on the iPhone and it shows on the watch. Faces have up to
  three complications you set from the watch's own face editor, and a low-power always-on mode
- Faces are described in [faces/specs.json](faces/specs.json) and drawn by the same small engine on
  both devices, so new faces need no app code (run `scripts/gen_face_specs.py` after editing)
- The iPhone shows your watch with the face that's on it now, plus every installed face with previews
- Google Play inside the iPhone app: browse faces and watch apps, then tap **Install on watch**

**Apps, tiles and complications**
- See watch apps with their size, open them or uninstall them
- The weather tile shows the next two days and the chance of rain
- Tiles: calendar, reminders, weather, iPhone battery (with the iPhone/Android switch), now
  playing, rest timer
- Complications: iPhone battery, weather, next event

**iPhone on the watch**
- Music controls with volume (also in the watch's own media controls)
- Camera remote with a live preview, flip and timer, or as a shutter for the stock Camera app
- Find my iPhone and find my watch
- Left-behind alert: the watch buzzes when the iPhone has been out of reach for 45 seconds (off until
  you turn it on; quiet while charging, asleep or used with an Android phone)
- **Forget iPhone** also removes that iPhone's contacts, calendar, call list, weather and app icons
  from the watch
- Siri and Shortcuts: Find My Watch, Watch Battery, Today's Steps, Start Rest Timer; a Control
  Centre button for Find My Watch (iOS 18)
- Focus filter: Settings → Focus → Add Filter → Wear OS Bridge turns watch Do Not Disturb on and
  off with a Focus
- iPhone widgets: watch status, steps with goal progress, this week's training
- Reminders, alarms and timers sent to the watch's Clock app
- Photos sent to the watch's Gallery; voice recordings copied from the watch

**Watch settings from the iPhone**
- Sound mode, volumes, ringtone and notification sound, brightness, screen timeout, font size,
  Do Not Disturb
- Always-on display, raise to wake, tap to wake, bezel wake, touch sensitivity, theatre mode,
  battery saver, water lock, bedtime mode
- Watch info: model, software, battery, storage; low battery and fully charged alerts
- The watch shows the iPhone's battery even when the iPhone app is closed (from the iPhone's
  Battery Service; charging is inferred from the level rising)

**Updates and reliability**
- Watch app updates itself from GitHub Releases: Settings → Software update (over the watch's
  Wi-Fi; the APK is checked against the release's SHA256SUMS.txt and its signing key)
- Reconnects quickly with backoff for a few minutes, then waits with a low-power background
  connect that never gives up; the link runs at balanced priority and speeds up only for camera
  preview and transfers; workouts batch heart rate and warm up GPS while you pick one

## Requirements and limits

- **The watch must already be set up** (with an Android phone, once). Pairing a freshly reset watch
  straight to an iPhone needs the Wear OS companion encryption layer, which isn't implemented yet;
  see [docs/NATIVE_PAIRING.md](docs/NATIVE_PAIRING.md), [HANDOFF.md](HANDOFF.md) and
  [research/PROTOCOL_NOTES.md](research/PROTOCOL_NOTES.md).
- **Watch faces:** Wear OS only lets Samsung's own software switch faces. The first time you pick
  a gallery face, choose **Wear OS Bridge** in the watch's face picker (or from a Mac, see below).
  After that, designs switch instantly. Faces from Google Play are installed from the iPhone but
  selected on the watch.
- Not possible for third-party apps on this watch: sending SMS (the watch has no Bluetooth message
  profile), SpO2/ECG/body composition (Samsung-only sensors) and setting the system clock.
- iPhone notifications on the watch need **Share System Notifications** turned on for the watch in
  iPhone Settings → Bluetooth → ⓘ.
- If another iPhone-bridge app is installed on the watch, turn off its notifications to avoid
  duplicates.

## Installing on the watch

Turn on **Developer options → Wireless debugging** on the watch, connect with `adb`, then run the
install script. It installs the APK, grants every permission below in one go, and prints anything
the watch refused:

```sh
scripts/install-watch.sh WearOSBridge-1.2.0.apk
```

Or by hand: `adb install WearOSBridge-1.2.0.apk`. Some features need one-time permissions that only `adb` can grant (they're optional; each feature
says when it's missing one):

```sh
P=nz.galaxybridge.watch
adb shell pm grant $P android.permission.WRITE_SECURE_SETTINGS   # display, gestures and modes
adb shell pm grant $P android.permission.DUMP                    # detect the active watch face
adb shell pm grant $P android.permission.PACKAGE_USAGE_STATS     # active face, app sizes
adb shell appops set $P GET_USAGE_STATS allow
adb shell appops set $P WRITE_SETTINGS allow                     # brightness, timeout, sounds
adb shell appops set $P SYSTEM_ALERT_WINDOW allow                # open Clock/Play Store from the iPhone
adb shell appops set $P REQUEST_INSTALL_PACKAGES allow           # push-install APKs from the iPhone (one-tap confirm)
adb shell cmd notification allow_dnd $P                          # Do Not Disturb
adb shell dumpsys deviceidle whitelist +$P                       # stay connected in the background
adb shell settings put global hidden_api_policy 1                # call audio, forgetting the iPhone
```

To make Wear OS Bridge the active face from a Mac instead of the watch's picker, the adb shell
(which may switch faces) can do it with a tiny helper; see `scripts/set_face.sh`.

## Pairing

1. On the watch, open Wear OS Bridge and tap **Pair iPhone** (the watch accepts a new phone for two minutes).
2. On the iPhone, open Wear OS Bridge, tap **Find my watch** and pick it.
3. Check the code matches on both screens and accept on both.

The iPhone only lists watches that are in pairing mode, and the watch only talks to the phone it
paired with.

## Building

### Watch app
Requires JDK 17+ and the Android SDK (compileSdk 35).

```sh
cd watch-app
./gradlew assembleDebug testDebugUnitTest
```

Release builds are signed when `tools/signing/keystore.properties` exists (kept out of git);
otherwise `assembleRelease` produces an unsigned APK.

**Every release must be signed with the same key.** The watch's self-update refuses an APK signed
with a different key than the installed app (Android would refuse to install it anyway). A watch
running a debug build can't self-update to a release build; reinstall it once with adb. Attach
`WearOSBridge-<version>.apk`, the IPA and `SHA256SUMS.txt` to each release; the Release workflow
then checks the APK checksum and publishes `apps.json` (the SideStore source, made by
`scripts/make_apps_json.py`).

### iPhone app
Requires Xcode 16+ (iOS 17 or later on the phone). Open `ios-app/GalaxyBridge.xcodeproj`, choose
your own signing team, and run on a device. With a free Apple ID the app has to be reinstalled
every 7 days.

### Tests
```sh
cd WearLink && swift test
cd watch-app && ./gradlew testDebugUnitTest lintDebug
```

## Security and privacy

- All traffic uses the OS Bluetooth stack's authenticated LE Secure Connections pairing (numeric
  comparison); there is no custom cryptography.
- Every message from the other device is strictly validated (types, sizes, ranges, timestamps) before
  use; malformed input is dropped.
- The iPhone app only **writes** to Apple Health; it never reads your existing health data.
- No accounts, analytics or servers. Network use: app-icon lookups by bundle ID on the iTunes
  Lookup API (from the iPhone), the watch's update check against GitHub Releases (only when you
  tap it), the optional weather lookup (location rounded to
  about 1 km, sent to [Open-Meteo](https://open-meteo.com)) and Google Play pages you open yourself,
  which are browsed without signing in and keep no cookies.
- Calendar events, contacts and photos go only to your watch.

## Disclaimer

Not affiliated with or endorsed by Google, Samsung or Apple. "Wear OS", "Galaxy" and "Google Play"
are trademarks of their owners. Health readings are informational and not for medical use. Use at
your own risk.

## License

[MIT](LICENSE)
