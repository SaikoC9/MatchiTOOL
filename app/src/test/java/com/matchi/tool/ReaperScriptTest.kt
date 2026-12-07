package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReaperScriptTest {
    private fun scriptFile(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            for (rel in listOf("app/src/main/assets/bin/matchi_reaper.sh", "src/main/assets/bin/matchi_reaper.sh")) {
                val f = File(dir, rel)
                if (f.isFile) return f
            }
            dir = dir.parentFile
        }
        throw AssertionError("matchi_reaper.sh not found from ${System.getProperty("user.dir")}")
    }
    private val text by lazy { scriptFile().readText() }
    /** The code lines: no blank lines, no comment-only lines. */
    private val code by lazy { text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") } }

    @Test fun firstLineIsAnAndroidShellShebangAndTheVersionLineIsRead() {
        assertEquals("#!/system/bin/sh", text.lines().first())
        val v = ReaperModel.scriptVersion(text)
        assertNotNull(v)
        assertTrue(v!! >= 3)
    }

    @Test fun usesNoToolThatLivesInTheAppSandbox() {
        val joined = code.joinToString("\n")
        for (w in listOf("jq ", "curl ", "wget ", "/data/data/com.matchi.tool/files")) assertFalse("uses $w", joined.contains(w))
    }

    @Test fun neverKillsByPatternAndNeverReadsProcCmdline() {
        val joined = code.joinToString("\n")
        assertFalse(joined.contains("pkill")); assertFalse(joined.contains("killall"))
        assertFalse(Regex("""kill[^\n]*-f""").containsMatchIn(joined))
        assertFalse(joined.contains("/cmdline"))
    }

    @Test fun neverDeletesABroadFolder() {
        for (l in code.filter { it.contains("rm -") }) {
            for (bad in listOf("/data/local\"", "/data/local ", "/data/local/tmp\"", "/data/local/tmp ", "/sdcard", " /data ", "\"/data\"", " / ")) assertFalse("$l ($bad)", l.contains(bad))
        }
        assertFalse(code.any { it.contains("rm -rf /") })
    }

    @Test fun deletesTheStubLastAndOnlyAfterACleanVerify() {
        val i = text.indexOf("rm -rf \"\$R\$RD\" 2>/dev/null\n  rmdir")
        assertTrue(i > 0)
        val tail = text.substring(i, text.indexOf("\nsingle() {"))
        assertTrue(tail.indexOf("rm -rf \"\$R\$RD\"") < tail.indexOf("safe_rm \"\$STUB\""))
        assertTrue(tail.indexOf("safe_rm \"\$STUB\"") < tail.indexOf("rm -f \"\$R\$LOGF\""))
        // the failure path returns before that block
        val before = text.substring(0, i)
        assertTrue(before.contains("return 1") && before.contains("retry=\$((tries + 1))"))
    }

    @Test fun runsOnlyTheTwoDocumentedModes() {
        assertTrue(text.contains("watch) watch_loop") && text.contains("wipe) run_wipe"))
    }
}
