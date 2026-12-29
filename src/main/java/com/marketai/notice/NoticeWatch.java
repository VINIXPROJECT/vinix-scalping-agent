package com.marketai.notice;

import com.marketai.ai.*;
import com.marketai.audit.Candles;
import com.marketai.autonomy.AgentRunner;
import com.marketai.broker.ExecutionLedger;
import com.marketai.market.MarketTickService;
import com.marketai.paper.PaperController;
import com.marketai.strategy.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * Compares the app's records with what they were a few seconds ago and writes a notification for what changed. It stands beside the trading code: that code does not know it exists,
 * so a mistake here can never delay or change an order. The first look after a start only remembers, so old events are not told again.
 */
@Service
public class NoticeWatch {
    private final Notices notices; private final ShadowTracker shadow; private final PaperController paper; private final ExecutionLedger ledger; private final MarketTickService ticks; private final AiTrader ai; private final LocalLearning learning; private final AgentRunner runner; private final SkipTracker skips; private Instant roomSeen = Instant.now();
    private final List<String> indices; private boolean primed; private Instant logSeen = Instant.now(); private String drawn = "";
    private final Map<String, String> state = new HashMap<>(); private final Map<String, Double> stops = new HashMap<>(); private final Set<String> stale = new HashSet<>(); private String model, candidate, drift;

    public NoticeWatch(Notices notices, ShadowTracker shadow, PaperController paper, ExecutionLedger ledger, MarketTickService ticks, AiTrader ai, LocalLearning learning, AgentRunner runner, SkipTracker skips,
                       @Value("${strategy.underlyings:NSE_INDEX|Nifty 50,NSE_INDEX|Nifty Bank,BSE_INDEX|SENSEX}") String underlyings) {
        this.notices = notices; this.shadow = shadow; this.paper = paper; this.ledger = ledger; this.ticks = ticks; this.ai = ai; this.learning = learning; this.runner = runner; this.skips = skips;
        indices = Arrays.stream(underlyings.split(",")).map(String::trim).filter(k -> k.contains("_INDEX|")).toList();
    }

    @Scheduled(scheduler = "agents", initialDelay = 40_000, fixedDelay = 4_000)
    public void look() {
        var now = Instant.now(); boolean first = !primed;
        for (Runnable r : List.<Runnable>of(() -> trades(now, first), () -> approvals(now, first), () -> orders(now, first), () -> decisions(now, first), () -> rooms(now), () -> prices(now), () -> learning(now, first))) try { r.run(); } catch (RuntimeException ignored) { }
        primed = true;
    }

    static String money(double v) { return (v < 0 ? "−₹" : "₹") + String.format(Locale.ROOT, "%,.0f", Math.abs(v)); }
    static String name(String strategy) { return strategy == null ? "" : strategy.startsWith(AiTrader.LAB_PREFIX) ? strategy.substring(AiTrader.LAB_PREFIX.length()) + " (test)" : strategy.startsWith(AiTrader.SCALP) ? "Normal scalper" : strategy; }

