package com.marketai.commodity;

import com.fasterxml.jackson.databind.*;
import com.marketai.audit.*;
import com.marketai.upstox.UpstoxTokenService;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** All commodity market data from Upstox: the contract list, candles, live quotes and the exchange hours. It only reads; there is no order call here. */
@Service
public class CommodityData {
    public record Contract(String commodity, String key, String symbol, LocalDate expiry, double lotSize, double multiplier, String warning, double tick) {
        public Contract(String commodity, String key, String symbol, LocalDate expiry, double lotSize, double multiplier, String warning) { this(commodity, key, symbol, expiry, lotSize, multiplier, warning, 0); }
    }
    static final String LIST = "https://assets.upstox.com/market-quote/instruments/exchange/MCX.json.gz";

    private final WebClient client; private final UpstoxTokenService tokens; private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public CommodityData(WebClient upstoxWebClient, UpstoxTokenService tokens, ObjectMapper json) { this.client = upstoxWebClient; this.tokens = tokens; this.json = json; }

    public boolean loggedIn() { return "VALID".equals(tokens.cachedValidation()); }
    /** Null when all is well. A connection that fails for a moment is not the same as being logged out. */
    public String loginProblem() { return loginProblem(tokens.cachedValidation()); }
    static String loginProblem(String state) {
        return "VALID".equals(state) ? null : "TOKEN_MISSING".equals(state) || "INVALID_OR_EXPIRED".equals(state) ? "Log in to Upstox to get commodity prices" : "Upstox cannot be reached right now; trying again";
    }

