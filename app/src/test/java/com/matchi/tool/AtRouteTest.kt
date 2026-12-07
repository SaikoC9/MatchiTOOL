package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AtRouteTest {
    @Test fun commandUsesTheNewServiceAbove33() {
        assertEquals("service call vendor.sprd.hardware.tool.IToolControl/default 3 i32 0 s16 \"AT+CESQ\"", AtRoute.command(34, "AT+CESQ", 0))
    }

    @Test fun commandUsesTheOldServiceOn33AndBelow() {
        val want = "service call vendor.sprd.hardware.log.ILogControl/default 1 s16 \"miscserver\" s16 \"sendAt 1 AT+COPS?\""
        assertEquals(want, AtRoute.command(33, "AT+COPS?", 1))
        assertEquals(want, AtRoute.command(30, "AT+COPS?", 1))
    }

    @Test fun commandEscapesQuotesAndBackslashes() {
        assertEquals("service call vendor.sprd.hardware.tool.IToolControl/default 3 i32 0 s16 \"AT+X=\\\"a\\\\b\\\"\"", AtRoute.command(34, "AT+X=\"a\\b\"", 0))
    }

    @Test fun refusedMeansTheShellRefusedNotTheModem() {
        assertTrue(AtRoute.binderRefused("Permission denied"))
        assertTrue(AtRoute.binderRefused("avc: denied ... SELinux"))
        assertTrue(AtRoute.binderRefused("Service call: not allowed"))
        assertTrue(AtRoute.binderRefused("Can't find service: vendor.sprd.hardware.tool.IToolControl/default"))
        assertFalse(AtRoute.binderRefused("Result: Parcel(00000000 00000005 004b004f 'O.K.')"))
        assertFalse(AtRoute.binderRefused(""))
        assertFalse(AtRoute.binderRefused("ERROR"))
    }

    @Test fun decodeReadsTheParcelWords() {
        assertEquals("OK", AtRoute.decode("Result: Parcel(00000000 00000002 004b004f '........')"))
        assertEquals("", AtRoute.decode("Result: Parcel(00000000 00000000 )"))
        assertEquals("", AtRoute.decode(""))
    }

    @Test fun pickPrefersTheBinderRoute() {
        assertEquals(AtRoute.Route.USER_BINDER, AtRoute.pick(null, true))
        assertEquals(AtRoute.Route.USER_BINDER, AtRoute.pick(null, false))
        assertEquals(AtRoute.Route.USER_BINDER, AtRoute.pick(false, true))
        assertEquals(AtRoute.Route.USER_BINDER, AtRoute.pick(false, false))
    }

    @Test fun pickFallsBackToRootOnlyWhenBinderWasRefusedAndRootWorks() {
        assertEquals(AtRoute.Route.ROOT_SENDAT, AtRoute.pick(true, true))
        assertEquals(AtRoute.Route.NONE, AtRoute.pick(true, false))
    }

    @Test fun memoRemembersARefusalThenTriesTheBinderAgain() {
        var t = 1_000L
        val m = AtRouteMemo({ t }, 60_000L)
        assertEquals(AtRoute.Route.USER_BINDER, m.route(true))
        m.noteBinder("Permission denied")
        assertEquals(AtRoute.Route.ROOT_SENDAT, m.route(true))
        assertEquals(AtRoute.Route.NONE, m.route(false))
        t += 59_999L
        assertEquals(AtRoute.Route.ROOT_SENDAT, m.route(true))
        t += 1L
        assertEquals(AtRoute.Route.USER_BINDER, m.route(true))
    }

    @Test fun memoForgetsARefusalWhenTheBinderWorksAgain() {
        val m = AtRouteMemo({ 5L }, 60_000L)
        m.noteBinder("Can't find service")
        assertEquals(AtRoute.Route.ROOT_SENDAT, m.route(true))
        m.noteBinder("Result: Parcel(00000000 00000002 004b004f 'OK')")
        assertEquals(AtRoute.Route.USER_BINDER, m.route(true))
    }

    @Test fun memoWorksWhenTheClockStartsAtZero() {
        val m = AtRouteMemo({ 0L }, 60_000L)
        m.noteBinder("Permission denied")
        assertEquals(AtRoute.Route.ROOT_SENDAT, m.route(true))
    }

    @Test fun commandEscapesShellExpansion() {
        assertEquals("service call vendor.sprd.hardware.tool.IToolControl/default 3 i32 0 s16 \"AT+X=\\$(id)\\`id\\`\"", AtRoute.command(34, "AT+X=\$(id)`id`", 0))
    }

    @Test fun scriptHasOneMarkedCallPerCommand() {
        val s = AtRoute.script(33, listOf("AT+COPS?", "AT+CESQ"), 0)
        assertEquals(listOf("echo '##AT0'; ", "echo '##AT1'; "), s.lines().take(2).map { it.substringBefore("service") })
        assertTrue(s.lines()[0].endsWith(" 2>&1"))
        assertEquals("echo '##END'", s.lines().last())
    }

    @Test fun sectionsSplitTheOutputPerCommand() {
        val raw = "##AT0\nResult: A\n##AT1\nResult: B\nmore\n##AT2\n##END\njunk"
        assertEquals(listOf("Result: A", "Result: B\nmore", ""), AtRoute.sections(raw, 3))
        assertEquals(listOf("", ""), AtRoute.sections("", 2))
        assertEquals(listOf("x\n##AT9\ny"), AtRoute.sections("##AT0\nx\n##AT9\ny", 1))
    }
}
