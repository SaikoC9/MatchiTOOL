package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CesqTest {
    @Test fun nrValuesAreDecoded() {
        val v = Cesq.parse("+CESQ: 99,99,255,255,255,255,74,53,71\n\nOK")!!
        assertEquals(-103, v.nrRsrp)
        assertEquals(-6, v.nrRsrq)
        assertEquals(13, v.nrSinr)
    }

    @Test fun lteValuesAreDecoded() {
        val v = Cesq.parse("+CESQ: 99,99,255,255,20,37,255,255,255")!!
        assertEquals(-103, v.lteRsrp)
        assertEquals(-10, v.lteRsrq)
        assertNull(v.nrRsrp)
    }

    @Test fun unknownValuesAreNull() {
        val v = Cesq.parse("+CESQ: 99,99,255,255,255,255,255,255,255")!!
        assertNull(v.lteRsrp); assertNull(v.lteRsrq); assertNull(v.nrRsrp); assertNull(v.nrRsrq); assertNull(v.nrSinr)
    }

    @Test fun sixFieldReplyHasNoNrValues() {
        val v = Cesq.parse("+CESQ: 99,99,255,255,20,37")!!
        assertEquals(-103, v.lteRsrp)
        assertNull(v.nrRsrp)
    }

    @Test fun noCesqLineGivesNull() {
        assertNull(Cesq.parse(""))
        assertNull(Cesq.parse("ERROR"))
    }
}
