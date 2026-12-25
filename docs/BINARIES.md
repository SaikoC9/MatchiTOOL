# Bundled executables

Files in `app/src/main/assets/bin/` are copied to the app's private folder at start-up and run **as root** when a tool or plugin calls them. Treat them as trusted code. Hashes are also in `NOTICE.md`.

| File | What | Source | SHA-256 |
|---|---|---|---|
| `skat` | AT client for the modem (C, static musl arm64, built with zig 0.17.1). Port file: `/data/local/matchitool/sendat.conf` | `tools/skat/` | `7b32ee3824783868d791775e52760b7f6cfd11bf425539519c14a82826e58c88` |
| `curl` | `mcurl 0.4`, arm64 Android. HTTP and HTTPS only; options in `tools/mcurl/README.md`. Includes Mbed TLS 3.6.8 (Apache-2.0), nghttp2 1.71.0 (MIT), Brotli 1.1.0 (MIT), Zstandard 1.5.6 (BSD-3-Clause) | `tools/mcurl/build.sh` (NDK clang, API 26) | `5bba13e590477ad986307228f23ce5d9df3d1d47e1f163d3d51b6dfab3ed398b` |
| `jq` | jq 1.8.2, static arm64. MIT | `build-binaries.yml` | `a8dc0221d8a6e7d67feb16882768585e6f339dcf0fce1e828761c2c4f1ca3050` |
| `iperf3` | iperf3 3.19.1, static, no OpenSSL. BSD-3-Clause. Client only (speed test) | `build-binaries.yml` | `4083aaf33932ad3fe353f74bbe575fb7e803feefe87428cb68f8ec3e91d08b4b` |
| `zreq` | HTTP client for the router goform API (zreq 1.2, LD sign-in). No built-in password; `-pwd`, `-pwd-file` or `ZREQ_PWD`; `-ip` must be private, loopback or link-local IPv4 | `tools/zreq/`, `build-zreq.yml` | `8758fdcb28e4ef16786ad2c9082b556a5cfe2ecdb201526ac741ef176f7641b0` |
| `matchi-guard` | Watches plugin processes (CPU per tag, stuck helpers, memory), writes JSON; `run` starts a command with limits; `size` is a bounded `du -skx`. Used only when the guard is on | `tools/guard/`, `build-guard.yml` | `8749ef62b97be0b5e15c38c09b801bd965aff7038efefb14887e145bc571fc36` |
| `matchi-sampler` | Reads `/proc` and `/sys` each second and prints the Live panel line (same as the shell loop in `LiveSampler.kt`). Used only when "Fast sampler" is on; app falls back to the shell loop if off, missing or refused | `tools/sampler/`, `build-sampler.yml` | `253c9fb4638ea15eedc3a0f24103969488d4d895d402dd7009c21bd4939c11e0` |
| `matchi-doctor` | One read-only command: root, SELinux, memory, /data, CA store, TLS, router, modem (`AT`), file hashes; prints JSON. Called by Full diagnose. C, static musl arm64, zig 0.17.1 | `tools/doctor/`, built locally, `ziglang==0.17.1` | `751858339a6674e5be39e43e21e4adc9049d67f16b59ef4131609f877c7fafab` |
| `saikorootd` | saikorootd 1.0 (`tools/saikorootd`), static arm64, statically links musl (MIT). Root channel listener for `SaikoRoot` (`matchi_root_bootstrap.sh`), installed on demand | built locally, `ziglang==0.17.1` | `0448515ad18c0651ad75864ba987d2539d5ace52246e86c30a005a1fd6ca690e` |
| `saikohookd` | saikohookd 1.0 (`tools/saikohookd`), static arm64, statically links musl (MIT). Runs `hook.sh` as root when a job file appears in the app's `files/hook/jobs` folder. Copied to `/data/local/matchitool/saikohookd` only when the Hook switch is on | built locally, `ziglang==0.17.1` | `dff93987836e49bc5c6b99faac7512fe6eb7a8c0d94fa2e6e6763e297fe43a42` |
| `sha256` | Shell script: SHA-256 of a file's content or a text argument. Replaced an earlier packed binary with no source (1.4.1) | the file itself | see `NOTICE.md` |
| `scrcpy-server` | scrcpy server jar 5.0.1, unmodified upstream release asset. Apache-2.0. Not run as root: pushed to `/data/local/tmp/` over ADB. Hash pinned in `ScrcpyServer.kt`, not in `BinaryHashes.kt` | upstream `scrcpy-server-v5.0.1` | `764eb6f79811d5211fe9df341120882ba9994c7a61b897d7bf3fb662e53bc536` |
| `hook.sh` | Shell script: root job runner for the Hook (mounts on, mounts off, install APK). Written to `/data/local/matchitool/hook.sh` only when the Hook switch is on; `saikohookd` runs it, the app does not | the file itself | `65cea99f3e621147a44cfa0684003b5991eafab6b019e89864edcd8b20bf9db8` |

Go tools: `CGO_ENABLED=0`, `-trimpath -buildvcs=false -ldflags "-s -w -buildid="` (same source and Go version give the same SHA-256).

## What the app checks

`BinaryHashes.kt` holds each file's SHA-256 as in the APK. The app compares its copy in the files folder with that list at every start, before each `skat` call, and before each Live reader start (`matchi-sampler`). A differing file is not run and is deleted (`BinaryGuard.kt`, `BinaryCheck.kt`); it is re-copied from the APK at next start.

Do not edit `BinaryHashes.kt` by hand. After a new binary run `python3 scripts/gen_binary_hashes.py` (or `update_binary_hashes.py`) and commit.

This stops damaged or swapped files. It does not stop someone who already has root.

## Verify

```sh
sha256sum app/src/main/assets/bin/*
```

After a deliberate replacement, update `NOTICE.md` and the table above.

## Still open

- `jq` is reproducible: the workflow fixes the build date (`SOURCE_DATE_EPOCH` = tag commit time) and strips build paths and ID. Same tags and NDK give the same SHA-256 (two runs, 2026-11-17, NDK 30.0.16248370). A different NDK or runner image may change the hash. The `jq` step of the workflow got these settings after the shipped `jq` was last recorded here, so the next build may give a new hash.
- `sha256` is a script now. It prints lowercase hex plus newline. A file path hashes the content (1.4.3 and earlier hashed the path text by mistake). Check plugins that expect other output on the F50.
