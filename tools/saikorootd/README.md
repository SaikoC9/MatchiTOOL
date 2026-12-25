# saikorootd

Root shell relay for `SaikoRoot`'s no-Magisk bootstrap. Replaces socat's
`EXEC:/system/bin/sh` role on the F50: listens on a UNIX socket and execs
`/system/bin/sh` per connection, wired straight to the socket fd. The wire
protocol RootShell/SaikoRoot speaks is unchanged, so this is a drop-in swap,
not a redesign of `talk()`/`runCommand`.

```
saikorootd <socket-path> <allowed-uid> <mode-octal>
saikorootd version
```

- `<socket-path>` — where to listen, e.g. the app's `matchi_root_boot.sock`.
- `<allowed-uid>` — the app's uid; the socket is chowned to it and every
  connection's peer uid (`SO_PEERCRED`) is checked against it.
- `<mode-octal>` — socket file mode, e.g. `600`.

The shell's stderr stays in the daemon's log, and a shell is sent SIGTERM when
its client disconnects, both as with socat.

Exits on SIGTERM/SIGINT, removing the socket first. Caps concurrent shells
at 16 (`MAX_CONNS` in saikorootd.c) so a stuck or hostile client can't fork-bomb it.

Why this over socat, same function: one small (about 14 KB), single-purpose static
binary instead of a general-purpose relay tool; peer-UID check on every
connect in addition to the socket's file mode; a connection cap; one file to
read and audit. See [DESIGN.md](DESIGN.md) for the fuller rationale,
including what this does *not* try to fix (the bootstrap script's own
poll-loop watchdogs are a separate change).

## Build

One C file, built with `zig cc` (pip package `ziglang==0.17.1`) against musl:

```
python -m ziglang cc -target aarch64-linux-musl -static -Os -s -Wall -Wextra saikorootd.c -o saikorootd
```

