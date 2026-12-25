# matchi-doctor

One read-only command that collects what "Full diagnose" needs and prints JSON. It starts no shell and changes nothing: no file written, no setting touched. Written in C. The only programs it runs are `skat` (a plain `AT` to the modem), `curl` (only with `-tls`) and `/system/bin/getprop` with a fixed key.

    matchi-doctor                                   # root, SELinux, memory, /data, CA store, router, modem
    matchi-doctor -pretty                           # indented
    matchi-doctor -tls example.com:443              # also a TLS handshake against the device's CA store
    matchi-doctor -files /data/data/com.matchi.tool/files -hash skat=<sha256> -hash curl=<sha256>
    matchi-doctor -router 192.168.1.1 -skip at,router

Flags: `-files` and `-hash name=sha256` (repeat per file; both needed for the binaries check), `-router` (192.168.0.1), `-router-ports` (8080,80,9090,9999), `-tls host:port` (off if empty), `-conf` (`/data/local/matchitool/sendat.conf`), `-sendat` (`<files>/skat`), `-at-timeout` (4 s), `-net-timeout` (2 s), `-skip` (comma list of `root,selinux,memory,storage,ca,tls,router,at,binaries`), `-pretty`, `-root` (prefix for `/proc`, `/sys`, `/data`, `/apex`, `/system`, `/dev`; tests only), `-version`.

Exit: `0` report written (a failed check is in the report, not the exit code), `2` usage error (including a bad `-router` or `-tls`), `1` report could not be written (reader went away).

## The report

    {"tool":"matchi-doctor 2.0 (MatchiTOOL)","arch":"arm64","generated":1763560000,
     "summary":{"fail":0,"ok":8,"skip":0,"warn":0},
     "checks":[{"id":"root","title":"Root","status":"ok","detail":"running as uid 0","data":{"uid":0}}, ...]}

Each check has `id`, `title`, `status` (`ok`, `warn`, `fail`, `skip`), `detail` (sentence to show), optional `hint`, and `data` (same facts as values).

| id | Looks at | fail | warn |
|----|----------|------|------|
| `root` | user id | not uid 0 | |
| `selinux` | `/sys/fs/selinux/enforce` (Permissive and Enforcing both ok; Enforcing adds a hint) | | unreadable or odd value |
| `memory` | `MemAvailable` / `MemTotal` | under 5 % free | under 10 % free |
| `storage` | `/data` space and inodes (rounded up like `df`), mount options | mounted read-only | 95 % used or more |
| `ca` | certificates in `/apex/com.android.conscrypt/cacerts`, else `/system/etc/security/cacerts` | none readable, no folder | fewer than 20 |
| `tls` | only with `-tls`: handshake trusting only the certificates above | certificate rejected (unknown authority, expired, wrong name) | no connection |
| `router` | HTTP `GET /` on the router, ports in order; any HTTP answer counts (also 401, 404) | | nothing answers, or a port open without HTTP |
| `at` | `skat -d <port> -c AT`: the pinned port, else the one `skat` would pick (`-n 0` if there is none) | no `skat`, no OK, timeout, pinned port missing | the port is held by another process: not touched |
| `binaries` | SHA-256 of each `-hash` file in `-files`; all-zero files are named | missing, zero-filled or different hash | |
| `platform` | `getprop ro.board.platform`, `ro.hardware`, model, Android, kernel | | board is not `ums9620` |
| `cpu` | `/sys/devices/system/cpu/cpu*/cpufreq`: governor, current and max kHz, grouped by max | | cpufreq present but unreadable |
| `gpu` | `/sys/class/devfreq/*gpu*`: `cur_freq`, `governor` | | node present but unreadable |
| `thermal` | `/sys/class/thermal/thermal_zone*`: `type`, `temp` (milli C); a zone whose `temp` fails is listed as unreadable | | zones present but none readable |
| `debugfs` | `/proc/mounts`: is debugfs mounted (tracefs noted) | | cannot read `/proc/mounts` |
| `regulator` | `/sys/class/regulator/*`: count, `name`/`state`/`microvolts` where readable; whether `regulator_summary` exists | | |
| `modem` | `/dev/stty_nr*` and `/dev/ttyGS*` counts; baseband, network type, SIM state, operator from `getprop` | | |

The hardware checks never fail. An interface the kernel does not have is `skip`, with the path in the detail, and no value is made up. On the F50 (tested 2026-12-19) debugfs is not mounted, so `debugfs` and the regulator summary are `skip`; two thermal zones (`osctsen`, `outtsen`) cannot be read.

Odd but on purpose:

- **Slot 1 is not checked.** The F50 has one SIM slot, and `sendat -n 1` used to write to `/dev/stty_nr1`, which the RIL (`urild`) reads. The page's "AT command, SIM slot 1" check is the one line the doctor does not repeat. That check can still pass: `skat` finds no slot 1 port, so the page asks the Android service instead, which answers `OK` for slot 1 as for slot 0.
- **A held port is reported, not probed.** Rules match `tools/skat` (`/proc/<pid>/fd` shows the holder; `skat` and `sendat` do not count; `stty_nr0..5` are urild's; `nr28` and `nr31` are other root services). Copied here because the two programs stay separate.
- **The TLS check uses the device store only.** The certificates read from the folder are held in memory and passed to `curl --cacert`. No file is written. An unknown CA shows as `fail`; no network shows as `warn`. `curl` is taken from `-files`, else from the doctor's own folder.
- **`skip`** is reported for what it cannot do, e.g. `tls` when the CA store was unreadable, `binaries` without `-hash`.

## Build

    python3 -m ziglang cc -target aarch64-linux-musl -static -Os -s -Wall -Wextra doctor.c -o matchi-doctor

Built locally with `ziglang==0.17.1`. Copy to `app/src/main/assets/bin/matchi-doctor`, update the SHA-256 in `NOTICE.md` and `docs/BINARIES.md`, then run `scripts/gen_binary_hashes.py`.
