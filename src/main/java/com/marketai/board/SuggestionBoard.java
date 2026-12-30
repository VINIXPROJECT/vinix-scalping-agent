package com.marketai.board;

import com.marketai.ai.AiTrader;
import com.marketai.audit.CostModel;
import com.marketai.broker.ExecutionLedger;
import com.marketai.controller.NseOptionsController.Contract;
import com.marketai.paper.PaperController.Trade;
import com.marketai.signal.SignalDesk;
import com.marketai.strategy.*;

import java.time.*;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * One list of everything the agents suggested, followed or refused, in the same shape, from the records that already exist (paper trades, approvals, broker orders, looks).
 * A value that is not known is null, never zero. It reads; nothing here can change a trade. Pure.
 *
 * Three quantities are kept apart: recommended (what was suggested), sim... (what a paper trade pretends) and bought / sold / open (what Upstox confirmed). mode comes from what was meant
 * when the trade was made, not from what was filled. realised is a broker result on LIVE rows and a simulated one on all others; the simulated result of a LIVE row is only in simResult.
 */
public final class SuggestionBoard {
    private SuggestionBoard() {}

    /** quote: {bid, ask} of an option now, or null. contract: null for an expired one. available: money not in use now. expected: the price an order was expected to get, by order tag. */
    public record Sources(List<ShadowTracker.Shadow> shadows, List<Trade> trades, Function<String, List<ExecutionLedger.Order>> orders, List<SkipTracker.Look> looks, List<SignalDesk.Outcome> ideas,
                          Function<String, Contract> contract, Function<String, double[]> quote, Double available, Map<String, Double> expected) {}

    static final Pattern NAME = Pattern.compile("^(.+?)\\s+([\\d.]+)\\s+(CE|PE)(?:\\s+(.+))?$");

    /** Who made it, and is it only a test that is followed in the background? */
    record Source(String agent, String strategy, boolean test, String timeframe) {}
    static Source source(String s) {
        if (s == null) s = "Unknown";
        if (s.startsWith(AiTrader.SCALP)) return new Source("Scalper", "Normal scalper", false, "1 min");
        if (s.equals(AiTrader.FLOW_SCALP)) return new Source("Order-flow scalper", "Order-flow scalper", true, "1 min");
        if (s.equals(AiTrader.LAB_VWAP)) return new Source("VWAP agent", "VWAP scalp", true, "1 min");
        if (s.equals(AiTrader.LAB_CROSS)) return new Source("EMA agent", "Golden / Death Cross", true, "5 min");
        if (s.equals(AiTrader.LAB_EMA)) return new Source("EMA agent", "EMA crossover", true, "5 min");
        if (s.equals(AiTrader.COMPARE)) return new Source("Claude", "Claude comparison", true, "1 min");
        if (s.startsWith("AI idea")) return new Source("Ideas agent", "Stock ideas", false, null);
        boolean test = s.equals(AiTrader.SKIPPED) || s.startsWith(AiTrader.WATCH_PREFIX) || s.startsWith(AiTrader.TIER2_PREFIX) || s.startsWith(AiTrader.FILTERED_PREFIX) || s.startsWith("Expiry");
        return new Source(s.startsWith("AI ") ? "Trade judge" : "Rule agent", s, test, null);
    }

    static Map<String, Object> blank(String id, Instant at, String symbol) {
        var m = new LinkedHashMap<String, Object>(); m.put("id", id); m.put("at", at == null ? null : at.toString()); m.put("symbol", symbol);
        for (String k : List.of("kind", "status", "mode", "agent", "strategy", "version", "timeframe", "regime", "day", "time", "paperHours", "bias", "action", "option", "strike", "expiry", "entry", "current", "quantity", "lots", "recommended", "simBought", "simSold", "simOpen", "bought", "sold", "open", "required", "available", "availableNow", "plannedEntry", "stop", "target",
                "indexEntry", "indexStop", "indexTarget", "risk", "reward", "rr", "netRisk", "netReward", "netRr", "rrProblem", "costs", "costsStop", "spreadCost", "slippage", "unrealised", "realised", "gross", "simResult", "resultFrom", "result", "overBudget", "paperLimit", "score", "mlProbability", "entryReason", "rejectReason", "exitReason", "ended", "riskEngine", "riskReason", "order", "closed", "minutes", "family", "times", "room")) m.put(k, null);
        return m;
    }
    private static Double pos(double v) { return Double.isFinite(v) && v > 0 ? (Double) v : null; }

