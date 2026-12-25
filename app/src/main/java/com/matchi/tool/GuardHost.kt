package com.matchi.tool

object GuardHost {
    const val BINARY = "matchi-guard"

    const val INTERVAL_S = 10
    val INTERVALS = listOf(1, 5, 10)
    fun validInterval(n: Int): Boolean = n in INTERVALS

    val ACTIONS = listOf("throttle", "freeze", "kill")
    const val ACTION_DEFAULT = "kill"
    fun validAction(a: String): Boolean = a in ACTIONS

    const val RUNAWAY_PCT = 90
    const val RUNAWAY_SECS = 30
    const val KILL_AFTER_S = 30

    const val STALE_INTERVALS = 3

    const val REPORT_DIR = "guard"
    const val REPORT_NAME = "report.json"

    const val REPORT_MAX = 64 * 1024

    fun reportPath(dir: String): String = "$dir/$REPORT_DIR/$REPORT_NAME"

    fun startScript(dir: String, interval: Int = INTERVAL_S, action: String = "throttle", runaway: Boolean = false): String? {
        if (!LiveEngine.pathIsSafe(dir) || !validInterval(interval) || !validAction(action)) return null
        val extra = (if (action != "throttle") " --action $action --kill-after $KILL_AFTER_S" else "") +
            (if (runaway) " --runaway $RUNAWAY_PCT --runaway-secs $RUNAWAY_SECS" else "")
        val g = "$dir/$BINARY"
        return listOf(
            stopLines(dir),
            "rm -f '${reportPath(dir)}'",
            "if command -v setsid >/dev/null 2>&1; then S=setsid; else S=; fi",
            "\$S nohup '$g' watch --interval $interval --report '${reportPath(dir)}'$extra </dev/null >/dev/null 2>&1 &",
            "P=\$!; sleep 1",
            "[ -d /proc/\$P ] && ! grep -q '^State:.*Z' /proc/\$P/status 2>/dev/null || { echo 'matchi-guard exited at once'; exit 1; }",
            "echo started",
        ).joinToString("\n")
    }

    fun stopScript(dir: String): String? {
        if (!LiveEngine.pathIsSafe(dir)) return null
        return stopLines(dir) + "\necho stopped"
    }

    private fun stopLines(dir: String): String {
        val g = "$dir/$BINARY"
        return "ps -A -o PID,ARGS 2>/dev/null | while read -r p a; do case \"\$p\" in ''|*[!0-9]*) continue ;; esac; " +
            "case \"\$a\" in '$g watch '*|'$BINARY watch '*'--report ${reportPath(dir)}'*) kill \"\$p\" 2>/dev/null ;; esac; done"
    }

    fun fresh(ts: Long, now: Long, intervalS: Int = INTERVAL_S): Boolean =
        ts > 0 && now - ts <= intervalS.toLong() * STALE_INTERVALS + 5
}
