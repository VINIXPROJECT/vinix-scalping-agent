package com.marketai.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/** Login with the PIN, log out, and "do I need to log in". Reachable without a login (see AccessControl). */
@RestController
@RequestMapping("/api/v1/session")
public class SessionController {
    static final String COOKIE = "marketai_session";
    private final AccessControl access;

    public SessionController(AccessControl access) { this.access = access; }

    static String tokenOf(HttpServletRequest req) {
        Cookie[] cs = req.getCookies();
        if (cs == null) return null;
        for (Cookie c : cs) if (COOKIE.equals(c.getName())) return c.getValue();
        return null;
    }

    private static String cookie(HttpServletRequest req, String value, long seconds) {
        boolean https = req.isSecure() || "https".equalsIgnoreCase(req.getHeader("X-Forwarded-Proto"));
        return COOKIE + "=" + value + "; Path=/; HttpOnly; SameSite=Lax; Max-Age=" + seconds + (https ? "; Secure" : "");
    }

    @GetMapping
    public Map<String, Object> status(HttpServletRequest req, HttpServletResponse res) {
        res.setHeader("Cache-Control", "no-store");
        return access.status(tokenOf(req));
    }

    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody Map<String, String> body, HttpServletRequest req, HttpServletResponse res) {
        res.setHeader("Cache-Control", "no-store");
        var r = access.login(body == null ? null : body.get("pin"), req.getRemoteAddr());
        var m = new LinkedHashMap<String, Object>();
        m.put("ok", r.ok());
        m.put("message", r.message());
        res.setStatus(r.status());
        if (r.ok()) res.addHeader("Set-Cookie", cookie(req, r.token(), access.sessionSeconds()));
        else try { Thread.sleep(400); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return m;
    }

    @PostMapping("/logout")
    public Map<String, Object> logout(HttpServletRequest req, HttpServletResponse res) {
        access.logout(tokenOf(req));
        res.addHeader("Set-Cookie", cookie(req, "", 0));
        return Map.of("ok", true);
    }
}
