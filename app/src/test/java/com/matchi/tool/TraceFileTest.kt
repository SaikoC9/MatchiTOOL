package com.matchi.tool

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceFileTest {
    private fun tmp() = File.createTempFile("trace", "").also { it.delete() }.let { File(it.path + "_d", "wifi_auto.log") }

    @Test fun cleanKeepsPlainCharactersAndCutsAt200() {
        assertEquals("a b   c", TraceFile.clean("a b \n c"))
        assertEquals("x  y", TraceFile.clean("x'\"y"))
        assertEquals(200, TraceFile.clean("a".repeat(300)).length)
    }

    @Test fun lineHasTimeUptimeAndMessage() {
        val l = TraceFile.line(0L, 42, "hello")
        assertTrue(l, Regex("""^\d\d-\d\d \d\d:\d\d:\d\d up=42 hello$""").matches(l))
    }

    @Test fun appendCreatesTheFolderAndAddsLines() {
        val f = tmp()
        TraceFile.append(f, "one"); TraceFile.append(f, "two")
        assertEquals("one\ntwo\n", f.readText())
    }

    @Test fun appendRollsToDotOneOverTheLimit() {
        val f = tmp()
        TraceFile.append(f, "a".repeat(50), 40)
        TraceFile.append(f, "b", 40)
        assertEquals("b\n", f.readText())
        assertEquals("a".repeat(50) + "\n", File(f.path + ".1").readText())
        TraceFile.append(f, "c", 40)
        assertFalse(f.length() > 40)
        assertEquals("b\nc\n", f.readText())
    }
}
