package com.matchi.tool

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SambaHookTest {
    private val stock = "#!/system/bin/sh\nwhile true; do\n  sleep 30\ndone\n"
    private val good = "a".repeat(64)
    private val loop = "echo loop\n"
    private val lsha = SambaHook.sha256("echo loop\n")

    private fun sh(script: String, path: String? = null): String {
        val pb = ProcessBuilder("sh", "-c", script).redirectErrorStream(true)
        if (path != null) pb.environment()["PATH"] = path + ":" + System.getenv("PATH")
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return out.trim()
    }

    private fun tmp(): File = Files.createTempDirectory("hook").toFile()

    private fun hookSh(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            for (rel in listOf("app/src/main/assets/bin/hook.sh", "src/main/assets/bin/hook.sh")) {
                val f = File(dir, rel)
                if (f.isFile) return f
            }
            dir = dir.parentFile
        }
        throw AssertionError("hook.sh not found")
    }

    private class Fake(val st: String, val conf: String?) {
        val calls = mutableListOf<String>()
        var failWrite = false
        fun run(s: String): ShellResult {
            calls += s
            return when {
                s.contains("h_uid") -> ShellResult(true, st)
                s.startsWith("echo MATCHI_BEGIN") -> ShellResult(true, if (conf == null) "" else "MATCHI_BEGIN\n$conf\nMATCHI_END\n")
                s.contains("matchi.tmp") -> ShellResult(true, if (failWrite) "ERR sh -n rejected it" else "OK")
                else -> ShellResult(true, "OK")
            }
        }
    }

    private val rootSt = "h_uid=0\nh_sh=1\nh_block=0\nh_hook=0\nh_sha=\nh_loop=0\nh_lsha=\nh_run=0\n"

    @Test fun blockHoldsOneLineThatRunsTheHook() {
        val b = SambaHook.block()
        val l = b.trimEnd().split("\n")
        assertEquals(3, l.size)
        assertEquals("# MatchiTOOL begin", l[0])
        assertEquals("# MatchiTOOL end", l[2])
        assertTrue(l[1].contains("/data/local/matchitool/hook.sh"))
        assertEquals(2, Regex("hook\\.sh").findAll(l[1]).count())
    }

    @Test fun blockParsesInSh() {
        val f = File(tmp(), "b.sh")
        f.writeText(SambaHook.block())
        assertEquals("", sh("sh -n '${f.path}' 2>&1"))
    }

    @Test fun onAppendsTheBlockAndKeepsOtherLines() {
        val e = SambaHook.apply(stock, true)
        assertNull(e.error)
        assertTrue(e.text!!.startsWith(stock))
        assertEquals(stock, SambaShares.strip(e.text!!))
    }

    @Test fun onTwiceStaysOneBlockAndOffRemovesIt() {
        val a = SambaHook.apply(stock, true).text!!
        val b = SambaHook.apply(a, true).text!!
        assertEquals(1, b.split("\n").count { it == SambaShares.BEGIN })
        assertEquals(a, b)
        assertEquals(stock, SambaHook.apply(b, false).text)
    }

    @Test fun missingFinalNewlineIsAddedBeforeTheBlock() {
        val e = SambaHook.apply("echo a", true)
        assertTrue(e.text!!.startsWith("echo a\n# MatchiTOOL begin\n"))
    }

    @Test fun unbalancedMarkersAreRejected() {
        val bad = stock + "# MatchiTOOL begin\n"
        assertEquals("Markers unbalanced", SambaHook.apply(bad, true).error)
        assertEquals("Markers unbalanced", SambaHook.apply(bad, false).error)
        assertEquals("Markers unbalanced", SambaHook.check(stock + "# MatchiTOOL end\n"))
        assertEquals("More than one block", SambaHook.check(SambaHook.block() + SambaHook.block()))
        assertNull(SambaHook.check(stock))
    }

    @Test fun onlyTheThreeJobsPass() {
        assertEquals(SambaHook.Job.MOUNTS_ON, SambaHook.parse("job=mounts_on\n")!!.job)
        assertEquals(SambaHook.Job.MOUNTS_OFF, SambaHook.parse("job=mounts_off\n")!!.job)
        val p = SambaHook.parse("job=install_apk\napk=pending.apk\nsha=$good\n")!!
        assertEquals(SambaHook.Job.INSTALL_APK, p.job)
        assertEquals(good, p.sha)
        assertEquals(listOf("install_apk", "mounts_off", "mounts_on"), SambaHook.Job.values().map { it.id }.sorted())
    }

    @Test fun unknownAndBadJobsAreRefused() {
        for (t in listOf("", "job=\n", "job=reboot\n", "job=mounts_on;id\n", "job=MOUNTS_ON\n", "rm -rf /\n", "mounts_on\n", "job= mounts_on\n"))
            assertNull(t, SambaHook.parse(t))
        assertNull(SambaHook.parse("job=mounts_on\n" + "#".repeat(600)))
    }

    @Test fun installJobNeedsTheFixedNameAndAGoodSha() {
        assertNull(SambaHook.parse("job=install_apk\n"))
        assertNull(SambaHook.parse("job=install_apk\napk=pending.apk\n"))
        assertNull(SambaHook.parse("job=install_apk\nsha=$good\n"))
        assertNull(SambaHook.parse("job=install_apk\napk=../pending.apk\nsha=$good\n"))
        assertNull(SambaHook.parse("job=install_apk\napk=other.apk\nsha=$good\n"))
        for (s in listOf("", "xyz", "A".repeat(64), "a".repeat(63), "a".repeat(65), "g".repeat(64)))
            assertNull(s, SambaHook.parse("job=install_apk\napk=pending.apk\nsha=$s\n"))
    }

    @Test fun jobTextRoundTrips() {
        for (j in listOf(SambaHook.Job.MOUNTS_ON, SambaHook.Job.MOUNTS_OFF)) assertEquals(j, SambaHook.parse(SambaHook.jobText(j))!!.job)
        val t = SambaHook.jobText(SambaHook.Job.INSTALL_APK, good)
        assertEquals(good, SambaHook.parse(t)!!.sha)
    }

    @Test fun installJobWithABadShaIsNotWritten() {
        var failed = false
        try { SambaHook.jobText(SambaHook.Job.INSTALL_APK, "nope") } catch (e: IllegalArgumentException) { failed = true }
        assertTrue(failed)
        failed = false
        try { SambaHook.jobText(SambaHook.Job.INSTALL_APK, null) } catch (e: IllegalArgumentException) { failed = true }
        assertTrue(failed)
    }

    @Test fun submitWritesOneJobFileAndNoTempFile() {
        val d = tmp()
        val id = SambaHook.submit(d, SambaHook.Job.MOUNTS_ON)
        val f = File(SambaHook.jobsDir(d), "$id.job")
        assertTrue(f.isFile)
        assertEquals(SambaHook.Job.MOUNTS_ON, SambaHook.parse(f.readText())!!.job)
        assertEquals(listOf("$id.job"), SambaHook.jobsDir(d).list()!!.toList())
    }

    @Test fun submitIdsAreUniqueAndNumeric() {
        val d = tmp()
        val ids = (1..5).map { SambaHook.submit(d, SambaHook.Job.MOUNTS_OFF) }
        assertEquals(5, ids.toSet().size)
        assertTrue(ids.all { it.all { c -> c.isDigit() } })
    }

    @Test fun submitStopsAtTheCap() {
        val d = tmp()
        repeat(SambaHook.MAX_JOBS) { SambaHook.submit(d, SambaHook.Job.MOUNTS_ON) }
        var failed = false
        try { SambaHook.submit(d, SambaHook.Job.MOUNTS_ON) } catch (e: IllegalStateException) { failed = true }
        assertTrue(failed)
    }

    @Test fun stageApkCopiesAndReturnsTheHash() {
        val d = tmp()
        val src = File(d, "in.apk")
        src.writeBytes(ByteArray(300_000) { (it % 251).toByte() })
        val sha = SambaHook.stageApk(d, src)
        val out = File(SambaHook.hookDir(d), SambaHook.APK_NAME)
        assertEquals(src.readBytes().toList(), out.readBytes().toList())
        assertEquals(SambaHook.sha256(src), sha)
        assertTrue(SambaHook.validSha(sha))
        assertFalse(File(SambaHook.hookDir(d), "pending.apk.tmp").exists())
        src.writeBytes(byteArrayOf(1, 2, 3))
        assertNotEquals(sha, SambaHook.stageApk(d, src))
        assertEquals(3L, out.length())
    }

    @Test fun sha256KnownValues() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", SambaHook.sha256(""))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", SambaHook.sha256("abc"))
    }

    @Test fun resultsReadOnlyForNumericIds() {
        val d = tmp()
        val jobs = SambaHook.jobsDir(d); jobs.mkdirs()
        File(jobs, "12.res").writeText("ok\n")
        File(jobs, "15.res").writeText("err sha mismatch\n")
        assertEquals("ok", SambaHook.result(d, "12"))
        assertNull(SambaHook.result(d, "13"))
        assertNull(SambaHook.result(d, "../12"))
        assertNull(SambaHook.result(d, "12.res"))
        assertEquals("err sha mismatch", SambaHook.lastResult(d))
        assertEquals("", SambaHook.lastResult(tmp()))
    }

    @Test fun clearJobsRemovesTheFolder() {
        val d = tmp()
        SambaHook.submit(d, SambaHook.Job.MOUNTS_ON)
        SambaHook.stageApk(d, File(d, "x").also { it.writeText("x") })
        SambaHook.clearJobs(d)
        assertFalse(SambaHook.hookDir(d).exists())
    }

    @Test fun statusScriptReadsTheFiles() {
        val d = tmp()
        val s = File(d, "samba.sh"); s.writeText(stock + SambaHook.block())
        val h = File(d, "hook.sh"); h.writeText("echo hi\n")
        val l = File(d, "matchi_samba.sh"); l.writeText(loop)
        val pid = File(d, "samba_loop.pid")
        val script = SambaHook.statusScript().replace(SambaHook.SAMBA_SH, s.path).replace(SambaHook.HOOK_SH, h.path).replace(SambaHook.LOOP_SH, l.path).replace(SambaHook.PID, pid.path)
        val st = SambaHook.parseStatus(sh(script))
        assertTrue(st.sh); assertTrue(st.hook); assertTrue(st.loop)
        assertEquals(1, st.block)
        assertEquals(sh("sha256sum '${h.path}' | cut -d' ' -f1"), st.sha)
        assertEquals(lsha, st.lsha)
        assertFalse(st.running)
        pid.writeText("999999\n")
        assertFalse(SambaHook.parseStatus(sh(script)).running)
        s.delete(); h.delete(); l.delete()
        val none = SambaHook.parseStatus(sh(script))
        assertFalse(none.sh); assertFalse(none.hook); assertFalse(none.loop); assertEquals(0, none.block); assertEquals("", none.lsha)
    }

    @Test fun parseStatusIgnoresShareKeys() {
        val st = SambaHook.parseStatus("uid=0\nblock=1\nh_uid=1000\nh_sh=1\n")
        assertFalse(st.root); assertEquals(0, st.block)
    }

    @Test fun isOnNeedsBlockHookLoopAndSameHashes() {
        val s = SambaHook.Status(true, true, 1, true, "x", true, lsha, true)
        assertTrue(SambaHook.isOn(s, "x", lsha))
        assertFalse(SambaHook.isOn(s, "y", lsha))
        assertFalse(SambaHook.isOn(s, "x", "z"))
        assertFalse(SambaHook.isOn(s.copy(block = 0), "x", lsha))
        assertFalse(SambaHook.isOn(s.copy(hook = false), "x", lsha))
        assertFalse(SambaHook.isOn(s.copy(block = 2), "x", lsha))
        assertFalse(SambaHook.isOn(s.copy(loop = false), "x", lsha))
        assertFalse(SambaHook.isOn(s.copy(running = false), "x", lsha))
    }

    @Test fun needsFixOnlyWhenWantedRootAndFileThere() {
        val off = SambaHook.Status(true, true, 0, false, "", false, "", false)
        assertTrue(SambaHook.needsFix(true, off, "x", lsha))
        assertFalse(SambaHook.needsFix(false, off, "x", lsha))
        assertFalse(SambaHook.needsFix(true, off.copy(root = false), "x", lsha))
        assertFalse(SambaHook.needsFix(true, off.copy(sh = false), "x", lsha))
        val on = SambaHook.Status(true, true, 1, true, "x", true, lsha, true)
        assertFalse(SambaHook.needsFix(true, on, "x", lsha))
        assertTrue(SambaHook.needsFix(true, on.copy(running = false), "x", lsha))
    }

    private fun local(script: String, d: File): String = script.replace(SambaHook.DIR, d.path).replace(SambaHook.LOOP_DIR, File(d, "sd").path)

    @Test fun installScriptWritesTheBodyLiterallyWithMode700() {
        val d = tmp()
        val body = "#!/system/bin/sh\necho \"\$HOME `id` 'q'\" \\n\n"
        assertEquals("OK", sh(local(SambaHook.installScript(body, loop), d)))
        val f = File(d, "hook.sh")
        assertEquals(body, f.readText())
        assertEquals("700", sh("stat -c %a '${f.path}'"))
        assertFalse(File(d, "hook.sh.tmp").exists())
    }

    @Test fun installScriptWritesTheLoopLiterallyWithMode755() {
        val d = tmp()
        val body = "#!/system/bin/sh\necho \"\$HOME `id` 'q'\" \\n\n"
        assertEquals("OK", sh(local(SambaHook.installScript("echo hook\n", body), d)))
        val f = File(d, "sd/matchi_samba.sh")
        assertEquals(body, f.readText())
        assertEquals("755", sh("stat -c %a '${f.path}'"))
        assertFalse(File(d, "sd/matchi_samba.sh.tmp").exists())
    }

    @Test fun installScriptRefusesACopyThatDoesNotMatch() {
        val d = tmp()
        val bin = tmp()
        File(bin, "sha256sum").writeText("#!/bin/sh\necho ${"0".repeat(64)}  x\n")
        File(bin, "sha256sum").setExecutable(true)
        assertEquals("ERR Hook copy failed", sh(local(SambaHook.installScript("echo a\n", loop), d), bin.path))
        assertFalse(File(d, "hook.sh").exists())
        assertFalse(File(d, "hook.sh.tmp").exists())
        assertFalse(File(d, "sd/matchi_samba.sh").exists())
    }

    @Test fun installScriptReplacesAnOldHookAndLoop() {
        val d = tmp()
        File(d, "hook.sh").writeText("old\n")
        File(d, "sd").mkdirs()
        File(d, "sd/matchi_samba.sh").writeText("old\n")
        assertEquals("OK", sh(local(SambaHook.installScript("new\n", "newer\n"), d)))
        assertEquals("new\n", File(d, "hook.sh").readText())
        assertEquals("newer\n", File(d, "sd/matchi_samba.sh").readText())
    }

    @Test fun installScriptRefusesTheHereDocMarkers() {
        var failed = 0
        try { SambaHook.installScript("a\nMATCHI_HOOK_EOF\nb\n", loop) } catch (e: IllegalArgumentException) { failed++ }
        try { SambaHook.installScript("echo hook\n", "a\nMATCHI_LOOP_EOF\nb\n") } catch (e: IllegalArgumentException) { failed++ }
        assertEquals(2, failed)
    }

    @Test fun removeScriptDeletesTheHookFilesAndStopsTheLoop() {
        val d = tmp()
        for (n in listOf("hook.sh", "hook.sh.tmp", "hook.log", "samba_loop.pid")) File(d, n).writeText("x")
        File(d, "sd").mkdirs()
        for (n in listOf("matchi_samba.sh", "matchi_samba.sh.tmp")) File(d, "sd/$n").writeText("x")
        File(d, "hooktmp").mkdirs(); File(d, "hook.lock").mkdirs(); File(d, "keep.txt").writeText("k")
        assertEquals("OK", sh(local(SambaHook.removeScript(), d)))
        assertEquals(listOf("keep.txt", "sd"), d.list()!!.toList().sorted())
        assertEquals(0, File(d, "sd").list()!!.size)
    }

    @Test fun removeScriptKillsTheLoopFromThePidFile() {
        val d = tmp()
        val loopFile = File(d, "matchi_samba.sh")
        loopFile.writeText("#!/bin/sh\nsleep 30\n")
        val p = ProcessBuilder("sh", loopFile.path).start()
        val pid = Process::class.java.getMethod("pid").invoke(p).toString()
        File(d, "samba_loop.pid").writeText("$pid\n")
        assertEquals("OK", sh(local(SambaHook.removeScript(), d)))
        assertTrue(p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS))
        assertFalse(File(d, "samba_loop.pid").exists())
    }

    @Test fun setOnInstallsTheHookThenWritesTheBlock() {
        val f = Fake(rootSt, stock)
        val r = SambaHook.set(true, "echo hook\n", loop, f::run)
        assertTrue(r.ok)
        val inst = f.calls.indexOfFirst { it.contains("MATCHI_HOOK_EOF") }
        val write = f.calls.indexOfFirst { it.contains("matchi.tmp") && it.contains("MATCHI_EOF") }
        assertTrue(inst in 0 until write)
        assertTrue(f.calls[write].contains("# MatchiTOOL begin"))
        assertTrue(f.calls[write].contains("sh -n"))
        assertTrue(f.calls[write].contains(SambaHook.SAMBA_SH))
    }

    @Test fun setOnWithTheBlockAlreadyThereWritesNothing() {
        val f = Fake(rootSt, stock + SambaHook.block())
        assertTrue(SambaHook.set(true, "echo hook\n", loop, f::run).ok)
        assertTrue(f.calls.none { it.contains("MATCHI_EOF") })
    }

    @Test fun setOffRemovesTheBlockThenTheHookFile() {
        val f = Fake(rootSt.replace("h_block=0", "h_block=1"), stock + SambaHook.block())
        assertTrue(SambaHook.set(false, "echo hook\n", loop, f::run).ok)
        val write = f.calls.indexOfFirst { it.contains("MATCHI_EOF") }
        val rm = f.calls.indexOfFirst { it.startsWith("rm -f") && it.contains("hook.sh") }
        assertTrue(write in 0 until rm)
        assertFalse(f.calls[write].contains("# MatchiTOOL begin"))
        assertTrue(f.calls[write].contains(stock.trimEnd()))
    }

    @Test fun setWithoutRootChangesNothing() {
        val f = Fake("h_uid=2000\nh_sh=1\n", stock)
        val r = SambaHook.set(true, "echo hook\n", loop, f::run)
        assertEquals(SambaShares.NEEDS_ROOT, r.error)
        assertEquals(1, f.calls.size)
    }

    @Test fun setOnStopsWhenSambaShCannotBeCreated() {
        val calls = mutableListOf<String>()
        val r = SambaHook.set(true, "echo hook\n", loop) {
            calls += it
            ShellResult(true, if (it == SambaHook.createScript()) "ERR create failed" else "h_uid=0\nh_sh=0\n")
        }
        assertEquals("create failed", r.error)
        assertEquals(2, calls.size)
    }

    @Test fun setOnReportsNoSambaShWhenStillMissingAfterCreate() {
        val f = Fake("h_uid=0\nh_sh=0\n", null)
        assertEquals(SambaHook.NO_SH, SambaHook.set(true, "echo hook\n", loop, f::run).error)
        assertEquals(listOf(SambaHook.statusScript(), SambaHook.createScript(), SambaHook.statusScript()), f.calls)
    }

    @Test fun setOnCreatesAMissingSambaShThenInstalls() {
        val f = Fake(rootSt, stock)
        var created = false
        val r = SambaHook.set(true, "echo hook\n", loop) {
            if (it == SambaHook.createScript()) created = true
            if (it == SambaHook.statusScript() && !created) ShellResult(true, "h_uid=0\nh_sh=0\n") else f.run(it)
        }
        assertTrue(r.ok)
        assertTrue(created)
        assertTrue(f.calls.any { it.contains("MATCHI_HOOK_EOF") })
    }

    @Test fun createScriptMakesSambaShRootWritableOnly() {
        val s = SambaHook.createScript()
        assertTrue(s.contains("chmod 755 "))
        assertFalse(s.contains("777"))
    }

    @Test fun setOffWithoutSambaShCreatesNothing() {
        val f = Fake("h_uid=0\nh_sh=0\n", null)
        assertEquals(SambaHook.NO_SH, SambaHook.set(false, "echo hook\n", loop, f::run).error)
        assertEquals(1, f.calls.size)
    }

    @Test fun setWithUnreadableSambaShInstallsNothing() {
        val f = Fake(rootSt, null)
        assertEquals(SambaHook.NO_SH, SambaHook.set(true, "echo hook\n", loop, f::run).error)
        assertTrue(f.calls.none { it.contains("MATCHI_HOOK_EOF") })
    }

    @Test fun setWithBrokenMarkersChangesNothing() {
        val f = Fake(rootSt, stock + "# MatchiTOOL begin\n")
        assertEquals("Markers unbalanced", SambaHook.set(true, "echo hook\n", loop, f::run).error)
        assertTrue(f.calls.none { it.contains("MATCHI_HOOK_EOF") || it.contains("MATCHI_EOF") })
    }

    @Test fun failedWriteOnRemovesTheHookFileAgain() {
        val f = Fake(rootSt, stock)
        f.failWrite = true
        val r = SambaHook.set(true, "echo hook\n", loop, f::run)
        assertEquals("sh -n rejected it", r.error)
        assertTrue(f.calls.last().startsWith("rm -f"))
    }

    @Test fun reapplyDoesNothingWhenOffOrAlreadyRight() {
        val body = "echo hook\n"
        assertNull(SambaHook.reapply(false, body, loop, Fake(rootSt, stock)::run))
        val f = Fake("h_uid=0\nh_sh=1\nh_block=1\nh_hook=1\nh_sha=${SambaHook.sha256(body)}\nh_loop=1\nh_lsha=$lsha\nh_run=1\n", stock + SambaHook.block())
        assertTrue(SambaHook.reapply(true, body, loop, f::run)!!.ok)
        assertEquals(1, f.calls.size)
    }

    @Test fun reapplyWhileSkipsWhenTheSettingTurnedOffMeanwhile() {
        val f = Fake(rootSt, stock)
        assertNull(SambaHook.reapplyWhile({ false }, "echo hook\n", loop, f::run))
        assertTrue(f.calls.isEmpty())
    }

    @Test fun reapplyFixesAHookThatWasRebuilt() {
        val f = Fake(rootSt, stock)
        assertTrue(SambaHook.reapply(true, "echo hook\n", loop, f::run)!!.ok)
        assertTrue(f.calls.any { it.contains("MATCHI_EOF") })
    }

    @Test fun writeKeepsModeOfSambaShWithTheRealWriter() {
        val d = tmp()
        val f = File(d, "samba.sh"); f.writeText(stock)
        sh("chmod 750 '${f.path}'")
        val text = SambaHook.apply(stock, true).text!!
        assertEquals("OK", sh(SambaShares.writeScript(f.path, text, SambaShares.Check.SH, false)))
        assertEquals("750", sh("stat -c %a '${f.path}'"))
        assertEquals(text, f.readText())
        assertEquals("OK", sh(SambaShares.writeScript(f.path, SambaHook.apply(text, false).text!!, SambaShares.Check.SH, false)))
        assertEquals(stock, f.readText())
        assertTrue(File(d, "samba.sh.matchi.bak").isFile)
        assertEquals(stock, File(d, "samba.sh.matchi.bak").readText())
    }

    @Test fun hookShCoversTheFixedFoldersAndOnlyTheThreeJobs() {
        val t = hookSh().readText()
        for (s in SambaShares.SOURCES) {
            assertTrue(s.src, t.contains("mt ${s.src} \"${s.dir}\""))
            assertTrue(s.dir, t.contains("um \"${s.dir}\""))
        }
        val cases = Regex("^    ([a-z_*]+)\\) ", RegexOption.MULTILINE).findAll(t).map { it.groupValues[1] }.toList()
        assertEquals(listOf("mounts_on", "mounts_off", "install_apk", "*"), cases)
        assertEquals(SambaHook.Job.values().map { it.id }.sorted(), cases.filter { it != "*" }.sorted())
    }

    @Test fun hookShInstallsOnlyThePinnedNameWithPlainReplace() {
        val t = hookSh().readText()
        assertTrue(t.contains("pm install -r -S"))
        assertFalse(t.contains("pm install -r -d"))
        assertFalse(Regex("pm install [^\\n]*-d").containsMatchIn(t))
        assertTrue(t.contains("[ \"\$1\" = ${SambaHook.APK_NAME} ]"))
        assertTrue(t.contains("APP=/data/data/com.matchi.tool/files/hook"))
        assertTrue(t.contains("D=${SambaHook.DIR}"))
        assertFalse(t.contains("eval "))
    }

    @Test fun hookShParses() {
        assertEquals("", sh("sh -n '${hookSh().path}' 2>&1"))
    }

    @Test fun hookShHasNoCommandRunnerForJobText() {
        val t = hookSh().readText()
        assertFalse(t.contains("eval"))
        assertFalse(Regex("\\$\\(\\s*\\$(job|apk|sha|k|v)\\b").containsMatchIn(t))
        assertNotNull(Regex("case \"\\\$job\" in").find(t))
    }

    private fun loopSh(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            for (rel in listOf("app/src/main/assets/bin/matchi_samba.sh", "src/main/assets/bin/matchi_samba.sh")) {
                val f = File(dir, rel)
                if (f.isFile) return f
            }
            dir = dir.parentFile
        }
        throw AssertionError("matchi_samba.sh not found")
    }

    @Test fun loopShParses() {
        assertEquals("", sh("sh -n '${loopSh().path}' 2>&1"))
    }

    @Test fun loopShUsesTheFixedPathsAndOnlyRunsSambaShWithTheBlock() {
        val t = loopSh().readText()
        assertTrue(t.contains("S=\${MS_SAMBA:-${SambaHook.SAMBA_SH}}"))
        assertTrue(t.contains("H=\${MS_HOOK:-${SambaHook.HOOK_SH}}"))
        assertTrue(t.contains("P=\${MS_PID:-${SambaHook.PID}}"))
        assertTrue(t.contains("Q=\${MS_SELF:-${SambaHook.LOOP_SH}}"))
        assertTrue(t.contains("grep -q '^${SambaShares.BEGIN}' \"\$S\""))
        assertTrue(t.contains("[ ! -L \"\$S\" ]"))
        assertFalse(t.contains("eval"))
    }
}
