# skat

AT command client for the modem. Bundled in the app as `assets/bin/skat`.

    skat -n <0|1> -c '<AT command>' [-d /dev/xxx] [-t seconds]
    skat -probe [-all]

Exit: 0 OK, 1 ERROR, bad usage or no port, 3 timeout.
Port: `-d`, then `SENDAT_DEV0`/`SENDAT_DEV1`, then `/data/local/matchitool/sendat.conf`, then the built-in list.

## Build

    python3 -m ziglang cc -target aarch64-linux-musl -static -Os -s -Wall -Wextra skat.c -o skat
