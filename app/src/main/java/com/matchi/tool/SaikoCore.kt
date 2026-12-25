package com.matchi.tool

import java.util.concurrent.locks.ReentrantLock

// SaikoRoot logic without Android classes, for unit tests.
object SaikoCore {
    data class Outcome(val ok: Boolean, val message: String)

    interface Ops {
        fun wanted(): Boolean
        fun setWanted(v: Boolean)
        fun active(): Boolean
        fun socketFileExists(): Boolean
        fun stage(): Outcome
        fun unstage(): Outcome
        fun lock(): Boolean
        fun connect()
        fun waitActive(ms: Long): Boolean
        fun restoreFota(): Boolean
        fun stopListener(): Outcome
        fun log(level: String, message: String)
        fun lockSoon() {}
        fun onError(message: String) {}
        fun onHealthy() {}
        // True if the socket is not locked down (mode 777).
        fun socketOpen(): Boolean = false
        // Replace an open listener with a locked one.
        fun hardenSocket() {}
    }

    private const val STALE_WAIT_MS = 10_000L
    const val LOCK_FOLLOW_MS = 20_000L
    const val LOCK_POLL_MS = 500L
    private val busy = ReentrantLock()

    // enable/disable wait here; rearm skips, so it cannot undo a disable.
    fun <T> exclusive(block: () -> T): T {
        busy.lock()
        try { return block() } finally { busy.unlock() }
    }

    fun tryExclusive(block: () -> Unit): Boolean {
        if (!busy.tryLock()) return false
        try { block() } finally { busy.unlock() }
        return true
    }

    enum class Rearm { IDLE, HEALTHY, WAITING, BLOCKED }

    fun rearm(o: Ops): Rearm {
        var result = Rearm.IDLE
        if (!tryExclusive { result = rearmLocked(o) }) o.log("INFO", "Re-arm skipped: enable or disable is running")
        return result
    }

    private fun rearmLocked(o: Ops): Rearm {
        if (!o.wanted()) { o.onHealthy(); return Rearm.IDLE }
        if (o.active()) {
            var healthy = true
            if (o.socketOpen()) {
                o.log("WARNING", "Root socket is not locked down, replacing the listener")
                val fresh = o.stage()
                if (fresh.ok) { o.hardenSocket(); o.lockSoon(); o.onHealthy(); return Rearm.HEALTHY }
                o.log("WARNING", "Could not re-stage the bootstrap: ${fresh.message}")
                o.onError("Could not restart the root listener: ${fresh.message}")
                healthy = false
            }
            if (!o.lock()) {
                o.log("WARNING", "Samba config is not locked, will retry")
                o.onError("Samba config is not locked")
            } else if (healthy) o.onHealthy()
            return Rearm.HEALTHY
        }
        val staged = o.stage()
        if (!staged.ok) {
            o.log("WARNING", "Re-arm stopped, no connection started: ${staged.message}")
            o.onError("Re-arm could not stage the bootstrap: ${staged.message}")
            return Rearm.BLOCKED
        }
        o.connect()
        o.lockSoon()
        return Rearm.WAITING
    }

    class RearmPacer(private val slowS: Long = 30, private val fastS: Long = 5, private val maxFast: Int = 6) {
        private var fast = 0

        fun next(r: Rearm, log: (String) -> Unit): Long {
            when (r) {
                Rearm.WAITING -> {
                    if (fast >= maxFast) {
                        if (fast == maxFast) { fast++; log("Root still not active after $maxFast quick retries, re-arm back to every $slowS s") }
                        return slowS
                    }
                    if (fast == 0) log("Root not active yet, re-arm retries every $fastS s")
                    fast++
                    return fastS
                }
                Rearm.HEALTHY -> {
                    if (fast > 0) log("Root active again, re-arm back to every $slowS s")
                    fast = 0
                }
                Rearm.IDLE -> fast = 0
                Rearm.BLOCKED -> {}
            }
            return slowS
        }
    }

