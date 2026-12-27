package com.marketai.security;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Runs before everything else: lets a request through only when {@link AccessControl} says so. */
@Component
@Order(-200)
public class AccessFilter implements Filter {
    private final AccessControl access;

    public AccessFilter(AccessControl access) { this.access = access; }

    @Override
    public void doFilter(ServletRequest rq, ServletResponse rs, FilterChain chain) throws IOException, ServletException {
        if (!(rq instanceof HttpServletRequest req) || !(rs instanceof HttpServletResponse res)) { chain.doFilter(rq, rs); return; }
        res.setHeader("X-Frame-Options", "SAMEORIGIN");
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("Referrer-Policy", "no-referrer");
        String path = req.getRequestURI();
        var verdict = access.decide(path, req.getRemoteAddr(), SessionController.tokenOf(req));
        switch (verdict) {
            case ALLOW -> chain.doFilter(rq, rs);
            case FORBIDDEN_REMOTE -> {
                res.setStatus(403);
                res.setContentType("text/plain");
                res.setCharacterEncoding("UTF-8");
                res.getWriter().write("This dashboard is open only on the computer it runs on. To use it from another device, set MARKETAI_PIN (at least 6 characters) in IntelliJ and restart.");
            }
            case LOGIN_REQUIRED -> {
                if (path != null && path.startsWith("/api/")) {
                    res.setStatus(401);
                    res.setHeader("Cache-Control", "no-store");
                    res.setContentType("application/json");
                    res.setCharacterEncoding("UTF-8");
                    res.getWriter().write("{\"message\":\"PIN required\",\"loginRequired\":true}");
                } else {
                    String next = path == null || !path.startsWith("/") || path.startsWith("//") ? "/" : path;
                    res.sendRedirect("/login.html?next=" + URLEncoder.encode(next, StandardCharsets.UTF_8));
                }
            }
        }
    }
}
