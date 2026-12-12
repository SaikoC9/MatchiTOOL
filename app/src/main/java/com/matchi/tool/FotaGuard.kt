package com.matchi.tool

import android.content.Context

// Disables the F50's ZTE firmware-update (zdm/FOTA) packages while the
// Advanced root bootstrap (SaikoRoot) is on, so an OTA cannot land while
// MatchiTOOL depends on a root channel no manager can revoke.
//
// Every change is checked afterwards against `pm list packages` (exact names)
// and retried, because pm gives no useful exit code and root can fail for a moment.
object FotaGuard {
    val PACKAGES = listOf("com.zte.zdm", "com.zte.zdmdaemon", "com.zte.zdmdaemon.install")
    private const val TRIES = 3
    private const val RETRY_MS = 1_500L

    data class Result(val ok: Boolean, val message: String)

    // Exact package names from `pm list packages [flags]`, or null if root failed.
    // "com.zte.zdm" is a prefix of the other two names, so a plain contains() is wrong.
    private fun packageSet(ctx: Context, flags: String): Set<String>? {
        val r = RootShell.run(ctx, "pm list packages $flags 2>/dev/null", 8_000)
        if (!r.success) return null
        return r.content.lineSequence().map { it.trim() }.filter { it.startsWith("package:") }.map { it.removePrefix("package:").trim() }.toSet()
    }

    // Brings every installed FOTA package to the wanted state. off = disabled.
    private fun converge(ctx: Context, off: Boolean): Result {
        val verb = if (off) "disable-user" else "enable"
        var last = "not tried"
        for (attempt in 1..TRIES) {
            val installed = packageSet(ctx, "")
            if (installed == null) {
                last = "root command failed"
            } else {
                val todo = PACKAGES.filter { it in installed }
                if (todo.isEmpty()) return Result(true, "")
                val r = RootShell.run(ctx, todo.joinToString("\n") { "pm $verb --user 0 $it 2>&1" }, 15_000)
                val dis = packageSet(ctx, "-d")
                last = when {
                    !r.success -> r.content.ifBlank { "pm $verb failed" }.take(160)
                    dis == null -> "could not read the package state"
                    todo.all { (it in dis) == off } -> return Result(true, "")
                    else -> "pm $verb did not change " + todo.filter { (it in dis) != off }.joinToString(",") + ": " + r.content.trim().take(120)
                }
            }
            if (attempt < TRIES) {
                try { Thread.sleep(RETRY_MS) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); break }
            }
        }
        LogCatcher.log("WARNING", "FotaGuard", "Could not ${if (off) "disable" else "re-enable"} FOTA after $TRIES tries: $last")
        return Result(false, last)
    }

    fun disable(ctx: Context): Result = converge(ctx, true)

    fun enable(ctx: Context): Result = converge(ctx, false)

    // True only if every installed FOTA package is currently disabled.
    fun isDisabled(ctx: Context): Boolean {
        val installed = packageSet(ctx, "") ?: return false
        val dis = packageSet(ctx, "-d") ?: return false
        val present = PACKAGES.filter { it in installed }
        return present.isNotEmpty() && present.all { it in dis }
    }
}
