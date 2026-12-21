# PhoneTrack Go

An experimental Android client for [Nextcloud PhoneTrack](https://github.com/julien-nc/phonetrack), with a small read-only web viewer for iPhone and desktop.

**Status: test version.** Not affiliated with or endorsed by the PhoneTrack project.

## Android app

- Login with the account of the Nextcloud Android app (Single Sign-On)
- Map (MapLibre, OpenFreeMap / OpenStreetMap) with all devices of a session, device details, daily history
- Battery-aware recording: GPS rests while the phone is still, filtering of impossible jumps
- Recording profiles (battery saver, balanced, walk, bike, drive, max precision) and a custom one; every value can be changed
- GPS interval follows speed; long intervals switch the GPS on per fix with a time limit, so it does not search for satellites indoors
- While still, the position is checked with Wi-Fi/cell location instead of GPS
- Adaptive zone: a circle around the last position (150 m standing, larger while moving); the GPS sleeps inside it and wakes when the system notices leaving it
- Pause zones (no recording, GPS off on Wi-Fi or when still)
- Arrival and departure notifications through PhoneTrack geofences and UnifiedPush (500 m radius, session owner only)
- Uploads every 30 s within 2 km of a zone, otherwise every 5 min while moving
- Autostart after reboot
- English and Polish

Android 8.0 or newer.

### Build

Needs JDK 17 or 21 and the Android SDK (platform 35). Set `sdk.dir` in `local.properties`, then:

```
./gradlew testDebugUnitTest assembleRelease
```

The release build is arm64 only (`-Pabi=x86_64` for an emulator) and is signed with the debug key, so it is meant for testing only.

## Web viewer (`web/`)

Static files showing the last positions and the daily track. It does not send the location of the device.

Serve the folder from the **same origin** as Nextcloud under `/ptg/`, for example with Caddy:

```
redir /ptg /ptg/ 308
handle_path /ptg/* {
    root * /path/to/web
    file_server
}
```

It logs in with Nextcloud Login Flow v2 and keeps the app password in the browser's local storage. Revoke it in Nextcloud under Settings → Security.

## Not yet verified

Battery consumption has not been measured, and notifications have had little real-world testing.

## Development

Written with the help of an AI coding assistant.

## Licence

GPL-3.0, see `LICENSE`. Bundled MapLibre GL JS in `web/` is under its own licence (`web/maplibre-LICENSE.txt`).
