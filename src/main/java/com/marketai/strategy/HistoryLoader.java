package com.marketai.strategy;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.audit.AuditData;
import com.marketai.audit.Ohlcv;
import com.marketai.upstox.UpstoxTokenService;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Consumer;

/** Months of 1-minute candles from Upstox v3 (data from Jan 2022; at most one month per request). */
@Service
public class HistoryLoader {
    private final WebClient client;
    private final UpstoxTokenService tokens;

    public HistoryLoader(WebClient upstoxWebClient, UpstoxTokenService tokens) {
        this.client = upstoxWebClient;
        this.tokens = tokens;
    }

    public List<Ohlcv> minutes(String key, LocalDate from, LocalDate to, Consumer<String> progress) throws InterruptedException {
        if (!"VALID".equals(tokens.cachedValidation())) throw new IllegalStateException("Log in to Upstox first");
        LocalDate earliest = LocalDate.of(2022, 1, 1);
        if (from.isBefore(earliest)) from = earliest;
        var bars = new TreeMap<Instant, Ohlcv>();
        int chunk = 0;
        for (LocalDate start = from; !start.isAfter(to); start = start.plusMonths(1)) {
            LocalDate end = start.plusMonths(1).minusDays(1);
            if (end.isAfter(to)) end = to;
            final String a = start.toString(), b = end.toString();
            progress.accept("Loading " + a + " to " + b + " (" + (++chunk) + ")");
            JsonNode r = client.get().uri(u -> u.pathSegment("v3", "historical-candle", key, "minutes", "1", b, a).build())
                    .headers(h -> h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(JsonNode.class)
                    .block(Duration.ofSeconds(30));
            for (Ohlcv o : AuditData.parse(r)) bars.put(o.time(), o);
            Thread.sleep(400); // well under Upstox's 500 requests/minute
        }
        return List.copyOf(bars.values());
    }
}
