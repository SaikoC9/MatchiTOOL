package com.matchi.tool

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbConfTest {
    private val text = "[global]\n    a = b\n# x begin\n[x]\n    p = 1\n# x end\n# y begin\n[y]\n    p = 2\n# y end\n"

    @Test fun stripRemovesOnlyTheNamedBlock() {
        assertEquals("[global]\n    a = b\n# y begin\n[y]\n    p = 2\n# y end\n", SmbConf.strip(text, "# x begin", "# x end"))
    }

    @Test fun stripRejectsUnbalancedMarkers() {
        assertNull(SmbConf.strip("# x begin\na\n", "# x begin", "# x end"))
        assertNull(SmbConf.strip("a\n# x end\n", "# x begin", "# x end"))
    }

    @Test fun lockedIsReentrant() {
        assertEquals(2, SmbConf.locked { SmbConf.locked { 2 } })
    }

    @Test fun lockedSerializesWriters() {
        val inside = AtomicInteger(0)
        val clash = AtomicInteger(0)
        val done = CountDownLatch(4)
        repeat(4) {
            Thread {
                repeat(50) {
                    SmbConf.locked {
                        if (inside.incrementAndGet() != 1) clash.incrementAndGet()
                        Thread.yield()
                        inside.decrementAndGet()
                    }
                }
                done.countDown()
            }.start()
        }
        done.await()
        assertEquals(0, clash.get())
    }

    private fun sh(script: String): String {
        val p = ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return out.trim()
    }

    private fun conf(text: String): File {
        val f = File(Files.createTempDirectory("smbconf").toFile(), "smb.conf")
        f.writeText(text)
        return f
    }

    @Test fun readScriptReturnsTheFile() {
        val f = conf("a\nb\n")
        assertEquals("a\nb\n", SambaShares.parseConf(sh(SmbConf.readScript(f.path))))
    }

    @Test fun readScriptRejectsAMissingFile() {
        val f = File(Files.createTempDirectory("smbconf").toFile(), "none")
        assertNull(SambaShares.parseConf(sh(SmbConf.readScript(f.path))))
        assertEquals("No config", SambaShares.failure(sh(SmbConf.readScript(f.path))))
    }

    @Test fun overwriteScriptWritesInPlace() {
        val f = conf("old\n")
        val before = Files.getPosixFilePermissions(f.toPath())
        assertEquals("OK", sh(SmbConf.overwriteScript(f.path, "new\n")))
        assertEquals("new\n", f.readText())
        assertEquals(before, Files.getPosixFilePermissions(f.toPath()))
    }

    @Test fun overwriteScriptDoesNotCreateTheFile() {
        val f = File(Files.createTempDirectory("smbconf").toFile(), "none")
        assertEquals("ERR No config", sh(SmbConf.overwriteScript(f.path, "x\n")))
        assertFalse(f.exists())
    }

    @Test fun lockScriptsVerifyTheFlag() {
        assertTrue(SmbConf.lockScript("/c").contains("chattr +i"))
        assertTrue(SmbConf.lockScript("/c").contains("lsattr"))
        assertTrue(SmbConf.unlockScript("/c").contains("chattr -i"))
        assertNotNull(SmbConf.unlockScript("/c"))
    }
}
