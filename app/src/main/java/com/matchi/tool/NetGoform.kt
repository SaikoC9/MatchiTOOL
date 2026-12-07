package com.matchi.tool

object NetGoform {
    val OPEN_SET: Set<String> = setOf(
        "LTE_BAND_LOCK", "NR_BAND_LOCK", "CELL_LOCK", "UNLOCK_ALL_CELL", "SET_BEARER_PREFERENCE", "PERFORMANCE_MODE_SETTING",
        // SMS tool
        "SEND_SMS", "DELETE_SMS", "SET_MSG_READ",
    )

    val GATED: Set<String> = setOf(
        // mobile data
        "CONNECT_NETWORK", "DISCONNECT_NETWORK", "SET_CONNECTION_MODE",
        // Wi-Fi
        "setAccessPointInfo", "switchWiFiModule", "switchWiFiChip", "SET_WIFI_SLEEP_INFO", "WIFI_NFC_SET",
        // connected devices
        "EDIT_HOSTNAME", "setDeviceAccessControlList",
        // APN
        "APN_PROC_EX",
        // router LAN / DHCP and MTU / MSS
        "DHCP_SETTING", "SET_DEVICE_MTU",
        "SET_USB_NETWORK_PROTOCAL", "REBOOT_DEVICE",
        "USB_PORT_SETTING",
        "INDICATOR_LIGHT_SETTING",
    )

    private val openLower: Set<String> = OPEN_SET.map { it.lowercase() }.toSet()

    fun needsGate(goformId: String?): Boolean = goformId == null || goformId.trim().lowercase() !in openLower

    fun needsGate(params: Map<String, String>): Boolean {
        val ids = params.entries.filter { it.key.equals("goformId", ignoreCase = true) }
        return ids.isEmpty() || ids.any { needsGate(it.value) }
    }
}
