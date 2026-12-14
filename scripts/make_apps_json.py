#!/usr/bin/env python3
"""Writes apps.json, the SideStore/AltStore source for the Wear OS Bridge iPhone app.

    scripts/make_apps_json.py --version 1.2.0 --date 2026-12-15 --size 1234567 \
        --url https://github.com/codemastervy/galaxy-bridge/releases/download/v1.2.0/WearOSBridge-1.2.0-unsigned.ipa \
        [--notes "What's new"] [--out apps.json]

Add the source in SideStore with:
    https://github.com/codemastervy/galaxy-bridge/releases/latest/download/apps.json
The release workflow runs this for every published release and attaches the result.
"""
import argparse
import json
import re
import sys

REPO = "codemastervy/galaxy-bridge"
RAW = f"https://raw.githubusercontent.com/{REPO}/main"

PRIVACY = {
    "NSBluetoothAlwaysUsageDescription": "Wear OS Bridge connects to your Galaxy Watch over Bluetooth.",
    "NSHealthUpdateUsageDescription": "Saves readings and workouts from your Galaxy Watch to Apple Health.",
    "NSHealthShareUsageDescription": "Reads height, weight, sex and age for the watch's body-composition reading.",
    "NSCalendarsFullAccessUsageDescription": "Your upcoming events are shown on your watch.",
    "NSRemindersFullAccessUsageDescription": "Your reminders are shown on a watch tile.",
    "NSContactsUsageDescription": "Your contacts are copied to your watch so you can call them from it.",
    "NSCameraUsageDescription": "The camera lets your watch act as a remote shutter.",
    "NSPhotoLibraryAddUsageDescription": "Photos you take with the watch shutter are saved to your library.",
    "NSLocationWhenInUseUsageDescription": "Your approximate location is used for the weather on your watch.",
    "NSAppleMusicUsageDescription": "Lets your watch scrub the song playing in Apple Music.",
}


def build(version, date, size, url, notes):
    if not re.fullmatch(r"\d+(\.\d+){0,3}", version):
        raise ValueError(f"bad version {version!r}")
    if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", date):
        raise ValueError(f"bad date {date!r}")
    if not url.startswith(f"https://github.com/{REPO}/releases/download/"):
        raise ValueError("download URL must be this repo's release asset")
    return {
        "name": "Wear OS Bridge",
        "identifier": "nz.galaxybridge.source",
        "sourceURL": f"https://github.com/{REPO}/releases/latest/download/apps.json",
        "website": f"https://github.com/{REPO}",
        "subtitle": "Use a Galaxy Watch with an iPhone.",
        "iconURL": f"{RAW}/ios-app/GalaxyBridge/Assets.xcassets/AppIcon.appiconset/icon-1024.png",
        "apps": [{
            "name": "Wear OS Bridge",
            "bundleIdentifier": "nz.isherveer.galaxybridge",
            "developerName": "codemastervy",
            "subtitle": "Galaxy Watch companion for iPhone",
            "localizedDescription": (
                "Notifications, calls, music, health sync to Apple Health, workouts with routes, "
                "watch faces and settings for a Samsung Galaxy Watch paired with an iPhone. "
                "Needs the Wear OS Bridge app on the watch."
            ),
            "iconURL": f"{RAW}/ios-app/GalaxyBridge/Assets.xcassets/AppIcon.appiconset/icon-1024.png",
            "tintColor": "#2ED1DB",
            "category": "utilities",
            "versions": [{
                "version": version,
                "date": date,
                "size": int(size),
                "downloadURL": url,
                "localizedDescription": notes or f"Wear OS Bridge {version}",
                "minOSVersion": "17.0",
            }],
            "appPermissions": {"entitlements": ["com.apple.developer.healthkit"], "privacy": PRIVACY},
        }],
        "news": [],
    }


def main(argv=None):
    p = argparse.ArgumentParser()
    p.add_argument("--version", required=True)
    p.add_argument("--date", required=True)
    p.add_argument("--size", required=True, type=int)
    p.add_argument("--url", required=True)
    p.add_argument("--notes", default="")
    p.add_argument("--out", default="apps.json")
    a = p.parse_args(argv)
    try:
        data = build(a.version, a.date, a.size, a.url, a.notes[:4000])
    except ValueError as e:
        print(e, file=sys.stderr)
        return 1
    with open(a.out, "w") as f:
        json.dump(data, f, indent=2)
        f.write("\n")
    print(f"wrote {a.out} for {a.version}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
