# MatchiTOOL 1.5.2

- Fixed: the plugin undo test could delete system commands when run as root.
- Fixed: `index.html` was out of date with `web-src/`.
- Removed: the "getting warm" and "overheating" banners in Live status. The red dangerous-temperature banner stays.
- Changed: Live refresh stays at 1 s when the phone is warm or hot. Balanced and Eco still slow down.
- Fixed: USB controls stayed stale after you turned ADB on or off. They refresh when opened and again after each change.
- Fixed: Network Diagnostics showed Limited when 1.1.1.1 ignored ping. It now tries several ping targets and a web check, and shows Online if the web works.
- Added: ADB link for no-root use. `GET /api/adb/status` shows its state. `POST /api/adb_shell {cmd, timeout}` runs a command as the shell user (default 8 s, max 30 s), with the same checks as `/api/shell`.
- Added: `matchi.adb(cmd, timeout)` for trusted plugins. Counts as root capability. Not in the sandbox.
- Changed: without root, shell calls try ADB first, then the app user.
- Changed: Clean memory, Network Diagnostics and USB tethering switches work over ADB. They ask you to turn on ADB if it is off.
- Changed: Release cached memory is greyed out over ADB (needs root).
- Added: Terminal modes: Root, ADB shell, App user.
- Added: Diagnostics and report export include logcat over ADB.
- Fixed: without root, Live status tiles (CPU, memory, load, uptime, temperature) were empty in Eco mode or over HTTP.
- Added: Advanced disables the ZTE FOTA packages while on, and restores them when off. It asks for confirmation first.
- Changed: the Access dialog has one table of what each switch does and its risk.
- Fixed: the Read-only choice is now saved on the device when Shares is off.
- Fixed: uninstall wipe removes MatchiTOOL blocks from `smb.conf` and `samba.sh`, their backups, empty share folders and `/data/local/tmp/matchi_scrdbg`.
- Changed: the plugin install dialog says when a plugin runs commands over ADB.
- Docs: `matchi.adb` and the `adb` header value.

# MatchiTOOL 1.5.1

