package com.marketai.upstox;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

/** One lost answer must not close price lines that work; a clear no still ends the login at once. */
class LoginCheckTest {
    static final Instant T = Instant.parse("2026-12-30T04:37:00Z");

    @Test void aFailedQuestionIsNotANo() {
        for (String a : new String[]{"VALIDATION_FAILED", "RATE_LIMIT_EXCEEDED", "UPSTOX_HTTP_503", "UNVERIFIED", "PERMISSION_DENIED"}) {
            assertEquals("VALID", LoginCheck.decide(a, T.minusSeconds(30), T), a);
            assertEquals(a, LoginCheck.decide(a, T.minusSeconds(600), T), "ten minutes without a yes is too long");
            assertEquals(a, LoginCheck.decide(a, null, T), "never confirmed");
        }
    }
    @Test void aClearAnswerCountsAtOnce() {
        assertEquals("INVALID_OR_EXPIRED", LoginCheck.decide("INVALID_OR_EXPIRED", T.minusSeconds(1), T)); assertEquals("TOKEN_MISSING", LoginCheck.decide("TOKEN_MISSING", T.minusSeconds(1), T)); assertEquals("VALID", LoginCheck.decide("VALID", null, T));
    }
}
