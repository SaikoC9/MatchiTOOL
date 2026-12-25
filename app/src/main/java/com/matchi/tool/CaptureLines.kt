package com.matchi.tool

internal object CaptureLines {
    class Parsed(val pid: Int?, val level: String, val tag: String, val message: String)

    private val APP_LINE = Regex("\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3} +\\d+ +\\d+ ([VDIWEAF]) +(.+?) *:(?: |$)(.*)")
    private val DEVICE_LINE = Regex("""^\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}\s+(\d+)\s+\d+\s+([VDIWEAF])\s+(.+?)\s*:(?: |$)(.*)$""")

    fun appLevel(priority: String): String = when (priority) { "E", "A", "F" -> "ERROR"; "W" -> "WARNING"; "D", "V" -> "DEBUG"; else -> "INFO" }

    fun deviceLevel(priority: String): String = when (priority) { "E", "A", "F" -> "ERROR"; "W" -> "WARNING"; "D", "V" -> "DEBUG"; else -> "INFO" }

    fun parseApp(line: String, ownTag: String): Parsed? {
        val m = APP_LINE.matchEntire(line.trim()) ?: return null
        val tag = m.groupValues[2].substringBefore(':').trim().ifBlank { "Android" }
        val message = m.groupValues[3]
        if (tag == ownTag || tag == "System.out" || message.isBlank()) return null
        return Parsed(null, appLevel(m.groupValues[1]), tag, message)
    }

    fun parseDevice(line: String, myPid: String): Parsed? {
        val m = DEVICE_LINE.matchEntire(line.trim()) ?: return null
        if (m.groupValues[1] == myPid) return null
        val msg = m.groupValues[4]
        if (msg.isBlank()) return null
        val tag = m.groupValues[3].substringBefore(':').trim().ifBlank { "android" }.replace('.', '_').take(60)
        return Parsed(m.groupValues[1].toIntOrNull(), deviceLevel(m.groupValues[2]), tag, msg)
    }
}
