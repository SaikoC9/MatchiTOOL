package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Test

class FpsPolicyTest {
    @Test fun fixedModesIgnoreAuto() {
        assertEquals(30, FpsPolicy.effective("30", 60))
        assertEquals(60, FpsPolicy.effective("60", 30))
        assertEquals(30, FpsPolicy.effective("auto", 30))
        assertEquals(60, FpsPolicy.effective("junk", 60))
    }

    @Test fun lowerRateGetsLowerBitrate() {
        assertEquals(true, FpsPolicy.bitrate(30) < FpsPolicy.bitrate(60))
    }

    @Test fun coolAndSmoothStaysAt60() {
        val a = FpsPolicy.Auto()
        assertEquals(60, a.update(1_000, 50.0, false))
        assertEquals(60, a.update(100_000, null, false))
    }

    @Test fun hotGoesTo30AtOnce() {
        val a = FpsPolicy.Auto()
        assertEquals(30, a.update(1_000, 90.0, false))
    }

    @Test fun staysAt30UntilCool() {
        val a = FpsPolicy.Auto()
        a.update(1_000, 90.0, false)
        assertEquals(30, a.update(100_000, 78.0, false))
        assertEquals(60, a.update(200_000, 68.0, false))
    }

    @Test fun justUnderHotStaysAt60() {
        val a = FpsPolicy.Auto()
        assertEquals(60, a.update(1_000, 84.0, false))
    }

    @Test fun lagHoldsAt30ForAMinute() {
        val a = FpsPolicy.Auto()
        assertEquals(30, a.update(1_000, 50.0, true))
        assertEquals(30, a.update(40_000, 50.0, false))
        assertEquals(60, a.update(70_000, 50.0, false))
    }

    @Test fun doesNotFlipBeforeTheMinimumTime() {
        val a = FpsPolicy.Auto()
        a.update(1_000, 90.0, false)
        assertEquals(30, a.update(10_000, 50.0, false))
        assertEquals(60, a.update(40_000, 50.0, false))
    }

    @Test fun thermalParsesMilliDegreesAndPicksSocZone() {
        assertEquals(68.9, Thermal.parse("68900\n")!!, 0.001)
        assertEquals(40.0, Thermal.parse("40")!!, 0.001)
        assertEquals(null, Thermal.parse("x"))
        assertEquals(70.0, Thermal.pick(mapOf("soc-thmzone" to 70.0, "big7-thmzone" to 95.0))!!, 0.001)
        assertEquals(95.0, Thermal.pick(mapOf("a" to 60.0, "b" to 95.0))!!, 0.001)
        assertEquals(null, Thermal.pick(emptyMap()))
    }

    @Test fun thermalParsesAdbZoneLines() {
        val z = Thermal.parseZones("soc-thmzone 68900\nbig7-thmzone 91500\ncat: /sys/x: Permission denied\n\napcpu1 thmzone 70000")
        assertEquals(68.9, z["soc-thmzone"]!!, 0.001)
        assertEquals(91.5, z["big7-thmzone"]!!, 0.001)
        assertEquals(70.0, z["apcpu1 thmzone"]!!, 0.001)
        assertEquals(3, z.size)
    }
}