    private void trades(Instant now, boolean first) {
        var sig = new StringBuilder();
        for (var s : shadow.since(Candles.day(now))) {
            if (s.strategy != null && s.strategy.startsWith("Crew AI")) continue;
            String id = String.valueOf(s.id), is = s.status, was = state.put("t" + id, is); sig.append(id).append(is);
            if (first) continue;
            if (was == null) notices.add("Trade opened", "INFO", "Paper trade: " + s.symbol, String.format(Locale.ROOT, "%s bought at %.2f, stop %.2f, target %.2f. No real money.", name(s.strategy), s.entry, s.premiumStop, s.premiumTarget), s.underlyingSymbol, "in|" + id, now);
            if (!"OPEN".equals(is) && (was == null || "OPEN".equals(was)) && !"Not observed".equals(s.outcome)) {
                Double net = ShadowTracker.netInr(s); String type = "Stop".equals(s.outcome) ? "Stop hit" : "Target".equals(s.outcome) ? "Target reached" : "Trade closed";
                notices.add(type, net == null ? "INFO" : net > 0 ? "GOOD" : "BAD", type + ": " + s.symbol, name(s.strategy) + ", paper, " + (net == null ? "result not checked" : money(net) + " after charges") + ".", s.underlyingSymbol, "out|" + id, now);
            }
            if ("OPEN".equals(is) && s.sellKey == null && s.bestUnderlying > 0) {
                double t = ExitPolicy.trailedStop("CE".equals(s.direction), s.underlyingEntry, s.underlyingStop, s.bestUnderlying), before = stops.getOrDefault(id, s.underlyingStop), risk = Math.abs(s.underlyingEntry - s.underlyingStop);
                if (Math.abs(t - before) >= 0.25 * risk && risk > 0) { stops.put(id, t); notices.add("Trailing stop", "INFO", "Trailing stop: " + s.symbol, String.format(Locale.ROOT, "%s would move its stop to %.2f on the index. On paper this is only measured.", name(s.strategy), t), s.underlyingSymbol, "trail|" + id + "|" + Math.round(t * 100), now); }
            }
        }
        for (var e : ledger.underlyingStops().entrySet()) { Double was = stops.put("live" + e.getKey(), e.getValue()); if (!first && was != null && was.doubleValue() != e.getValue()) notices.add("Trailing stop", "INFO", "Stop moved on a real trade", String.format(Locale.ROOT, "New stop %.2f on the index (was %.2f).", e.getValue(), was), null, "live-trail|" + e.getKey() + "|" + e.getValue(), now); }
        if (!sig.toString().equals(drawn)) { drawn = sig.toString(); notices.changed("trades"); }
    }

    private void approvals(Instant now, boolean first) {
        for (var t : paper.current()) {
            String id = String.valueOf(t.id), was = state.put("p" + id, t.status), what = t.contract == null ? t.instrument : t.contract.tradingSymbol(); if (first || t.status.equals(was)) continue;
            switch (t.status) {
                case "PENDING" -> notices.add("Suggestion", "WAIT", "Waiting for your approval: " + what, String.format(Locale.ROOT, "Entry %.2f, stop %.2f, target %.2f, quantity %d.", t.entry, t.stop, t.target, t.quantity), t.underlyingSymbol, "ask|" + id, now);
                case "OPEN" -> notices.add("Trade opened", "INFO", "Real trade open: " + what, "Bought " + t.quantity + " at " + t.entry + ".", t.underlyingSymbol, "real-in|" + id, now);
                case "CLOSED" -> notices.add("Trade closed", t.pnl > 0 ? "GOOD" : "BAD", "Real trade closed: " + what, money(t.pnl) + " before charges.", t.underlyingSymbol, "real-out|" + id, now);
                case "NOT_FILLED", "REJECTED" -> notices.add("Order problem", "BAD", (t.status.equals("REJECTED") ? "Refused: " : "Not filled: ") + what, t.rejectionReason == null ? "You refused it." : t.rejectionReason, t.underlyingSymbol, t.status + "|" + id, now);
                default -> { }
            }
        }
    }

    private void orders(Instant now, boolean first) {
        for (var o : ledger.allOrders()) {
            String is = o.status() + "|" + o.filled(), was = state.put("o" + o.tag(), is); if (first || is.equals(was)) continue; String st = o.status().toLowerCase(Locale.ROOT);
            if (st.equals("rejected")) notices.add("Order problem", "BAD", "Upstox refused an order", o.side() + " " + o.quantity() + ", nothing was filled beyond " + o.filled() + ".", null, "rej|" + o.tag(), now);
            else if (o.filled() > 0 && o.filled() < o.quantity()) notices.add("Order problem", "WAIT", "Order partly filled", o.side() + ": " + o.filled() + " of " + o.quantity() + " filled, status " + st + ".", null, "part|" + o.tag() + "|" + o.filled(), now);
        }
    }