    static void option(Map<String, Object> m, String name, String key, int qty, Sources s) {
        m.put("option", name); var c = key == null ? null : s.contract().apply(key);
        if (c != null) { m.put("strike", c.strike()); m.put("expiry", c.expiry()); if (c.lotSize() > 0 && qty > 0) m.put("lots", qty % c.lotSize() == 0 ? (Object) (qty / c.lotSize()) : null); }
        else { var x = NAME.matcher(name == null ? "" : name); if (x.matches()) { m.put("strike", Double.valueOf(x.group(2))); m.put("expiry", x.group(4)); } }
    }
    static void money(Map<String, Object> m, String key, double entry, double stop, double target, int qty) {
        if (!(entry > 0) || qty <= 0) return;
        m.put("entry", entry); m.put("plannedEntry", entry); m.put("quantity", qty); m.put("recommended", qty); m.put("required", entry * qty); m.put("stop", pos(stop)); m.put("target", pos(target));
        var cost = CostModel.forKey(key == null ? "" : key); boolean known = stop > 0 && target > 0; Double cs = stop > 0 ? (Double) cost.roundTrip(entry, stop, qty) : null, ct = target > 0 ? (Double) cost.roundTrip(entry, target, qty) : null;
        m.put("costsStop", cs); m.put("costs", ct); if (!known) return; var x = RiskReward.of(entry, stop, target, qty, cs, ct);
        m.put("risk", x.risk()); m.put("reward", x.reward()); m.put("rr", x.ratio()); m.put("netRisk", x.netRisk()); m.put("netReward", x.netReward()); m.put("netRr", x.netRatio()); m.put("rrProblem", x.problem());
    }

    /** A result this close to zero is neither won nor lost: within 5% of the money at risk, or 10 rupees when the risk is not known. */
    static final double EVEN_SHARE = 0.05, EVEN_INR = 10;
    static String result(Double net, Object risk, double scale) { if (net == null) return null; double t = risk instanceof Double r && r > 0 ? EVEN_SHARE * r * scale : EVEN_INR; return Math.abs(net) <= t ? "EVEN" : net > 0 ? "WON" : "LOST"; }

    /** The decision written down when the trade was made. Nothing written down is NOT_EVALUATED, never approved. */
    static void risk(Map<String, Object> m, String status, String reason) { m.put("riskEngine", status == null ? ShadowTracker.RISK_NOT_EVALUATED : status); m.put("riskReason", status == null ? "No risk decision was recorded for this trade" : reason); }

    /** Newest first. */
    public static List<Map<String, Object>> rows(Sources s) {
        var out = new ArrayList<Map<String, Object>>(); var byId = new HashMap<String, Trade>(); for (var t : s.trades()) byId.put(t.id.toString(), t);
        var seen = new HashSet<String>();
        for (var x : s.shadows()) {
            if (x.strategy != null && x.strategy.startsWith("Crew AI")) continue; // copies that only score the helpers: the trade itself is in the list
            String id = String.valueOf(x.id); var t = byId.get(id); var orders = s.orders().apply(id); seen.add(id); out.add(shadow(x, t, orders, s));
        }
        for (var t : s.trades()) if (!seen.contains(t.id.toString())) out.add(trade(t, s.orders().apply(t.id.toString()), s));
        for (var i : s.ideas()) if (i.notTaken() != null) out.add(idea(i));
        out.addAll(looks(s.looks()));
        out.sort(Comparator.comparing((Map<String, Object> m) -> String.valueOf(m.get("at"))).reversed());
        return out;
    }

    /** The parts of the day the results are compared by. The last one is after the hours for real scalper orders. */
    static String timeOfDay(Instant t) { if (t == null) return null; int m = com.marketai.audit.Candles.minuteOfDay(t); return m < 690 ? "09:15 to 11:30" : m < 810 ? "11:30 to 13:30" : m <= 885 ? "13:30 to 14:45" : "After 14:45"; }

