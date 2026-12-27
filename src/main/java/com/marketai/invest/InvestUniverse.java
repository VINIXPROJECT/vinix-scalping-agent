package com.marketai.invest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/** Every NSE cash-market equity from Upstox's public instrument file, minus ETFs, funds and series with a dash (e.g. trade-for-trade). */
@Service
public class InvestUniverse {
    public record Stock(String key, String symbol, String name) {}

    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build();

    public InvestUniverse(ObjectMapper mapper) { this.mapper = mapper; }

    public List<Stock> load() throws Exception {
        var request = HttpRequest.newBuilder(URI.create("https://assets.upstox.com/market-quote/instruments/exchange/NSE.json.gz")).timeout(Duration.ofSeconds(60)).GET().build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IllegalStateException("NSE instrument file HTTP " + response.statusCode());
        var out = new ArrayList<Stock>();
        try (var in = new GZIPInputStream(new java.io.ByteArrayInputStream(response.body()))) {
            for (JsonNode n : mapper.readTree(in)) {
                String key = n.path("instrument_key").asText(), symbol = n.path("trading_symbol").asText(), name = n.path("name").asText(symbol);
                if (!"NSE_EQ".equals(n.path("segment").asText()) || !"EQ".equals(n.path("instrument_type").asText()) || key.isBlank()) continue;
                if (keep(symbol, name)) out.add(new Stock(key, symbol, name));
            }
        }
        return out;
    }

    /** Pure: drops ETFs, index funds, liquid funds and dashed series. */
    public static boolean keep(String symbol, String name) {
        if (symbol == null || symbol.isBlank() || symbol.contains("-")) return false;
        String u = (symbol + " " + (name == null ? "" : name)).toUpperCase(Locale.ROOT);
        for (String bad : new String[]{"ETF", "BEES", "LIQUID", "NIFTY", "SENSEX", "MUTUAL", "FUND", "INDEX"})
            if (u.contains(bad)) return false;
        return true;
    }
}
