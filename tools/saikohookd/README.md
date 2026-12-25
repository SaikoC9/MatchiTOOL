# saikohookd

Root daemon for the Hook. Waits for a job file in the app's jobs folder and runs `hook.sh` as root. Replaces the 30 s sleep loop (`matchi_samba.sh`) and the `samba.sh` step.

```
saikohookd <jobs-dir> <hook-script> <state-dir> [tick-seconds]
saikohookd version
```

- Watches `<jobs-dir>` with inotify (new `.job` file, by rename or by write). A job runs at once, not on the next tick.
- Runs `/system/bin/sh <hook-script>` with no time limit. Jobs that arrive while it runs are handled right after.
- Runs once at start, so jobs left from before a reboot are done.
- Tick (default 60 s, 5 to 3600): looks for `.job` files again and re-adds a lost watch. It only starts the script when a job is waiting.
- `<state-dir>` holds `hookd.pid`, `hookd.lock` (a second copy exits) and `hookd.log` (time, exit code; one old log kept, about 32 KB at most).
- SIGTERM removes the pid file and exits. A running script is not killed.

## Build

```
python -m ziglang cc -target aarch64-linux-musl -static -Os -s -Wall -Wextra saikohookd.c -o saikohookd
```
