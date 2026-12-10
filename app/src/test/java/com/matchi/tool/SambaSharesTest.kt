package com.matchi.tool

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SambaSharesTest {
    private val stock = "[global]\n    workgroup = SAMBA\n\n[F50]\n    path = /data/SAMBA_SHARE\n    guest ok = yes\n"
    private val stockNoGuest = "[global]\n    workgroup = SAMBA\n\n[docs]\n    path = /tmp\n"
    private val here: (String) -> Boolean = { true }

    private fun sh(script: String, path: String? = null): String {
        val pb = ProcessBuilder("sh", "-c", script).redirectErrorStream(true)
        if (path != null) pb.environment()["PATH"] = path + ":" + System.getenv("PATH")
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return out.trim()
    }

    private fun tmp(): File = Files.createTempDirectory("samba").toFile()

    private fun conf(dir: File, text: String, mode: String = "640"): File {
        val f = File(dir, "smb.conf")
        f.writeText(text)
        sh("chmod $mode '${f.path}'")
        return f
    }

    @Test fun blockIsReadOnlyByDefault() {
        val b = SambaShares.block(ro = true, guest = false)
        assertTrue(b.startsWith("# MatchiTOOL begin\n[MatchiTOOL]\n"))
        assertTrue(b.contains("read only = yes"))
        assertTrue(b.contains("path = /data/SAMBA_SHARE"))
        assertFalse(b.contains("guest"))
        assertTrue(b.endsWith("# MatchiTOOL end\n"))
    }

    @Test fun blockWritableAndGuestOnlyWhenAsked() {
        val b = SambaShares.block(ro = false, guest = true)
        assertTrue(b.contains("read only = no"))
        assertTrue(b.contains("guest ok = yes"))
    }

    @Test fun onAddsTheBlockAtTheEndAndKeepsOtherLines() {
        val e = SambaShares.apply(stock, on = true, ro = true, exists = here)
        assertNull(e.error)
        assertTrue(e.text!!.startsWith(stock))
        assertEquals(stock, SambaShares.strip(e.text!!))
    }

    @Test fun missingFinalNewlineIsAddedBeforeTheBlock() {
        val e = SambaShares.apply("[global]\n    a = b", on = true, ro = true, exists = here)
        assertTrue(e.text!!.startsWith("[global]\n    a = b\n# MatchiTOOL begin\n"))
        assertEquals("[global]\n    a = b\n", SambaShares.strip(e.text!!))
    }

    @Test fun onTwiceHoldsOneBlockAndRoSwitchReplacesIt() {
        val a = SambaShares.apply(stock, true, true, here).text!!
        val b = SambaShares.apply(a, true, false, here).text!!
        assertEquals(1, b.split("\n").count { it == SambaShares.BEGIN })
        assertTrue(b.contains("read only = no"))
        assertFalse(b.contains("read only = yes"))
        assertEquals(stock, SambaShares.strip(b))
    }

    @Test fun offRemovesTheBlockAndLeavesTheRest() {
        val on = SambaShares.apply(stock, true, true, here).text!!
        assertEquals(stock, SambaShares.apply(on, false, true, here).text)
    }

    @Test fun offWithoutBlockChangesNothing() {
        assertEquals(stock, SambaShares.apply(stock, false, true, here).text)
    }

    @Test fun unbalancedMarkersAreRejected() {
        val bad = stock + "# MatchiTOOL begin\n[MatchiTOOL]\n"
        assertEquals("Markers unbalanced", SambaShares.apply(bad, true, true, here).error)
        assertEquals("Markers unbalanced", SambaShares.apply(bad, false, true, here).error)
        assertEquals("Markers unbalanced", SambaShares.check(stock + "# MatchiTOOL end\n", here))
    }

    @Test fun shareNameInUseIsRejected() {
        val e = SambaShares.apply(stock + "\n[matchitool]\n    path = /tmp\n", true, true, here)
        assertEquals("Share name in use: MatchiTOOL", e.error)
    }

    @Test fun duplicateNamesAreCaught() {
        assertEquals("Duplicate share: f50", SambaShares.check(stock + "\n[f50]\n    path = /tmp\n", here))
    }

    @Test fun missingFolderIsRejected() {
        val e = SambaShares.apply(stock, true, true) { it != "/data/SAMBA_SHARE" }
        assertEquals("No folder: /data/SAMBA_SHARE", e.error)
        assertNull(e.text)
    }

    @Test fun guestFollowsTheStockConfig() {
        assertTrue(SambaShares.guestAllowed(stock))
        assertFalse(SambaShares.guestAllowed(stockNoGuest))
        assertTrue(SambaShares.apply(stock, true, true, here).text!!.contains("guest ok = yes"))
        assertFalse(SambaShares.apply(stockNoGuest, true, true, here).text!!.contains("guest ok"))
    }

    @Test fun guestInAnotherShareIsIgnored() {
        val conf = "[global]\n    workgroup = SAMBA\n\n[docs]\n    path = /tmp\n\n[other]\n    path = /tmp\n    guest ok = yes\n"
        assertFalse(SambaShares.guestAllowed(conf))
        assertFalse(SambaShares.apply(conf, true, true, here).text!!.substringAfter(SambaShares.BEGIN).contains("guest ok"))
    }

    @Test fun globalGuestIsTheDefaultForTheStockShare() {
        val conf = "[global]\n    guest ok = yes\n\n[docs]\n    path = /tmp\n"
        assertTrue(SambaShares.guestAllowed(conf))
    }

    @Test fun stockShareSettingBeatsTheGlobalDefault() {
        val conf = "[global]\n    guest ok = yes\n\n[docs]\n    path = /tmp\n    guest ok = no\n"
        assertFalse(SambaShares.guestAllowed(conf))
    }

    @Test fun guestParsingIgnoresCaseSpacingAndComments() {
        val on = "[GLOBAL]\n\n[F50]\n    # guest ok = no\n    Guest   OK = Yes\n"
        assertTrue(SambaShares.guestAllowed(on))
        val commented = "[global]\n\n[docs]\n    ; guest ok = yes\n    # public = yes\n"
        assertFalse(SambaShares.guestAllowed(commented))
        assertTrue(SambaShares.guestAllowed("[global]\n\n[docs]\n    public = true\n"))
    }

    @Test fun lastGuestLineInTheStockShareWins() {
        val conf = "[global]\n\n[docs]\n    guest ok = yes\n    guest ok = no\n"
        assertFalse(SambaShares.guestAllowed(conf))
    }

    @Test fun printerSectionsAreNotTheStockShare() {
        val conf = "[global]\n\n[printers]\n    guest ok = yes\n\n[docs]\n    path = /tmp\n"
        assertFalse(SambaShares.guestAllowed(conf))
    }

    @Test fun missingSectionsOrDirectivesMeanNoGuest() {
        assertFalse(SambaShares.guestAllowed(""))
        assertFalse(SambaShares.guestAllowed("guest ok = yes\n"))
        assertFalse(SambaShares.guestAllowed("[global]\n    workgroup = X\n"))
    }

    @Test fun ourOwnGuestLineDoesNotCountAsStock() {
        val on = SambaShares.apply(stock, true, true, here).text!!
        assertFalse(SambaShares.guestAllowed(SambaShares.apply(stockNoGuest, true, true, here).text!!))
        assertTrue(SambaShares.guestAllowed(on))
    }

    @Test fun sourcesAreTheFixedList() {
        assertEquals(
            listOf(
                "/sdcard/DCIM" to "/data/SAMBA_SHARE/Internal",
                "/mnt/media_rw" to "/data/SAMBA_SHARE/External",
                "/storage/sdcard0" to "/data/SAMBA_SHARE/SDCard"
            ),
            SambaShares.SOURCES.map { it.src to it.dir }
        )
    }

    @Test fun writeReplacesContentBacksUpAndKeepsMode() {
        val d = tmp()
        val f = conf(d, "old\n", "640")
        val out = sh(SambaShares.writeScript(f.path, "new line\n", SambaShares.Check.SH, false))
        assertEquals("OK", out)
        assertEquals("new line\n", f.readText())
        assertEquals("old\n", File(d, "smb.conf.matchi.bak").readText())
        assertTrue(File(d, "smb.conf.matchi.meta").exists())
        assertEquals("640", sh("stat -c %a '${f.path}'"))
        assertFalse(File(d, "smb.conf.matchi.tmp").exists())
    }

    @Test fun secondWriteKeepsTheOriginalBackupAndMakesPrev() {
        val d = tmp()
        val f = conf(d, "one\n")
        sh(SambaShares.writeScript(f.path, "two\n", SambaShares.Check.SH, false))
        sh(SambaShares.writeScript(f.path, "three\n", SambaShares.Check.SH, false))
        assertEquals("one\n", File(d, "smb.conf.matchi.bak").readText())
        assertEquals("two\n", File(d, "smb.conf.matchi.prev").readText())
        assertEquals("three\n", f.readText())
    }

    @Test fun badFileIsRejectedAndTheOriginalStays() {
        val d = tmp()
        val f = conf(d, "echo ok\n")
        val out = sh(SambaShares.writeScript(f.path, "if then fi (\n", SambaShares.Check.SH, false))
        assertEquals("ERR sh -n rejected it", out)
        assertEquals("echo ok\n", f.readText())
        assertFalse(File(d, "smb.conf.matchi.tmp").exists())
    }

    @Test fun missingFileIsAnError() {
        val d = tmp()
        val out = sh(SambaShares.writeScript(File(d, "none").path, "x\n", SambaShares.Check.SH, false))
        assertTrue(out.startsWith("ERR No "))
    }

    @Test fun failedReloadRestoresTheBackup() {
        val d = tmp()
        val bin = tmp()
        File(bin, "pidof").writeText("#!/bin/sh\nexit 1\n")
        File(bin, "pidof").setExecutable(true)
        val f = conf(d, "before\n", "600")
        val out = sh(SambaShares.writeScript(f.path, "after\n", SambaShares.Check.SH, true), bin.path)
        assertEquals("ERR Reload failed", out)
        assertEquals("before\n", f.readText())
        assertEquals("600", sh("stat -c %a '${f.path}'"))
    }

    @Test fun successfulReloadUsesSmbcontrol() {
        val d = tmp()
        val bin = tmp()
        val log = File(d, "calls")
        File(bin, "smbcontrol").writeText("#!/bin/sh\necho \"smbcontrol \$*\" >> '${log.path}'\n")
        File(bin, "smbcontrol").setExecutable(true)
        val f = conf(d, "a\n")
        assertEquals("OK", sh(SambaShares.writeScript(f.path, "b\n", SambaShares.Check.SH, true), bin.path))
        assertEquals("smbcontrol smbd reload-config\n", log.readText())
    }

    @Test fun contentIsWrittenLiterally() {
        val d = tmp()
        val f = conf(d, "x\n")
        val text = "a = \$HOME `id` \"q\" 'r' \\n\n[x]\n"
        assertEquals("OK", sh(SambaShares.writeScript(f.path, text, SambaShares.Check.SH, false)))
        assertEquals(text, f.readText())
    }

    @Test fun herDocMarkerInContentIsRefused() {
        var failed = false
        try {
            SambaShares.writeScript("/x", "a\nMATCHI_EOF\nb\n", SambaShares.Check.SH, false)
        } catch (e: IllegalArgumentException) {
            failed = true
        }
        assertTrue(failed)
    }

    @Test fun testparmRunsOnlyWhenPresent() {
        val d = tmp()
        val bin = tmp()
        File(bin, "testparm").writeText("#!/bin/sh\nexit 1\n")
        File(bin, "testparm").setExecutable(true)
        val f = conf(d, "[global]\n")
        assertEquals("OK", sh(SambaShares.writeScript(f.path, "[global]\n    a = b\n", SambaShares.Check.TESTPARM, false)))
        val g = conf(tmp(), "[global]\n")
        val out = sh(SambaShares.writeScript(g.path, "[global]\n    a = b\n", SambaShares.Check.TESTPARM, false), bin.path)
        assertEquals("ERR testparm rejected it", out)
        assertEquals("[global]\n", g.readText())
    }

    private fun lockStubs(attr: String): Pair<File, File> {
        val bin = tmp()
        val log = File(bin, "chattr.log")
        File(bin, "lsattr").writeText("#!/bin/sh\necho \"$attr \$1\"\n")
        File(bin, "chattr").writeText("#!/bin/sh\necho \"\$*\" >> '${log.path}'\n")
        File(bin, "lsattr").setExecutable(true)
        File(bin, "chattr").setExecutable(true)
        return bin to log
    }

    @Test fun immutableFileIsUnlockedThenLockedAgain() {
        val (bin, log) = lockStubs("----i----E----------")
        val f = conf(tmp(), "a\n")
        assertEquals("OK", sh(SambaShares.writeScript(f.path, "b\n", SambaShares.Check.SH, false), bin.path))
        assertEquals("-i ${f.path}\n+i ${f.path}\n", log.readText())
    }

    @Test fun unlockedFileIsNeverLocked() {
        val (bin, log) = lockStubs("--------------E----")
        val f = conf(tmp(), "a\n")
        assertEquals("OK", sh(SambaShares.writeScript(f.path, "b\n", SambaShares.Check.SH, false), bin.path))
        assertFalse(log.exists())
    }

    @Test fun failedCheckOnLockedFileLocksItAgain() {
        val (bin, log) = lockStubs("----i----E----------")
        val f = conf(tmp(), "echo ok\n")
        val out = sh(SambaShares.writeScript(f.path, "( (\n", SambaShares.Check.SH, false), bin.path)
        assertEquals("ERR sh -n rejected it", out)
        assertEquals("-i ${f.path}\n+i ${f.path}\n", log.readText())
        assertEquals("echo ok\n", f.readText())
    }

    @Test fun mountScriptKeepsTheRulesInText() {
        val m = SambaShares.mountScript()
        assertFalse(m.contains("remount"))
        assertTrue(m.contains("mount -o bind \"\$s\" \"\$d\" 2>&1"))
        assertTrue(m.contains("[ -d \"\$s\" ] || { echo \"skip \$s\"; return 0; }"))
        assertTrue(m.contains("if ! grep -q \" \$d \" /proc/mounts"))
        assertTrue(m.contains("echo \"ERR \$err\""))
        for (s in SambaShares.SOURCES) assertTrue(m.contains("mt '${s.src}' '${s.dir}'"))
        assertFalse(m.contains("/data'"))
    }

    @Test fun unmountScriptCoversEveryFolder() {
        val u = SambaShares.unmountScript()
        for (s in SambaShares.SOURCES) assertTrue(u.contains("um '${s.dir}'"))
        assertTrue(u.contains("umount -l"))
    }

    @Test fun statusParsesAF50Output() {
        val out = "uid=0\nsmbd=1\nchecker=0\nconf=1\nlocked=1\nblock=1\nm|/data/SAMBA_SHARE/Internal|1|1|1\nm|/data/SAMBA_SHARE/External|0|0|0\nm|/data/SAMBA_SHARE/SDCard|1|1|1\n"
        val s = SambaShares.parse(out)
        assertTrue(s.root && s.smbd && s.conf && s.locked)
        assertFalse(s.checker)
        assertEquals(1, s.block)
        assertEquals(3, s.mounts.size)
        assertEquals(SambaShares.Mount("/data/SAMBA_SHARE/Internal", true, true, true), s.mounts[0])
        assertFalse(s.mounts[1].source)
        assertTrue(SambaShares.isOn(s))
        assertNull(SambaShares.reason(s, false))
    }

    @Test fun missingSourceDoesNotBlockOn() {
        val m = listOf(SambaShares.Mount("a", false, false, false), SambaShares.Mount("b", true, true, false))
        assertTrue(SambaShares.isOn(SambaShares.Status(true, true, true, true, false, 1, m)))
        val none = listOf(SambaShares.Mount("a", false, false, false))
        assertFalse(SambaShares.isOn(SambaShares.Status(true, true, true, true, false, 1, none)))
        assertFalse(SambaShares.isOn(SambaShares.Status(true, true, true, true, false, 0, m)))
    }

    @Test fun reasonNamesTheBlocker() {
        val base = SambaShares.Status(true, true, true, true, false, 0, emptyList())
        assertEquals("Needs root", SambaShares.reason(base.copy(root = false), false))
        assertNull(SambaShares.reason(base.copy(root = false), true))
        assertEquals("No smbd", SambaShares.reason(base.copy(smbd = false), false))
        assertEquals("No smb.conf", SambaShares.reason(base.copy(conf = false), false))
        assertNull(SambaShares.reason(base, false))
    }

    @Test fun garbageOutputParsesAsOff() {
        val s = SambaShares.parse("sh: not found\n")
        assertFalse(s.root)
        assertFalse(s.smbd)
        assertEquals(0, s.block)
        assertTrue(s.mounts.isEmpty())
        assertFalse(SambaShares.isOn(s))
    }

    @Test fun statusScriptRunsAndReadsTheBlockCount() {
        val d = tmp()
        val f = conf(d, SambaShares.apply(stock, true, true, here).text!!)
        val s = SambaShares.parse(sh(SambaShares.statusScript(f.path)))
        assertTrue(s.conf)
        assertEquals(1, s.block)
        assertEquals(3, s.mounts.size)
        assertTrue(s.mounts.none { it.mounted })
        val none = SambaShares.parse(sh(SambaShares.statusScript(File(d, "missing").path)))
        assertFalse(none.conf)
        assertEquals(0, none.block)
        assertNotNull(none.mounts)
    }

    @Test fun fullFlowOnThenOffGivesBackTheOriginal() {
        val d = tmp()
        val f = conf(d, stock, "644")
        val on = SambaShares.apply(f.readText(), true, true, here).text!!
        assertEquals("OK", sh(SambaShares.writeScript(f.path, on, SambaShares.Check.TESTPARM, false)))
        assertEquals(on, f.readText())
        val off = SambaShares.apply(f.readText(), false, true, here).text!!
        assertEquals("OK", sh(SambaShares.writeScript(f.path, off, SambaShares.Check.TESTPARM, false)))
        assertEquals(stock, f.readText())
        assertEquals("644", sh("stat -c %a '${f.path}'"))
        assertEquals(stock, File(d, "smb.conf.matchi.bak").readText())
    }

    private class Fake(val status: String, val conf: String, val mount: String = "OK", val write: String = "OK", val reload: String = "OK") {
        val kinds = mutableListOf<String>()
        val scripts = mutableListOf<String>()
        fun run(s: String): ShellResult {
            scripts += s
            val (k, out) = when {
                s.contains("echo \"uid=") -> "status" to status
                s.startsWith("echo MATCHI_BEGIN") -> "read" to "MATCHI_BEGIN\n$conf\nMATCHI_END"
                s.startsWith("[ -d") -> "exists" to "Y"
                s.contains("matchi.tmp") -> "write" to write
                s.contains("mt() {") -> "mount" to mount
                s.contains("um() {") -> "umount" to "OK"
                else -> "reload" to reload
            }
            kinds += k
            return ShellResult(true, out)
        }
    }

    private val rootOn = "uid=0\nsmbd=1\nchecker=0\nconf=1\nlocked=0\nblock=0\nm|/d/a|1|0|0\nm|/d/b|1|0|0\n"
    private val rootWasOn = "uid=0\nsmbd=1\nchecker=0\nconf=1\nlocked=0\nblock=1\nm|/d/a|1|1|1\nm|/d/b|1|1|1\n"

    @Test fun setOnMountsThenWritesWithReload() {
        val f = Fake(rootOn, stock)
        val r = SambaShares.set(true, true, false) { f.run(it) }
        assertTrue(r.ok)
        assertEquals(listOf("status", "read", "mount", "exists", "write"), f.kinds)
        assertTrue(f.scripts[2].contains("mount -o bind"))
        assertFalse(f.scripts[2].contains("remount"))
        assertTrue(f.scripts[4].contains("reload-config"))
        assertTrue(f.scripts[4].contains("# MatchiTOOL begin"))
    }

    @Test fun setOffWritesWithoutReloadThenUnmountsThenReloads() {
        val f = Fake(rootWasOn, SambaShares.apply(stock, true, true, here).text!!)
        val r = SambaShares.set(false, true, false) { f.run(it) }
        assertTrue(r.ok)
        assertEquals(listOf("status", "read", "write", "umount", "reload"), f.kinds)
        assertFalse(f.scripts[2].contains("reload-config"))
        assertFalse(f.scripts[2].contains("MatchiTOOL begin"))
    }

    @Test fun setOffStillSucceedsWhenOnlyTheReloadFails() {
        val f = Fake(rootWasOn, SambaShares.apply(stock, true, true, here).text!!, reload = "ERR Reload failed")
        val r = SambaShares.set(false, true, false) { f.run(it) }
        assertTrue(r.ok)
        assertEquals("Reload failed", r.error)
        assertEquals(listOf("status", "read", "write", "umount", "reload"), f.kinds)
    }

    @Test fun setOffWithNoBlockWritesNothing() {
        val f = Fake(rootOn, stock)
        assertTrue(SambaShares.set(false, true, false) { f.run(it) }.ok)
        assertEquals(listOf("status", "read", "umount", "reload"), f.kinds)
    }

    @Test fun setOnTwiceWithSameBlockSkipsTheWrite() {
        val f = Fake(rootWasOn, SambaShares.apply(stock, true, true, here).text!!)
        assertTrue(SambaShares.set(true, true, false) { f.run(it) }.ok)
        assertFalse(f.kinds.contains("write"))
    }

    @Test fun noRootChangesNothing() {
        val f = Fake(rootOn.replace("uid=0", "uid=2000"), stock)
        val r = SambaShares.set(true, true, false) { f.run(it) }
        assertEquals(SambaShares.Result(false, "Needs root"), r)
        assertEquals(listOf("status"), f.kinds)
        assertEquals(SambaShares.Result(false, "Needs root"), SambaShares.set(true, true, true) { f.run(it) })
    }

    @Test fun noSmbdOrNoConfChangesNothing() {
        val a = Fake(rootOn.replace("smbd=1", "smbd=0"), stock)
        assertEquals("No smbd", SambaShares.set(true, true, false) { a.run(it) }.error)
        assertEquals(listOf("status"), a.kinds)
        val b = Fake(rootOn.replace("conf=1", "conf=0"), stock)
        assertEquals("No smb.conf", SambaShares.set(false, true, false) { b.run(it) }.error)
        assertEquals(listOf("status"), b.kinds)
    }

    @Test fun mountFailureUnmountsAndWritesNothing() {
        val f = Fake(rootOn, stock, mount = "ERR mount /d/a: busy")
        val r = SambaShares.set(true, true, false) { f.run(it) }
        assertEquals("mount /d/a: busy", r.error)
        assertEquals(listOf("status", "read", "mount", "umount"), f.kinds)
    }

    @Test fun writeFailureAfterFreshOnUnmounts() {
        val f = Fake(rootOn, stock, write = "ERR testparm rejected it")
        val r = SambaShares.set(true, true, false) { f.run(it) }
        assertEquals("testparm rejected it", r.error)
        assertEquals("umount", f.kinds.last())
    }

    @Test fun writeFailureWhileOnKeepsTheMounts() {
        val f = Fake(rootWasOn, SambaShares.apply(stock, true, true, here).text!!, write = "ERR Reload failed")
        val r = SambaShares.set(true, false, false) { f.run(it) }
        assertEquals("Reload failed", r.error)
        assertEquals("write", f.kinds.last())
        assertFalse(f.kinds.contains("umount"))
    }

    @Test fun nameInUseStopsBeforeAnyWrite() {
        val f = Fake(rootOn, stock + "\n[MatchiTOOL]\n    path = /tmp\n")
        val r = SambaShares.set(true, true, false) { f.run(it) }
        assertEquals("Share name in use: MatchiTOOL", r.error)
        assertFalse(f.kinds.contains("write"))
        assertEquals("umount", f.kinds.last())
    }

    @Test fun reapplyDoesNothingWhenNotWanted() {
        val f = Fake(rootOn, stock)
        assertNull(SambaShares.reapply(false, true, false) { f.run(it) })
        assertTrue(f.kinds.isEmpty())
    }

    @Test fun reapplyWhenAlreadyOnOnlyReadsStatus() {
        val f = Fake(rootWasOn, SambaShares.apply(stock, true, true, here).text!!)
        assertEquals(SambaShares.Result(true, null), SambaShares.reapply(true, true, false) { f.run(it) })
        assertEquals(listOf("status"), f.kinds)
    }

    @Test fun reapplyPutsTheBlockBackWhenItIsMissing() {
        val f = Fake(rootOn, stock)
        assertTrue(SambaShares.reapply(true, true, false) { f.run(it) }!!.ok)
        assertTrue(f.kinds.contains("mount"))
        assertTrue(f.kinds.contains("write"))
    }

    @Test fun reapplyWhileSkipsWhenTheSettingTurnedOffMeanwhile() {
        val f = Fake(rootOn, stock)
        assertNull(SambaShares.reapplyWhile({ false }, { true }, { false }) { f.run(it) })
        assertTrue(f.kinds.isEmpty())
    }

    @Test fun reapplyWhileReappliesWhenStillWanted() {
        val f = Fake(rootOn, stock)
        assertTrue(SambaShares.reapplyWhile({ true }, { true }, { false }) { f.run(it) }!!.ok)
        assertTrue(f.kinds.contains("write"))
    }

    @Test fun reapplyWithoutRootChangesNothing() {
        val f = Fake(rootOn.replace("uid=0", "uid=2000"), stock)
        assertEquals("Needs root", SambaShares.reapply(true, true, false) { f.run(it) }!!.error)
        assertFalse(f.kinds.contains("write"))
    }

    @Test fun needsFixOnlyWhenWantedRootAndNotOn() {
        val off = SambaShares.parse(rootOn)
        val on = SambaShares.parse(rootWasOn)
        assertTrue(SambaShares.needsFix(true, off, false))
        assertFalse(SambaShares.needsFix(false, off, false))
        assertFalse(SambaShares.needsFix(true, on, false))
        assertFalse(SambaShares.needsFix(true, SambaShares.parse(rootOn.replace("uid=0", "uid=2000")), false))
        assertFalse(SambaShares.needsFix(true, SambaShares.parse(rootOn.replace("smbd=1", "smbd=0")), false))
    }

    @Test fun onlyMissingSmbdOrConfIsWorthWaitingFor() {
        assertTrue(SambaShares.waitable("No smbd"))
        assertTrue(SambaShares.waitable("No smb.conf"))
        assertFalse(SambaShares.waitable("Needs root"))
        assertFalse(SambaShares.waitable("Markers unbalanced"))
        assertFalse(SambaShares.waitable(null))
    }

    @Test fun readScriptRoundTripsTheFileExactly() {
        val d = tmp()
        for (text in listOf("  [global]\n\ta = b\n", "[global]\n\ta = b", "\n\nx\n\n")) {
            val f = conf(d, text)
            assertEquals(text, SambaShares.parseConf(sh(SambaShares.readScript(f.path))))
        }
        assertNull(SambaShares.parseConf("cat: no such file"))
    }

    @Test fun failureReadsTheLastLine() {
        assertNull(SambaShares.failure("ok something\nOK"))
        assertEquals("sh -n rejected it", SambaShares.failure("noise\nERR sh -n rejected it"))
        assertEquals("Failed", SambaShares.failure(""))
    }
}
