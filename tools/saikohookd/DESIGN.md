# saikohookd design

## Problem
The Hook ran `matchi_samba.sh`, a shell loop that woke every 30 s, ran `samba.sh`, whose block ran `hook.sh`, which looked for jobs. Cost:

- A job waited up to 30 s.
- A shell woke twice a minute with nothing to do.
- `hook.sh` ran under a 25 s `timeout`. A slow `pm install` could be cut after its job file was already deleted, so no `.res` was written.
- Firmware never calls `samba.sh`; the app created it only to carry the block.

## What changes
- inotify on `files/hook/jobs`: a job runs when it lands.
- `hook.sh` is run directly. No `samba.sh`, no block, no timeout.
- One process, one lock (`flock`, released when the process dies), so no stale pid problem.
- Capped log with time and exit code.

## Details
- Watch mask: `IN_MOVED_TO | IN_CLOSE_WRITE` (the app writes `.tmp`, then renames; probed on the F50). Only `.job` names count; `.res` and `.tmp` writes do not start the script.
- The watch is added before each scan, so a job that lands in between is not missed.
- If the folder is removed, the watch is lost and re-added every 10 s until the folder is back. The app keeps the folder (`clearJobs` empties it).
- The jobs folder is opened with `O_NOFOLLOW` and watched with `IN_DONT_FOLLOW`; the daemon only reads names, `hook.sh` checks each file.
- Jobs left after a run (more than 20, or the script's own lock was busy) are retried after 5 s.
- Not done: waiting for `sys.boot_completed`. The app starts the daemon after boot (`HostService`), and the old Magisk `service.d` stub is gone.

## Where it lives
`/data/local/matchitool/saikohookd` (root-owned, mode 700), copied by root from the app's files folder and checked against the pinned SHA-256. Written only when the Hook switch is on; removed when it is off or the app is wiped (`matchi_reaper.sh`).

## Upgrade
Turning the Hook on (or the app's boot re-apply, which sees the old loop file) stops the old loop, deletes `/data/adb/service.d/matchi_samba.sh`, cuts the MatchiTOOL block out of `samba.sh` and deletes the file if nothing is left.
