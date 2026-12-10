package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenModeTest {
    @Test fun adbReadyMeansVideo() {
        val c = ScreenMode.choose(listening = true, ready = true)
        assertEquals("video", c.mode); assertEquals("", c.reason)
    }

    @Test fun adbOffMeansOffWithTheReason() {
        val c = ScreenMode.choose(listening = false, ready = false)
        assertEquals("off", c.mode); assertEquals(ScreenMode.OFF_REASON, c.reason)
    }

    @Test fun adbWaitingForAllowMeansOffWithAnotherReason() {
        val c = ScreenMode.choose(listening = true, ready = false)
        assertEquals("off", c.mode); assertEquals(ScreenMode.WAITING_REASON, c.reason)
    }
}
