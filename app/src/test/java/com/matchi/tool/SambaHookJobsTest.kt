package com.matchi.tool

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SambaHookJobsTest {
    private fun tmp(): File = Files.createTempDirectory("hookjobs").toFile()

    private fun apk(d: File, name: String, text: String): File = File(d, name).also { it.writeText(text) }

    private fun pending(d: File): File = File(SambaHook.hookDir(d), SambaHook.APK_NAME)

    private fun leftovers(dir: File): List<String> = dir.list()?.filter { it.endsWith(".tmp") }.orEmpty()

    private fun failingMove(): (File, File) -> Unit = { _, _ -> throw IOException("disk full") }

    private fun race(n: Int, work: (Int) -> Unit) {
        val start = CountDownLatch(1)
        val done = CountDownLatch(n)
        repeat(n) { i ->
            Thread {
                start.await()
                try { work(i) } finally { done.countDown() }
            }.start()
        }
        start.countDown()
        assertTrue(done.await(30, TimeUnit.SECONDS))
    }

    // submit

    @Test fun concurrentSubmitsNeverDuplicateOrLeavePartialJobs() {
        val d = tmp()
        val ids = Collections.synchronizedList(mutableListOf<String>())
        race(16) { ids += SambaHook.submit(d, SambaHook.Job.MOUNTS_ON) }
        assertEquals(16, ids.toSet().size)
        val dir = SambaHook.jobsDir(d)
        assertEquals(ids.map { "$it.job" }.toSet(), dir.list()!!.toSet())
        dir.listFiles()!!.forEach { assertNotNull(it.name, SambaHook.parse(it.readText())) }
    }

    @Test fun concurrentSubmitsStopAtTheCapExactly() {
        val d = tmp()
        val ok = Collections.synchronizedList(mutableListOf<String>())
        val refused = Collections.synchronizedList(mutableListOf<String>())
        race(SambaHook.MAX_JOBS * 2) {
            try { ok += SambaHook.submit(d, SambaHook.Job.MOUNTS_OFF) } catch (e: IllegalStateException) { refused += e.message.orEmpty() }
        }
        assertEquals(SambaHook.MAX_JOBS, ok.size)
        assertEquals(SambaHook.MAX_JOBS, refused.size)
        assertTrue(refused.all { it == "Too many jobs" })
        assertEquals(SambaHook.MAX_JOBS, SambaHook.jobsDir(d).list()!!.count { it.endsWith(".job") })
        assertEquals(emptyList<String>(), leftovers(SambaHook.jobsDir(d)))
    }

    @Test fun failedRenameLeavesNoJobAndNoTempFile() {
        val d = tmp()
        var failed: String? = null
        try { SambaHook.submit(d, SambaHook.Job.MOUNTS_ON, move = failingMove()) } catch (e: IllegalStateException) { failed = e.message }
        assertTrue(failed, failed != null && failed.startsWith("Could not write the job"))
        assertEquals(emptyList<String>(), SambaHook.jobsDir(d).list()!!.toList())
    }

    @Test fun submitWorksAgainAfterAFailedRename() {
        val d = tmp()
        try { SambaHook.submit(d, SambaHook.Job.MOUNTS_ON, move = failingMove()) } catch (e: IllegalStateException) { }
        val id = SambaHook.submit(d, SambaHook.Job.MOUNTS_ON)
        assertEquals(listOf("$id.job"), SambaHook.jobsDir(d).list()!!.toList())
    }

    @Test fun submitSweepsTempFilesLeftByACrash() {
        val d = tmp()
        val dir = SambaHook.jobsDir(d); dir.mkdirs()
        File(dir, "123.tmp").writeText("job=install_apk\napk=pending.apk\nsha=")
        val id = SambaHook.submit(d, SambaHook.Job.MOUNTS_ON)
        assertEquals(listOf("$id.job"), dir.list()!!.toList())
    }

    @Test fun jobAppearsOnlyAfterTheTempIsComplete() {
        val d = tmp()
        var seen: String? = null
        val check: (File, File) -> Unit = { from, to ->
            assertFalse(to.exists())
            seen = from.readText()
            SambaHook.atomicMove(from, to)
        }
        val id = SambaHook.submit(d, SambaHook.Job.MOUNTS_ON, move = check)
        assertEquals("job=mounts_on\n", seen)
        assertEquals("job=mounts_on\n", File(SambaHook.jobsDir(d), "$id.job").readText())
    }

    // stageApk

    @Test fun failedRenameKeepsTheOldApkAndDeletesTheTemp() {
        val d = tmp()
        SambaHook.stageApk(d, apk(d, "old.apk", "old"))
        var failed: String? = null
        try { SambaHook.stageApk(d, apk(d, "new.apk", "new"), failingMove()) } catch (e: IllegalStateException) { failed = e.message }
        assertTrue(failed, failed != null && failed.startsWith("Could not stage the APK"))
        assertEquals("old", pending(d).readText())
        assertEquals(emptyList<String>(), leftovers(SambaHook.hookDir(d)))
    }

    @Test fun missingSourceKeepsTheOldApkAndLeavesNoTemp() {
        val d = tmp()
        SambaHook.stageApk(d, apk(d, "old.apk", "old"))
        var failed = false
        try { SambaHook.stageApk(d, File(d, "missing.apk")) } catch (e: IOException) { failed = true }
        assertTrue(failed)
        assertEquals("old", pending(d).readText())
        assertEquals(emptyList<String>(), leftovers(SambaHook.hookDir(d)))
    }

    @Test fun oldApkIsStillThereWhenTheRenameRuns() {
        val d = tmp()
        SambaHook.stageApk(d, apk(d, "old.apk", "old"))
        var presentAtMove = false
        var tempHash = ""
        val sha = SambaHook.stageApk(d, apk(d, "new.apk", "new")) { from, to ->
            presentAtMove = to.isFile && to.readText() == "old"
            tempHash = SambaHook.sha256(from)
            SambaHook.atomicMove(from, to)
        }
        assertTrue(presentAtMove)
        assertEquals(tempHash, sha)
        assertEquals(sha, SambaHook.sha256(pending(d)))
        assertEquals("new", pending(d).readText())
    }

    @Test fun stageApkSweepsOldTempFiles() {
        val d = tmp()
        val dir = SambaHook.hookDir(d); dir.mkdirs()
        File(dir, "pending.apk.old.tmp").writeText("partial")
        SambaHook.stageApk(d, apk(d, "a.apk", "a"))
        assertEquals(emptyList<String>(), leftovers(dir))
    }

    @Test fun concurrentStagesNeverMixFiles() {
        val d = tmp()
        val hashes = Collections.synchronizedMap(mutableMapOf<Int, String>())
        val srcs = (0 until 6).map { i -> apk(d, "s$i.apk", "content-$i-".repeat(5000 + i)) }
        race(6) { i -> hashes[i] = SambaHook.stageApk(d, srcs[i]) }
        srcs.forEachIndexed { i, f -> assertEquals(SambaHook.sha256(f), hashes[i]) }
        assertTrue(srcs.any { it.readText() == pending(d).readText() })
        assertEquals(emptyList<String>(), leftovers(SambaHook.hookDir(d)))
    }
}
