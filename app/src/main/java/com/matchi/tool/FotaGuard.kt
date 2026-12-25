package com.matchi.tool

import android.content.Context

// Disables the ZTE FOTA packages while Advanced root is on.
// Each change is verified with `pm list packages` and retried.
object FotaGuard {
    val PACKAGES = listOf("com.zte.zdm", "com.zte.zdmdaemon", "com.zte.zdmdaemon.install")
    private const val TRIES = 3
    private const val RETRY_MS = 1_500L
    private const val RECORD = "${Footprint.BASE_DIR}/fota_off"

    data class Result(val ok: Boolean, val message: String)

    // Exact package names from `pm list packages [flags]`, or null if root failed.
    // "com.zte.zdm" is a prefix of the other two names, so a plain contains() is wrong.
    private fun packageSet(ctx: Context, flags: String): Set<String>? {
        val r = RootShell.run(ctx, "pm list packages $flags 2>/dev/null", 8_000)
        if (!r.success) return null
        return r.content.lineSequence().map { it.trim() }.filter { it.startsWith("package:") }.map { it.removePrefix("package:").trim() }.toSet()
    }

    private fun record(ctx: Context, packages: List<String>): Boolean {
        val add = packages.joinToString("") { "\ngrep -qxF $it $RECORD || echo $it >> $RECORD || exit 1" }
        return RootShell.run(ctx, "umask 022\nmkdir -p ${Footprint.BASE_DIR} && touch $RECORD || exit 1$add", 8_000).success
    }

    // Without a record (disabled by an older version), every package is re-enabled.
    private fun recorded(ctx: Context): List<String>? {
        val r = RootShell.run(ctx, "if [ -f $RECORD ]; then echo RECORD; cat $RECORD; fi", 8_000)
        if (!r.success) return null
        val lines = r.content.lines().map { it.trim() }
        return if ("RECORD" in lines) PACKAGES.filter { it in lines } else PACKAGES
    }

    private fun converge(ctx: Context, off: Boolean): Result {
        val verb = if (off) "disable-user" else "enable"
        var last = "not tried"
        for (attempt in 1..TRIES) {
            val installed = packageSet(ctx, "")
            val before = packageSet(ctx, "-d")
            val wanted = if (off) PACKAGES else recorded(ctx)
            if (installed == null || before == null || wanted == null) {
                last = "root command failed"
            } else {
                val todo = wanted.filter { it in installed && !(off && it in before) }
                if (off && !record(ctx, todo)) {
                    last = "could not record the packages"
                } else if (todo.isEmpty()) {
                    return done(ctx, off)
                } else {
                    val r = RootShell.run(ctx, todo.joinToString("\n") { "pm $verb --user 0 $it 2>&1" }, 15_000)
                    val dis = packageSet(ctx, "-d")
                    last = when {
                        !r.success -> r.content.ifBlank { "pm $verb failed" }.take(160)
                        dis == null -> "could not read the package state"
                        todo.all { (it in dis) == off } -> return done(ctx, off)
                        else -> "pm $verb did not change " + todo.filter { (it in dis) != off }.joinToString(",") + ": " + r.content.trim().take(120)
                    }
                }
            }
            if (attempt < TRIES) {
                try { Thread.sleep(RETRY_MS) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); break }
            }
        }
        LogCatcher.log("WARNING", "FotaGuard", "Could not ${if (off) "disable" else "re-enable"} FOTA after $TRIES tries: $last")
        return Result(false, last)
    }

    private fun done(ctx: Context, off: Boolean): Result {
        if (!off) RootShell.run(ctx, "rm -f $RECORD", 8_000)
        return Result(true, "")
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
