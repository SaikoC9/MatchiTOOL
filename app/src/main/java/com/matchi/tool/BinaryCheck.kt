package com.matchi.tool

import android.content.Context
import java.io.File
import java.nio.file.Files

object BinaryCheck {
    fun problem(ctx: Context, name: String): String? {
        val f = File(ctx.filesDir, name)
        if (!f.isFile) return "$name is not installed. Restart the MatchiTOOL host to copy it again."
        val size = f.length()
        val modified = f.lastModified()
        if (BinaryGuard.isStamped(name, size, modified)) return null
        return when (BinaryGuard.verdict(name, BinaryGuard.hashFile(f))) {
            BinaryGuard.Verdict.OK, BinaryGuard.Verdict.UNKNOWN -> { BinaryGuard.stamp(name, size, modified); BinaryGuard.clearRefusal(name); null }
            else -> reject(ctx, name, "it does not match the hash from the build")
        }
    }

    fun reject(ctx: Context, name: String, why: String): String {
        val f = File(ctx.filesDir, name)
        BinaryGuard.unstamp(name)
        val gone = try { !f.exists() || f.delete() } catch (e: Exception) { Quiet.note("BinaryCheck.reject", e); false }
        val text = "$name was refused: $why." + if (gone) " The file was removed; restart the MatchiTOOL host to copy the original again." else " The file could not be removed."
        BinaryGuard.refuse(name, text)
        LogCatcher.log("ERROR", "BinaryCheck", text)
        return text
    }

    fun checkPermissions(ctx: Context) {
        try {
            val dir = ctx.filesDir
            if (BinaryGuard.folderOpenToOthers(Files.getPosixFilePermissions(dir.toPath())))
                LogCatcher.log("WARNING", "BinaryCheck", "The folder that holds the bundled binaries can be written by other users (${dir.absolutePath})")
            for (name in BinaryHashes.names()) {
                val f = File(dir, name)
                if (!f.isFile) continue
                if (BinaryGuard.othersCanWrite(Files.getPosixFilePermissions(f.toPath()))) {
                    f.setWritable(false, false)   // clears the write bit for everybody ...
                    f.setWritable(true, true)     // ... and gives it back to the owner only
                    LogCatcher.log("WARNING", "BinaryCheck", "$name could be written by other users; changed to owner only")
                }
            }
        } catch (e: Exception) { Quiet.note("BinaryCheck.checkPermissions", e) }
    }

    fun report(ctx: Context): String {
        val refusals = BinaryGuard.refusals()
        return BinaryHashes.names().joinToString("\n") { name ->
            BinaryGuard.reportLine(name, BinaryGuard.verdict(name, BinaryGuard.hashFile(File(ctx.filesDir, name))), refusals[name])
        }
    }
}
