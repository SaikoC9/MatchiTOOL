package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbCoexistTest {
    private val stock = "[global]\n    workgroup = SAMBA\n\n[docs]\n    path = /tmp\n"
    private val script = "/data/data/com.matchi.tool/files/matchi_root_bootstrap.sh"

    private class Disk(var text: String) {
        private fun body(s: String): String {
            val l = s.split("\n")
            val a = l.indexOfFirst { it.contains("<<'MATCHI_EOF'") }
            val b = l.indexOfLast { it == "MATCHI_EOF" }
            return l.subList(a + 1, b).joinToString("\n") + "\n"
        }

        val run: (String) -> ShellResult = { s ->
            ShellResult(true, when {
                s.contains(".matchi.tmp") -> { text = body(s); "OK" }
                s.contains("echo \"uid=") -> "uid=0\nsmbd=1\nconf=1"
                s.contains("echo MATCHI_BEGIN") -> "MATCHI_BEGIN\n$text\nMATCHI_END"
                s.startsWith("[ -d ") -> "Y"
                else -> "OK"
            })
        }
    }

    private fun shares(d: Disk, on: Boolean) {
        val r = SambaShares.set(on, true, false, d.run)
        assertTrue(r.error, r.ok)
    }

    private fun boot(d: Disk, on: Boolean) {
        val before = BootBlock.read("/c", d.run)!!
        val e = if (on) BootBlock.add(before, "F50", script) else BootBlock.remove(before)
        val r = BootBlock.commit("/c", before, e.text!!, d.run)
        assertTrue(r.error, r.ok)
    }

    private fun count(d: Disk, line: String) = d.text.split("\n").count { it == line }

    private fun both(d: Disk) {
        assertEquals(1, count(d, SambaShares.BEGIN))
        assertEquals(1, count(d, BootBlock.BEGIN))
    }

    @Test fun sharesFirstThenRemoveBootstrap() {
        val d = Disk(stock)
        shares(d, true)
        val only = d.text
        boot(d, true)
        both(d)
        boot(d, false)
        assertEquals(only, d.text)
    }

    @Test fun bootstrapFirstThenRemoveShares() {
        val d = Disk(stock)
        boot(d, true)
        val only = d.text
        shares(d, true)
        both(d)
        shares(d, false)
        assertEquals(only, d.text)
    }

    @Test fun removingBothInEitherOrderRestoresTheOriginal() {
        for (sharesOffFirst in listOf(true, false)) {
            val d = Disk(stock)
            shares(d, true)
            boot(d, true)
            if (sharesOffFirst) { shares(d, false); boot(d, false) } else { boot(d, false); shares(d, false) }
            assertEquals(stock, d.text)
        }
    }
}
