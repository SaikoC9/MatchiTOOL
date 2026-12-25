# API

The console page talks to the host over `/api/...` on port **2334**. Plugins use the same routes.

## Access

- Use the IP address, not a host name. Only this device and hotspot or USB tether clients are served.
- Every route needs a session: the `matchi_sid` cookie plus an `x-token` header (value ignored). Exceptions: `POST /api/login` and `/api/terms`.
- Cross-origin requests are refused. Bodies need a `Content-Length` (no chunked). JSON bodies up to 16 MiB, login and terms up to 4 KB.
- Errors are JSON: `{"error": "..."}`. Some add a `code` (`reauth`, `insecure`, `insecure-off`, `plugin-password`, `risky`, `newcaps`).
- Status codes: 401 no session, 403 refused (gate, origin, network), 409 conflict, 429 too many (login or streams), 411 no length.
- **Root gate** (below): the route also needs a sign-in under 4 h and passes the HTTP rules. Details: [`SECURITY_DETAILS.md`](SECURITY_DETAILS.md).

## Sign-in and security

| Route | Method | Gate | Does |
| --- | --- | --- | --- |
| `/api/login` | POST | open | Sign in with `{password}`. Sets the cookie. |
| `/api/logout` | POST | | End the session. |
| `/api/terms` | GET, POST | open | Read or accept the terms. |
| `/api/console/password` | GET, POST | | Read or set the separate console password. |
| `/api/security/net` | GET, POST | POST root | Network allow list for outgoing calls. |
| `/api/security/http` | GET, POST | | Allow root calls over plain HTTP. POST needs a fresh sign-in. |
| `/api/ping` | any | | Host version and page tag. |

## Shell and AT

Commands: 1 byte to 128 KB, no NUL. Timeout 1 to 120 s.

| Route | Method | Gate | Does |
| --- | --- | --- | --- |
| `/api/shell` | POST | root | Root shell command. Body `{cmd, timeout}`. Reply `{success, content}`. |
| `/api/matchi_shell` | POST | root | Root shell command. Body `{command, timeout}`. Reply `{result}` or `{error}`. |
| `/api/user_shell` | POST | root | Command as the app user. Body `{command, timeout}`. |
| `/api/adb_shell` | POST | root | Command through local ADB. |
| `/api/at` | POST | writes root | AT command through `skat`. Read-only queries skip the gate. |
| `/api/at/batch` | POST | writes root | Several AT commands in one call. |
| `/api/matchi_at` | POST | writes root | AT command through the app, with the Android service fallback (`matchiUserMode`). |
| `/api/imei/apply` | POST | root | Apply the saved IMEI. |
| `/api/imei/original` | POST | root | Save each SIM's original IMEI, or restore it. |

## Device and live status

| Route | Method | Gate | Does |
| --- | --- | --- | --- |
| `/api/root/status` | GET | | Root state: `granted`, `uid`, `suPath`, `manager`, `lastError`. |
| `/api/root/samba-bootstrap` | POST | root | Start or check the Advanced root channel. |
| `/api/diagnostics` | GET | | Full diagnose. Root parts run only when the gate passes. |
| `/api/matchi_probe` | GET | | Device probe report. |
| `/api/matchi_battery` | GET | | Battery level, status, temperature. |
| `/api/matchi_cpu` | GET | | CPU text for the Live card. |
| `/api/live/stream` | GET | root | Live push stream (one line per second). |
| `/api/live/view` | POST | root | Tell the stream a viewer is visible or hidden. |
| `/api/live/engine` | GET, POST | POST root | Read or set the fast reader (`matchi-sampler`). |
| `/api/usb/status` | GET | | USB mode, ADB, tethering. |
| `/api/usb/control` | POST | root | Switch USB mode. |
| `/api/adb/status` | GET | root | Local ADB state. |
| `/api/firmware/inspect` | POST | | Read a firmware manifest. Never flashes. |
| `/api/usage/daily` | GET | | Daily data usage. |
| `/api/usermode/medium` | GET | | What the app can do as a plain app user. |

## Screen

