package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrcpyServerOptionsTest {
    @Test fun optionString() {
        assertEquals(
            "scid=0000abcd tunnel_forward=true audio=false control=false video_bit_rate=2000000 max_fps=60 max_size=720 send_frame_meta=true cleanup=true video_codec_options=i-frame-interval=1",
            ScrcpyServer.options("0000abcd", 2_000_000, 60, 720))
    }

    @Test fun valuesAreClamped() {
        val o = ScrcpyServer.options("0000abcd", 1, 500, 99999)
        assertTrue(o.contains("video_bit_rate=500000 "))
        assertTrue(o.contains("max_fps=60 "))
        assertTrue(o.contains("max_size=1920 "))
        val p = ScrcpyServer.options("0000abcd", 99_000_000, 1, 1)
        assertTrue(p.contains("video_bit_rate=8000000 "))
        assertTrue(p.contains("max_fps=5 "))
        assertTrue(p.contains("max_size=240 "))
    }

    @Test fun scidIsEightLowercaseHexAndNeverNegative() {
        assertEquals("00000000", ScrcpyServer.scid(0))
        assertEquals("7fffffff", ScrcpyServer.scid(-1))
        assertEquals("0000abcd", ScrcpyServer.scid(0xabcd))
        assertTrue(Regex("^[0-9a-f]{8}$").matches(ScrcpyServer.scid(Int.MIN_VALUE)))
    }

    @Test fun socketName() {
        assertEquals("localabstract:scrcpy_0000abcd", ScrcpyServer.socket("0000abcd"))
    }

    @Test fun startCommandRunsTheServerWithItsVersionAndOptions() {
        val c = ScrcpyServer.startCommand("0000abcd", 2_000_000, 60, 720)
        assertTrue(c.contains("com.genymobile.scrcpy.Server ${ScrcpyServer.VERSION} scid=0000abcd"))
        assertTrue(c.contains("CLASSPATH=${ScrcpyServer.REMOTE_JAR}"))
        assertTrue(c.contains("echo \$\$ > ${ScrcpyServer.REMOTE_PID}"))
        assertTrue(c.contains("exec app_process / "))
        assertTrue(c.endsWith("> ${ScrcpyServer.REMOTE_LOG} 2>&1 &"))
        assertEquals(2, c.count { it == '\'' })
    }

    @Test fun stopCommandKillsOnlyThePidFileProcess() {
        val c = ScrcpyServer.stopCommand()
        assertTrue(c.contains("kill \$(cat ${ScrcpyServer.REMOTE_PID})"))
        assertFalse(c.contains("pkill"))
        assertFalse(c.contains("killall"))
    }

    @Test fun readyAndHashCommands() {
        assertEquals("grep -q scrcpy_0000abcd /proc/net/unix", ScrcpyServer.readyCommand("0000abcd"))
        assertEquals("sha256sum ${ScrcpyServer.REMOTE_JAR} 2>/dev/null", ScrcpyServer.remoteHashCommand())
    }

    @Test fun firstTokenOfSha256sumOutput() {
        assertEquals("abc", ScrcpyServer.firstToken("ABC  /data/local/tmp/x\n"))
        assertEquals("", ScrcpyServer.firstToken(""))
    }
}
