# MatchiTOOL 1.5.1

Root denied (app user):
- Added: Devices shows a dimmed Limit button; no limits read.
- Added: plugin scan and stop sweep run as the app user. Plugins with stop commands or undo are kept.
- Added: battery exemption is asked on the F50 screen, at most twice.
- Added: Update installs through the system installer. Open MatchiTOOL on the F50 and tap confirm.
- Added: Update installs through ADB (127.0.0.1:5555, dadb 1.2.10) with no tap when Network adb is on and the one-time Allow prompt was accepted; if ADB is off or fails it falls back to the system installer. Order without root: hook (if on), ADB, system installer. Rollbacks still need root.
- Added: first open without root asks for Install unknown apps (at most 2 times) and the ADB Allow prompt (at most 3 tries).
- Added: Change IP, Speed test and Band test work (router data toggle, app curl and iperf3).
- Added: AT console, VoLTE and VoNR, Restart modem, and IMEI, IMSI, ICCID, Number reads work through the no-root AT route. IMEI change and SIM 1 need root.
- Added: Live panel reads CPU, temperatures, memory, load and uptime in the app. 4G and 5G cell info comes from the router.
- Added: CPU Governor window is read only.
- Added: Device diagnostics, Full diagnose and matchi-doctor run as the app user; root-only lines say "skipped".
- Added: Reboot works through the router.
- Changed: Wi-Fi auto log, router IP change note and Wi-Fi-off state files are in `files/`.
- Changed: cell lock and register wait no longer depend on root.
- Changed: password search, old temp cleanup and Reaper snapshot are skipped, logged once.
- Changed: export adds `dmesg` and `boot_user.txt`; bundle says "boot capture: root only, skipped".
- Changed: notification uses the silent channel `matchi_min`; the old `matchi` channel is deleted.
- Changed: manifest adds `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` and `REQUEST_INSTALL_PACKAGES`.
- Added: Shares card (F50 storage as a network drive) and Hook switch (samba.sh runs fixed root jobs: mounts, APK install; a boot loop runs it every 30 s). Update installs through the hook when root is missing.
- Added: socat 1.8.0.3 binary bundled (not used yet).

Both modes:
- Added: `/api/matchi_shell` root shell route, with the same sign-in, HTTPS confirm and audit as `/api/shell`.
- Added: `/api/user_shell` takes `timeout` (1000 to 120000 ms); plugin API `runShellAuto(cmd, timeout)`.
- Added: USB controls show Network adb and have Enable / Disable (port 5555, root).
- Changed: Performance mode switches cores 4 to 7 until all four match; no reboot needed.
- Fixed: AT commands escape `$` and backticks. AT writes need the 4 h sign-in and HTTPS confirm.

# MatchiTOOL 1.5.0

- Fixed: uninstall wipe now checks the GPU stats folder at the end and removes it again; if Android recreated it, the wipe retries.
- Added: uninstall wipe also removes Android's GPU stats of the app, `/data/system/graphicsstats/*/com.matchi.tool`.
- Added: first-open agreement. Shown once, before sign-in, on a fresh install; an update never shows it. `/api/terms` needs no session.
- Fixed: Live status stuck on "Reading modem…" after a page reload.
- Added: Today tile in Live status. Tap it for Daily usage (last 30 days, day changes at 00:00). Use before the first read is not counted.
- Changed: the web host is Ktor (Netty) instead of NanoHTTPD. HTTPS uses the software key, TLS 1.3 then 1.2, plain HTTP only as the last resort. Routes, answers and security rules are the same.
- Fixed: a stream closed by the browser no longer logs a false error; a POST over HTTP/2 without Content-Length is refused (411); login Keystore and session work runs off the Netty threads; R8 keeps Netty and Ktor whole.
- Changed: Android Gradle Plugin 8.7.2, Kotlin 2.0.21, compileSdk 34 (targetSdk stays 28).
- Changed: root, router and modem calls run off the network threads.
- Changed: the APK upload is streamed to a temp file with its own size cap.
- Removed: NanoHTTPD.
- Fixed: uninstall wipe did nothing when Android left `/data/data/com.matchi.tool`. The reaper now removes it.
- Changed: AT & Radio, SIM 1 (the second slot) has no AT port on the F50. The tab now greys the AT controls and shows SIM state, operator, network and IMEI from Android, read-only.
- Changed: the Update MatchiTOOL window is one popup (ready, downloading, confirm, installing, done). Added a Reset button for the update link.

