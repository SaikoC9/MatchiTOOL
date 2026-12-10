package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootUserTest {
    @Test fun infoReadsBootPropsAndPstoreList() {
        val s = BootUser.INFO
        assertTrue(s.contains("ro\\.boot\\.bootreason"))
        assertTrue(s.contains("ro\\.boottime"))
        assertTrue(s.contains("ls -l /sys/fs/pstore"))
    }

    @Test fun infoNeedsNoRootAndNoCaptureFolder() {
        assertFalse(BootUser.INFO.contains("su "))
        assertFalse(BootUser.INFO.contains("bootlogs"))
        assertFalse(BootUser.INFO.contains("cat "))
    }

    @Test fun dmesgIsTheLastFiveHundredLines() {
        assertEquals("dmesg 2>&1 | tail -n 500", BootUser.DMESG)
    }

    @Test fun noteNamesTheSkippedPart() {
        assertEquals("boot capture: root only, skipped", BootUser.SKIPPED_NOTE)
    }

    @Test fun oldTmpRunsOnlyWithRootAndNoFlag() {
        assertEquals(OldTmpGate.Step.RUN, OldTmpGate.step(cleaned = false, userMode = false))
        assertEquals(OldTmpGate.Step.SKIP_USER, OldTmpGate.step(cleaned = false, userMode = true))
        assertEquals(OldTmpGate.Step.DONE, OldTmpGate.step(cleaned = true, userMode = false))
        assertEquals(OldTmpGate.Step.DONE, OldTmpGate.step(cleaned = true, userMode = true))
    }
}