    // Lock the config once the socket is up. A disable always wins.
    fun rootCheck(success: Boolean, out: String): String? {
        val last = out.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
        if (success && last == "0") return null
        return "Root shell check failed: uid ${last ?: "unknown"}, expected 0"
    }

    fun followLock(o: Ops, waitMs: Long = LOCK_FOLLOW_MS, pollMs: Long = LOCK_POLL_MS): Boolean {
        val deadline = System.currentTimeMillis() + waitMs
        while (true) {
            if (!o.wanted()) return false
            if (o.active()) {
                var locked = false
                var ran = false
                tryExclusive {
                    ran = true
                    if (o.wanted() && o.active()) locked = o.lock()
                }
                if (ran) {
                    if (!locked && o.wanted()) o.log("WARNING", "Samba config not locked right after connect, the watchdog will retry")
                    return locked
                }
            }
            if (System.currentTimeMillis() >= deadline) return false
            try { Thread.sleep(pollMs) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return false }
        }
    }

    // Restore config first, then stop the listener. Failure stays retryable.
    fun disable(o: Ops): Outcome = exclusive { disableLocked(o) }

    private fun disableLocked(o: Ops): Outcome {
        if (o.socketFileExists() && !o.active()) {
            // Dead listener: reconnect so the restore can run.
            o.connect()
            o.waitActive(STALE_WAIT_MS)
        }
        val restored = o.unstage()
        if (!restored.ok) {
            return Outcome(false, "The bootstrap is still enabled because the Samba config was not restored. ${restored.message}")
        }
        o.setWanted(false)
        val done = "Root bootstrap disabled." + if (o.restoreFota()) "" else " FOTA is still disabled."
        if (!o.active()) return Outcome(true, done)
        val stopped = o.stopListener()
        if (!stopped.ok) {
            return Outcome(false, "Samba config restored, but the root listener did not stop: ${stopped.message}. Run disable again.")
        }
        return Outcome(true, done)
    }

    // Kill only if boot id matches and the process is a listener.
    fun cleanupScript(pidFile: String, bootFile: String, sockFile: String): String = """
        pf=${SmbConf.q(pidFile)}; bf=${SmbConf.q(bootFile)}; sk=${SmbConf.q(sockFile)}
        pid=§(cat "§pf" 2>/dev/null); case "§pid" in ''|*[!0-9]*) pid= ;; esac
        old=§(cat "§bf" 2>/dev/null); case "§old" in ''|*[!0-9]*) old= ;; esac
        up=§(cut -d. -f1 /proc/uptime 2>/dev/null); now=§(date +%s 2>/dev/null)
        cur=; [ -n "§up" ] && [ -n "§now" ] && cur=§((now - up))
        same=0
        if [ -n "§cur" ] && [ -n "§old" ]; then d=§((cur - old)); [ "§d" -lt 0 ] && d=§((0 - d)); [ "§d" -le 10 ] && same=1; fi
        if [ -n "§pid" ] && [ "§same" = 1 ] && kill -0 "§pid" 2>/dev/null && { c=§(cat "/proc/§pid/comm" 2>/dev/null); [ "§c" = saikorootd ] || [ "§c" = socat ]; }; then
            kill "§pid" 2>/dev/null
            i=0; while [ "§i" -lt 3 ] && kill -0 "§pid" 2>/dev/null; do sleep 1; i=§((i + 1)); done
            if kill -0 "§pid" 2>/dev/null; then kill -9 "§pid" 2>/dev/null; sleep 1; fi
            if kill -0 "§pid" 2>/dev/null; then echo "ERR Listener still running"; exit 1; fi
        fi
        rm -f "§pf" "§bf" "§sk"
        if [ -e "§sk" ]; then echo "ERR Could not remove the socket"; exit 1; fi
        sync
        echo OK
    """.trimIndent().replace("§", "$")
}
