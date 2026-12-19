package com.matchi.tool

import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter

object SessionFiles {
    fun textOf(log: File): File = File(log.parentFile, log.nameWithoutExtension + ".txt")

    fun deletePair(log: File): Boolean {
        val text = textOf(log)
        if (log.exists()) log.delete()
        if (text.exists()) text.delete()
        return !log.exists() && !text.exists()
    }

    fun appendIfPresent(file: File, line: String): Boolean {
        if (!file.exists()) return false
        BufferedWriter(FileWriter(file, true)).use { it.append(line) }
        return true
    }

    fun rotatePair(
        log: File,
        rotated: File,
        header: String,
        renameText: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
    ): Boolean {
        if (!log.renameTo(rotated)) return false
        val text = textOf(log)
        val fresh = !text.exists() || moveText(text, textOf(rotated), renameText)
        log.writeText(header)
        if (fresh) text.writeText(header)
        return true
    }

    fun sweepOrphans(dir: File) {
        dir.listFiles()?.filter { it.isFile && it.extension == "txt" }?.forEach { text ->
            if (!File(dir, text.nameWithoutExtension + ".log").exists()) text.delete()
        }
    }

    private fun moveText(text: File, target: File, rename: (File, File) -> Boolean): Boolean {
        if (rename(text, target)) return true
        return try {
            text.copyTo(target, overwrite = true)
            text.writeText("")
            true
        } catch (e: Exception) {
            Quiet.note("SessionFiles.moveText", e)
            false
        }
    }
}
