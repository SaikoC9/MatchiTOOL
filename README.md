# MatchiTOOL

**Control your ZTE F50 from any browser.**

MatchiTOOL is an Android app for the F50. It runs a web console, so you control the F50 from a phone or PC browser.

- **Without root:** works in user mode, no ADB needed. A few tools need ADB on.
- **With root:** all features work. Use Magisk.

MatchiTOOL does not root your F50. To root the stock F50, see [`docs/F50_STOCK_ROOT.md`](docs/F50_STOCK_ROOT.md).

## How it works

```
┌────────────┐      ┌──────────────────┐      ┌─────────────────────────┐
│ Phone / PC │ ───▶│ MatchiTOOL :2334 │ ───▶│ F50 root, modem, router │
└────────────┘      └──────────────────┘      └─────────────────────────┘
```

## Features

- **Network:** Live signal, AT commands, SMS, router API, speed and band tests, network settings, per-device speed limits
- **Device:** CPU, memory, load and temperature status, CPU governor, USB controls, storage shares
- **Power tools:** Terminal (Root, ADB shell, App user), plugins, screen view and control from a second phone (needs ADB on port 5555)
- **Logs:** Log Catcher, with optional boot capture (needs root)
- **Safety:** Password sign-in, expiring sessions, HTTPS first
- **Tools:** seven built-in tools (AT Radio, Network Diagnostics, Live Status, Memory Cleaner, Change IP, SMS, and Screen Control)
- **Maintenance:** In-console APK update with signature and SHA-256 check, wipe on uninstall

## Install

Needs Android 8.0+. Root is required for full features.

1. Install the APK.
2. Open the app and press **Request / check root access**.
3. On a device connected by hotspot or USB tether, open the URL the app shows.
4. Sign in with your router admin password, or the console password if you set one.

SMS not working? Sign out, then sign in again with your router admin password.

> [!WARNING]
> Never forward port 2334 to the internet. The console gives root access.

> [!CAUTION]
> **Use at your own risk.** The author is not responsible for damage, data loss, a bricked device or a voided warranty.
>
> - **Root terminal and plugins** run commands as root. A wrong command or a bad plugin can wipe data or brick the F50. Only install plugins you trust.
> - **Advanced** gives root with no root manager and no permission prompt. It also lets anyone on the network read `/sdcard` with no password, and blocks ZTE updates. Use it only if you cannot install Magisk, KernelSU or APatch. Turn it off when you have a root manager.

## Build

Needs JDK 17 and Android SDK 34.

```sh
./gradlew :app:assembleRelease
```

Details: [`docs/BUILD.md`](docs/BUILD.md).

## Docs

- [Features](docs/FEATURES.md): see everything the app can do
- [Plugins](docs/PLUGINS.md): add or remove your own tools
- [API](docs/API.md): every `/api` route and who may call it
- [Modules](docs/MODULES.md): what each part does
- [F50 hardware](docs/HARDWARE.md): what the F50 has and the workarounds
- [Known limits](docs/LIMITS.md)
- [Uninstall wipe](docs/UNINSTALL_WIPE.md): what is cleaned up when you uninstall
- [Security](SECURITY.md): what is protected, and what is not
- [Smbd root](docs/SMBD_ROOT.md): a backup root channel, turned on with **Advanced**. Read the warning first

## License

MIT. See [`LICENSE`](LICENSE) and [`NOTICE.md`](NOTICE.md).
