package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardRulesTest {
    @Test fun bodyWithinLimitPasses() {
        assertNull(bodyRefusal(null, null, 10)); assertNull(bodyRefusal("0", null, 10)); assertNull(bodyRefusal(" 10 ", null, 10))
    }

    @Test fun bodyOverLimitIsRefused() = assertEquals(BodyRefusal.TOO_LARGE, bodyRefusal("11", null, 10))

    @Test fun badLengthIsRefused() {
        for (v in listOf("abc", "-1", "", "1.5", "0x5")) assertEquals(v, BodyRefusal.BAD_LENGTH, bodyRefusal(v, null, 10))
    }

    @Test fun chunkedWithoutLengthIsRefused() {
        assertEquals(BodyRefusal.CHUNKED, bodyRefusal(null, "chunked", 10))
        assertEquals(BodyRefusal.CHUNKED, bodyRefusal("5", "chunked", 10))
    }

    @Test fun limitsPerPath() {
        assertEquals(4096L, bodyLimit("/api/login"))
        assertEquals(4096L, bodyLimit("/api/terms"))
        assertEquals(setOf("/api/terms"), GUARD_OPEN_PATHS)
        assertEquals(16L * 1024 * 1024, bodyLimit("/api/shell"))
        assertTrue("/api/update/stage" in GUARD_UPLOAD_PATHS)
    }

    @Test fun plainApiPathsPass() {
        for (p in listOf("/api/login", "/api/plugins/a.b.js", "/api/user_shell", "/api/x-y_z", "/api/a..b"))
            assertFalse(p, pathSuspicious(p))
    }

    @Test fun oddPathsAreSuspicious() {
        for (p in listOf("/api/../x", "/api/./x", "/api//x", "/api/%2e%2e/x", "/api/x%2Fy", "/api\\x", "/api/x/..", "/api/x/."))
            assertTrue(p, pathSuspicious(p))
    }

    @Test fun sameOriginPasses() {
        assertTrue(originAllowed("http://192.168.0.1", "192.168.0.1", false))
        assertTrue(originAllowed("http://192.168.0.1:8080", "192.168.0.1:8080", false))
        assertTrue(originAllowed("https://192.168.0.1", "192.168.0.1:443", true))
        assertTrue(originAllowed("http://LOCALHOST", "localhost", false))
        assertTrue(originAllowed("http://[fe80::1]:8080", "[fe80::1]:8080", false))
    }

    @Test fun otherOriginIsRefused() {
        assertFalse(originAllowed("http://192.168.0.1:8081", "192.168.0.1:8080", false))   // port
        assertFalse(originAllowed("https://192.168.0.1", "192.168.0.1", false))            // scheme
        assertFalse(originAllowed("http://evil.example", "192.168.0.1", false))            // host
        assertFalse(originAllowed("null", "192.168.0.1", false))
        assertFalse(originAllowed("http://192.168.0.1", null, false))
    }

    @Test fun loopbackAddresses() {
        for (a in listOf("127.0.0.1", "127.1.2.3", "::1", "0:0:0:0:0:0:0:1", "::ffff:127.0.0.1", "localhost", "::1%lo")) assertTrue(a, isLoopbackAddress(a))
        for (a in listOf("192.168.0.2", "::ffff:192.168.0.2", "fe80::1", "10.0.0.1")) assertFalse(a, isLoopbackAddress(a))
    }

    @Test fun waitTextFormat() {
        assertEquals("1 s", waitText(500)); assertEquals("119 s", waitText(119_000))
        assertEquals("2 minutes", waitText(120_000)); assertEquals("3 minutes", waitText(121_000))
    }
}
