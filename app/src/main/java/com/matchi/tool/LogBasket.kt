package com.matchi.tool

internal object LogBasket {
    const val SESSION = "session"
    const val EXPORT = "export"     // files/logs/exports/*.txt
    const val AUDIT = "audit"
    const val BOOT = "boot"

    /** Display order of the types in the list. */
    private val order = listOf(SESSION, EXPORT, AUDIT, BOOT)

    data class Row(
        val type: String, val name: String, val size: Long,
        val modified: Long,              // epoch ms, 0 when unknown
        val modifiedText: String = "",
        val active: Boolean = false,     // the session still being written
        val rootOnly: Boolean = false
    ) {
        val id: String get() = "$type:$name"
        val canDelete: Boolean get() = !active && when (type) {
            SESSION, EXPORT, AUDIT -> true
            BOOT -> bootDeletable(name)
            else -> false
        }
        val canView: Boolean get() = true
        val canCopy: Boolean get() = true
    }

    private val rotatedBoot = Regex("^(logcat|dmesg)\\.log\\.\\d{1,2}$")

    fun bootDeletable(name: String): Boolean = rotatedBoot.matches(name)

    fun isSafeName(name: String): Boolean =
        name.isNotEmpty() && name.length <= 120 && !name.startsWith(".") && !name.contains("..") &&
            name.all { it.isLetterOrDigit() && it.code < 128 || it == '.' || it == '-' || it == '_' }

    fun parseId(id: String): Pair<String, String>? {
        val i = id.indexOf(':')
        if (i <= 0) return null
        val type = id.substring(0, i); val name = id.substring(i + 1)
        return if (type in order && isSafeName(name)) type to name else null
    }

    fun arrange(rows: List<Row>): List<Row> =
        rows.filter { isSafeName(it.name) }
            .sortedWith(compareBy<Row>({ order.indexOf(it.type) }, { -it.modified }, { it.name }))

    fun bootNote(installed: Boolean, rootOk: Boolean): String = when {
        !installed -> "Boot capture is not installed"
        !rootOk -> "Sign in for root to list boot files"
        else -> ""
    }

    const val TAIL_DEFAULT = 500
    const val TAIL_MAX = 5000

    fun clampTail(n: Int): Int = n.coerceIn(1, TAIL_MAX)

    fun tailLines(text: String, n: Int): List<String> {
        val lines = text.split('\n').let { if (it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
        return lines.takeLast(clampTail(n)).map { it.trimEnd('\r') }
    }
}
