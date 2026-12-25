package com.matchi.tool

object ReaperSettings {
    data class Group(val title: String, val lines: List<String>)

    fun removed(): List<Group> = listOf(
        Group("Start-up entries", listOf(
            "Boot scripts: " + Footprint.BOOT_STUBS.joinToString(", ") { it.substringAfterLast('/') },
            "Boot entries of MatchiTOOL and plugins (boot.sh, boot.d)"
        )),
        Group("Firewall", listOf(
            "Console port ${Footprint.CONSOLE_PORT} rule (hotspot and USB, IPv4 and IPv6)",
            "AdGuard chain ${Footprint.AGH_CHAIN} and its jump",
            "Plugin firewall rules, DNS redirects included",
            "OpenWrt VM network: chains ${(Footprint.OWRT_FILTER_CHAINS + Footprint.OWRT_NAT_CHAINS).joinToString(", ")} (the DHCP block on ${Footprint.TC_DEVICE} included), " +
                "policy rules ${Footprint.OWRT_RULE_PREFS.first}-${Footprint.OWRT_RULE_PREFS.last}, ${Footprint.OWRT_LINKS.joinToString(" and ")}, ${Footprint.OWRT_BRIDGE_ADDR.substringBefore('/')} on ${Footprint.TC_DEVICE}"
        )),
        Group("Speed limits", listOf(
            "Speed limits set by MatchiTOOL on ${Footprint.TC_DEVICE}, ${Footprint.TC_INGRESS_DEVICES.joinToString(" and ")} (other limits are left alone)"
        )),
        Group("Running programs", listOf(
            Footprint.PROCESS_NAMES.joinToString(", "),
            "Boot log capture and its helpers",
            "OpenWrt VM (cloud-hypervisor) and other programs run from a plugin folder",
            "Plugin programs (run their own stop commands)"
        )),
        Group("Files", listOf(
            "Folder ${Footprint.BASE_DIR} and everything in it",
            "Old temp files: " + Footprint.LEGACY_TMP.joinToString(", ") { it.substringAfterLast('/') } + " (in /data/local/tmp)",
            "Plugin files under /data/local, the OpenWrt VM folder ${Footprint.OWRT_DIR.substringAfterLast('/')} included",
            "Retry log " + Footprint.REAPER_LOG.substringAfterLast('/') + ", after a clean wipe (kept after 5 failed tries)"
        ))
    )

    const val NOT_RESTORED = "Not touched: Wi-Fi, a pending LAN IP change, IMEI, router settings, USB mode, adb. " +
        "If Wi-Fi is off, turn it on from the router page."

    const val ON_TEXT = "A small root watcher runs outside the app, with a boot script. " +
        "After you uninstall MatchiTOOL, it removes everything below in about a minute, then deletes itself. " +
        "Without Magisk, KernelSU or APatch it does not start after a reboot."
    const val OFF_TEXT = "Turn this off BEFORE uninstalling and the items below stay on the phone. FOTA stays off if the watcher is off or not running."

    const val PLUGIN_NOTE = "Only installed plugins are cleaned. A plugin deleted without erasing its data keeps that data."
}
