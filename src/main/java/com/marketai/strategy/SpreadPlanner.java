package com.marketai.strategy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * Turns an underlying breakout signal into a two-leg spread IDEA (advice only: you place both legs yourself).
 *
 * DEBIT  - bullish: bull call spread (buy CE near delta 0.5, sell a higher CE near the underlying target)
 *          bearish: bear put spread (buy PE near delta 0.5, sell a lower PE near the underlying target)
 *          max loss = net debit; max profit = width - net debit.
 * CREDIT - bullish: bull put spread (sell PE with |delta| near 0.30 below the price, buy a PE widthStrikes further down)
 *          bearish: bear call spread (sell CE with delta near 0.30 above the price, buy a CE widthStrikes further up)
 *          max profit = net credit; max loss = width - net credit.
 * Both legs use the same expiry (nearest that is not today when avoidExpiryDay) and need valid quotes.
 * Lots = how many fit inside the available risk at the spread's max loss.
 */
public final class SpreadPlanner {
    private SpreadPlanner() {}

    public enum Kind { DEBIT, CREDIT }

    public record Leg(String key, String symbol, String side, String type, double strike, LocalDate expiry, double price, double delta) {}

    public record Params(double longMinDelta, double longMaxDelta, double shortMinDelta, double shortMaxDelta,
                         int creditWidthStrikes, double maxLegSpreadPct, double maxDebitShare, double minCreditShare) {
        public static Params defaults() { return new Params(0.40, 0.60, 0.20, 0.40, 2, 3.0, 0.75, 0.20); }
    }

    public record Plan(boolean ok, String reason, Kind kind, String name, Leg buy, Leg sell, int lotSize, int lots, int quantity,
                       double net, double width, double maxProfit, double maxLoss, double breakeven,
                       double underlyingEntry, double underlyingStop, double underlyingTarget, Instant timeStop, OrbSetup.Dir dir) {
        static Plan no(String why, Kind kind) { return new Plan(false, why, kind, "", null, null, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null, null); }
        /** Value of the position per unit if closed now, given current quotes: what you would receive (debit) or pay (credit). */
        public double markToClose(double buyLegBid, double sellLegAsk) { return buyLegBid - sellLegAsk; }
    }

    private static boolean quoted(OptionPicker.Candidate c, double maxSpreadPct) {
        // Cheap far-away legs often show a large percentage spread that is only paise wide: accept up to INR 0.50.
        return c.bid() > 0 && c.ask() >= c.bid() && ((c.ask() - c.bid()) / c.ask() * 100 <= maxSpreadPct || c.ask() - c.bid() <= 0.50);
    }

    private static Leg leg(OptionPicker.Candidate c, String side) {
        return new Leg(c.key(), c.symbol(), side, c.type(), c.strike(), c.expiry(), side.equals("BUY") ? c.ask() : c.bid(), c.delta());
    }

