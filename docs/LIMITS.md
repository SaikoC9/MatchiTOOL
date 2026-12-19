# Known limits

## Access

- The console serves only this device and hotspot or USB tether clients. There is no local-only mode. Never forward port 2334.
- Open it by IP address. A host name is refused.
- If TLS fails, the console falls back to plain HTTP. Root calls from other devices are then refused until **Root over HTTP** is on.
- Sessions end after 2 h idle or 12 h. Root routes need a sign-in under 4 h.
- A plugin's requests carry the session cookie, so a plugin can call every route the page can.
- Cookies are not scoped by port. Another web server on the device IP receives the `/api` cookie.

## Root

- The F50 has no `su` file. Root comes from a root manager, or from **Advanced** ([`SMBD_ROOT.md`](SMBD_ROOT.md)).
- **Advanced** lets anyone on the network read `/sdcard` without a password and disables ZTE FOTA while it is on.
- After a reinstall, the old root listener keeps running until reboot. Nothing can connect to it.
- Without root, only app-user and ADB features work. Features that need root say so.

## Modem

- Slot 1 has no AT port. It answers only through the Android service. `sendat -n 1` fails with "no modem AT device found for slot 1".
- `sendat -probe -all` writes to ports the RIL uses. It can cost mobile data until you toggle it.
- On 5G NR, `CSQ` reads `99,99`. Use `CESQ` or the cell block in the telephony registry.

## Hardware readings

- debugfs is not mounted. The debugfs check and the regulator summary are `skip`.
- Two thermal zones (`osctsen-thmzone`, `outtsen-thmzone`) cannot be read.
- `regulator.0` is a dummy and has no `state` or `microvolts`.
- Regulator voltages change between reads.

## Features

- Screen control needs ADB on port 5555.
- The Live stream ends after 3600 rounds, or when the last viewer leaves. Too many open streams get 429.
- AT commands are up to 300 characters. Writes need the root gate.
- Log Catcher keeps 3,000 entries in memory, about 8 MiB per session and 30 sessions.
- An update APK can be up to 120 MB. Uploads must be multipart with the field `apk`.
- Request bodies need a `Content-Length`. Chunked bodies get 411.
- The AdGuard page door is per IP address. A device that spoofs the address gets in until the door closes.
- Wipe on uninstall needs the root watcher. Android removes only the app's own folder.
- Bundled programs are arm64 only. A file whose hash differs from the build is not run and is deleted. It is copied again from the APK at next start.

## Build

- The Go tools need Go 1.26 or newer.
- With no keystore, the APK is signed with the debug key.

See also: [`SECURITY_DETAILS.md`](SECURITY_DETAILS.md), [`HARDWARE.md`](HARDWARE.md).
