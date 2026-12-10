package com.matchi.tool

import android.content.Context
import java.io.File

object LiveEngineSetting {
    @Volatile private var app: Context? = null

    fun bind(c: Context) { app = c.applicationContext ?: c }

    fun available(): Boolean {
        val c = app ?: return false
        return BinaryGuard.verdict(LiveEngine.BINARY, BinaryGuard.hashFile(File(c.filesDir, LiveEngine.BINARY))) == BinaryGuard.Verdict.OK
    }

    /** The root socket path when something is listening on it, else null (then su is used). */
    fun socketPath(): String? {
        val c = app ?: return null
        if (!SaikoRoot.isActive(c)) return null
        return SaikoRoot.socketFile(c).absolutePath
    }

    fun binaryPath(): String? {
        val c = app ?: return null
        val on = Prefs.liveBinary(c)
        val problem = if (on) BinaryCheck.problem(c, LiveEngine.BINARY) else null
        if (!LiveEngine.useBinary(on, problem)) {
            if (on) LogCatcher.log("WARNING", "LiveSampler", "Fast sampler is on but matchi-sampler is not used, the shell loop runs instead: $problem")
            return null
        }
        val path = File(c.filesDir, LiveEngine.BINARY).absolutePath
        if (!LiveEngine.pathIsSafe(path)) {
            LogCatcher.log("WARNING", "LiveSampler", "matchi-sampler path is not a plain path ($path), the shell loop runs instead")
            return null
        }
        return path
    }
}
