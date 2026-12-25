# F50 hardware notes

Device: ZTE F50, board `ums9620` (`ums9620_2h10_feimao`), Android 13, kernel 5.4.254, arm64. Every bundled binary is aarch64 and its hash is checked at start.

`matchi-doctor` reads the hardware read-only. An interface the kernel does not have shows as `skip` with the path. No value is made up. See [`tools/doctor/README.md`](../tools/doctor/README.md).

## What the F50 has

- **CPU:** 8 cores, governor `schedutil`. Max 2002 MHz on cpu0 to 3, 2301 MHz on cpu4 to 6, 2210 MHz on cpu7.
- **GPU:** devfreq node `23140000.gpu`, governor `simple_ondemand`.
- **Thermal:** 26 zones in milli degrees C. `osctsen-thmzone` and `outtsen-thmzone` return "Invalid argument". The doctor counts readable zones.
- **Regulators:** 52 in `/sys/class/regulator`. No `regulator_summary`. `regulator.0` is `regulator-dummy` and has no `state` or `microvolts` file.
- **debugfs:** not mounted. tracefs is at `/sys/kernel/tracing`.
- **Modem:** 32 ports `/dev/stty_nr0` to `31`, 8 ports `/dev/ttyGS0` to `7`, no `ttyUSB*`.

## Workarounds

| Problem on the F50 | What MatchiTOOL does |
| --- | --- |
| No `su` file anywhere | **Advanced** root: smbd runs `matchi_root_bootstrap.sh` as root (`root preexec` in `smb.conf`). It starts a `saikorootd` listener on a socket in the app folder (mode 600). Each connection runs `/system/bin/sh` as uid 0. See [`SMBD_ROOT.md`](SMBD_ROOT.md). |
| Root must come back after a reboot | The boot receiver starts the host, which re-arms smbd root. No init file or property does it. |
| Old listener after a reinstall | It stays until reboot. Its socket folder is gone, so nothing can connect. |
| Listener log grew without limit | The listener logs errors only. `root_boot.log` stays under 1 MB. |
| AT ports are shared with the RIL | `skat -probe` skips ports held by other processes: `stty_nr0` to `5` (`urild`), `stty_nr28` (`vendor.sprd.har`), `stty_nr31` (`engpc`). `-probe -all` writes to them and can cost mobile data. |
| One SIM tray, no AT port for slot 1 | `skat -n 1` finds no port. The page asks the Android service instead, which answers AT for slot 1. The doctor does not check slot 1. |
| `CSQ` reads `99,99` on 5G NR | Signal comes from `CESQ` and the telephony registry. `csiRsrp` and `csiRsrq` show 2147483647, which means not reported. |
| Several cell blocks in `dumpsys telephony.registry` | Only the registered cell is the live one. |
| No debugfs | The debugfs and regulator summary checks are `skip`. |
| ZTE firmware update packages (`com.zte.zdm`) | While **Advanced** is on, `FotaGuard` disables them. Turning it off enables them again. |

## See also

- Rooting the stock F50: [`F50_STOCK_ROOT.md`](F50_STOCK_ROOT.md)
- AT command formats: [`AT_RADIO_FORMATS.md`](AT_RADIO_FORMATS.md)
- Bundled binaries: [`BINARIES.md`](BINARIES.md)
