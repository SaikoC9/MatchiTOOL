package com.matchi.tool

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouterLoginTest {
    @Test fun goformJsonIsAccepted() {
        assertTrue(RouterLogin.looksLikeGoformJson("{\"LD\":\"ABC123\"}"))
        assertTrue(RouterLogin.looksLikeGoformJson("  {}\n"))   // old firmware: an object without LD
    }

    @Test fun otherAnswersAreRefused() {
        for (b in listOf("", "   ", "<html><body>404</body></html>", "Not Found", "[]", "{", "}", "ok"))
            assertFalse(b, RouterLogin.looksLikeGoformJson(b))
    }
}