| Route | Method | Gate | Does |
| --- | --- | --- | --- |
| `/api/screen/video` | GET | root | H.264 video stream. |
| `/api/screen/mode` | GET | root | Current mode and reason. |
| `/api/screen/video/probe` | GET | root | Check that video can start. |
| `/api/screen/input` | POST | root | Send touch or key input. |

## Router

| Route | Method | Gate | Does |
| --- | --- | --- | --- |
| `/api/zte` | POST | `set` on gated keys | Router API call. Body `{op: get or set, params}`. |
| `/api/zte/page` | POST | | Text of a router page by `path`. |
| `/api/zte/config` | GET, POST | POST root | Router host, and whether a router password is saved. |
| `/api/net/whoami` | GET | | The caller's IP address. |
| `/api/net/lan-applied` | POST | root | Confirm a router IP change. |
| `/api/net/limits` | GET | root | Per-device speed limits. |
| `/api/net/limit` | POST | root | Set or clear a limit. See [`LIMIT_SPEED.md`](LIMIT_SPEED.md). |
| `/api/wifiauto` | GET, POST | POST root | Wi-Fi auto-off state and setting. |

## Logs

| Route | Method | Gate | Does |
| --- | --- | --- | --- |
| `/api/logs/start`, `/stop` | POST | | Start or stop the Log Catcher. |
| `/api/logs/status` | GET | | Running, session, counters. |
| `/api/logs/entries` | GET | | New entries after an id. |
| `/api/logs/stream` | GET | | Live log stream. |
| `/api/logs/search`, `/export` | GET | | Search or export as an archive. |
| `/api/logs/sessions`, `/api/logs/session/<name>` | GET | | List sessions, read one. |
| `/api/logs/delete` | POST | | Delete a session. |
| `/api/logs/basket`, `/basket/read` | GET | | List or read stored logs. |
| `/api/logs/basket/delete`, `/snapshot` | POST | | Delete logs, make a snapshot. |
| `/api/logs/clienterror` | POST | | The page reports its own error. |
| `/api/logs/device` | GET, POST | POST root | Device log levels (logcat, dmesg). |
| `/api/logs/boot/status`, `/files`, `/counters`, `/read` | GET | root | Boot capture. |
| `/api/logs/boot/install`, `/uninstall` | POST | root | Turn boot capture on or off. |

## Plugins

| Route | Method | Gate | Does |
| --- | --- | --- | --- |
| `/api/plugins` | GET, POST | POST root | List, or install and update. |
| `/api/plugins/toggle` | POST | root | Turn a plugin on or off. |
| `/api/plugins/delete` | POST | root when it erases data or stops | Delete a plugin. |
| `/api/plugins/state` | POST | root for the sweep | Plugin process sweep. |
| `/api/plugins/data` | POST | root for two calls | Plugin data plan. |
| `/api/plugins/scan` | POST | | Scan code for risky parts. |
| `/api/plugins/call` | POST | | Router call for a sandboxed plugin, limited to what it was granted. |
| `/api/plugins/approve`, `/mode`, `/order` | POST | root | Approve, set trusted or sandbox, reorder. |
| `/api/plugins/pwskip` | GET, POST | POST root | Plugin password switch. |

Rules: [`PLUGINS.md`](PLUGINS.md), [`PLUGIN_GATE.md`](PLUGIN_GATE.md).

## Services

| Route | Method | Gate | Does |
| --- | --- | --- | --- |
| `/api/samba/status`, `/set`, `/hook` | GET, POST | root | Storage shares. |
| `/api/guard/report` | GET | | Plugin guard report. |
| `/api/guard/state` | POST | root | Plugin guard on or off, interval. |
| `/api/reaper`, `/api/reaper/status` | GET, POST | POST and status root | Uninstall wipe watcher. See [`UNINSTALL_WIPE.md`](UNINSTALL_WIPE.md). |
| `/api/gate/open`, `/api/agh/gate`, `/api/agh/door` | POST | root | Open a plugin web page or the AdGuard page for the caller's address. |
| `/api/update/check`, `/fetch`, `/install` | POST | root | In-console APK update. |
| `/api/update/stage` | POST | root | Upload an APK (multipart field `apk`, up to 120 MB). |
| `/api/update/status` | GET | | Update state. |
