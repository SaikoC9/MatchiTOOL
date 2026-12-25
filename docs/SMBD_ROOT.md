# Smbd root fallback (root-preexec bootstrap)

MatchiTOOL's default root channel is `su -c sh`, through an already-installed
root manager (Magisk, KernelSU or APatch) - see `F50_STOCK_ROOT.md`. This
document covers an additional, optional fallback:
`SaikoRoot.kt` + `assets/bin/matchi_root_bootstrap.sh`.

## What it does

On stock ZTE F50 firmware, `smbd` runs as root, and smb.conf's
`root preexec` directive runs whatever command it names, as root, before each
connection. On builds where `/data/samba/etc/smb.conf` is writable without
root in the first place (a vendor misconfiguration, not anything MatchiTOOL
does), `SaikoRoot.enable()`:

1. Installs `matchi_root_bootstrap.sh` and the bundled `saikorootd` binary into the
   app's own private files directory.
2. Adds a marked block to `smb.conf` (its own share with `root preexec` pointing at that script). Everything else in the file is kept. The write is verified and rolled back on failure. **That share (`MatchiBoot`) also lets guests read `/sdcard` without a password while the block is in place.** The share is an empty folder and accepts only `127.0.0.1`.
3. Waits for the script to run (the next time `smbd` handles a connection) and
   open a Unix-domain socket that execs `/system/bin/sh` as root.

`RootShell.run()` then uses that socket automatically whenever `su` is not
available - callers don't need to know which backend answered a command.

## Staying rooted

- **Two write paths.** `smb.conf` is written by the app's own (non-root)
  process first; if that doesn't stick and a localhost ADB connection has
  already been authorized once, the same write is retried over ADB, so both
  paths get tried before giving up.
- **Locked once rooted.** After the self-connect, a short background follow waits for the root socket (up to 20 s) and locks `smb.conf` (`chattr +i`) through it. A disable that runs meanwhile wins. If the lock fails, the watchdog retries.
- **Watchdog.** `Prefs.sambaBootstrapWanted` remembers that bootstrap was
  turned on. On boot, and every 30s while the host service runs,
  `SaikoRoot.rearm()` checks in: if the socket is already up it just
  re-applies the lock (in case some vendor process reverted it); if the
  socket is gone (reboot, `saikorootd` killed, device wiped the conf) it re-stages
  the block without blocking and starts the self-connect. If staging fails it
  logs the reason and starts nothing; the next tick tries again. It also skips
  a tick while enable or disable is running. This covers the root channel
  itself only - SMB sharing is a separate
  MatchiTOOL feature, not part of this bootstrap.
- **Disable is retryable.** `disable()` first restores the config (block
  removed, read back, unlocked). Only then does it clear the wanted flag, and
  only after that does it stop the listener. If the restore fails, the
  bootstrap stays enabled and the call returns a failure; call it again. No
  block in the file counts as already restored. If the listener will not
  stop, the config is already restored and the call returns a failure; call
  it again. The listener is killed by its recorded PID only when the boot id
  stamp matches this boot and the process is `saikorootd`; the PID, boot-id and
  socket files are removed only after that.

## What it does **not** do

- It is not a universal root method. It only works where `smb.conf` happens
  to be writable without root already, and where `smbd` runs as root. Most
  firmware does not have this misconfiguration.
- It grants nothing an attacker couldn't already reach: writing `smb.conf`
  itself requires the same shell-level access the stock-root route in
  `F50_STOCK_ROOT.md` assumes.

## Trade-off vs. a real root manager - read this before enabling

Unlike `su -c sh`, this channel is **not gated by any root manager's per-app
consent screen**. Once `smb.conf` points at the bootstrap script, anything
able to reach `matchi_root_boot.sock` gets a root shell - there is no prompt,
no per-app grant, and no entry in Magisk/KernelSU's UI to review or revoke
later. The socket lives inside MatchiTOOL's own private data directory, which
ordinary Android app sandboxing (DAC + SELinux) keeps other apps out of, but
that is a materially weaker guarantee than an explicit, revocable root grant.

Prefer installing an actual root manager (`F50_STOCK_ROOT.md`) when that's an
option for your device. Use this bootstrap only when it isn't, and disable it
(`POST /api/root/samba-bootstrap {"enable": false}`) once you've moved to a
real root manager, or when you're done with it.

## FOTA is disabled while this is on

Once the root socket is active, `FotaGuard` runs `pm disable-user` on
`com.zte.zdm`, `com.zte.zdmdaemon` and `com.zte.zdmdaemon.install` (the F50's
firmware-update stack), so a firmware update cannot land and revert or break
this channel mid-use. Disabling Advanced runs `pm enable` on the same
packages first, while the channel is still usable. The web UI asks for
confirmation before turning Advanced on.

## API

- `GET /api/root/status` - `sambaBootstrapActive` reports whether the socket
  is currently up; `manager` reads `"Samba root-preexec bootstrap"` when
  MatchiTOOL is actually rooted through this channel rather than `su`.
- `POST /api/root/samba-bootstrap` - body `{"enable": true}` installs the hook
  and waits briefly for the socket; `{"enable": false}` tears it down (asks
  the live socket to remove its block from `smb.conf` and kill its own listener). Gated the same way as every
  other root-adjacent route (`rootGate`: TLS/loopback + session freshness).

## Scope

This covers just the root-acquisition mechanism - MatchiTOOL's own SMB
sharing is a separate
feature, not part of this bootstrap.
