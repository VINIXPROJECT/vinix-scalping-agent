package com.marketai.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Who may open the dashboard and its API. All rules live here (no web classes), so they are unit tested.
 * <ul>
 * <li><b>MARKETAI_PIN set</b> (at least 6 characters): every page and API call needs a login with that PIN, from any address,
 *     this computer included. A login lasts MARKETAI_SESSION_HOURS (default 12) and is remembered in an HttpOnly cookie.
 *     5 wrong PINs from one address lock that address for 5 minutes.</li>
 * <li><b>No PIN</b>: only this computer (loopback) is let in. Any other address gets a 403 that says how to set a PIN.
 *     So opening the app to a phone or the network is never possible by accident without a PIN.</li>
 * </ul>
 * The login page, the session calls and the Upstox login callback (which checks its own one-time state) are always reachable.
 * Sessions live in memory: restarting the app logs everyone out.
 */
@Service
public class AccessControl {
    public enum Verdict { ALLOW, LOGIN_REQUIRED, FORBIDDEN_REMOTE }
    public record Login(boolean ok, String token, int status, String message) {}
    private record Fail(int count, Instant lockedUntil) {}

    public static final int MIN_PIN = 6, MAX_FAILS = 5, LOCK_SECONDS = 300, MAX_SESSIONS = 20;

    private final Clock clock;
    private final byte[] pinHash;
    private final long sessionSeconds;
    private final String problem;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Instant> sessions = new LinkedHashMap<>();
    private final Map<String, Fail> fails = new LinkedHashMap<>();

    @Autowired
    public AccessControl(@Value("${access.pin:}") String pin, @Value("${access.session-hours:12}") int hours) {
        this(pin, hours, Clock.systemUTC());
    }

    AccessControl(String pin, int hours, Clock clock) {
        this.clock = clock;
        this.sessionSeconds = Math.max(1, Math.min(hours, 24 * 30)) * 3600L;
        String p = pin == null ? "" : pin.trim();
        if (p.isEmpty()) { pinHash = null; problem = ""; }
        else if (p.length() < MIN_PIN) { pinHash = null; problem = "MARKETAI_PIN is shorter than " + MIN_PIN + " characters, so it is ignored. Use at least " + MIN_PIN + "."; }
        else { pinHash = sha(p); problem = ""; }
    }

    private static byte[] sha(String s) {
        try { return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    public boolean enabled() { return pinHash != null; }
    public String problem() { return problem; }

    public static boolean loopback(String addr) {
        return addr != null && (addr.equals("127.0.0.1") || addr.startsWith("127.") || addr.equals("::1") || addr.equals("0:0:0:0:0:0:0:1"));
    }

    /** Pages and calls that must work without a login. */
    static boolean isPublic(String path) {
        if (path == null || path.contains("..") || path.contains("%2e") || path.contains("%2E") || path.contains("//")) return false;
        return path.equals("/login.html") || path.equals("/vinix.css") || path.equals("/depth.css") || path.equals("/favicon.ico") || path.equals("/api/v1/session") || path.startsWith("/api/v1/session/")
                || path.equals("/api/v1/auth/upstox/callback");
    }

    public synchronized Verdict decide(String path, String remoteAddr, String token) {
        if (isPublic(path)) return Verdict.ALLOW;
        if (!enabled()) return loopback(remoteAddr) ? Verdict.ALLOW : Verdict.FORBIDDEN_REMOTE;
        return validSession(token) ? Verdict.ALLOW : Verdict.LOGIN_REQUIRED;
    }

    public synchronized boolean validSession(String token) {
        if (token == null || token.isEmpty()) return false;
        var until = sessions.get(token);
        if (until == null) return false;
        if (!until.isAfter(clock.instant())) { sessions.remove(token); return false; }
        return true;
    }

    public synchronized Login login(String pin, String remoteAddr) {
        if (!enabled()) return new Login(false, null, 400, "No PIN is set. Set MARKETAI_PIN in IntelliJ and restart.");
        Instant now = clock.instant();
        String who = remoteAddr == null ? "?" : remoteAddr;
        var f = fails.get(who);
        if (f != null && f.lockedUntil() != null && f.lockedUntil().isAfter(now)) {
            long mins = Math.max(1, (java.time.Duration.between(now, f.lockedUntil()).getSeconds() + 59) / 60);
            return new Login(false, null, 429, "Too many wrong PINs. Try again in " + mins + " minute" + (mins == 1 ? "" : "s") + ".");
        }
        boolean ok = pin != null && MessageDigest.isEqual(pinHash, sha(pin.trim()));
        if (!ok) {
            int c = (f == null || (f.lockedUntil() != null && !f.lockedUntil().isAfter(now)) ? 0 : f.count()) + 1;
            fails.put(who, c >= MAX_FAILS ? new Fail(0, now.plusSeconds(LOCK_SECONDS)) : new Fail(c, null));
            if (fails.size() > 500) fails.remove(fails.keySet().iterator().next());
            return c >= MAX_FAILS ? new Login(false, null, 429, "Too many wrong PINs. Locked for " + (LOCK_SECONDS / 60) + " minutes.")
                    : new Login(false, null, 401, "Wrong PIN. " + (MAX_FAILS - c) + " tr" + (MAX_FAILS - c == 1 ? "y" : "ies") + " left.");
        }
        fails.remove(who);
        sessions.values().removeIf(u -> !u.isAfter(now));
        while (sessions.size() >= MAX_SESSIONS) sessions.remove(sessions.keySet().iterator().next());
        byte[] b = new byte[32]; random.nextBytes(b);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        sessions.put(token, now.plusSeconds(sessionSeconds));
        return new Login(true, token, 200, "ok");
    }

    public synchronized void logout(String token) { if (token != null) sessions.remove(token); }
    public long sessionSeconds() { return sessionSeconds; }

    public synchronized Map<String, Object> status(String token) {
        var m = new LinkedHashMap<String, Object>();
        m.put("required", enabled());
        m.put("loggedIn", enabled() && validSession(token));
        m.put("sessionHours", sessionSeconds / 3600);
        m.put("problem", problem);
        return m;
    }
}