    static Map<String, Object> shadow(ShadowTracker.Shadow x, Trade t, List<ExecutionLedger.Order> orders, Sources s) {
        var m = blank(String.valueOf(x.id), x.created, x.underlyingSymbol); var src = source(x.strategy); boolean open = "OPEN".equals(x.status), spread = x.sellKey != null, unseen = "Not observed".equals(x.outcome), over = ShadowTracker.overBudget(x); int qty = x.quantity;
        double scale = x.riskScale > 0 && x.riskScale < 1 ? x.riskScale : 1; String intent = !orders.isEmpty() ? "LIVE" : t != null && t.intent != null ? t.intent : x.intent; boolean live = "LIVE".equals(intent);
        m.put("agent", src.agent()); m.put("strategy", src.strategy()); m.put("version", x.version); m.put("timeframe", src.timeframe()); m.put("regime", x.regime == null || x.regime.equals("null") ? null : x.regime); m.put("bias", x.trend5m == null || x.trend5m.equals("null") ? null : x.trend5m); m.put("family", x.family); m.put("day", x.indexExpiry == null ? null : x.indexExpiry ? "Expiry day" : "Normal day"); m.put("time", timeOfDay(x.created)); m.put("paperHours", x.paperHours);
        m.put("action", spread ? "SELL" : "PE".equals(x.direction) ? "BUY PE" : "BUY CE"); option(m, x.symbol, spread ? null : x.optionKey, qty, s);
        if (x.lots > 0 && !spread) m.put("lots", x.lots); // written down at the entry, so it stays known after the contract has expired
        if (!spread) money(m, x.optionKey, x.entry, x.premiumStop, x.premiumTarget, qty); else { m.put("quantity", qty > 0 ? qty : null); m.put("recommended", qty > 0 ? qty : null); m.put("entry", x.entry); }
        m.put("available", x.capitalAtEntry); m.put("availableNow", s.available()); m.put("indexEntry", pos(x.underlyingEntry)); m.put("indexStop", pos(x.underlyingStop)); m.put("indexTarget", pos(x.underlyingTarget));
        m.put("score", x.ruleScore); m.put("mlProbability", x.mlProbability); m.put("entryReason", x.why != null ? x.why : t != null ? t.reason : null);
        m.put("mode", live ? "LIVE" : intent != null ? intent : src.test() || over ? "SHADOW" : "PAPER"); m.put("overBudget", over); m.put("paperLimit", x.paperLimit);
        if (x.paperLimit) m.put("riskNote", x.riskReason != null && (x.riskReason.startsWith("After charges") || x.riskReason.startsWith("A real order still")) ? x.riskReason + ". The full result counts here." : "One lot was above your real limits but inside the limits for paper trades. The full result counts here; it could not have been a real trade.");
        if (over) m.put("riskNote", "One lot was above the risk limit. This is an experiment: its result is counted at " + Math.round(scale * 100) + "% of a lot and is kept out of the normal results.");
        if (x.riskStatus == null && over) risk(m, ShadowTracker.RISK_SHADOW_ONLY, "One lot was above the risk limit"); else risk(m, x.riskStatus, x.riskReason);
        // the paper side: a pretended purchase and, only when its end was seen, a pretended sale
        if (qty > 0) { m.put("simBought", qty); m.put("simSold", open ? (Integer) 0 : unseen ? null : (Integer) qty); m.put("simOpen", open ? (Integer) qty : unseen ? null : (Integer) 0); }
        Double net = open || unseen ? null : ShadowTracker.netInr(x); double exit = x.asTradedKnown ? x.asTradedExit : ShadowTracker.verified(x) ? x.exitPremium : 0; m.put("simResult", net);
        double[] q = open && !spread ? s.quote().apply(x.optionKey) : null; if (q != null && q[1] > q[0] && q[0] > 0 && qty > 0) m.put("spreadCost", (q[1] - q[0]) * qty);
        if (live) {
            m.put("kind", orders.isEmpty() ? "SUGGESTION" : "ORDER"); m.put("status", t == null ? "NOT_SENT" : t.status); m.put("order", "Not sent"); m.put("rejectReason", t == null ? null : t.rejectionReason);
            if (!orders.isEmpty()) broker(m, orders, x.optionKey, t, open && x.liveBid > 0 ? (Double) x.liveBid : q == null ? null : (Double) q[0], s);
            return m;
        }
        m.put("kind", "PAPER"); m.put("status", open ? "OPEN" : unseen ? "NO_RESULT" : "CLOSED"); m.put("order", "No order: simulated"); m.put("resultFrom", "Simulated, charges estimated");
        if (open && !spread && x.liveBid > 0) { m.put("current", x.asTradedKnown ? x.asTradedExit : x.liveBid); m.put("unrealised", x.asTradedKnown ? x.asTradedPnlInr : x.livePnlInr); }
        if (open && x.asTradedKnown) m.put("exitReason", "Already sold: " + String.valueOf(x.asTradedOutcome).toLowerCase(Locale.ROOT) + ". This result is final; only the index is still followed"); // the option has left at its own stop or target: its price now is no longer this trade's result
        if (!open) {
            m.put("closed", x.closed == null ? null : x.closed.toString()); if (x.closed != null && x.created != null) m.put("minutes", Duration.between(x.created, x.closed).toSeconds() / 60.0);
            m.put("realised", net); m.put("result", result(net, m.get("risk"), scale)); if (exit > 0 && !spread) m.put("current", exit);
            if (net != null && !spread && qty > 0 && exit > 0) m.put("gross", net + CostModel.forKey(x.optionKey).roundTrip(x.entry, exit, qty) * scale);
            m.put("exitReason", exitText(x)); m.put("ended", x.asTradedKnown && x.asTradedOutcome != null && !x.asTradedOutcome.isBlank() ? x.asTradedOutcome : x.outcome);
        }
        return m;
    }
    static String exitText(ShadowTracker.Shadow x) {
        String a = switch (String.valueOf(x.outcome)) { case "Stop" -> "The index reached the stop"; case "Target" -> "The index reached the target"; case "Time stop" -> "The time limit ended"; case "Day end" -> "The trading day ended"; case "Sold" -> "The option was sold"; case "Not observed" -> "The app was off, so the result is not known"; default -> x.outcome; };
        if (x.asTradedKnown && x.asTradedOutcome != null && !x.asTradedOutcome.isBlank()) a += "; the option itself: " + x.asTradedOutcome.toLowerCase(Locale.ROOT);
        return a;
    }

