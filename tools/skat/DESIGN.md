# skat design

- Same behaviour, variables and config file as the old `sendat`.
- Ports are `radio:system` 0660. If an open is refused, it is retried with effective group `system` (1000), then the group is restored. Not proven on Enforcing.
- `-probe` skips ports that another process holds (`skat` and `sendat` do not count) and the known RIL, log and engineering ports.
- Differences from `sendat`: shorter usage and flag error text.