- Fixed: a plugin upload is written to a temp file and renamed, so a crash cannot leave a half-written plugin. Stale `.tmp` files are removed at start.
- Changed: the HTTPS certificate lists the hotspot IP (SAN), so a browser can trust it. The old certificate is replaced once; trust the new one again.
- Fixed: the Samba share follows the guest setting of the global section and the stock share only; other shares are ignored.
- Fixed: boot capture (`matchi_logd.sh` v11) removes a stale `.paused` file at start. A copy that died while paused used to leave capture idle for good, even after a reboot, with plenty of free space.
- Changed: boot capture notes also go to the log buffer (tag `MatchiLogd`), so a pause, resume or exit is still recorded when the disk is full and `events.log` cannot be written. An unexpected exit and a TERM, INT or HUP are noted with the step the script was in. The pause step now notes what it is about to do and each process it stops, so a signal in the middle can be traced.
- Fixed: the boot capture pause step could hang while reading the name of a process it was stopping, so capture never paused cleanly or resumed.
- Fixed: pausing boot capture could stop the whole capture script, when the kernel log writer was still running at the moment it was stopped.
- Fixed: a plugin update that adds `matchi.root` now asks for confirmation. Only `runShellWithRoot` and the shell routes were detected before.
- Fixed: a `samba.sh` created by the Hook switch is now mode 755 (was 777), so only root can change it. A file that already exists is left as it is.
- Docs: SECURITY.md notes that the F50 was tested with SELinux Permissive only, and the 128 MB root reserve on `/data`.
- Changed: Screen control is video only (scrcpy over local ADB, H.264 in the browser). Needs HTTPS, WebCodecs and ADB on port 5555.
- Removed: PNG screenshot stream, `/api/screen/frame`, the quality list. Fps list is Auto, 30, 60.
- Changed: Full Check "Screen Control" reads `/api/screen/mode`.
- Removed: the blue tap ring and its animation on the Screen control picture (it drifted to the right while it faded). Taps, swipes and long press work as before.
- Added: Devices shows a dimmed Limit button; no limits read.
- Added: plugin scan and stop sweep run as the app user. Plugins with stop commands or undo are kept.
- Added: battery exemption is asked on the F50 screen, at most twice.
- Added: Update installs through the system installer. Open MatchiTOOL on the F50 and tap confirm.
- Added: Update installs via ADB (no tap) when Network adb is on; falls back to system installer. Order: hook, ADB, system installer. Rollbacks still need root.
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
- Fixed: Root access line shows "Advanced" when the root shell comes through the bootstrap (checked by its parent process, since su can exist on PATH without being granted); otherwise the su manager name.
- Added: `/api/matchi_shell` root shell route, with the same sign-in, HTTPS confirm and audit as `/api/shell`.
- Added: `/api/user_shell` takes `timeout` (1000 to 120000 ms); plugin API `runShellAuto(cmd, timeout)`.
- Added: USB controls show Network adb and have Enable / Disable (port 5555, root).
- Changed: Performance mode switches cores 4 to 7 until all four match; no reboot needed.
- Fixed: AT commands escape `$` and backticks. AT writes need the 4 h sign-in and HTTPS confirm.
- Fixed: Advanced locks smb.conf within 3 s of the root socket coming up (was up to 17 s).
- Fixed: Advanced comes back by itself after a reboot. The bootstrap share is now `MatchiBoot`, not the device model.
- Changed: Root access shows "User mode" (blue) when there is no root, not a red "Not granted".
- Fixed: Shares dialog shows "Internal storage", "External storage" and "SD card" instead of the Chinese folder names. Display only; folders unchanged.
- Fixed: Advanced toggle's listener now tracked by PID file, not `pgrep` (fixed stuck ghost process blocking re-enable).
- Fixed: `SaikoConnect` opens a fresh `CIFSContext` per trigger instead of reusing jcifs's pooled connection.
- Added: "Advanced" home card (`root-advanced.js`) - one-click on/off switch for `SaikoRoot`.
- Added: `SaikoRoot` - fallback root channel for stock F50 firmware via `smb.conf` root preexec. See `docs/SMBD_ROOT.md`.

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
- Changed: `zreq` 1.2 speaks HTTP/1.1 itself (no `net/http`). Same flags, exit codes and output; several MB smaller.
- Changed: Go tools build with `-buildvcs=false` and `-buildid=`, so the same source gives the same file.
- Changed: unread SMS count no longer shows on the browser tab. It stays on the SMS button.
- Changed: Network Diagnostics look: Online / Limited / Offline banner, four tiles (gateway, IPv4, IPv6, DNS), address, route and DNS lists. Same read-only checks.
- Changed: Speed test uses 4 streams, skips the first second, retries on a busy port. Added ping, jitter, result tiles, progress bar.
- Added: Network > Light tab. Indicator light On / Off.
- Added: uninstall wipe. A root watcher removes MatchiTOOL's root files, firewall rules, speed limits and programs after uninstall. Plugins are cleaned from a saved list.
- Added: home button **Wipe on uninstall** (ON by default) with status and list.
- Not touched on uninstall: Wi-Fi, LAN IP, IMEI, router settings, USB mode, adb.
- Fixed: uninstall left the OpenWrt VM running and the console unreachable. The wipe now stops the VM, removes its network and `/data/local/matchi_owrt`.
- Fixed: after 5 failed tries the wipe left its folder and boot script. It now removes them and keeps a one-line log.
- Fixed: boot log capture could fail to start after a reboot or power cut when an old `logd.pid` named another process. Now the process name is checked first. Boot script version 7.

# MatchiTOOL 1.4.5

- Added: plugin guard kill mode (default): kills a plugin over CPU budget, or a non-plugin program hogging 90% of a core, after 30 s. `POST /api/guard/state` takes `action` and `runaway`.
- Fixed: Mobile data toggle and Rename device silently failing on a dropped sign-in; host now re-checks sign-in and retries.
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
