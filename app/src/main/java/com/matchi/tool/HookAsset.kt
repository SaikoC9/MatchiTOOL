package com.matchi.tool

import android.content.Context
import java.io.File
import java.io.FileOutputStream

object HookAsset {
    private const val DAEMON_ASSET = "bin/saikohookd"
    private const val DAEMON_NAME = "saikohookd"
    private const val SAIKOHOOKD_SHA256 = "dff93987836e49bc5c6b99faac7512fe6eb7a8c0d94fa2e6e6763e297fe43a42"

    fun body(ctx: Context): String = ctx.assets.open("bin/hook.sh").bufferedReader().use { it.readText() }
    fun sha(ctx: Context): String = SambaHook.sha256(body(ctx))
    val binSha: String get() = SAIKOHOOKD_SHA256

    // The copy in the files folder is only the source: root copies it to the Hook folder and checks the hash again.
    fun bin(ctx: Context): SambaHook.Bin {
        val dest = File(ctx.filesDir, DAEMON_NAME)
        if (BinaryGuard.hashFile(dest) != SAIKOHOOKD_SHA256) {
            val tmp = File(ctx.filesDir, "$DAEMON_NAME.new")
            try {
                ctx.assets.open(DAEMON_ASSET).use { i -> FileOutputStream(tmp).use { o -> i.copyTo(o); o.flush(); o.fd.sync() } }
                if (BinaryGuard.hashFile(tmp) != SAIKOHOOKD_SHA256) throw IllegalStateException("Bundled $DAEMON_NAME did not match its pinned hash")
                tmp.setReadable(true, false)
                if (!tmp.renameTo(dest)) throw IllegalStateException("Could not install $DAEMON_NAME into place")
            } catch (e: Exception) {
                tmp.delete()
                throw if (e is IllegalStateException) e else IllegalStateException("Could not install $DAEMON_NAME: ${e.message}")
            }
        }
        return SambaHook.Bin(dest.absolutePath, SAIKOHOOKD_SHA256)
    }
}
