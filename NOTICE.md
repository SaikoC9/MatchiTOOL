# Third-party notices

- MatchiTOOL's own changes: see `LICENSE`.
- Ktor 3.0.3 (server core, Netty engine) and the libraries it brings (Netty, kotlinx.coroutines, SLF4J API): external Gradle dependencies, Apache-2.0 / MIT. See their upstream licenses.
- dadb 1.2.10 (`dev.mobile:dadb`, package `dadb`, ADB client used for the no-root update over 127.0.0.1:5555) and the Okio library it brings: external Gradle dependencies, Apache-2.0. See their upstream licenses.
- No `nfqws` executable is bundled.
- `ttyd`, `adb`, `imei_reader` are not bundled. No collected plugin needs them yet.

All executables are in `app/src/main/assets/bin/`, run as root, and are arm64. Replace the hash here and in `docs/BINARIES.md` with every new build. Origins and verification: `docs/BINARIES.md`.

Build flags for the Go tools: `CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -buildvcs=false -ldflags "-s -w -buildid="`.

| File | What | Built from | SHA-256 |
|---|---|---|---|
| `skat` | AT client for the modem (C, static musl arm64, built with zig 0.17.1). Port file: `/data/local/matchitool/sendat.conf` | `tools/skat/` | `7b32ee3824783868d791775e52760b7f6cfd11bf425539519c14a82826e58c88` |
| `matchi-sampler` | Live panel reader. Only reads `/proc` and `/sys`. Used only when "Fast sampler" is on (default off) | `tools/sampler/`, `build-sampler.yml` | `253c9fb4638ea15eedc3a0f24103969488d4d895d402dd7009c21bd4939c11e0` |
| `matchi-guard` | Watches and limits plugin processes. Reads `/proc`, writes one JSON report, signals only tagged plugin processes | `tools/guard/`, `build-guard.yml` | `8749ef62b97be0b5e15c38c09b801bd965aff7038efefb14887e145bc571fc36` |
| `matchi-doctor` | Read-only diagnostics (root, SELinux, memory, /data, CA store, TLS, router, modem, file hashes). Prints JSON. Full diagnose calls it. C, static arm64, statically links musl (MIT), zig 0.17.1 | `tools/doctor/`, built locally, `ziglang==0.17.1` | `751858339a6674e5be39e43e21e4adc9049d67f16b59ef4131609f877c7fafab` |
| `curl` | `mcurl 0.4 (MatchiTOOL)`, C, NDK clang API 26. Needs only system libc, libdl and libz. Includes Mbed TLS 3.6.8 (Apache-2.0, https://github.com/Mbed-TLS/mbedtls/blob/v3.6.8/LICENSE), nghttp2 1.71.0 (MIT), Brotli 1.1.0 (MIT), Zstandard 1.5.6 (BSD-3-Clause) | `tools/mcurl/`, built locally | `5bba13e590477ad986307228f23ce5d9df3d1d47e1f163d3d51b6dfab3ed398b` |
| `jq` | jq 1.8.2, static. MIT (https://github.com/jqlang/jq) | `build-binaries.yml` | `a8dc0221d8a6e7d67feb16882768585e6f339dcf0fce1e828761c2c4f1ca3050` |
| `iperf3` | iperf3 3.19.1, static, no OpenSSL. Client only (speed test). BSD-3-Clause (https://github.com/esnet/iperf/blob/master/LICENSE) | `build-binaries.yml` | `4083aaf33932ad3fe353f74bbe575fb7e803feefe87428cb68f8ec3e91d08b4b` |
| `sha256` | 6-line shell script. Calls the system `sha256sum`; hashes a file's content, a text argument, or stdin | written for MatchiTOOL | `c937b0f3728d3ade2212d2de2e3ec258b396e5efc26821c4816528f484a868eb` |
| `zreq` | `zreq 1.2 (MatchiTOOL)`, Go, static, module `matchitool/zreq`. No built-in password: sign-in only with `-pwd`, `-pwd-file` or `ZREQ_PWD`. Router address must be private, loopback or link-local IPv4 | `tools/zreq/`, `build-zreq.yml` | `8758fdcb28e4ef16786ad2c9082b556a5cfe2ecdb201526ac741ef176f7641b0` |
| `saikorootd` | saikorootd 1.0 (`tools/saikorootd`), static arm64, statically links musl (MIT). Root channel listener for `SaikoRoot` (`matchi_root_bootstrap.sh`), installed on demand | built locally, `ziglang==0.17.1` | `0448515ad18c0651ad75864ba987d2539d5ace52246e86c30a005a1fd6ca690e` |
| `saikohookd` | saikohookd 1.0 (`tools/saikohookd`), static arm64, statically links musl (MIT). Watches the app's `files/hook/jobs` folder and runs `hook.sh` as root when a `.job` file appears. Written to `/data/local/matchitool/` only when the Hook switch is on | built locally, `ziglang==0.17.1` | `dff93987836e49bc5c6b99faac7512fe6eb7a8c0d94fa2e6e6763e297fe43a42` |
| `scrcpy-server` | scrcpy-server 5.0.1 (Genymobile/scrcpy v5.0.1 release jar, unmodified). Apache-2.0 (https://github.com/Genymobile/scrcpy/blob/master/LICENSE). Not run as root and not in `BinaryHashes.kt`: the app pushes it to `/data/local/tmp/` over ADB and checks `ScrcpyServer.SHA256` first. Used by Screen Control video | upstream release asset `scrcpy-server-v5.0.1` | `764eb6f79811d5211fe9df341120882ba9994c7a61b897d7bf3fb662e53bc536` |
| `hook.sh` | Root job runner for the Hook. Runs three fixed jobs from the app's `files/hook/jobs` folder: mounts on, mounts off, install APK (file must be `pending.apk`, SHA-256 must match). Unknown jobs are ignored and logged. Not run by the app; `saikohookd` calls it | written for MatchiTOOL | `65cea99f3e621147a44cfa0684003b5991eafab6b019e89864edcd8b20bf9db8` |

`curl`, `jq`, `iperf3`, `sha256` and `zreq` are copied to the app files folder at start-up.
