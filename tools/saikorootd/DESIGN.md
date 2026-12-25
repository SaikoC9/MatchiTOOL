# saikorootd design notes

## Problem
`matchi_root_bootstrap.sh` used to start socat as the root-side listener:
`socat UNIX-LISTEN:$SOCK,fork,reuseaddr,unlink-early,user=...,group=...,mode=600 EXEC:/system/bin/sh`.
Functionally fine, but:

- socat is a general-purpose multi-protocol relay (TCP, UDP, SSL, PTY, exec,
  proxy chains...). Only one of its many address types is used here; the
  rest is dead capability sitting in a root-run binary.
- The only access control is the socket's file mode (600) and ownership.
  Nothing checks *who* actually connected if that ever slips (a bind-mount,
  a mode change race, a bug in the bootstrap script).
- `fork` has no connection cap: anything that can open the socket can open
  it as many times as it wants.

## What changes
`saikorootd` keeps the exact same behavior RootShell/SaikoRoot depend on
(accept a connection, exec `/system/bin/sh` with the connection as its
stdio) and adds:

1. **SO_PEERCRED check.** Every accepted connection's real uid is read from
   the kernel and compared to the expected app uid before `sh` is started.
   Defense in depth on top of the file mode, not instead of it.
2. **Connection cap (16).** Bounds how many root shells can exist at once.
3. **Narrower surface.** One source file, no generic relay/exec-chaining,
   nothing socat-specific to reason about (no SSL engine, no proxy modes,
   no PTY allocation code path we don't use).
4. **Kernel-side plumbing, not a copy loop.** The accepted connection's fd
   is handed directly to the child process as stdin/stdout (stderr stays in
   the log, as with socat), so there's no userspace relay thread doing `io.Copy` — no
   extra CPU wakeups per byte moved.

## What this does NOT change
- The wire protocol (`talk()`'s markers, pooled sessions) — unchanged.
- The Hook's 30s poll loop (`matchi_samba.sh`) — replaced separately by
  `saikohookd` (see `tools/saikohookd`).

## Wiring
`matchi_root_bootstrap.sh` starts `saikorootd`. `SaikoRoot.kt` pins and installs it. `SaikoCore.kt` still
accepts `socat` when stopping a listener left by an older version.
