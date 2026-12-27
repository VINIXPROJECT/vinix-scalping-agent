package com.marketai.security;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static com.marketai.security.AccessControl.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

class AccessControlTest {
    static class T extends Clock {
        Instant now = Instant.parse("2026-12-21T05:00:00Z");
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return now; }
    }

    @Test void withoutAPinOnlyThisComputerGetsIn() {
        var a = new AccessControl("", 12, new T());
        assertFalse(a.enabled());
        assertEquals(ALLOW, a.decide("/paper.html", "127.0.0.1", null));
        assertEquals(ALLOW, a.decide("/api/v1/paper", "0:0:0:0:0:0:0:1", null));
        assertEquals(FORBIDDEN_REMOTE, a.decide("/api/v1/paper", "192.168.1.20", null));
        assertEquals(FORBIDDEN_REMOTE, a.decide("/paper.html", "100.101.102.103", null), "a Tailscale or proxy address is not this computer");
        assertEquals(FORBIDDEN_REMOTE, a.decide("/paper.html", null, null), "unknown address is refused");
        assertFalse(a.login("123456", "127.0.0.1").ok(), "no login without a PIN");
    }

    @Test void aTooShortPinIsIgnoredAndSaysSo() {
        var a = new AccessControl("1234", 12, new T());
        assertFalse(a.enabled());
        assertTrue(a.problem().contains("shorter than 6"));
        assertEquals(FORBIDDEN_REMOTE, a.decide("/paper.html", "10.0.0.5", null));
    }

    @Test void withAPinEveryoneNeedsALogin() {
        var a = new AccessControl("482913", 12, new T());
        assertTrue(a.enabled());
        assertEquals(LOGIN_REQUIRED, a.decide("/paper.html", "127.0.0.1", null), "even this computer");
        assertEquals(LOGIN_REQUIRED, a.decide("/api/v1/broker/execution/live", "127.0.0.1", null));
        assertEquals(LOGIN_REQUIRED, a.decide("/api/v1/paper", "192.168.1.20", "not-a-token"));
        var ok = a.login(" 482913 ", "192.168.1.20");
        assertTrue(ok.ok());
        assertEquals(ALLOW, a.decide("/api/v1/paper", "192.168.1.20", ok.token()));
        a.logout(ok.token());
        assertEquals(LOGIN_REQUIRED, a.decide("/api/v1/paper", "192.168.1.20", ok.token()), "logged out");
    }

    @Test void loginPageSessionCallsAndUpstoxCallbackAreAlwaysOpen() {
        var a = new AccessControl("482913", 12, new T());
        for (String p : new String[]{"/login.html", "/vinix.css", "/api/v1/session", "/api/v1/session/login", "/api/v1/session/logout", "/api/v1/auth/upstox/callback", "/favicon.ico"})
            assertEquals(ALLOW, a.decide(p, "192.168.1.20", null), p);
        for (String p : new String[]{"/", "/index.html", "/paper.html", "/api/v1/auth/upstox/login", "/api/v1/auth/upstox/callback2", "/api/v1/session/../paper", "/api/v1/session//x", "/login.html/../paper.html", "/actuator/health"})
            assertEquals(LOGIN_REQUIRED, a.decide(p, "192.168.1.20", null), p);
    }

    @Test void fiveWrongPinsLockThatAddressForFiveMinutes() {
        var t = new T(); var a = new AccessControl("482913", 12, t);
        for (int i = 1; i <= 4; i++) { var r = a.login("000000", "10.0.0.9"); assertEquals(401, r.status()); assertTrue(r.message().contains((5 - i) + " tr"), r.message()); }
        var fifth = a.login("000000", "10.0.0.9");
        assertEquals(429, fifth.status());
        assertEquals(429, a.login("482913", "10.0.0.9").status(), "even the right PIN is refused while locked");
        assertTrue(a.login("482913", "10.0.0.10").ok(), "another address is not locked");
        t.now = t.now.plusSeconds(301);
        assertTrue(a.login("482913", "10.0.0.9").ok(), "lock ends after 5 minutes");
    }

    @Test void aGoodLoginResetsTheCountAndSessionsExpire() {
        var t = new T(); var a = new AccessControl("482913", 2, t);
        for (int i = 0; i < 3; i++) a.login("111111", "10.0.0.9");
        var ok = a.login("482913", "10.0.0.9");
        assertTrue(ok.ok());
        for (int i = 0; i < 3; i++) assertEquals(401, a.login("111111", "10.0.0.9").status(), "count started again from 0");
        t.now = t.now.plusSeconds(2 * 3600 - 1);
        assertTrue(a.validSession(ok.token()));
        t.now = t.now.plusSeconds(2);
        assertFalse(a.validSession(ok.token()), "expired after the session hours");
        assertEquals(LOGIN_REQUIRED, a.decide("/paper.html", "127.0.0.1", ok.token()));
    }

    @Test void tokensAreRandomAndOldSessionsAreDropped() {
        var a = new AccessControl("482913", 12, new T());
        var first = a.login("482913", "1.1.1.1").token();
        assertNotEquals(first, a.login("482913", "1.1.1.1").token());
        assertTrue(first.length() >= 40);
        for (int i = 0; i < AccessControl.MAX_SESSIONS + 5; i++) a.login("482913", "1.1.1.1");
        assertFalse(a.validSession(first), "oldest sessions are removed beyond the limit");
    }

    @Test void statusSaysWhetherALoginIsNeeded() {
        var a = new AccessControl("482913", 12, new T());
        assertEquals(true, a.status(null).get("required"));
        assertEquals(false, a.status(null).get("loggedIn"));
        var tok = a.login("482913", "1.1.1.1").token();
        assertEquals(true, a.status(tok).get("loggedIn"));
        assertEquals(false, new AccessControl("", 12, new T()).status(null).get("required"));
    }
}
