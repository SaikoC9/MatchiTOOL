package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLiveShellTest {
    private val files = mapOf(
        "/proc/stat" to "cpu  100 0 50 800 10 0 0 0 0 0\ncpu0 50 0 25 400 5 0 0 0 0 0\ncpu1 50 0 25 400 5 0 0 0 0 0\nintr 1 2 3\n",
        "/proc/loadavg" to "8.48 8.55 8.51 2/1914 32218\n",
        "/proc/uptime" to "11393.44 88514.17\n",
        "/proc/meminfo" to "MemTotal:        1503044 kB\nMemFree: 1 kB\nMemAvailable:   600000 kB\n",
        "/sys/devices/system/cpu/possible" to "0-1\n",
        "/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq" to "2002000\n",
        "/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq" to "614400\n",
        "/sys/devices/system/cpu/cpu1/online" to "0\n",
        "/sys/devices/system/cpu/cpu1/cpufreq/cpuinfo_max_freq" to "2002000\n",
        "/sys/class/thermal/thermal_zone0/temp" to "47185\n",
        "/sys/class/thermal/thermal_zone0/type" to "chg-thmzone\n",
        "/sys/class/thermal/thermal_zone1/temp" to "44254\n"
    )

    private fun shell(m: Map<String, String> = files, rounds: Int = 3) = AppLiveShell({ m[it] }, sleepMs = 1, rounds = rounds)

    @Test fun lineParsesWithTheSharedParser() {
        val l = LiveScript.parse(shell().line(0))!!
        assertEquals(CpuTimes(960, 810), l.cpu)
        assertEquals(setOf(0, 1), l.cores.keys)
        assertEquals(CoreFreq(0, true, 614400, 2002000), l.freqs[0])
        assertFalse(l.freqs[1].online)
        assertEquals(listOf("chg-thmzone", "zone1"), l.zones.map { it.name })
        assertEquals(47.185, l.zones[0].celsius, 0.0001)
        assertEquals(SysInfo(8.48, 8.55, 8.51, 11393.44, 1503044, 600000), l.sys)
    }

    @Test fun slowSectionOnlyEveryFifthRound() {
        val s = shell()
        assertNotNull(LiveScript.parse(s.line(0))!!.sys)
        assertNull(LiveScript.parse(s.line(1))!!.sys)
        assertNotNull(LiveScript.parse(s.line(5))!!.sys)
    }

    @Test fun unreadableFilesGiveNoReading() {
        assertNull(LiveScript.parse(shell(emptyMap()).line(0)))
    }

    @Test fun partlyUnreadableStillGivesWhatIsReadable() {
        val l = LiveScript.parse(shell(files - "/proc/stat").line(0))!!
        assertNull(l.cpu)
        assertTrue(l.zones.isNotEmpty())
        assertNotNull(l.sys)
    }

    @Test fun endsAfterRoundsAndOnClose() {
        val s = shell(rounds = 2)
        assertNotNull(s.readLine()); assertNotNull(s.readLine()); assertNull(s.readLine())
        val c = shell(rounds = 5)
        assertNotNull(c.readLine()); c.close(); assertNull(c.readLine())
    }
}
