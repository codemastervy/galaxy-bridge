#!/usr/bin/env bash
# Installs the Wear OS Bridge watch app and grants every permission it can use, in one go.
# Works on macOS and Linux. Needs adb (Android platform-tools) and Wireless debugging on the watch.
#
#   scripts/install-watch.sh                      # newest APK in watch-app/app/build/outputs/apk
#   scripts/install-watch.sh WearOSBridge-1.2.0.apk
#   ANDROID_SERIAL=192.168.1.20:41235 scripts/install-watch.sh   # pick one watch if several are connected
#
# Reinstalling over the same build keeps pairing and data. Each grant is optional for the app; any
# that the watch refuses are listed at the end with what they're for.
set -u

P=nz.galaxybridge.watch
ADB=${ADB:-adb}
here="$(cd "$(dirname "$0")/.." && pwd)"

if ! command -v "$ADB" >/dev/null 2>&1; then
  echo "adb not found. Install Android platform-tools, or set ADB=/path/to/adb." >&2
  exit 1
fi

apk="${1:-}"
if [ -z "$apk" ]; then
  apk="$(ls -t "$here"/watch-app/app/build/outputs/apk/*/*.apk "$here"/WearOSBridge-*.apk 2>/dev/null | head -1)"
fi
if [ -z "$apk" ] || [ ! -f "$apk" ]; then
  echo "No APK found. Pass one, or build it: cd watch-app && ./gradlew assembleDebug" >&2
  exit 1
fi

if ! "$ADB" get-state >/dev/null 2>&1; then
  echo "No watch connected. Turn on Developer options > Wireless debugging, then: adb connect <ip:port>" >&2
  "$ADB" devices >&2
  exit 1
fi

echo "Installing $(basename "$apk")…"
if ! "$ADB" install -r "$apk"; then
  echo "Install failed. If it says the signatures don't match, uninstall the old app first:" >&2
  echo "  $ADB uninstall $P   (this forgets the iPhone pairing)" >&2
  exit 1
fi

missing=()
run() { # run <what it's for> <adb shell command...>
  local why="$1"; shift
  if ! out="$("$ADB" shell "$@" 2>&1)" || echo "$out" | grep -qiE "exception|not allowed|unknown|failure|error"; then
    missing+=("$why  ($*)")
  fi
}

# Runtime permissions the app would otherwise ask for one by one on the watch.
for perm in BLUETOOTH_CONNECT BLUETOOTH_ADVERTISE BODY_SENSORS ACTIVITY_RECOGNITION POST_NOTIFICATIONS \
            ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION READ_CONTACTS WRITE_CONTACTS READ_MEDIA_AUDIO \
            READ_CALENDAR WRITE_CALENDAR; do
  run "runtime permission $perm" pm grant $P android.permission.$perm
done
run "heart rate in the background (Wear OS 5+)" pm grant $P android.permission.health.READ_HEART_RATE
run "sensors in the background" pm grant $P android.permission.BODY_SENSORS_BACKGROUND

# The one-time grants listed in the README.
run "display, gestures and modes"           pm grant $P android.permission.WRITE_SECURE_SETTINGS
run "detect the active watch face"          pm grant $P android.permission.DUMP
run "active face, app sizes"                pm grant $P android.permission.PACKAGE_USAGE_STATS
run "usage stats"                           appops set $P GET_USAGE_STATS allow
run "brightness, timeout, sounds"           appops set $P WRITE_SETTINGS allow
run "open Clock/Play Store from the iPhone" appops set $P SYSTEM_ALERT_WINDOW allow
run "push-install APKs and self-update"     appops set $P REQUEST_INSTALL_PACKAGES allow
run "rest timer on time"                    appops set $P SCHEDULE_EXACT_ALARM allow
run "Do Not Disturb and Focus filter"       cmd notification allow_dnd $P
run "stay connected in the background"      dumpsys deviceidle whitelist +$P
run "call audio, forgetting the iPhone"     settings put global hidden_api_policy 1

# Start the link service so the iPhone can find the watch straight away.
"$ADB" shell am start -n $P/.MainActivity >/dev/null 2>&1 || true

echo
echo "Checking…"
granted="$("$ADB" shell dumpsys package $P 2>/dev/null)"
for perm in WRITE_SECURE_SETTINGS BLUETOOTH_CONNECT BODY_SENSORS POST_NOTIFICATIONS health.READ_HEART_RATE; do
  if ! echo "$granted" | grep -q "android.permission.$perm: granted=true"; then
    missing+=("$perm is still not granted")
  fi
done
if ! "$ADB" shell dumpsys deviceidle whitelist 2>/dev/null | grep -q "$P"; then
  missing+=("battery optimisation is still on (the link may drop in the background)")
fi

if [ ${#missing[@]} -eq 0 ]; then
  echo "Done. Everything is granted. Open Wear OS Bridge on the watch and pair your iPhone."
else
  echo "Installed, but these weren't granted (the features they're for won't work until they are):"
  printf '  - %s\n' "${missing[@]}"
  exit 2
fi
