package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class NotifyChannelTest {
    @Test fun newIdDiffersFromTheOldOne() {
        assertNotEquals(NotifyChannel.OLD_ID, NotifyChannel.ID)
        assertEquals("matchi", NotifyChannel.OLD_ID)
    }
}
