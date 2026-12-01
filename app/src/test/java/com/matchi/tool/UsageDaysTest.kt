package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageDaysTest {
    private val gb = 1024L * 1024 * 1024

    @Test fun firstReadOnlySetsTheStartingPoint() {
        val u = UsageDays()
        assertTrue(u.record("2026-12-01", 10 * gb, 3 * gb))
        assertEquals(0L, u.days["2026-12-01"]!![0]); assertEquals(0L, u.days["2026-12-01"]!![1])
    }

    @Test fun growthIsAddedToTheDayItHappenedOn() {
        val u = UsageDays()
        u.record("2026-12-01", 10 * gb, 3 * gb)
        u.record("2026-12-01", 11 * gb, 3 * gb + 100)
        u.record("2026-12-02", 12 * gb, 3 * gb + 100)
        assertEquals(gb, u.days["2026-12-01"]!![0]); assertEquals(100L, u.days["2026-12-01"]!![1])
        assertEquals(gb, u.days["2026-12-02"]!![0]); assertEquals(0L, u.days["2026-12-02"]!![1])
    }

    @Test fun counterThatWentDownRestartsFromZero() {
        val u = UsageDays()
        u.record("2026-12-31", 50 * gb, 5 * gb)
        u.record("2027-01-01", 2 * gb, gb)   // new month
        assertEquals(2 * gb, u.days["2027-01-01"]!![0]); assertEquals(gb, u.days["2027-01-01"]!![1])
    }

    @Test fun nothingChangedMeansNothingToSave() {
        val u = UsageDays()
        u.record("2026-12-01", gb, gb)
        assertFalse(u.record("2026-12-01", gb, gb))
        assertTrue(u.record("2026-12-02", gb, gb))   // a new day is a change
    }

    @Test fun absurdStepAndBadInputAreIgnored() {
        assertEquals(0L, UsageDays.step(0L, UsageDays.MAX_STEP + 1))
        assertEquals(5L, UsageDays.step(5L, 10L))
        val u = UsageDays()
        assertFalse(u.record("not-a-day", 1, 1)); assertFalse(u.record("2026-12-01", -1, 1))
        assertTrue(u.days.isEmpty()); assertNull(u.lastDown)
    }

    @Test fun onlyTheNewest30DaysAreKept() {
        val u = UsageDays()
        for (d in 1..40) u.record(if (d <= 30) "2026-11-%02d".format(d) else "2026-12-%02d".format(d - 30), d * 10L, 0)
        assertEquals(UsageDays.KEEP_DAYS, u.days.size)
        assertEquals("2026-12-10", u.days.lastKey())
    }

    @Test fun saveAndLoadGiveTheSameNumbers() {
        val u = UsageDays()
        u.record("2026-12-01", 10, 5); u.record("2026-12-01", 30, 9)
        val back = UsageDays.decode(u.encode())
        assertEquals(30L, back.lastDown); assertEquals(9L, back.lastUp)
        assertEquals(20L, back.days["2026-12-01"]!![0]); assertEquals(4L, back.days["2026-12-01"]!![1])
    }

    @Test fun brokenFileLinesAreSkipped() {
        val back = UsageDays.decode("junk\nL x y\nD 2026-12-01 1 2\nD bad 1 2\nD 2026-12-02 -1 2\nD 2026-12-03 a b\n")
        assertNull(back.lastDown); assertEquals(listOf("2026-12-01"), back.days.keys.toList())
    }
}