    /** The future to trade for each commodity today. */
    public Map<String, Contract> contracts(LocalDate today, int rollDays) throws Exception {
        var r = http.send(HttpRequest.newBuilder(URI.create(LIST)).timeout(Duration.ofSeconds(45)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        if (r.statusCode() != 200) throw new IllegalStateException("MCX contract list: answer " + r.statusCode());
        try (var in = new GZIPInputStream(new java.io.ByteArrayInputStream(r.body()))) { return pick(json.readTree(in), today, rollDays); }
    }
    /** The nearest future with at least rollDays left; near its last days a contract gets thin and margins rise. */
    static Map<String, Contract> pick(JsonNode all, LocalDate today, int rollDays) {
        var m = new LinkedHashMap<String, Contract>();
        for (var s : CommoditySpec.ALL) {
            Contract best = null;
            for (JsonNode n : all) {
                if (!"FUT".equals(n.path("instrument_type").asText()) || !"MCX_FO".equals(n.path("segment").asText()) || !isIt(n, s) || n.path("instrument_key").asText().isBlank()) continue;
                var d = Instant.ofEpochMilli(n.path("expiry").asLong()).atZone(MarketHours.IST).toLocalDate(); if (d.isBefore(today)) continue;
                boolean ok = !d.isBefore(today.plusDays(rollDays)), bestOk = best != null && !best.expiry().isBefore(today.plusDays(rollDays));
                if (best != null && (bestOk ? !ok || !d.isBefore(best.expiry()) : !ok && !d.isAfter(best.expiry()))) continue;
                double lot = n.path("lot_size").asDouble(), mul = n.path("qty_multiplier").asDouble();
                best = new Contract(s.id(), n.path("instrument_key").asText(), n.path("trading_symbol").asText(s.symbols().get(0)), d, lot, mul, sizeWarning(s, lot, mul), n.path("tick_size").asDouble());
            }
            if (best != null) m.put(s.id(), best);
        }
        return m;
    }
    private static boolean isIt(JsonNode n, CommoditySpec s) {
        for (var f : List.of("asset_symbol", "underlying_symbol", "name")) if (s.symbols().contains(n.path(f).asText().trim().toUpperCase(Locale.ROOT))) return true;
        return s.symbols().contains(n.path("trading_symbol").asText().trim().toUpperCase(Locale.ROOT).split("[\\s\\d]")[0]);
    }
    /** The size of one lot is fixed in CommoditySpec. When the broker's list clearly says something else, the screen shows it. */
    static String sizeWarning(CommoditySpec s, double lot, double mul) {
        var known = new HashSet<Double>(List.of(s.perPoint(), 1.0)); if (s.id().equals("GOLD")) known.add(100.0);
        for (double v : new double[]{lot, mul}) if (v > 0 && !known.contains(v)) return "The broker's list shows a lot size of " + (v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v)) + ". This app counts ₹" + (long) s.perPoint() + " per point. Please check it before trusting the rupee figures.";
        return null;
    }

    /** Finished days plus today, oldest first. Today's last candle may still be running. */
    public List<Ohlcv> candles(String key, int frame, LocalDate from, LocalDate to, boolean withToday) throws InterruptedException {
        var bars = new TreeMap<Instant, Ohlcv>();
        for (var a = from; !a.isAfter(to); a = a.plusDays(28)) {
            var b = a.plusDays(27).isAfter(to) ? to : a.plusDays(27); final String x = a.toString(), y = b.toString();
            JsonNode r = client.get().uri(u -> u.pathSegment("v3", "historical-candle", key, "minutes", "" + frame, y, x).build()).headers(h -> h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(20));
            for (var o : AuditData.parse(r)) bars.put(o.time(), o); Thread.sleep(300);
        }
        if (withToday) for (var o : today(key, frame)) bars.put(o.time(), o);
        return new ArrayList<>(bars.values());
    }
    public List<Ohlcv> today(String key, int frame) {
        JsonNode r = client.get().uri(u -> u.pathSegment("v3", "historical-candle", "intraday", key, "minutes", "" + frame).build()).headers(h -> h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(12));
        return AuditData.parse(r);
    }

    public Map<String, CommodityBroker.Quote> quotes(Collection<String> keys, Instant now) {
        if (keys.isEmpty()) return Map.of(); var list = String.join(",", keys);
        JsonNode r = client.get().uri(u -> u.path("/v2/market-quote/quotes").queryParam("instrument_key", list).build()).headers(h -> h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(8));
        return quotes(r, now);
    }
    static Map<String, CommodityBroker.Quote> quotes(JsonNode r, Instant now) {
        var m = new HashMap<String, CommodityBroker.Quote>(); if (r == null || !"success".equals(r.path("status").asText())) return m;
        for (JsonNode n : r.path("data")) {
            double last = n.path("last_price").asDouble(); if (!(last > 0) || n.path("instrument_token").asText().isBlank()) continue;
            Instant traded = null; try { long ms = Long.parseLong(n.path("last_trade_time").asText("0").trim()); if (ms > 0) traded = Instant.ofEpochMilli(ms); } catch (NumberFormatException e) { /* unknown stays unknown */ }
            m.put(n.path("instrument_token").asText(), new CommodityBroker.Quote(last, n.path("depth").path("buy").path(0).path("price").asDouble(), n.path("depth").path("sell").path(0).path("price").asDouble(), n.path("volume").asDouble(), n.path("oi").asDouble(), traded, now, n.path("depth").path("buy").path(0).path("quantity").asDouble(), n.path("depth").path("sell").path(0).path("quantity").asDouble(), new Depth(levels(n.path("depth").path("buy")), levels(n.path("depth").path("sell")))));
        }
        return m;
    }

    private static List<Depth.Level> levels(JsonNode side) { var l = new ArrayList<Depth.Level>(); for (JsonNode x : side) { double p = x.path("price").asDouble(), q = x.path("quantity").asDouble(); if (p == 0 && q == 0) continue; l.add(new Depth.Level(p, q)); } return List.copyOf(l); }

    /** What Upstox would block for one lot, for a buy. It only asks for a figure; nothing is ordered. For MCX the quantity is the number of lots (seen on 29 Dec 2026: 250 for gas gave the margin of 250 lots). Null when it gives none. */
    public Double margin(Contract c) { return margin(c, 1); }
    public Double margin(Contract c, int side) {
        JsonNode r = client.post().uri(u -> u.path("/v2/charges/margin").build()).headers(h -> h.setBearerAuth(tokens.requireToken())).bodyValue(Map.of("instruments", List.of(Map.of("instrument_key", c.key(), "quantity", 1, "product", "I", "transaction_type", side > 0 ? "BUY" : "SELL")))).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(12));
        return margin(r);
    }
    static Double margin(JsonNode r) { double v = r == null ? 0 : r.path("data").path("final_margin").asDouble(r.path("data").path("required_margin").asDouble()); return v > 0 && Double.isFinite(v) ? v : null; }
    /** Every future of the four commodities that is listed now, nearest first. */
    public Map<String, List<Contract>> listed(LocalDate today) throws Exception {
        var r = http.send(HttpRequest.newBuilder(URI.create(LIST)).timeout(Duration.ofSeconds(45)).GET().build(), HttpResponse.BodyHandlers.ofByteArray()); if (r.statusCode() != 200) throw new IllegalStateException("MCX contract list: answer " + r.statusCode());
        JsonNode all; try (var in = new GZIPInputStream(new java.io.ByteArrayInputStream(r.body()))) { all = json.readTree(in); } return listed(all, today);
    }
    static Map<String, List<Contract>> listed(JsonNode all, LocalDate today) {
        var m = new LinkedHashMap<String, List<Contract>>();
        for (var s : CommoditySpec.ALL) { var l = new ArrayList<Contract>(); for (JsonNode n : all) { if (!"FUT".equals(n.path("instrument_type").asText()) || !"MCX_FO".equals(n.path("segment").asText()) || !isIt(n, s) || n.path("instrument_key").asText().isBlank()) continue; var d = Instant.ofEpochMilli(n.path("expiry").asLong()).atZone(MarketHours.IST).toLocalDate(); if (d.isBefore(today)) continue; double lot = n.path("lot_size").asDouble(), mul = n.path("qty_multiplier").asDouble(); l.add(new Contract(s.id(), n.path("instrument_key").asText(), n.path("trading_symbol").asText(s.symbols().get(0)), d, lot, mul, sizeWarning(s, lot, mul), n.path("tick_size").asDouble())); } l.sort(Comparator.comparing(Contract::expiry)); m.put(s.id(), l); }
        return m;
    }

    public MarketHours.Day hours(LocalDate d) {
        JsonNode r = client.get().uri(u -> u.pathSegment("v2", "market", "timings", d.toString()).build()).headers(h -> h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(12));
        return hours(r, d);
    }
    /** An exchange that is not in the answer is closed that day. */
    static MarketHours.Day hours(JsonNode r, LocalDate d) {
        if (r == null || !"success".equals(r.path("status").asText()) || !r.path("data").isArray()) throw new IllegalStateException("No trading hours in the answer");
        Instant a = null, b = null;
        for (JsonNode n : r.path("data")) if ("MCX".equals(n.path("exchange").asText())) {
            long x = n.path("start_time").asLong(), y = n.path("end_time").asLong(); if (x <= 0 || y <= x) continue;
            var s = Instant.ofEpochMilli(x); var e = Instant.ofEpochMilli(y); if (a == null || s.isBefore(a)) a = s; if (b == null || e.isAfter(b)) b = e;
        }
        return a == null ? new MarketHours.Day(d, null, null, true, "MCX is closed today") : new MarketHours.Day(d, a, b, true, "Hours from Upstox");
    }
}
