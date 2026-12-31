package com.bench.tanaw.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoginPanelTest {
    @Test fun signInOnlyNeedsBothFields() {
        assertEquals("empty", loginProblem(false, " ", "x", ""))
        assertEquals("empty", loginProblem(false, "bench", "", ""))
        assertNull(loginProblem(false, "bench", "x", ""))
    }

    @Test fun setupChecksLengthThenMatch() {
        assertEquals("invalid", loginProblem(true, "ab", "longenough", "longenough"))
        assertEquals("invalid", loginProblem(true, "bench", "short", "short"))
        assertEquals("mismatch", loginProblem(true, "bench", "longenough", "longenougj"))
        assertNull(loginProblem(true, " bench ", "longenough", "longenough"))
    }
}