    private static boolean ended(ExecutionLedger.Order o) { return ExecutionLedger.terminalStatus(o.status()); }
    /**
     * The broker's side, from its confirmed fills only: quantities, average prices, result and slippage. An order Upstox has not answered yet leaves what is still open unknown.
     * Charges are always an estimate here: Upstox sends the real ones with the contract note.
     */
    static void broker(Map<String, Object> m, List<ExecutionLedger.Order> orders, String key, Trade t, Double bid, Sources s) {
        int buy = 0, sell = 0; double bv = 0, sv = 0, slip = 0; boolean prices = true, slipKnown = true, unclear = false, buying = false, refused = true; var st = new ArrayList<String>();
        for (var o : orders) {
            boolean b = "BUY".equals(o.side()); if (b) { buy += o.filled(); bv += o.filled() * o.average(); if (!ended(o)) buying = true; } else { sell += o.filled(); sv += o.filled() * o.average(); }
            if (!ended(o) && (o.brokerId() == null || o.brokerId().isBlank())) unclear = true; if (!"rejected".equals(o.status())) refused = false;
            if (o.filled() > 0) { if (!(o.average() > 0)) prices = false; Double want = s.expected().get(o.tag()); if (want == null || !(o.average() > 0)) slipKnown = false; else slip += (b ? o.average() - want : want - o.average()) * o.filled(); }
            st.add((b ? "Buy " : "Sell ") + o.status().toLowerCase(Locale.ROOT) + " " + o.filled() + " of " + o.quantity());
        }
        if (sell > buy) unclear = true; // more sold than this app bought: do not guess
        Integer left = unclear ? null : (Integer) (buy - sell); m.put("kind", buy > 0 ? "EXECUTED" : "ORDER"); m.put("mode", "LIVE"); m.put("bought", buy); m.put("sold", sell); m.put("open", left); m.put("order", String.join("; ", st) + (unclear ? ". Upstox has not confirmed all of it yet" : ""));
        m.put("status", unclear ? "UNCONFIRMED" : buy == 0 ? buying ? "PENDING" : refused ? "REJECTED" : "NOT_FILLED" : left > 0 || buying ? "OPEN" : "CLOSED"); if (buy + sell > 0 && slipKnown) m.put("slippage", slip);
        if (buy == 0 || !prices) return;
        double in = bv / buy, out = sell > 0 ? sv / sell : 0; int done = Math.min(buy, sell); var cost = CostModel.forKey(key == null ? "" : key); m.put("entry", in); m.put("quantity", buy); m.put("resultFrom", "Upstox fills, charges estimated");
        if (done > 0) { double gross = (out - in) * done; m.put("gross", gross); m.put("realised", gross - cost.roundTrip(in, out, done)); }
        if (left != null && left > 0 && bid != null && bid > 0) { m.put("current", bid); m.put("unrealised", (bid - in) * left - cost.roundTrip(in, bid, left)); }
        if ("CLOSED".equals(m.get("status"))) {
            m.put("current", out); m.put("result", result((Double) m.get("realised"), m.get("risk"), 1)); if (t != null && t.closed != null) { m.put("closed", t.closed.toString()); m.put("minutes", Duration.between(t.created, t.closed).toSeconds() / 60.0); } m.put("exitReason", "Sold at Upstox"); m.put("ended", "Sold at Upstox");
        }
    }