    /** The scalper's own log: chances it waits for, and what the risk checks refused. The same message for the same index at most once in ten minutes. */
    @SuppressWarnings("unchecked")
    private void decisions(Instant now, boolean first) {
        var l = new ArrayList<>((List<AiTrader.Decision>) ai.status(Map.of()).get("decisions")); Collections.reverse(l); var newest = logSeen;
        for (var d : l) {
            if (!d.at().isAfter(logSeen)) continue; newest = d.at(); if (first) continue; String slot = d.underlying() + "|" + d.at().getEpochSecond() / 600, out = d.outcome();
            if (d.kind().equals("SCALP") && out.startsWith("Waits for ")) notices.add("Opportunity", "WAIT", d.underlying() + ": waiting for " + out.substring(10), d.reason(), d.underlying(), "wait|" + slot, now);
            else if (d.kind().equals("SCALP") && List.of("Audit blocked", "Not sized", "Rejected", "Spread too wide").contains(out)) notices.add("Risk check", "BAD", d.underlying() + ": refused by the risk checks", d.reason(), d.underlying(), "risk|" + out + "|" + slot, now);
        }
        logSeen = newest;
        if (runner.localHealth().get("warnings") instanceof List<?> w) for (var x : w) if (x instanceof Map<?, ?> m) { String id = m.get("symbol") + "|" + m.get("at"); if (state.put("w" + id, "1") == null && !first) notices.add("Market warning", "BAD", m.get("symbol") + ": unusual market", String.valueOf(m.get("why")), String.valueOf(m.get("symbol")), "odd|" + id, now); }
    }

    /** A trade that was left out because a level is in the way, with its numbers. The same index and side at most once in ten minutes. */
    private void rooms(Instant now) {
        for (var l : skips.since(Candles.day(now))) {
            if (l.room == null || !l.at.isAfter(roomSeen)) continue; roomSeen = l.at;
            notices.add("Skipped trade", "INFO", l.symbol + ": " + (l.room.put() ? "put" : "call") + " skipped", l.room.lines(), l.symbol, "room|" + l.symbol + "|" + l.room.put() + "|" + l.at.getEpochSecond() / 600, now);
        }
    }

    private void prices(Instant now) {
        int minute = Candles.minuteOfDay(now); if (!Candles.isSession(now) || minute < Candles.OPEN_MIN + 3) { stale.clear(); return; }
        for (String k : indices) {
            var t = ticks.latest(k); boolean old = t == null || t.receivedTime().plusSeconds(90).isBefore(now); String n = k.substring(k.indexOf('|') + 1);
            if (old && stale.add(k)) notices.add("Data problem", "BAD", n + ": prices stopped", "No new price for more than 90 seconds. Check the Upstox login and the internet.", null, "stale|" + k + "|" + now.getEpochSecond() / 60, now);
            else if (!old && stale.remove(k)) notices.add("Data problem", "GOOD", n + ": prices are back", "Live prices arrive again.", null, "fresh|" + k + "|" + now.getEpochSecond() / 60, now);
        }
    }

    private void learning(Instant now, boolean first) {
        var s = learning.status(); String m = String.valueOf(s.get("version")), d = s.get("drift") instanceof Map<?, ?> x ? String.valueOf(x.get("state")) : ""; var c = learning.newestCandidate(); String cv = c == null ? "" : String.valueOf(c.get("version"));
        if (!first && !m.equals(model)) notices.add("ML model", "INFO", m.equals("rules-only") ? "ML model switched off" : "ML model in use: " + m, String.valueOf(s.get("status")), null, "model|" + m + "|" + now.getEpochSecond() / 60, now);
        if (!first && !cv.isEmpty() && !cv.equals(candidate)) notices.add("ML model", Boolean.TRUE.equals(c.get("passesScreen")) ? "GOOD" : "BAD", "ML training finished: " + (Boolean.TRUE.equals(c.get("passesScreen")) ? "passed the test" : "did not pass"), cv + ", trained on " + c.get("trades") + " trades. It is not used until you approve it.", null, "cand|" + cv, now);
        if (!first && !d.equals(drift) && d.contains("OFF")) notices.add("ML model", "BAD", "ML model stopped", "Its forecasts no longer match the results.", null, "drift|" + m, now);
        model = m; candidate = cv; drift = d;
    }
}
