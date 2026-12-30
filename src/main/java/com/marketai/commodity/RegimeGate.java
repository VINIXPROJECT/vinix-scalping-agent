package com.marketai.commodity;

import java.util.*;

/**
 * The Market type agent as an entry filter: the main desk and the lab ask the same question with the same definition (Regime.read) and the same ADX setting per commodity.
 * Finished candles only: value i uses candles 0 to i, and the bigger candles only when they are completely finished at the end of candle i. Missing numbers are a no, never a yes.
 * A sell is the mirror of a buy: a buy needs TREND_UP, a sell TREND_DOWN. Pure.
 */
final class RegimeGate {
    private RegimeGate() { }
    static final int SLOPE_BARS = 10;

    /**
     * allowed = the market types a BUY may take (seen from the buyer; a sell uses the mirror). minSlope = directional move of the 50 EMA over the last 10 candles, in ATR14, or NaN for off.
     * adx = ADX needed for a trend, or NaN for the commodity's setting. maxCrosses = largest number of 50 EMA crosses in the last 40 candles, or 0 for off. higher = the bigger candles must agree.
     */
    record Policy(String name, Set<Regime> allowed, double minSlope, double adx, int maxCrosses, boolean higher) {
        static Policy conservative(boolean breakout, boolean jumpy) { var s = EnumSet.of(Regime.TREND_UP); if (breakout) s.add(Regime.BREAKOUT_TRANSITION); if (jumpy) s.add(Regime.HIGH_VOLATILITY); return new Policy("conservative", s, Double.NaN, Double.NaN, 0, false); }
        boolean regimeOn() { return allowed != null; }
    }
    /** The numbers behind the answer, kept on every trade and refusal. */
    record Result(boolean pass, Regime regime, double adx, double adxNeeded, double slope10, int crosses, double atr, double atrPct, int higher, List<Check> checks, String reason) {
        Map<String, Object> facts() {
            var m = new LinkedHashMap<String, Object>(); m.put("regime", regime.name()); m.put("adx", num(adx)); m.put("adxNeeded", num(adxNeeded)); m.put("emaSlope10Atr", num(slope10)); m.put("crosses40", crosses); m.put("atr", num(atr)); m.put("atrPercentile", num(atrPct)); m.put("higherTimeframe", higher); m.put("passed", pass); m.put("reason", reason); return m;
        }
    }

    /** side +1 buy, -1 sell. higher may be null (then a policy that needs it says no). */
    static Result check(Tech t, int i, int side, Policy p, double adxTrend, Tech higher) {
        var l = new ArrayList<Check>(); double need = Double.isFinite(p.adx()) ? p.adx() : adxTrend; boolean ok = t != null && i >= 0 && i < t.n;
        Regime r = ok ? Regime.read(t, i, need) : Regime.UNKNOWN; double adx = ok ? t.adx[i] : Double.NaN, atr = ok ? t.s.atr[i] : Double.NaN, pct = ok ? t.atrPct[i] : Double.NaN;
        double slope = ok && i >= SLOPE_BARS && atr > 0 && Double.isFinite(t.e50[i]) && Double.isFinite(t.e50[i - SLOPE_BARS]) ? side * (t.e50[i] - t.e50[i - SLOPE_BARS]) / atr : Double.NaN;
        int crosses = ok ? t.crosses[i] : -1, up = 0; String regimeText = r.label + " (ADX " + f(adx) + ", trend needs " + f(need) + "; EMA move " + f(slope) + " ATR in 10 candles; " + crosses + " crosses in 40)";
        if (p.regimeOn()) {
            boolean fits = r != Regime.UNKNOWN && p.allowed().contains(side > 0 ? r : r.mirror());
            l.add(r == Regime.UNKNOWN ? Check.unknown("Market type agent", "Not known yet: " + regimeText) : Check.of("Market type agent", fits, (fits ? "" : (side > 0 ? "A buy" : "A sell") + " is not taken in this market: ") + regimeText + ". Allowed: " + names(p.allowed(), side)));
        }
        if (Double.isFinite(p.minSlope())) l.add(!Double.isFinite(slope) ? Check.unknown("EMA slope", "Not known") : Check.of("EMA slope", slope >= p.minSlope(), String.format(Locale.ROOT, "The 50 EMA moved %+.2f ATR %s in 10 candles (needs %.2f)", slope, side > 0 ? "up" : "down", p.minSlope())));
        if (p.maxCrosses() > 0) l.add(crosses < 0 ? Check.unknown("Whipsaw", "Not known") : Check.of("Whipsaw", crosses <= p.maxCrosses(), crosses + " crosses of the 50 EMA in 40 candles (limit " + p.maxCrosses() + ")"));
        if (p.higher()) { up = higher == null || !ok ? 0 : side * higher.trend(t.end(i)); l.add(higher == null ? Check.unknown("Bigger candles", "Not available") : Check.of("Bigger candles", up > 0, up > 0 ? "Point the same way" : up < 0 ? "Point the other way" : "No clear direction")); }
        var bad = l.stream().filter(c -> !c.passed()).toList();
        return new Result(bad.isEmpty(), r, adx, need, slope, crosses, atr, pct, up, List.copyOf(l), bad.isEmpty() ? "Passed" : bad.stream().map(c -> c.name() + ": " + c.text()).reduce((a, b) -> a + ". " + b).orElse(""));
    }

    /** A decision that passed the strategy but not the filter becomes a refusal with the reason; one that was waiting keeps waiting, with the reason in its text. */
    static EmaFibStrategy.Decision apply(EmaFibStrategy.Decision d, Result r) {
        if (d.state() == EmaFibStrategy.State.NONE) return d; var c = new ArrayList<>(d.checks()); c.addAll(r.checks());
        if (r.pass()) return new EmaFibStrategy.Decision(d.state(), d.side(), d.at(), d.crossAt(), d.price(), d.stop(), d.target(), d.atr(), d.fib(), List.copyOf(c), d.text());
        var st = d.state() == EmaFibStrategy.State.WAIT ? EmaFibStrategy.State.WAIT : EmaFibStrategy.State.REFUSED;
        return new EmaFibStrategy.Decision(st, d.side(), d.at(), d.crossAt(), d.price(), d.stop(), d.target(), d.atr(), d.fib(), List.copyOf(c), (d.state() == EmaFibStrategy.State.READY ? "" : d.text() + " ") + r.reason());
    }
    private static String names(Set<Regime> s, int side) { return s.stream().map(x -> (side > 0 ? x : x.mirror()).label.toLowerCase(Locale.ROOT)).reduce((a, b) -> a + ", " + b).orElse("none"); }
    private static String f(double v) { return Double.isFinite(v) ? String.format(Locale.ROOT, "%.2f", v) : "not known"; }
    private static Double num(double v) { return Double.isFinite(v) ? Math.round(v * 1000) / 1000.0 : null; }
}
