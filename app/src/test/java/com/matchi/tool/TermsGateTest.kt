package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TermsGateTest {
    private val t0 = 1_800_000_000_000L

    @Test fun freshInstallIsPending() {
        assertEquals(TermsGate.PENDING, TermsGate.firstState(0, t0, t0))
        assertEquals(TermsGate.PENDING, TermsGate.firstState(0, t0, t0 + 5_000))
    }

    @Test fun updateOverAnOlderBuildIsNotAsked() {
        assertEquals(TermsGate.OK, TermsGate.firstState(500, t0, t0 + 86_400_000))
        assertEquals(TermsGate.OK, TermsGate.firstState(0, t0, t0 + 86_400_000))
        assertEquals(TermsGate.OK, TermsGate.firstState(500, t0, t0))
    }

    @Test fun cleanClockAndEdgeValues() {
        assertEquals(TermsGate.PENDING, TermsGate.firstState(0, t0, t0 + TermsGate.FRESH_WINDOW_MS))
        assertEquals(TermsGate.OK, TermsGate.firstState(0, t0, t0 + TermsGate.FRESH_WINDOW_MS + 1))
        assertEquals(TermsGate.OK, TermsGate.firstState(0, t0, t0 - 1))
        assertEquals(TermsGate.OK, TermsGate.firstState(0, 0L, t0))
    }

    @Test fun onlyOkCountsAsAccepted() {
        assertTrue(TermsGate.accepted(TermsGate.OK))
        assertFalse(TermsGate.accepted(TermsGate.PENDING))
        assertFalse(TermsGate.accepted(null))
        assertFalse(TermsGate.accepted(""))
    }
}