    public static Plan plan(Kind kind, OrbSetup.Signal s, List<OptionPicker.Candidate> chain, LocalDate today, boolean avoidExpiryDay,
                            Params p, double availableRisk, int timeStopMinutes, int squareOffMinute, Instant now) {
        if (s == null || !s.active()) return Plan.no("No active signal", kind);
        boolean bull = s.dir() == OrbSetup.Dir.CE;
        var expiries = new TreeSet<LocalDate>();
        for (var c : chain) if (c.expiry() != null && !c.expiry().isBefore(today) && !(avoidExpiryDay && c.expiry().equals(today))) expiries.add(c.expiry());
        if (expiries.isEmpty()) return Plan.no("No usable expiry in the watched options", kind);
        LocalDate expiry = expiries.first();
        String legType = kind == Kind.DEBIT ? (bull ? "CE" : "PE") : (bull ? "PE" : "CE");
        var side = chain.stream().filter(c -> expiry.equals(c.expiry()) && c.type().equalsIgnoreCase(legType) && quoted(c, p.maxLegSpreadPct()))
                .sorted(Comparator.comparingDouble(OptionPicker.Candidate::strike)).toList();
        if (side.size() < 2) return Plan.no("Not enough quoted " + legType + " strikes for " + expiry, kind);

        OptionPicker.Candidate buy, sell;
        if (kind == Kind.DEBIT) {
            buy = side.stream().filter(c -> Math.abs(c.delta()) >= p.longMinDelta() && Math.abs(c.delta()) <= p.longMaxDelta())
                    .min(Comparator.comparingDouble(c -> Math.abs(Math.abs(c.delta()) - 0.5))).orElse(null);
            if (buy == null) return Plan.no(String.format(Locale.ROOT, "No %s with delta %.2f-%.2f to buy", legType, p.longMinDelta(), p.longMaxDelta()), kind);
            final OptionPicker.Candidate b = buy;
            var further = side.stream().filter(c -> bull ? c.strike() > b.strike() : c.strike() < b.strike()).toList();
            if (further.isEmpty()) return Plan.no("No strike beyond " + (long) b.strike() + " to sell", kind);
            sell = further.stream().min(Comparator.comparingDouble(c -> Math.abs(c.strike() - s.target()))).orElseThrow();
        } else {
            sell = side.stream().filter(c -> (bull ? c.strike() < s.entryRef() : c.strike() > s.entryRef())
                            && Math.abs(c.delta()) >= p.shortMinDelta() && Math.abs(c.delta()) <= p.shortMaxDelta())
                    .min(Comparator.comparingDouble(c -> Math.abs(Math.abs(c.delta()) - 0.30))).orElse(null);
            if (sell == null) return Plan.no(String.format(Locale.ROOT, "No out-of-the-money %s with delta %.2f-%.2f to sell", legType, p.shortMinDelta(), p.shortMaxDelta()), kind);
            int i = side.indexOf(sell), j = bull ? i - p.creditWidthStrikes() : i + p.creditWidthStrikes();
            if (j < 0 || j >= side.size()) return Plan.no("No quoted strike " + p.creditWidthStrikes() + " steps beyond " + (long) sell.strike() + " to buy as the hedge", kind);
            buy = side.get(j);
        }
        int lot = buy.lotSize();
        double width = Math.abs(sell.strike() - buy.strike());
        double net, maxProfit, maxLoss, breakeven;
        String name;
        if (kind == Kind.DEBIT) {
            net = buy.ask() - sell.bid();
            if (!(net > 0)) return Plan.no("Quotes give no positive debit", kind);
            if (net > width * p.maxDebitShare()) return Plan.no(String.format(Locale.ROOT, "Debit %.2f is %.0f%% of the %.0f-point width: too expensive", net, net / width * 100, width), kind);
            maxLoss = net; maxProfit = width - net;
            breakeven = bull ? buy.strike() + net : buy.strike() - net;
            name = bull ? "Bull call spread" : "Bear put spread";
        } else {
            net = sell.bid() - buy.ask();
            if (!(net > 0)) return Plan.no("Quotes give no positive credit", kind);
            if (net < width * p.minCreditShare()) return Plan.no(String.format(Locale.ROOT, "Credit %.2f is only %.0f%% of the %.0f-point width: not worth the risk", net, net / width * 100, width), kind);
            maxProfit = net; maxLoss = width - net;
            breakeven = bull ? sell.strike() - net : sell.strike() + net;
            name = bull ? "Bull put spread" : "Bear call spread";
        }
        int lots = (int) Math.floor(availableRisk / (maxLoss * lot));
        Instant squareOff = today.atTime(squareOffMinute / 60, squareOffMinute % 60).atZone(com.marketai.audit.Candles.IST).toInstant();
        Instant timeStop = now.plusSeconds(60L * timeStopMinutes);
        if (timeStop.isAfter(squareOff)) timeStop = squareOff;
        if (lots < 1) return new Plan(false, String.format(Locale.ROOT, "One lot can lose INR %.0f; only INR %.0f of risk available", maxLoss * lot, availableRisk),
                kind, name, leg(buy, "BUY"), leg(sell, "SELL"), lot, 0, 0, net, width, maxProfit, maxLoss, breakeven, s.entryRef(), s.stop(), s.target(), timeStop, s.dir());
        return new Plan(true, "Ready", kind, name, leg(buy, "BUY"), leg(sell, "SELL"), lot, lots, lots * lot, net, width, maxProfit, maxLoss, breakeven,
                s.entryRef(), s.stop(), s.target(), timeStop, s.dir());
    }
}
