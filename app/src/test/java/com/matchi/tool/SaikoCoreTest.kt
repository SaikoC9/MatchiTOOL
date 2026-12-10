package com.matchi.tool

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class SaikoCoreTest {
    private class Fake : SaikoCore.Ops {
        val calls = mutableListOf<String>()
        val logs = mutableListOf<String>()
        var want = true
        var live = false
        var sockExists = false
        var lockOk = true
        var stageResult = SaikoCore.Outcome(true, "staged")
        var unstageResult = SaikoCore.Outcome(true, "restored")
        var stopResult = SaikoCore.Outcome(true, "stopped")
        var onUnstage: () -> Unit = {}

        override fun wanted(): Boolean = want
        override fun setWanted(v: Boolean) { calls += "setWanted($v)"; want = v }
        override fun active(): Boolean = live
        override fun socketFileExists(): Boolean = sockExists
        override fun stage(): SaikoCore.Outcome { calls += "stage"; return stageResult }
        override fun unstage(): SaikoCore.Outcome { calls += "unstage"; onUnstage(); return unstageResult }
        override fun lock(): Boolean { calls += "lock"; return lockOk }
        override fun connect() { calls += "connect" }
        override fun waitActive(ms: Long): Boolean { calls += "waitActive"; return live }
        override fun stopListener(): SaikoCore.Outcome { calls += "stop"; return stopResult }
        override fun log(level: String, message: String) { logs += "$level $message" }
        override fun lockSoon() { calls += "lockSoon" }
    }

    // rearm

    @Test fun rearmDoesNothingWhenNotWanted() {
        val f = Fake().apply { want = false }
        SaikoCore.rearm(f)
        assertEquals(emptyList<String>(), f.calls)
    }

    @Test fun rearmWhenActiveOnlyRetriesTheLock() {
        val f = Fake().apply { live = true; lockOk = false }
        SaikoCore.rearm(f)
        assertEquals(listOf("lock"), f.calls)
        assertTrue(f.logs.single().contains("not locked"))
    }

    @Test fun rearmStopsWhenStagingFailsAndStartsNoConnection() {
        val f = Fake().apply { stageResult = SaikoCore.Outcome(false, "Write failed") }
        SaikoCore.rearm(f)
        assertEquals(listOf("stage"), f.calls)
        assertTrue(f.logs.single().contains("Write failed"))
    }

    @Test fun rearmConnectsAfterStaging() {
        val f = Fake()
        SaikoCore.rearm(f)
        assertEquals(listOf("stage", "connect", "lockSoon"), f.calls)
    }

    @Test fun rearmSkipsWhileDisableIsRunning() {
        val f = Fake()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        f.onUnstage = { inside.countDown(); release.await(5, TimeUnit.SECONDS) }
        val t = Thread { SaikoCore.disable(f) }
        t.start()
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        val other = Fake()
        SaikoCore.rearm(other)
        assertEquals(emptyList<String>(), other.calls)
        release.countDown()
        t.join(5000)
        assertEquals(listOf("unstage", "setWanted(false)"), f.calls)
    }

    // disable

    @Test fun failedRestoreKeepsWantedAndFailsVisibly() {
        val f = Fake().apply { live = true; unstageResult = SaikoCore.Outcome(false, "Read-back did not match; previous config kept") }
        val r = SaikoCore.disable(f)
        assertFalse(r.ok)
        assertTrue(r.message.contains("still enabled"))
        assertTrue(r.message.contains("previous config kept"))
        assertTrue(f.want)
        assertEquals(listOf("unstage"), f.calls)
    }

    @Test fun retryAfterFailedRestoreSucceeds() {
        val f = Fake().apply { unstageResult = SaikoCore.Outcome(false, "Write failed") }
        assertFalse(SaikoCore.disable(f).ok)
        assertTrue(f.want)
        f.unstageResult = SaikoCore.Outcome(true, "restored")
        val r = SaikoCore.disable(f)
        assertTrue(r.ok)
        assertFalse(f.want)
    }

    @Test fun noBlockCountsAsAlreadyDisabled() {
        val f = Fake()
        val r = SaikoCore.disable(f)
        assertTrue(r.ok)
        assertFalse(f.want)
        assertFalse(f.calls.contains("stop"))
    }

    @Test fun wantedTurnsFalseOnlyAfterRestoreAndBeforeTheListenerStops() {
        val f = Fake().apply { live = true }
        assertTrue(SaikoCore.disable(f).ok)
        assertEquals(listOf("unstage", "setWanted(false)", "stop"), f.calls)
    }

    @Test fun listenerThatWillNotStopFailsAndRetryStopsIt() {
        val f = Fake().apply { live = true; stopResult = SaikoCore.Outcome(false, "Listener still running") }
        val r = SaikoCore.disable(f)
        assertFalse(r.ok)
        assertTrue(r.message.contains("restored"))
        assertTrue(r.message.contains("Listener still running"))
        assertFalse(f.want)
        f.stopResult = SaikoCore.Outcome(true, "stopped")
        assertTrue(SaikoCore.disable(f).ok)
    }

    @Test fun staleSocketIsRevivedBeforeTheRestore() {
        val f = Fake().apply { sockExists = true; live = false }
        assertTrue(SaikoCore.disable(f).ok)
        assertEquals(listOf("connect", "waitActive", "unstage", "setWanted(false)"), f.calls)
    }

    @Test fun exclusiveIsReentrantAndTryFailsOnlyWhenAnotherThreadHoldsIt() {
        assertEquals(3, SaikoCore.exclusive { SaikoCore.exclusive { 3 } })
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val t = Thread { SaikoCore.exclusive { inside.countDown(); release.await(5, TimeUnit.SECONDS) } }
        t.start()
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        assertFalse(SaikoCore.tryExclusive { })
        release.countDown()
        t.join(5000)
        assertTrue(SaikoCore.tryExclusive { })
    }

    // cleanup script (real shell, real processes)

    private class Env {
        val dir: File = Files.createTempDirectory("saiko").toFile()
        val pid = File(dir, "x.pid")
        val boot = File(dir, "x.bootid")
        val sock = File(dir, "x.sock")
        val socat = File(dir, "socat")
        val other = File(dir, "other")
        val procs = mutableListOf<Process>()
        fun script() = SaikoCore.cleanupScript(pid.path, boot.path, sock.path)
        fun sh(s: String): String {
            val p = ProcessBuilder("sh", "-c", s).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            return out.trim()
        }
        fun curBoot(): Long = sh("echo \$(( \$(date +%s) - \$(cut -d. -f1 /proc/uptime) ))").toLong()
        fun start(bin: File): Process {
            val p = ProcessBuilder(bin.path, "30").start()
            procs += p
            return p
        }
        fun clean() { procs.forEach { it.destroyForcibly() }; dir.deleteRecursively() }
    }

    // android.jar has no Process.pid(); the test JVM does.
    private fun pidOf(p: Process): Long = Process::class.java.getMethod("pid").invoke(p) as Long

    private fun env(block: (Env) -> Unit) {
        assumeTrue(File("/proc/uptime").exists())
        val e = Env()
        try {
            val sleep = e.sh("command -v sleep")
            assumeTrue(sleep.isNotEmpty())
            File(sleep).copyTo(e.socat)
            File(sleep).copyTo(e.other)
            e.socat.setExecutable(true)
            e.other.setExecutable(true)
            val probe = e.start(e.socat)
            val comm = e.sh("cat /proc/${pidOf(probe)}/comm")
            probe.destroyForcibly()
            assumeTrue(comm == "socat")
            block(e)
        } finally { e.clean() }
    }

    private fun write(e: Env, p: Process, bootId: Long?) {
        e.pid.writeText("${pidOf(p)}\n")
        if (bootId != null) e.boot.writeText("$bootId\n")
        e.sock.writeText("")
    }

    @Test fun cleanupKillsTheSocatListenerOfThisBootAndClearsTheFiles() = env { e ->
        val p = e.start(e.socat)
        write(e, p, e.curBoot())
        assertEquals("OK", e.sh(e.script()).lines().last())
        assertTrue(p.waitFor(5, TimeUnit.SECONDS))
        assertFalse(e.pid.exists() || e.boot.exists() || e.sock.exists())
    }

    @Test fun cleanupNeverKillsAProcessThatIsNotSocat() = env { e ->
        val p = e.start(e.other)
        write(e, p, e.curBoot())
        assertEquals("OK", e.sh(e.script()).lines().last())
        assertTrue(p.isAlive)
        assertFalse(e.pid.exists() || e.boot.exists() || e.sock.exists())
    }

    @Test fun cleanupNeverTrustsAPidFromAnotherBoot() = env { e ->
        val p = e.start(e.socat)
        write(e, p, e.curBoot() - 99999)
        assertEquals("OK", e.sh(e.script()).lines().last())
        assertTrue(p.isAlive)
        assertFalse(e.pid.exists() || e.boot.exists() || e.sock.exists())
    }

    @Test fun cleanupWithoutABootIdKillsNothing() = env { e ->
        val p = e.start(e.socat)
        write(e, p, null)
        assertEquals("OK", e.sh(e.script()).lines().last())
        assertTrue(p.isAlive)
    }

    @Test fun cleanupIgnoresGarbageInThePidFileAndMissingFiles() = env { e ->
        e.pid.writeText("12abc\n")
        assertEquals("OK", e.sh(e.script()).lines().last())
        assertFalse(e.pid.exists())
        assertEquals("OK", e.sh(e.script()).lines().last())
    }

    // followLock: lock right after connect instead of waiting for the watchdog

    @Test fun followLockLocksAsSoonAsTheSocketIsUp() {
        val f = Fake()
        val t = Thread { Thread.sleep(150); f.live = true }
        t.start()
        assertTrue(SaikoCore.followLock(f, 5_000, 20))
        t.join()
        assertEquals(listOf("lock"), f.calls)
    }

    @Test fun followLockGivesUpWhenTheSocketNeverComesUp() {
        val f = Fake()
        assertFalse(SaikoCore.followLock(f, 150, 20))
        assertEquals(emptyList<String>(), f.calls)
    }

    @Test fun followLockDoesNotLockAfterADisable() {
        val f = Fake().apply { want = false; live = true }
        assertFalse(SaikoCore.followLock(f, 150, 20))
        assertEquals(emptyList<String>(), f.calls)
    }

    @Test fun followLockLeavesAFailedLockToTheWatchdog() {
        val f = Fake().apply { live = true; lockOk = false }
        assertFalse(SaikoCore.followLock(f, 500, 20))
        assertEquals(listOf("lock"), f.calls)
        assertTrue(f.logs.single().contains("watchdog"))
    }

    @Test fun followLockWaitsWhileEnableOrDisableIsRunning() {
        val f = Fake().apply { live = true }
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = Thread { SaikoCore.exclusive { inside.countDown(); release.await(5, TimeUnit.SECONDS) } }
        holder.start()
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        val r = booleanArrayOf(false)
        val t = Thread { r[0] = SaikoCore.followLock(f, 5_000, 20) }
        t.start()
        Thread.sleep(150)
        assertEquals(emptyList<String>(), f.calls)
        release.countDown()
        holder.join(); t.join()
        assertTrue(r[0])
        assertEquals(listOf("lock"), f.calls)
    }

    @Test fun followLockSkipsTheLockWhenDisableWinsTheRace() {
        val f = Fake().apply { live = true }
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = Thread { SaikoCore.exclusive { inside.countDown(); release.await(5, TimeUnit.SECONDS); f.want = false } }
        holder.start()
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        val r = booleanArrayOf(true)
        val t = Thread { r[0] = SaikoCore.followLock(f, 5_000, 20) }
        t.start()
        Thread.sleep(100)
        release.countDown()
        holder.join(); t.join()
        assertFalse(r[0])
        assertEquals(emptyList<String>(), f.calls)
    }
}
