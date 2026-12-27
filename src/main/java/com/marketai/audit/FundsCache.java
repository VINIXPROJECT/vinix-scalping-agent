package com.marketai.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.upstox.UpstoxTokenService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/** Upstox equity available margin, refreshed every minute after login. NaN = unknown or older than 3 minutes. */
@Service
public class FundsCache {
    private final WebClient client;
    private final UpstoxTokenService tokens;
    private volatile double available = Double.NaN;
    private volatile Instant at = Instant.EPOCH;
    private volatile String error = "";

    public FundsCache(WebClient upstoxWebClient, UpstoxTokenService tokens) {
        this.client = upstoxWebClient;
        this.tokens = tokens;
    }

    @Scheduled(initialDelay = 20_000, fixedDelay = 60_000)
    public void refresh() {
        if (!"VALID".equals(tokens.cachedValidation())) return;
        try {
            JsonNode r = client.get().uri(u -> u.pathSegment("v2", "user", "get-funds-and-margin").build())
                    .headers(h -> h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(10));
            double a = r == null ? Double.NaN : r.path("data").path("equity").path("available_margin").asDouble(Double.NaN);
            if (!Double.isFinite(a)) throw new IllegalStateException("No equity available_margin in the response");
            available = a;
            at = Instant.now();
            error = "";
        } catch (Exception e) {
            error = String.valueOf(e.getMessage());
        }
    }

    public double available() { return at.plusSeconds(180).isAfter(Instant.now()) ? available : Double.NaN; }

    public Map<String, Object> status() {
        return Map.of("available", Double.isNaN(available()) ? "unknown" : available(), "checkedAt", at.equals(Instant.EPOCH) ? "never" : at.toString(), "error", error);
    }
}
