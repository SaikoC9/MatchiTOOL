package com.matchi.tool

object Footprint {
    const val BASE_DIR = "/data/local/matchitool"

    val BOOT_STUBS = listOf("/data/adb/service.d/matchi_logd.sh", "/data/adb/service.d/matchi_reaper.sh")

    const val SAMBA_LOOP = "/data/adb/service.d/matchi_samba.sh"

    val LEGACY_TMP = listOf(
        "/data/local/tmp/matchi_jobs", "/data/local/tmp/matchi_memory_clean", "/data/local/tmp/mt_isms.sh",
        "/data/local/tmp/matchi_update.log", "/data/local/tmp/.matchi_out_prev.apk", "/data/local/tmp/matchi_scrdbg"
    )

    val SCRCPY_TMP = listOf(
        "/data/local/tmp/scrcpy-server.jar", "/data/local/tmp/scrcpy-server.pid", "/data/local/tmp/scrcpy-server.log"
    )

    val BYPASS_DIRS = listOf(
        "/data/local/matchi_ttl", "/data/local/matchi_dpi", "/data/local/matchi_lock", "/data/local/matchi_boot"
    )

    val PLUGIN_KNOWN_DIRS = listOf("/data/local/adguardhome", "/data/local/matchi_owrt")

    const val OWRT_DIR = "/data/local/matchi_owrt"
    val OWRT_FILTER_CHAINS = listOf("OWRT_FWD", "OWRT_IN")
    val OWRT_NAT_CHAINS = listOf("OWRT_NAT", "OWRT_PRE")
    val OWRT_LINKS = listOf("owrt-lan", "owrt-wan")
    const val OWRT_BRIDGE_ADDR = "192.168.88.2/24"
    const val OWRT_GUEST_NET = "192.168.66.0/24"
    val OWRT_RULE_PREFS = 5000..5002

    const val REAPER_LOG = "/data/local/matchitool-uninstall.log"

    val NOT_OURS = listOf("/data/local/tmp/curl", "/data/local/tmp/sqlite3")

    const val CONSOLE_PORT = 2334

    val LAN_IF_PREFIXES = listOf("br", "ap", "swlan", "usb", "rndis", "ecm")

    const val AGH_CHAIN = "AGH_UI"

    const val TC_DEVICE = "br0"
    const val TC_ROOT_QDISC = "htb 1:"
    val TC_INGRESS_DEVICES = listOf("wlan0", "usb0")
    val TC_PRIO_V4 = 1000..1255               // 1000 + last octet
    val TC_PRIO_V6 = 1300..1555               // 1300 + last octet

    val PROCESS_NAMES = listOf("matchi-guard", "matchi-sampler", "matchi-doctor", "sendat", "zreq", "AdGuardHome")

    const val LOGD_PID = "$BASE_DIR/bootlogs/logd.pid"
    const val LOGD_CAP_PREFIX = "$BASE_DIR/bootlogs/.cap."

    enum class Class { REMOVE, LEAVE, UNKNOWN }

    fun classify(path: String): Class = when {
        path.contains("..") || path.contains("//") || !path.startsWith("/") -> Class.UNKNOWN
        path in NOT_OURS -> Class.LEAVE
        path == BASE_DIR || path.startsWith("$BASE_DIR/") -> Class.REMOVE
        path in BOOT_STUBS || path == SAMBA_LOOP || path in LEGACY_TMP || path in SCRCPY_TMP || path == REAPER_LOG || (BYPASS_DIRS + PLUGIN_KNOWN_DIRS).any { path == it || path.startsWith("$it/") } -> Class.REMOVE
        else -> Class.UNKNOWN
    }

    fun isLanInterface(ifName: String): Boolean = LAN_IF_PREFIXES.any { ifName.startsWith(it) }

    fun isOurTcPrio(prio: Int): Boolean = prio in TC_PRIO_V4 || prio in TC_PRIO_V6
}
