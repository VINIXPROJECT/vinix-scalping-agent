
package com.marketai.upstox;

import com.marketai.config.UpstoxProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.http.MediaType;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class UpstoxTokenService {

    private final UpstoxProperties properties;
    private final WebClient client;
    private final AtomicReference<String> token;
    private String cachedStatus = "UNVERIFIED";
    private java.time.Instant checkedAt = java.time.Instant.EPOCH;
    private java.time.Instant lastYes; // when Upstox last confirmed this login
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(UpstoxTokenService.class);

    // JWT expiry is informational only; the broker profile API validates the token.
    public String expiryHint() {
        try {
            String[] parts = requireToken().split("\\.");
            if (parts.length != 3) return "Unknown";
            var payload = new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                java.util.Base64.getUrlDecoder().decode(parts[1]));
            long exp = payload.path("exp").asLong(0);
            return exp > 0 ? java.time.Instant.ofEpochSecond(exp).toString() : "Unknown";
        } catch (Exception e) { return "Unknown"; }
    }
    public synchronized String cachedValidation() {
        if (!hasToken()) return "TOKEN_MISSING";
        try { if (!expiryHint().equals("Unknown") && !java.time.Instant.parse(expiryHint()).isAfter(java.time.Instant.now())) return "INVALID_OR_EXPIRED"; }
        catch (Exception ignored) { }
        if (checkedAt.plusSeconds(30).isBefore(java.time.Instant.now())) {
            String answer = validateToken();
            if (LoginCheck.EXPIRED.equals(answer) && lastYes != null) answer = validateToken(); // a working login is ended only by two answers in a row
            var now = java.time.Instant.now();
            if (LoginCheck.VALID.equals(answer)) lastYes = now;
            cachedStatus = LoginCheck.decide(answer, lastYes, now);
            if (LoginCheck.EXPIRED.equals(cachedStatus)) lastYes = null;
            if (!LoginCheck.VALID.equals(answer)) log.warn("Upstox login check: {}. {}", answer, LoginCheck.VALID.equals(cachedStatus) ? "The login was fine at " + lastYes + ", so prices stay on and it is asked again." : "Log in to Upstox again if this stays.");
            checkedAt = now;
        }
        return cachedStatus;
    }
    public synchronized void invalidateValidation() { checkedAt = java.time.Instant.EPOCH; }


    public UpstoxTokenService(
            UpstoxProperties properties,
            WebClient upstoxWebClient) {

        this.properties = properties;
        this.client = upstoxWebClient;
        this.token = new AtomicReference<>(
                properties.accessToken());
    }

    /**
     * Check whether an access token is available.
     */
    public boolean hasToken() {
        String t = token.get();
        return t != null && !t.isBlank();
    }

    /**
     * Return the available access token.
     */
    public String requireToken() {
        String t = token.get();

        if (t == null || t.isBlank()) {
            throw new IllegalStateException(
                    "Login with Upstox first");
        }

        return t;
    }

    /**
     * Exchange OAuth authorization code
     * for an Upstox access token.
     */
    public synchronized void exchange(String code) {

        JsonNode result = client.post()
                .uri("/v2/login/authorization/token")
                .contentType(
                        MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .body(BodyInserters.fromFormData("code", code)
                        .with("client_id",
                                properties.clientId())
                        .with("client_secret",
                                properties.clientSecret())
                        .with("redirect_uri",
                                properties.redirectUri())
                        .with("grant_type",
                                "authorization_code"))
                .retrieve()
                .bodyToMono(JsonNode.class)
                .block(Duration.ofSeconds(20));

        String value = result == null
                ? ""
                : result.path("access_token").asText();

        if (value.isBlank()) {
            throw new IllegalStateException(
                    "Access token missing in Upstox response");
        }

        token.set(value.trim());
        lastYes = null;
        invalidateValidation();
    }

    /**
     * Validate the access token against
     * the Upstox User Profile API.
     */
    public String validateToken() {

        if (!hasToken()) {
            return "TOKEN_MISSING";
        }

        try {

            JsonNode response = client.get()
                    .uri("/v2/user/profile")
                    .headers(headers ->
                            headers.setBearerAuth(
                                    requireToken()))
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .bodyToMono(JsonNode.class)
                    .block(Duration.ofSeconds(15));

            if (response != null
                    && "success".equalsIgnoreCase(
                    response.path("status").asText())) {

                return "VALID";
            }

            return "UNVERIFIED";

        } catch (WebClientResponseException e) {

            int statusCode = e.getStatusCode().value();

            if (statusCode == 401
                    || e.getResponseBodyAsString()
                    .contains("UDAPI100050")) {

                return "INVALID_OR_EXPIRED";
            }

            if (statusCode == 403) {
                return "PERMISSION_DENIED";
            }

            if (statusCode == 429) {
                return "RATE_LIMIT_EXCEEDED";
            }

            return "UPSTOX_HTTP_" + statusCode;

        } catch (Exception e) {

            return "VALIDATION_FAILED";
        }
    }
}
