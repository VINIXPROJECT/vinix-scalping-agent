package com.marketai.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;

/**
 * Minimal client for the NSE website's JSON endpoints (www.nseindia.com/api/...).
 * These are NOT an official API: they need the session cookies the home page sets, browser-like
 * headers and a slow request rate, and NSE can change or block them at any time.
 * One request at a time, at most one every throttleMs. On 401/403 the cookies are refreshed once.
 */
public class NseClient {
    private static final String BASE = "https://www.nseindia.com";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36";
    private final ObjectMapper mapper;
    private final long throttleMs;
    private final HttpClient http;
    private Instant primed = Instant.EPOCH;
    private long last;

    public NseClient(ObjectMapper mapper, long throttleMs) {
        this.mapper = mapper;
        this.throttleMs = throttleMs;
        var cookies = new CookieManager();
        cookies.setCookiePolicy(CookiePolicy.ACCEPT_ALL);
        this.http = HttpClient.newBuilder().cookieHandler(cookies).followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(15)).version(HttpClient.Version.HTTP_1_1).build();
    }

    private synchronized void pace() throws InterruptedException {
        long wait = last + throttleMs - System.currentTimeMillis();
        if (wait > 0) Thread.sleep(wait);
        last = System.currentTimeMillis();
    }

    private HttpRequest.Builder request(String url, String accept) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(25)).GET()
                .header("User-Agent", UA).header("Accept", accept)
                .header("Accept-Language", "en-US,en;q=0.9").header("Referer", BASE + "/");
    }

    private void prime() throws Exception {
        if (primed.plus(Duration.ofMinutes(20)).isAfter(Instant.now())) return;
        pace();
        http.send(request(BASE + "/", "text/html,application/xhtml+xml").build(), HttpResponse.BodyHandlers.discarding());
        primed = Instant.now();
    }

    /** GET a JSON endpoint path such as "/api/holiday-master?type=trading". */
    public synchronized JsonNode get(String pathAndQuery) throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            prime();
            pace();
            var res = http.send(request(BASE + pathAndQuery, "application/json, text/plain, */*").build(), HttpResponse.BodyHandlers.ofString());
            int code = res.statusCode();
            if ((code == 401 || code == 403) && attempt == 0) { primed = Instant.EPOCH; continue; }
            if (code != 200) throw new IllegalStateException("NSE " + pathAndQuery + " returned HTTP " + code);
            String body = res.body().trim();
            if (body.isEmpty() || body.charAt(0) == '<') throw new IllegalStateException("NSE " + pathAndQuery + " returned HTML instead of JSON (blocked?)");
            return mapper.readTree(body);
        }
        throw new IllegalStateException("NSE " + pathAndQuery + " refused access");
    }
}
