# Bundled executables

Files in `app/src/main/assets/bin/` are copied to the app's private folder at start-up and run **as root** when a tool or plugin calls them. Treat them as trusted code. Hashes are also in `NOTICE.md`.

| File | What | Source | SHA-256 |
|---|---|---|---|
| `sendat` | AT client for the modem (arm64, static Go 1.26.10, unpacked). | `tools/sendat/`, `build-sendat.yml` | `ebea4bf5bfc22378508725d9b87d933ea09b8ce0ea8e24ebd4fce453178d5e82` |
| `curl` | curl 8.23.0, OpenSSL 3.5.9 static, arm64 Android (system libc/libdl/libz). Protocols: HTTP, HTTPS, FILE, WS, WSS only (FTP, SMTP, IMAP, POP3, TFTP, TELNET, DICT, GOPHER, MQTT, RTSP, SMB, IPFS, LDAP are not built in). Built with -Os. MIT-style license | `build-binaries.yml` (NDK clang, API 26) | `45fe3a3c778f0e783e16bac4568f6b385b25fa339e28e3f09d2f4d37b490d901` |
| `jq` | jq 1.8.2, static arm64. MIT | `build-binaries.yml` | `a8dc0221d8a6e7d67feb16882768585e6f339dcf0fce1e828761c2c4f1ca3050` |
| `iperf3` | iperf3 3.19.1, static, no OpenSSL. BSD-3-Clause. Client only (speed test) | `build-binaries.yml` | `4083aaf33932ad3fe353f74bbe575fb7e803feefe87428cb68f8ec3e91d08b4b` |
| `zreq` | HTTP client for the router goform API (zreq 1.2, LD sign-in). No built-in password; `-pwd`, `-pwd-file` or `ZREQ_PWD`; `-ip` must be private, loopback or link-local IPv4 | `tools/zreq/`, `build-zreq.yml` | `98e655ad4fe996ca75570026fec0a72dadca692b7f8fdfeb65d09018fb355b18` |
| `matchi-guard` | Watches plugin processes (CPU per tag, stuck helpers, memory), writes JSON; `run` starts a command with limits; `size` is a bounded `du -skx`. Used only when the guard is on | `tools/guard/`, `build-guard.yml` | `cea4aa8fdaa9fcf0288460b5b4c1ad70097277ced4f2d29efedc24e70468425f` |
| `matchi-sampler` | Reads `/proc` and `/sys` each second and prints the Live panel line (same as the shell loop in `LiveSampler.kt`). Used only when "Fast sampler" is on; app falls back to the shell loop if off, missing or refused | `tools/sampler/`, `build-sampler.yml` | `1b2bb7b42ab86ab91358d8aae61510307d1f2345ceb8cf7bb45c28f4814791f7` |
| `matchi-doctor` | One read-only command: root, SELinux, memory, /data, CA store, TLS, router, modem (`AT`), file hashes; prints JSON. Called by Full diagnose | `tools/doctor/`, `build-doctor.yml` | `b80f79d30ee1c2b7e4a759c120d333872168c3c7e30acac529ba552692ea384c` |
| `socat` | socat 1.8.0.3, static arm64, no OpenSSL. GPL-2.0. Used by `SaikoRoot`'s fallback root channel (`matchi_root_bootstrap.sh`), installed on demand, not at first run | `build-socat.yml` (separate repo) | `047641628e81823df3f211cabdbfdf549dc3508fc4121837de7bce1fa67e216e` |
| `sha256` | Shell script: SHA-256 of a file's content or a text argument. Replaced an earlier packed binary with no source (1.4.1) | the file itself | see `NOTICE.md` |
| `scrcpy-server` | scrcpy server jar 5.0.1, unmodified upstream release asset. Apache-2.0. Not run as root: pushed to `/data/local/tmp/` over ADB. Hash pinned in `ScrcpyServer.kt`, not in `BinaryHashes.kt` | upstream `scrcpy-server-v5.0.1` | `764eb6f79811d5211fe9df341120882ba9994c7a61b897d7bf3fb662e53bc536` |
| `hook.sh` | Shell script: root job runner for the samba.sh hook (mounts on, mounts off, install APK). Written to `/data/local/matchitool/hook.sh` only when the Hook switch is on; the app does not run it | the file itself | `07e0c03b19b4ebc449df84a9f83c1fb75eab5e9c12e7da2d4b57c7dce567ecc7` |
| `matchi_samba.sh` | Shell script: boot loop that runs `samba.sh` at boot and every 30 s while the Hook switch is on. Written to `/data/adb/service.d/matchi_samba.sh` only when the Hook switch is on; the app starts it once, Magisk starts it at boot | the file itself | `6b577dba4ea7c00104abe1942200b8e44f1cf37217264b27aaa90017be0e97b7` |

Go tools: `CGO_ENABLED=0`, `-trimpath -buildvcs=false -ldflags "-s -w -buildid="` (same source and Go version give the same SHA-256).

## What the app checks

`BinaryHashes.kt` holds each file's SHA-256 as in the APK. The app compares its copy in the files folder with that list at every start, before each `sendat` call, and before each Live reader start (`matchi-sampler`). A differing file is not run and is deleted (`BinaryGuard.kt`, `BinaryCheck.kt`); it is re-copied from the APK at next start.

Do not edit `BinaryHashes.kt` by hand. After a new binary run `python3 scripts/gen_binary_hashes.py` (or `update_binary_hashes.py`) and commit.

This stops damaged or swapped files. It does not stop someone who already has root.

## Verify

```sh
sha256sum app/src/main/assets/bin/*
```

After a deliberate replacement, update `NOTICE.md` and the table above.

## Still open

- `curl` and `jq` are reproducible: the workflow fixes the build date (`SOURCE_DATE_EPOCH` = tag commit time) and strips build paths and ID. Same tags and NDK give the same SHA-256 (two runs, 2026-11-17, NDK 30.0.16248370). A different NDK or runner image may change the hash.
- `sha256` is a script now. It prints lowercase hex plus newline. A file path hashes the content (1.4.3 and earlier hashed the path text by mistake). Check plugins that expect other output on the F50.
