package com.matchi.tool

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AtomicWriteTest {
    private fun dir(): File = Files.createTempDirectory("atomic").toFile()

    @Test fun writesNewFile() {
        val d = dir(); val f = File(d, "a.js")
        AtomicWrite.write(f, "one".toByteArray())
        assertEquals("one", f.readText())
        assertFalse(File(d, "a.js.tmp").exists())
    }

    @Test fun replacesExistingFile() {
        val d = dir(); val f = File(d, "a.js"); f.writeText("old")
        AtomicWrite.write(f, "new".toByteArray())
        assertEquals("new", f.readText())
    }

    @Test fun failedWriteKeepsOldFile() {
        val d = dir(); val f = File(d, "a.js"); f.writeText("old")
        File(d, "a.js.tmp").mkdir()
        try { AtomicWrite.write(f, "new".toByteArray()) } catch (_: Exception) {}
        assertEquals("old", f.readText())
    }

    @Test fun failedMoveKeepsOldFileAndRemovesTemp() {
        val d = dir(); val f = File(d, "a.js"); f.mkdir(); File(f, "x").writeText("x")
        try { AtomicWrite.write(f, "new".toByteArray()) } catch (_: Exception) {}
        assertTrue(f.isDirectory)
        assertFalse(File(d, "a.js.tmp").exists())
    }

    @Test fun cleanStaleRemovesOnlyTemps() {
        val d = dir()
        File(d, "a.js").writeText("keep"); File(d, "b.js.tmp").writeText("half")
        AtomicWrite.cleanStale(d)
        assertTrue(File(d, "a.js").exists())
        assertFalse(File(d, "b.js.tmp").exists())
    }
}