# MatchiTOOL 1.4.6

- Changed: CI uses the Gradle wrapper (8.14.8), not a separate 8.7.
- Fixed: docs said Gradle 8.7, zreq 1.1, and that nothing calls `matchi-doctor`.
- Changed: Go tools declare `go 1.26`.
- Changed: `curl` has only HTTP, HTTPS, FILE and WS/WSS, built with `-Os`. Smaller APK. Check `curl -V` on the F50.
- Changed: `zreq` 1.2 speaks HTTP/1.1 itself (no `net/http`). Same flags, exit codes and output. Several MB smaller. Sends `Accept-Encoding: gzip`, no redirects, rejects a request line with a space or control character.
- Changed: Go tools build with `-buildvcs=false` and `-buildid=`, so the same source gives the same file.
- Changed: unread SMS count no longer shows on the browser tab. It stays on the SMS button.
- Changed: Network Diagnostics look: Online / Limited / Offline banner, four tiles (gateway, IPv4, IPv6, DNS), address, route and DNS lists. Same read-only checks.
- Changed: Speed test uses 4 streams and skips the first second, so fast links read right. Busy server retries on the next port. Added ping, jitter, result tiles and progress bar. Stop works before upload. Bands load only when Band test opens.
- Added: Network > Light tab. Indicator light On / Off.
- Added: uninstall wipe. A root watcher removes MatchiTOOL's root files, firewall rules, speed limits and programs after uninstall. Plugins are cleaned from a saved list.
- Added: home button **Wipe on uninstall** (ON by default) with status and list.
- Not touched on uninstall: Wi-Fi, LAN IP, IMEI, router settings, USB mode, adb.
- Fixed: uninstall left the OpenWrt VM running and the console unreachable. The wipe now stops the VM, removes its network and `/data/local/matchi_owrt`.
- Fixed: after 5 failed tries the wipe left its folder and boot script. It now removes them and keeps a one-line log.
- Fixed: boot log capture could fail to start after a reboot or power cut when an old `logd.pid` named another process. Now the process name is checked first. Boot script version 7.

# MatchiTOOL 1.4.5

- Added: plugin guard kill mode (default). A plugin over its CPU budget for 30 s is killed. A non-plugin program holding 90 % of one core for 30 s is killed (summed per program name; system, radio and network programs protected). `POST /api/guard/state` takes `action` (throttle|freeze|kill) and `runaway`.
- Fixed: Mobile data off / on and Rename device did nothing until a router reboot. The router could drop the console's sign-in while reads still worked. The host now checks the sign-in before each change, signs in again, and resends when no change shows.
- Added: Limit speed in Network > Devices. Per-device Download and Upload caps in KB/s via `tc`, restored after reboot. IPv4 only. See `docs/LIMIT_SPEED.md`.
- Added: Network > Wi-Fi switch (off by default) to turn hotspot Wi-Fi off while USB tethering works.
- Added: bundled programs are hash-checked before they run as root. Full diagnose lists each file.
- Added: `matchi-doctor`, a read-only checker run by Full diagnose.
- Added: `matchi-guard` and a Plugin guard card on home (off by default): per-plugin CPU and memory, throttling, ending stuck helpers.
- Changed: Plugin guard card has a new look.
- Added: resource-rule lint in CI and `docs/PLUGIN_RULES.md`. Delete-dialog size probe moved to `PluginProbe.kt`.
- Fixed: plugin process scan no longer reads `/proc/PID/cmdline` via `grep` and `tr`; it uses `ps`.
- Added: optional "Fast sampler" for the Live panel (off by default). Shell loop stays as fallback.
- Changed: rebuilt `curl` 8.23.0, OpenSSL 3.5.9, `jq` 1.8.2, `sendat` and `zreq` on Go 1.26.10, one release pipeline (`release-tools.yml`).
- Fixed: false "folder can be written by other users" warning at every start.

