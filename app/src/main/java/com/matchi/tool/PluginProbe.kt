package com.matchi.tool

internal fun quotedList(paths: List<String>) = paths.joinToString(" ") { "'$it'" }

internal class ProbeCacheImpl(private val ttlMs: Long = 10_000, private val clock: () -> Long = System::currentTimeMillis) {
    private var key = ""; private var at = 0L; private var res: ShellResult? = null
    @Synchronized fun get(k: String, run: () -> ShellResult): ShellResult {
        val r = res
        if (r != null && k == key && clock() - at < ttlMs && r.success) return r
        val n = run(); key = k; at = clock(); res = n; return n
    }
    @Synchronized fun clear() { res = null }
}

internal val ProbeCache = ProbeCacheImpl()

internal fun probeScript(paths: List<String>) =
    "T=; command -v timeout >/dev/null 2>&1 && T='timeout 8'; " +
    "for p in ${quotedList(paths)}; do if [ -e \"\$p\" ] || [ -L \"\$p\" ]; then " +
    "echo \"EXISTS \$(\$T du -skx -- \"\$p\" 2>/dev/null | cut -f1) \$p\"; fi; done; true"
