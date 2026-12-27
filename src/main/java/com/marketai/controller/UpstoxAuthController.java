package com.marketai.controller;

import com.marketai.config.UpstoxProperties;
import com.marketai.upstox.UpstoxTokenService;
import jakarta.servlet.http.HttpSession;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.web.util.UriComponentsBuilder;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth/upstox")
public class UpstoxAuthController {
    private final UpstoxProperties properties;
    private final UpstoxTokenService tokens;
    private final SecureRandom random = new SecureRandom();
    private record Pending(String state, Instant expires) {}
    public UpstoxAuthController(UpstoxProperties properties, UpstoxTokenService tokens) {
        this.properties = properties; this.tokens = tokens;
    }
    @GetMapping("/login")
    public ResponseEntity<?> login(HttpSession session) {
        if (properties.clientId().isBlank() || properties.clientSecret().isBlank())
            return ResponseEntity.badRequest().body(Map.of("message", "Configure Upstox client credentials"));
        byte[] bytes = new byte[32]; random.nextBytes(bytes);
        String state = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        session.setAttribute("upstox.pending", new Pending(state, Instant.now().plusSeconds(600)));
        var uri = UriComponentsBuilder.fromUriString(properties.baseUrl())
            .path("/v2/login/authorization/dialog")
            .queryParam("response_type", "code").queryParam("client_id", "{id}")
            .queryParam("redirect_uri", "{redirect}").queryParam("state", "{state}")
            .encode().buildAndExpand(properties.clientId(), properties.redirectUri(), state).toUri();
        return ResponseEntity.status(HttpStatus.FOUND).location(uri).cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping("/callback")
    public ResponseEntity<?> callback(@RequestParam(name="code", required=false) String code,
            @RequestParam(name="state", required=false) String state, HttpSession session) {
        Pending pending;
        synchronized (session) {
            pending = (Pending) session.getAttribute("upstox.pending");
            session.removeAttribute("upstox.pending");
        }
        if (pending == null || state == null || code == null || code.isBlank()
            || Instant.now().isAfter(pending.expires())
            || !MessageDigest.isEqual(pending.state().getBytes(StandardCharsets.UTF_8), state.getBytes(StandardCharsets.UTF_8)))
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(Map.of("message", "Invalid or expired login. Start again."));
        try { tokens.exchange(code); }
        catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).cacheControl(CacheControl.noStore())
                .body(Map.of("message", "Token exchange failed. Start a new login."));
        }
        return ResponseEntity.status(HttpStatus.SEE_OTHER).location(java.net.URI.create("/"))
            .cacheControl(CacheControl.noStore()).build();
    }
    @GetMapping("/status")
    public ResponseEntity<?> status() {

        String validationStatus = tokens.cachedValidation();
        boolean valid = "VALID".equals(validationStatus);

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(Map.of(
                        "tokenPresent", tokens.hasToken(),
                        "validityVerified", valid,
                        "authenticated", valid,
                        "validationStatus", validationStatus,
                        "expiryHint", tokens.expiryHint()
                ));
    }
}
