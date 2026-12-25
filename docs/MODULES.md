# Modules

The main parts and what each does. Code is in `app/src/main/java/com/matchi/tool/`.

## Layers

```
page (web-src, index.html) -> HTTP host (Ktor) -> routes -> root / modem / router / files
```

- Page code never runs commands itself. It calls `/api/...` ([`API.md`](API.md)).
- Routes check the session and the root gate, then call one module.
- Modules that touch the device go through `RootShell`, `UserShell`, `AdbShell`, the bundled tools or `ZteClient`.

## Kotlin

| Area | Files | Job |
| --- | --- | --- |
| App and service | `MainActivity`, `HostService`, `BootReceiver`, `HostControl`, `Ui`, `Prefs` | App screen, host service lifetime, boot start, hotspot checks, settings |
| HTTP host | `KtorHost`, `KtorRoutes*`, `KtorGuard*`, `GuardRules`, `LoginGuard`, `Tls`, `WebServer` | Listener, TLS, request guard, login lockout, route dispatch |
| Sessions | `Sessions`, `SessionStore`, `SessionFiles`, `SessionCookie`, `RootGate` | Tokens, cookie, expiry, root gate rules |
| Routes | `WebRoutes*` | One file per route group, see [`API.md`](API.md) |
| USB scripts | `UsbScripts` | Shell text for USB status, ADB and tethering switches, used by `WebRoutesDevice` |
| Root | `RootShell`, `SaikoRoot`, `SaikoCore`, `SaikoConnect`, `SmbConf`, `BootBlock` | Root shell, Advanced root channel, boot re-arm |
| Shells | `UserShell`, `ShellFallback`, `AdbShell`, `AdbFallback`, `AdbInstall`, `AdbStatus`, `AppLiveShell` | App user and ADB shells, install through ADB; `ShellFallback` runs the root shell first and the app user shell when root is refused |
| Modem | `AtRoute`, `AtRun`, `AtBatch`, `MatchiAt`, `ImeiGuard` | AT calls, signal parsing, IMEI keeper |
| Router | `ZteClient`, `RouterHost`, `RouterLogin`, `NetGoform`, `WifiGoform`, `LanPending`, `LanRevert`, `SpeedLimit`, `SpeedLimitHost` | Router API, IP change and revert, speed limits |
| Wi-Fi auto-off | `WifiAuto*`, `WifiSwitch`, `TetherState` | Turn Wi-Fi off while tethering over USB |
| Live status | `LiveEngine`, `LiveEngineSetting`, `LiveSampler`, `LiveStream`, `MatchiCpu`, `MatchiProbe`, `SysReader`, `Thermal` | CPU, memory, thermal and speed push stream; `SysReader` reads one `/sys` or `/proc` value and the thermal zone list; `Thermal` (screen stream FPS) reads through it |
| Screen | `Screen*`, `Scrcpy*`, `VideoViewer`, `ViewerLock`, `FpsPolicy` | Video and input over local ADB |
| Logs | `LogCatcher`, `LogTools`, `LogBasket`, `LogSnapshot`, `LogLineParser`, `BootLogd*`, `PluginLog`, `Quiet` | Log sessions, boot capture, rate-limited error notes |
| Plugins | `Plugin*`, `WebGate`, `WebGateProxy`, `GateDecl`, `AghDoor` | Install, scan, sandbox, sweep, undo, uninstall, plugin web pages |
| Samba | `SambaShares`, `SambaHook` | Storage shares |
| Wipe on uninstall | `Reaper*`, `Footprint` | Root watcher that removes MatchiTOOL's files |
| Binaries | `BinaryGuard`, `BinaryCheck`, `BinaryHashes`, `HookAsset`, `Doctor*` | Hash check of bundled programs, doctor call |
| Update | `ApkUpdater`, `UpdateLinks`, `InstallReceiver` | In-console APK update and install confirm |
| Support | `AtomicWrite`, `ParallelShutdown`, `Redactor`, `TraceFile`, `ExitReasons`, `SourceCounters` | Small helpers |

## Page (`app/src/main/web-src/`)

Source files are joined into `app/src/main/assets/web/index.html` by `scripts/build-web.js`. See [`WEB_SOURCE.md`](WEB_SOURCE.md).

| Files | Job |
| --- | --- |
| `api-core.js`, `sse-core.js`, `data-check.js`, `store.js` | Request wrapper, stream frames, value checks, saved page settings |
| `plugin-*.js` | Plugin headers, sandbox, host API, trace, undo, sweep, disable |
| `radio-core.js`, `at-radio-ui.js`, `at-console.js`, `dash-radio.js`, `dash-cell.js` | AT and radio |
| `net-core.js`, `net-views.js`, `net-tools.js`, `changeip-core.js`, `speed-test.js` | Network window and tools |
| `cpu-core.js`, `memclean-core.js`, `perf-mode.js` | CPU and memory |
| `guard-ui.js`, `samba-ui.js`, `reaper-ui.js`, `root-advanced.js`, `terms-ui.js` | Cards for the services above |
| `log-catcher.js`, `log-basket.js` | Logs |
| `i18n.js`, `a11y.js`, `info-tip.js`, `pick-ui.js`, `safe-html.js`, `version-footer.js`, `glass.css` | Language, access, shared widgets, styling |

## Tools (`tools/`)

Sources of the bundled programs in `app/src/main/assets/bin/`. `guard`, `sampler` and `zreq` are Go, built by workflows. `doctor` and `skat` are C, built locally.

| Tool | Job |
| --- | --- |
| `doctor` | Read-only report as JSON |
| `guard` | Run, watch and size-limit plugin processes |
| `sampler` | Live panel readings |
| `skat` | AT over modem ports |
| `zreq` | Router HTTP client |

## Shell scripts (`app/src/main/assets/bin/`)

`hook.sh` (root job runner for the Samba hook), `imei_apply.sh`, `matchi_logd.sh` (boot logs), `matchi_reaper.sh` (wipe watcher), `matchi_root_bootstrap.sh` (root listener), `saikohookd` (binary, runs `hook.sh`).