    /** A suggestion that waits for approval, or was refused, and is not followed as a paper trade. */
    static Map<String, Object> trade(Trade t, List<ExecutionLedger.Order> orders, Sources s) {
        var m = blank(t.id.toString(), t.created, t.underlyingSymbol != null ? t.underlyingSymbol : t.contract == null ? null : t.contract.tradingSymbol()); boolean spread = "ADVICE".equals(t.status); int qty = t.plannedQuantity > 0 ? t.plannedQuantity : t.quantity;
        m.put("agent", "Rule agent"); m.put("strategy", t.setup == null ? "Manual" : t.setup); m.put("action", spread ? "SELL" : "PE".equals(t.direction) || t.contract != null && "PE".equals(t.contract.optionType()) ? "BUY PE" : t.contract != null && "EQ".equals(t.contract.optionType()) ? "BUY" : "BUY CE");
        option(m, spread ? t.spreadName : t.contract == null ? null : t.contract.tradingSymbol(), t.instrument, qty, s); if (!spread) money(m, t.instrument, t.plannedEntry > 0 ? t.plannedEntry : t.entry, t.stop, t.target, qty); else m.put("recommended", qty > 0 ? qty : null);
        m.put("available", t.capitalAtEntry); m.put("availableNow", s.available()); m.put("indexEntry", pos(t.underlyingEntry)); m.put("indexStop", pos(t.underlyingStop)); m.put("indexTarget", pos(t.underlyingTarget)); m.put("entryReason", t.reason);
        m.put("status", t.status); m.put("kind", "SUGGESTION"); m.put("mode", orders.isEmpty() ? t.intent : "LIVE"); m.put("rejectReason", t.rejectionReason != null ? t.rejectionReason : "REJECTED".equals(t.status) && orders.isEmpty() ? "You refused it" : null); risk(m, t.riskStatus, t.riskReason); m.put("order", "Not sent"); m.put("overBudget", false);
        if (!orders.isEmpty()) { double[] q = t.instrument == null ? null : s.quote().apply(t.instrument); broker(m, orders, t.instrument, t, q == null ? null : (Double) q[0], s); }
        return m;
    }

    /** The first words of an answer that came from the risk checks themselves. */
    static boolean riskSaidNo(String why) { return why != null && (why.startsWith("safety check") || why.startsWith("position size") || why.startsWith("charges would eat")); }
    static final String NOT_REACHED = "Turned down before the risk checks";

    static Map<String, Object> idea(SignalDesk.Outcome o) {
        var i = o.idea(); var m = blank(o.id(), o.at(), o.symbol()); boolean vwap = SignalDesk.VWAP.equals(i.kind()), no = riskSaidNo(o.notTaken()); m.put("times", o.times());
        m.put("agent", vwap ? "VWAP agent" : "EMA agent"); m.put("strategy", vwap ? "VWAP scalp" : SignalDesk.CROSS.equals(i.kind()) ? "Golden / Death Cross" : "EMA crossover"); m.put("version", i.version()); m.put("timeframe", vwap ? "1 min" : "5 min"); m.put("bias", i.put() ? "DOWN" : "UP"); m.put("action", "SKIP"); m.put("kind", "SUGGESTION"); m.put("status", "SKIPPED"); m.put("mode", "SHADOW");
        m.put("score", i.score() > 0 ? (Double) (double) i.score() : null); m.put("indexStop", Double.isNaN(i.stop()) ? null : i.stop()); m.put("indexTarget", Double.isNaN(i.target()) ? null : i.target()); m.put("entryReason", i.why() + (i.reasons().isEmpty() ? "" : " (" + String.join("; ", i.reasons()) + ")")); m.put("rejectReason", words(o.notTaken())); m.put("order", "Not sent");
        risk(m, no ? ShadowTracker.RISK_REJECTED : ShadowTracker.RISK_NOT_EVALUATED, no ? o.notTaken() : NOT_REACHED); return m;
    }

