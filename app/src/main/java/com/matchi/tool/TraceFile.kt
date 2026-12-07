package com.matchi.tool

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object TraceFile {
    const val MAX_BYTES = 100_000L

    fun clean(message: String): String = message.replace(Regex("[^A-Za-z0-9 .,:;=()_/+-]"), " ").take(200)

    fun line(nowMs: Long, upSec: Long, message: String): String =
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(nowMs)) + " up=$upSec " + message

    fun append(file: File, line: String, maxBytes: Long = MAX_BYTES) {
        file.parentFile?.mkdirs()
        if (file.length() > maxBytes) file.renameTo(File(file.path + ".1"))
        file.appendText(line + "\n")
    }
}
