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
| `sendat` | AT client (Go 1.26.10). ENODATA fix, `stty_nr0/1` ports, `-probe` skips held ports (`-probe -all` overrides), `/dev/stty_nr6` first for slot 0. Test with `sendat -probe`; pin the port in `/data/local/matchitool/sendat.conf` if needed | `tools/sendat/`, `build-sendat.yml` | `417f31fb348d0a9c905bd0dee78f0b10af7caa12ebcad84f6d86851cab4b4f9d` |
| `matchi-sampler` | Live panel reader. Only reads `/proc` and `/sys`. Used only when "Fast sampler" is on (default off) | `tools/sampler/`, `build-sampler.yml` | `253c9fb4638ea15eedc3a0f24103969488d4d895d402dd7009c21bd4939c11e0` |
| `matchi-guard` | Watches and limits plugin processes. Reads `/proc`, writes one JSON report, signals only tagged plugin processes | `tools/guard/`, `build-guard.yml` | `59af3e7da88fb5f70a7e36ce42555ef4f6f3cde0ae1bb12742e609805881944a` |
| `matchi-doctor` | Read-only diagnostics (root, SELinux, memory, /data, CA store, TLS, router, modem, file hashes). Prints JSON. Full diagnose calls it | `tools/doctor/`, `build-doctor.yml` | `2fae44e4086c6aad2233c2d74e4365377139602dce130e4eebd0a22e10e1f6d5` |
| `curl` | curl 8.23.0, OpenSSL 3.5.9 static, NDK clang API 26. Needs only system libc/libdl/libz. License: MIT-style (https://curl.se/docs/copyright.html) | `build-binaries.yml` | `45fe3a3c778f0e783e16bac4568f6b385b25fa339e28e3f09d2f4d37b490d901` |
| `jq` | jq 1.8.2, static. MIT (https://github.com/jqlang/jq) | `build-binaries.yml` | `a8dc0221d8a6e7d67feb16882768585e6f339dcf0fce1e828761c2c4f1ca3050` |
| `iperf3` | iperf3 3.19.1, static, no OpenSSL. Client only (speed test). BSD-3-Clause (https://github.com/esnet/iperf/blob/master/LICENSE) | `build-binaries.yml` | `4083aaf33932ad3fe353f74bbe575fb7e803feefe87428cb68f8ec3e91d08b4b` |
| `sha256` | 6-line shell script. Calls the system `sha256sum`; hashes a file's content, a text argument, or stdin | written for MatchiTOOL | `c937b0f3728d3ade2212d2de2e3ec258b396e5efc26821c4816528f484a868eb` |
| `zreq` | `zreq 1.2 (MatchiTOOL)`, Go, static, module `matchitool/zreq`. No built-in password: sign-in only with `-pwd`, `-pwd-file` or `ZREQ_PWD`. Router address must be private, loopback or link-local IPv4 | `tools/zreq/`, `build-zreq.yml` | `98e655ad4fe996ca75570026fec0a72dadca692b7f8fdfeb65d09018fb355b18` |
| `socat` | socat 1.8.0.3 (source SHA-256 `a9f9eb6cfb9aa6b1b4b8fe260edbac3f2c743f294db1e362b932eb3feca37ba4`), static, no OpenSSL, NDK clang API 26. GPL-2.0 (http://www.dest-unreach.org/socat/). Used by the fallback root channel (`SaikoRoot`); installed on demand | `build-socat.yml` (separate repo) | `d2fdd8fbd67e5e177c523aff5cca04ea436fc62b1e08330fa0871749268bd29d` |
| `scrcpy-server` | scrcpy-server 5.0.1 (Genymobile/scrcpy v5.0.1 release jar, unmodified). Apache-2.0 (https://github.com/Genymobile/scrcpy/blob/master/LICENSE). Not run as root and not in `BinaryHashes.kt`: the app pushes it to `/data/local/tmp/` over ADB and checks `ScrcpyServer.SHA256` first. Used by Screen Control video | upstream release asset `scrcpy-server-v5.0.1` | `764eb6f79811d5211fe9df341120882ba9994c7a61b897d7bf3fb662e53bc536` |
| `hook.sh` | Root job runner for the samba.sh hook. Runs three fixed jobs from the app's `files/hook/jobs` folder: mounts on, mounts off, install APK (file must be `pending.apk`, SHA-256 must match). Unknown jobs are ignored and logged. Not run by the app; the samba.sh block calls it | written for MatchiTOOL | `be49fc9557c9899d8390ec066a97abe00a1aa939d66baead3ee1a21d9257db9b` |
| `matchi_samba.sh` | Boot loop for the samba.sh hook. Runs `/data/samba/samba.sh` as root at boot and every 30 s, only while it holds the MatchiTOOL block and `hook.sh` exists. Installed to `/data/adb/service.d/` only when the Hook switch is on; removes itself when `hook.sh` is gone | written for MatchiTOOL | `6b577dba4ea7c00104abe1942200b8e44f1cf37217264b27aaa90017be0e97b7` |

`curl`, `jq`, `iperf3`, `sha256` and `zreq` are copied to the app files folder at start-up.