    /** The scalper's waits and skips. The same answer for the same index within ten minutes is one line with a count. */
    static List<Map<String, Object>> looks(List<SkipTracker.Look> looks) {
        var out = new ArrayList<Map<String, Object>>(); var open = new HashMap<String, Map<String, Object>>(); var last = new HashMap<String, Instant>();
        for (var l : looks) { // oldest first
            if (l.at == null || l.decision == null || List.of("CALL", "PUT", "RECLAIM_CALL", "REJECTION_PUT").contains(l.decision)) continue; // taken: in the list as a trade
            boolean wait = l.decision.startsWith("WAIT"); String key = l.symbol + "|" + l.decision + "|" + l.code; var m = open.get(key);
            if (m == null || last.get(key).plusSeconds(600).isBefore(l.at)) { m = blank("look|" + l.symbol + "|" + l.at, l.at, l.symbol); m.put("times", 0); open.put(key, m); out.add(m); }
            last.put(key, l.at); m.put("at", l.at.toString()); m.put("times", (Integer) m.get("times") + 1);
            m.put("agent", "Scalper"); m.put("strategy", "Normal scalper"); m.put("version", l.version); m.put("timeframe", "1 min"); m.put("regime", l.regime); m.put("bias", l.trend5m); m.put("family", l.family); m.put("action", wait ? "WAIT" : "SKIP"); m.put("kind", "SUGGESTION");
            m.put("status", wait ? "WAITING" : "SKIPPED"); m.put("mode", "PAPER"); m.put("order", "Not sent"); if (wait) { m.put("entryReason", l.reason); m.put("side", l.decision.endsWith("PUT") ? "PE" : "CE"); } else m.put("rejectReason", riskSaidNo(l.code) ? l.code : "REJECTED".equals(l.decision) && l.code != null ? refused(l.code) : l.reason != null ? l.reason : words(l.code));
            if ("REJECTED".equals(l.decision) && l.code != null) m.put("entryReason", l.reason); // a good setup that a later check stopped: what was good about it goes with "Why"
            m.put("room", l.room); if (l.room != null) m.put("rejectReason", name(l) + l.room.line());
            String said = riskSaidNo(l.code) ? l.code : riskSaidNo(l.reason) ? l.reason : null; risk(m, said != null ? ShadowTracker.RISK_REJECTED : ShadowTracker.RISK_NOT_EVALUATED, said != null ? said : wait ? "Checked when the price is reached" : NOT_REACHED);
            if ("EXPIRED".equals(l.decision)) m.put("status", "EXPIRED");
        }
        return out;
    }
    /** "Pullback in a trend, put: " */
    private static String name(SkipTracker.Look l) { String f = ScalpFamily.rules(l.family == null ? ScalpFamily.OTHER : l.family).label(); return Character.toUpperCase(f.charAt(0)) + f.substring(1) + (l.room.put() ? ", put: " : ", call: "); }
    /** What stopped a setup that was good enough by itself: "EXTENDED: price is already 3.9x ..." without the code word. */
    static String refused(String code) {
        if (code.equals("RANKED_LOWER")) return "Another index had the better trade at the same moment"; int i = code.indexOf(": "); String t = i > 0 && code.substring(0, i).matches("[A-Z_]+") ? code.substring(i + 2) : words(code);
        return t.isEmpty() ? code : Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }
    static String words(String code) {
        if (code == null) return null;
        return switch (code) { case "CHOPPY" -> "Price keeps crossing VWAP: no direction"; case "VWAP_UNKNOWN" -> "VWAP is not known yet"; case "AGAINST_VWAP" -> "Price is on the other side of VWAP"; case "VWAP_STALE" -> "The VWAP reading is too old"; case "VWAP_MISMATCH" -> "The VWAP reading is from another contract"; case "NO_ANSWER" -> "No answer in time"; default -> code; };
    }