# MatchiTOOL 1.4.4

- Added: protected web pages for plugins (`// @matchi-gate`, `matchi.gate.open`). AdGuard Home uses it.
- Added: live push stream, about one reading per second, only while a tab watches.
- Changed: UFI-TOOLS code removed. Plugins use the `matchi.*` API.
- Changed: Change IP and Memory Cleaner rewritten. `zreq` and `curl` were rebuilt.
- Fixed: network and radio changes the router ignored are now detected and retried.

# MatchiTOOL 1.4.2

- Added: Turn off and store-install dialogs list a plugin's stop commands.
- Changed: every "type the password again" check uses one helper with the login lockout.
- Changed: more routes need a fresh sign-in (plugin toggle, update, screen frame, router set calls).
- Fixed: SMS delete, long texts, multiple numbers. Full diagnose reads the `sendat` header correctly.
- Removed: one-time Bypass cleanup of `boot.sh`. Delete any Bypass lines by hand.

# MatchiTOOL 1.4.1

- Added: Radio settings and Cell lock cards, Live status polling guard, Log basket.
- Added: **Delete and stop** and **Turn off and stop** for plugins (process sweep, firewall and boot-script undo).
- Added: sandboxed plugins, integrity checks, HttpOnly session cookie.
- Changed: root over plain HTTP off by default. Console password: 310,000 PBKDF2 iterations.
- Changed: `WebServer.kt` split into `WebRoutes*.kt`. One version source: `version.properties`.

# MatchiTOOL 1.4.0

- Added: plugin manager, plugin store, bundled tools (`jq`, `sha256`, `zreq`), security pass.

# MatchiTOOL 1.3.9

- Added: bundled arm64 `curl` for plugins that download files.

# MatchiTOOL 1.3.8

- Changed: Log Catcher hides private data in single-file exports and copies. Keep-every-line switch.

# MatchiTOOL 1.3.7

- Added: boot capture (Magisk, KernelSU, APatch), log redaction, full bundle export, boot-log viewer.

# MatchiTOOL 1.3.6 - 1.3.3

- Added: Log Catcher recovery of interrupted sessions, device-wide capture, live stream, search, export.
- Fixed: whole-process logcat capture, paired `.log` and `.txt` files, session file created before "active".

# MatchiTOOL 1.3.2 - 1.3.0

- Changed: Log Catcher polling 1.5 s to 3 s. Session IDs no longer collide.

# MatchiTOOL 1.2.x

- Added: Advanced Network Diagnostics (1.2.0), self-signed HTTPS (1.2.1), sign-out and per-login sessions (1.2.2).
- Added: Change IP and CPU Governor built in (1.2.19-1.2.20).
- Changed: one `rootGate()` guards every root call (1.2.28). Login lockout, upload limits, audit log (1.2.27).
- Fixed: update error "The APK has no valid signature" (1.2.1-1.2.3).

# MatchiTOOL 1.1.x

- Added: admin password login and LAN access (1.1.0-1.1.13). Live device status and Full diagnose (1.1.14-1.1.30).
- Added: Screen control (1.1.31-1.1.46). Permanent signing key and OTA update from an https link (1.1.47).
- Changed: router password in Android Keystore (1.1.48-1.1.49). Bounded root output (1.1.52-1.1.54).

# MatchiTOOL 1.0.x (2026-11-05)

- 1.0.1: product name and archive names standardised as MatchiTOOL.
- 1.0.0: forked the Android host. UFI `socat` bridge replaced by an optional direct `su -c sh` backend.

Full per-version notes: [`docs/history/CHANGELOG_DETAIL.md`](docs/history/CHANGELOG_DETAIL.md).
