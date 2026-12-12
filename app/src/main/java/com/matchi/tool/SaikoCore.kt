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
        fun stopListener(): Outcome
        fun log(level: String, message: String)
        fun lockSoon() {}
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

    fun rearm(o: Ops) {
        if (!tryExclusive { rearmLocked(o) }) o.log("INFO", "Re-arm skipped: enable or disable is running")
    }

    private fun rearmLocked(o: Ops) {
        if (!o.wanted()) return
        if (o.active()) {
            if (!o.lock()) o.log("WARNING", "Samba config is not locked, will retry")
            return
        }
        val staged = o.stage()
        if (!staged.ok) {
            o.log("WARNING", "Re-arm stopped, no connection started: ${staged.message}")
            return
        }
        o.connect()
        o.lockSoon()
    }

    // Lock the config once the socket is up. A disable always wins.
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
        if (!o.active()) return Outcome(true, "Root bootstrap disabled.")
        val stopped = o.stopListener()
        if (!stopped.ok) {
            return Outcome(false, "Samba config restored, but the root listener did not stop: ${stopped.message}. Run disable again.")
        }
        return Outcome(true, "Root bootstrap disabled.")
    }

    // Kill only if boot id matches and the process is socat.
    fun cleanupScript(pidFile: String, bootFile: String, sockFile: String): String = """
        pf=${SmbConf.q(pidFile)}; bf=${SmbConf.q(bootFile)}; sk=${SmbConf.q(sockFile)}
        pid=§(cat "§pf" 2>/dev/null); case "§pid" in ''|*[!0-9]*) pid= ;; esac
        old=§(cat "§bf" 2>/dev/null); case "§old" in ''|*[!0-9]*) old= ;; esac
        up=§(cut -d. -f1 /proc/uptime 2>/dev/null); now=§(date +%s 2>/dev/null)
        cur=; [ -n "§up" ] && [ -n "§now" ] && cur=§((now - up))
        same=0
        if [ -n "§cur" ] && [ -n "§old" ]; then d=§((cur - old)); [ "§d" -lt 0 ] && d=§((0 - d)); [ "§d" -le 10 ] && same=1; fi
        if [ -n "§pid" ] && [ "§same" = 1 ] && kill -0 "§pid" 2>/dev/null && [ "§(cat "/proc/§pid/comm" 2>/dev/null)" = socat ]; then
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