    // ------------------------------------------------------------------ results per strategy
    /**
     * One line per strategy and mode, so simulated and real results are never added together. Rule versions are one line too (since 30 Dec 2026): each is in byVersion, version is the newest. Over-budget experiments are only counted beside them.
     */
    public static List<Map<String, Object>> performance(List<Map<String, Object>> rows) {
        var by = new TreeMap<String, List<Map<String, Object>>>(); for (var r : rows) by.computeIfAbsent(r.get("strategy") + "|" + (r.get("mode") == null ? "" : r.get("mode")), k -> new ArrayList<>()).add(r);
        var out = new ArrayList<Map<String, Object>>();
        for (var e : by.entrySet()) {
            var f = e.getValue().get(0); var m = totals(e.getValue()); m.put("id", e.getKey()); m.put("strategy", String.valueOf(f.get("strategy"))); m.put("version", f.get("version")); m.put("mode", f.get("mode"));
            m.put("bySymbol", split(e.getValue(), "symbol")); m.put("byRegime", split(e.getValue(), "regime")); m.put("byFamily", split(e.getValue(), "family")); m.put("byDay", split(e.getValue(), "day")); m.put("byTime", split(e.getValue(), "time")); var v = split(e.getValue(), "version"); m.put("byVersion", v); m.put("versions", v.size()); out.add(m);
        }
        out.sort(Comparator.comparing((Map<String, Object> m) -> (Integer) m.get("trades")).reversed()); join(out, by); return out;
    }
    /**
     * Order-flow tests that differ in one setting often buy exactly the same trades. Each keeps its own numbers here; the first of such a group names the others ("same") and they point to it
     * ("joinedTo"), so the page can show one line instead of the same result several times. As soon as one trade differs they are separate again.
     */
    private static void join(List<Map<String, Object>> out, Map<String, List<Map<String, Object>>> by) {
        var first = new ArrayList<Map<String, Object>>();
        for (var m : out) {
            if (!com.marketai.flow.FlowResearch.research(String.valueOf(m.get("strategy")))) continue; var mine = by.get(m.get("id"));
            var like = first.stream().filter(x -> Objects.equals(x.get("mode"), m.get("mode")) && sameTrades(by.get(x.get("id")), mine)).findFirst().orElse(null); if (like == null) { first.add(m); continue; }
            m.put("joinedTo", like.get("id")); @SuppressWarnings("unchecked") var names = (List<String>) like.computeIfAbsent("same", k -> new ArrayList<>(List.of(String.valueOf(like.get("strategy"))))); names.add(String.valueOf(m.get("strategy")));
        }
    }
    /** The same options, bought within a minute of each other at the same price and in the same quantity, with the same result or all still open. */
    static boolean sameTrades(List<Map<String, Object>> a, List<Map<String, Object>> b) {
        var x = a.stream().filter(SuggestionBoard::trade).toList(); var left = new ArrayList<>(b.stream().filter(SuggestionBoard::trade).toList()); if (x.isEmpty() || x.size() != left.size()) return false;
        for (var p : x) { var q = left.stream().filter(r -> sameTrade(p, r)).findFirst().orElse(null); if (q == null) return false; left.remove(q); } return true;
    }
    private static boolean sameTrade(Map<String, Object> p, Map<String, Object> q) {
        for (String k : List.of("option", "entry", "quantity", "realised", "overBudget")) if (!Objects.equals(p.get(k), q.get(k))) return false;
        return p.get("at") != null && q.get("at") != null && (p.get("closed") == null) == (q.get("closed") == null) && Math.abs(Duration.between(Instant.parse(String.valueOf(p.get("at"))), Instant.parse(String.valueOf(q.get("at")))).toSeconds()) <= 60;
    }
    static final List<String> TRADE = List.of("id", "at", "closed", "symbol", "option", "action", "strategy", "version", "mode", "kind", "status", "lots", "quantity", "entry", "stop", "target", "current", "ended", "realised", "unrealised", "result", "overBudget", "paperLimit", "day", "paperHours");
    /** The trades behind the results, newest first, with only what a table needs. rows: newest first. Over-budget ones are in it and marked. */
    public static List<Map<String, Object>> trades(List<Map<String, Object>> rows, int most) {
        return rows.stream().filter(SuggestionBoard::trade).limit(most).map(r -> { Map<String, Object> m = new LinkedHashMap<>(); for (String k : TRADE) m.put(k, r.get(k)); return m; }).toList();
    }
    private static boolean trade(Map<String, Object> r) { return !"SUGGESTION".equals(r.get("kind")); }
    private static List<Map<String, Object>> split(List<Map<String, Object>> rows, String field) {
        var by = new TreeMap<String, List<Map<String, Object>>>(); for (var r : rows) if (trade(r)) by.computeIfAbsent(r.get(field) == null ? "Not known" : String.valueOf(r.get(field)), k -> new ArrayList<>()).add(r);
        var out = new ArrayList<Map<String, Object>>(); for (var e : by.entrySet()) { var m = totals(e.getValue()); m.put("name", e.getKey()); out.add(m); } return out;
    }
    private static int count(List<Map<String, Object>> l, java.util.function.Predicate<Map<String, Object>> p) { return (int) l.stream().filter(p).count(); }
    private static double sum(Map<String, Object> r, String k) { return r.get(k) instanceof Integer n ? n : 0; }

