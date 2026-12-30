package com.marketai.upstox;

import java.time.Duration;
import java.time.Instant;

/**
 * What one answer to "is this login still valid?" means. Only a clear no from Upstox ends a login. When the question itself fails (slow internet, Upstox busy, an error on their side), the last yes
 * stands for ten minutes and the question is asked again every 30 seconds: otherwise one lost answer closes price lines that work. Pure.
 */
public final class LoginCheck {
    public static final String VALID = "VALID", EXPIRED = "INVALID_OR_EXPIRED";
    static final Duration STANDS = Duration.ofMinutes(10);
    private LoginCheck() {}

    /** answer: what the check gave now. lastYes: when Upstox last said yes to this same login, or null. */
    public static String decide(String answer, Instant lastYes, Instant now) {
        if (VALID.equals(answer) || EXPIRED.equals(answer) || "TOKEN_MISSING".equals(answer)) return answer;
        return lastYes != null && Duration.between(lastYes, now).compareTo(STANDS) < 0 ? VALID : answer;
    }
}
