package com.matchi.tool

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagScriptTest {
    private val dir = "/data/data/com.matchi.tool/files"

    @Test fun rootScriptKeepsTheRootCheck() {
        val s = DiagScript.script(dir, false)
        assertTrue(s.contains("[ \"$(id -u)\" = 0 ] && echo 'UID 0 confirmed'"))
        assertTrue(s.contains("for x in busybox"))
        assertTrue(s.contains("echo \"\$x: \${p:-unavailable}\""))
        assertTrue(s.contains("[ -x \"$dir/sendat\" ]"))
        assertFalse(s.contains("skipped"))
    }

    @Test fun userScriptMarksRootAsSkipped() {
        val s = DiagScript.script(dir, true)
        assertTrue(s.startsWith("echo '--- mode ---'"))
        assertTrue(s.contains("root: skipped (app user)"))
        assertFalse(s.contains("UID 0 confirmed"))
    }
}