    /** From the same rows as the list, so the two pages can never disagree. The win rate is won / (won + lost): breakeven trades are in neither. */
    static Map<String, Object> totals(List<Map<String, Object>> rows) {
        var m = new LinkedHashMap<String, Object>(); var over = rows.stream().filter(r -> Boolean.TRUE.equals(r.get("overBudget"))).toList(); var in = rows.stream().filter(r -> !Boolean.TRUE.equals(r.get("overBudget"))).toList();
        // the life of a suggestion: every line has one id and is counted once in each step it really reached
        m.put("suggestions", rows.size()); m.put("looks", rows.stream().mapToInt(r -> r.get("times") instanceof Integer n ? n : 1).sum()); m.put("waiting", count(rows, r -> "WAITING".equals(r.get("status")) || "PENDING".equals(r.get("status")))); m.put("rejected", count(rows, r -> "SUGGESTION".equals(r.get("kind")) && List.of("SKIPPED", "REJECTED").contains(String.valueOf(r.get("status")))));
        m.put("accepted", count(rows, SuggestionBoard::trade)); m.put("simulated", count(rows, r -> "PAPER".equals(r.get("kind")))); m.put("executed", count(rows, r -> "EXECUTED".equals(r.get("kind"))));
        m.put("overBudget", count(over, SuggestionBoard::trade)); m.put("paperLimit", count(in, r -> Boolean.TRUE.equals(r.get("paperLimit")))); var on = over.stream().filter(r -> r.get("realised") != null).toList(); m.put("overBudgetNet", on.isEmpty() ? null : on.stream().mapToDouble(r -> (Double) r.get("realised")).sum());
        var trades = in.stream().filter(r -> "PAPER".equals(r.get("kind")) || "EXECUTED".equals(r.get("kind"))).toList(); var done = trades.stream().filter(r -> "CLOSED".equals(r.get("status")) && r.get("realised") != null).sorted(Comparator.comparing(r -> r.get("closed") == null ? Instant.MAX : Instant.parse(String.valueOf(r.get("closed"))))).toList();
        double net = 0, win = 0, loss = 0, top = 0, fall = 0, gross = 0, rr = 0, nrr = 0, minutes = 0; int won = count(done, r -> "WON".equals(r.get("result"))), even = count(done, r -> "EVEN".equals(r.get("result"))), rrN = 0, nrrN = 0, minN = 0, grossN = 0; long bought = 0, sold = 0;
        for (var r : done) { double v = (Double) r.get("realised"); net += v; if (v > 0) win += v; else loss -= v; top = Math.max(top, net); fall = Math.max(fall, top - net); if (r.get("gross") instanceof Double g) { gross += g; grossN++; } if (r.get("minutes") instanceof Double d) { minutes += d; minN++; } }
        for (var r : trades) { boolean live = "EXECUTED".equals(r.get("kind")); if (r.get("rr") instanceof Double d) { rr += d; rrN++; } if (r.get("netRr") instanceof Double d) { nrr += d; nrrN++; } bought += (long) sum(r, live ? "bought" : "simBought"); sold += (long) sum(r, live ? "sold" : "simSold"); }
        int lost = done.size() - won - even; m.put("trades", trades.size()); m.put("open", count(trades, r -> "OPEN".equals(r.get("status")))); m.put("finished", done.size()); m.put("won", won); m.put("lost", lost); m.put("even", even);
        m.put("winRate", won + lost == 0 ? null : 100.0 * won / (won + lost)); m.put("bought", bought); m.put("sold", sold); m.put("gross", grossN < done.size() || done.isEmpty() ? null : gross); m.put("net", done.isEmpty() ? null : net); m.put("averageRr", rrN == 0 ? null : rr / rrN); m.put("averageNetRr", nrrN == 0 ? null : nrr / nrrN);
        m.put("profitFactor", loss > 0 ? win / loss : null); m.put("drawdown", done.isEmpty() ? null : fall); m.put("minutes", minN == 0 ? null : minutes / minN); return m;
    }
}
