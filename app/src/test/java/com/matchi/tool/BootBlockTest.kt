package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BootBlockTest {
    private val stock = "[global]\n    workgroup = SAMBA\n\n[docs]\n    path = /tmp\n"
    private val script = "/data/data/com.matchi.tool/files/matchi_root_bootstrap.sh"
    private val shares = SambaShares.block(true, false)

    private fun add(conf: String) = BootBlock.add(conf, "F50", script)

    @Test fun addKeepsExistingContent() {
        val e = add(stock)
        assertNull(e.error)
        assertEquals(stock, BootBlock.strip(e.text!!))
        assertEquals(1, e.text!!.split("\n").count { it == BootBlock.BEGIN })
    }

    @Test fun blockPointsRootPreexecAtTheScript() {
        assertTrue(add(stock).text!!.contains("root preexec = /system/bin/sh $script"))
    }

    @Test fun addIsIdempotent() {
        val once = add(stock).text!!
        assertEquals(once, add(once).text)
    }

    @Test fun addKeepsPositionWhenSharesBlockFollows() {
        val conf = add(stock).text!! + shares
        assertEquals(conf, add(conf).text)
    }

    @Test fun removeRestoresTheOriginal() {
        assertEquals(stock, BootBlock.remove(add(stock).text!!).text)
        assertEquals(stock, BootBlock.remove(stock).text)
    }

    @Test fun removeLeavesTheSharesBlock() {
        val conf = add(stock + shares).text!!
        val off = BootBlock.remove(conf).text!!
        assertTrue(off.contains(SambaShares.BEGIN))
        assertFalse(off.contains(BootBlock.BEGIN))
    }

    @Test fun unbalancedMarkersAbort() {
        assertEquals("Markers unbalanced", add(stock + BootBlock.BEGIN + "\n").error)
        assertEquals("Markers unbalanced", BootBlock.remove(stock + BootBlock.END + "\n").error)
    }

    @Test fun existingShareNameAborts() {
        assertEquals("Share name in use: docs", BootBlock.add(stock, "docs", script).error)
    }

    @Test fun sharesMarkersAreNotTheBootstrapMarkers() {
        val conf = add(stock + shares).text!!
        assertNotNull(SambaShares.strip(conf))
        assertNull(SambaShares.check(conf) { true })
    }

    @Test fun bootstrapGuestSettingDoesNotLeakIntoShares() {
        val noGuest = "[global]\n    workgroup = SAMBA\n\n[docs]\n    path = /tmp\n"
        assertFalse(SambaShares.guestAllowed(add(noGuest).text!!))
    }

    private class Disk(var text: String) {
        var atomic = "OK"
        var corruptNext = false
        var refuseAfterCorrupt = false
        private var dead = false

        private fun body(s: String): String {
            val l = s.split("\n")
            val a = l.indexOfFirst { it.contains("<<'MATCHI_EOF'") }
            val b = l.indexOfLast { it == "MATCHI_EOF" }
            return l.subList(a + 1, b).joinToString("\n") + "\n"
        }

        val run: (String) -> ShellResult = { s ->
            when {
                s.contains("echo MATCHI_BEGIN") -> ShellResult(true, "MATCHI_BEGIN\n" + text + "\nMATCHI_END\n")
                s.contains(".matchi.tmp") -> {
                    if (atomic == "OK" && !dead) text = body(s)
                    ShellResult(true, if (dead) "ERR Backup failed" else atomic)
                }
                s.contains("ERR Write failed") -> {
                    if (dead) ShellResult(true, "ERR Write failed") else {
                        text = if (corruptNext) "corrupt\n" else body(s)
                        if (corruptNext && refuseAfterCorrupt) dead = true
                        corruptNext = false
                        ShellResult(true, "OK")
                    }
                }
                else -> ShellResult(false, "")
            }
        }
    }

    @Test fun commitWritesAndVerifies() {
        val d = Disk(stock)
        val after = add(stock).text!!
        val r = BootBlock.commit("/c", stock, after, d.run)
        assertTrue(r.error, r.ok)
        assertEquals(after, d.text)
    }

    @Test fun commitSkipsWhenNothingChanges() {
        val d = Disk(stock)
        d.atomic = "ERR boom"
        assertTrue(BootBlock.commit("/c", stock, stock, d.run).ok)
    }

    @Test fun rejectedWriteLeavesTheOldFile() {
        val d = Disk(stock)
        d.atomic = "ERR testparm rejected it"
        val r = BootBlock.commit("/c", stock, add(stock).text!!, d.run)
        assertFalse(r.ok)
        assertTrue(r.error, r.error!!.endsWith("previous config kept"))
        assertEquals(stock, d.text)
    }

    @Test fun inPlaceFallbackWhenTheFolderIsNotWritable() {
        val d = Disk(stock)
        d.atomic = "ERR Backup failed"
        val after = add(stock).text!!
        assertTrue(BootBlock.commit("/c", stock, after, d.run).ok)
        assertEquals(after, d.text)
    }

    @Test fun badReadBackIsRolledBack() {
        val d = Disk(stock)
        d.atomic = "ERR Backup failed"
        d.corruptNext = true
        val r = BootBlock.commit("/c", stock, add(stock).text!!, d.run)
        assertFalse(r.ok)
        assertTrue(r.error, r.error!!.endsWith("previous config kept"))
        assertEquals(stock, d.text)
    }

    @Test fun failedRollbackIsReported() {
        val d = Disk(stock)
        d.atomic = "ERR Backup failed"
        d.corruptNext = true
        d.refuseAfterCorrupt = true
        val r = BootBlock.commit("/c", stock, add(stock).text!!, d.run)
        assertFalse(r.ok)
        assertTrue(r.error, r.error!!.endsWith(BootBlock.RECOVERY_FAILED))
    }
}
