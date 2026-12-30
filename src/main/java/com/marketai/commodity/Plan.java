package com.marketai.commodity;

import java.util.*;

/**
 * One strategy configuration. Its id says everything, and stands on every trade, signal and refusal: family.side.candle.target, then only what differs from the normal settings, for example
 * "ema20-pullback.BUY.15m.2R" or "vwap.SELL.5m.1.5R+be=1+trail=atr+hold=60". An id that cannot be read is refused with the reason; nothing is ever put in its place.
 */
public record Plan(String id, Family family, int side, int frame, double targetR, String stop, double breakEvenR, String trail, int holdMinutes, String exit, double minNetR, boolean regime, boolean flow, int emaPeriod,
                   String regimeMode, double minSlope, double adx, int maxCrosses, boolean higher) {
    /** The 50 EMA cross filters (research only): regime=on|breakout|jumpy, slope=, adx=, crosses=, htf=on. Each combination has its own id, so its results stay apart. */
    boolean gated() { return family == Family.EMA50_CROSS && (!"off".equals(regimeMode) || Double.isFinite(minSlope) || maxCrosses > 0 || higher); }
    RegimeGate.Policy gate() {
        java.util.Set<Regime> s = "off".equals(regimeMode) ? null : java.util.EnumSet.of(Regime.TREND_UP); if ("breakout".equals(regimeMode)) s.add(Regime.BREAKOUT_TRANSITION); if ("jumpy".equals(regimeMode)) s.add(Regime.HIGH_VOLATILITY);
        return new RegimeGate.Policy(id, s, minSlope, adx, maxCrosses, higher);
    }
    /** Changes when the rules behind the ids change, so results of different rules are never added up. */
    static final String VERSION = "lab-v1";
    static final List<Double> TARGETS = List.of(1.5, 2.0, 3.0); static final List<Integer> FRAMES = List.of(5, 15);
    static final List<String> STOPS = List.of("own", "swing", "atr"), TRAILS = List.of("none", "atr", "swing"), EXITS = List.of("none", "ema", "vwap", "momentum");

    static String base(Family f, int side, int frame, double r) { return f.id + "." + (side > 0 ? "BUY" : "SELL") + "." + frame + "m." + num(r) + "R"; }
    private static String num(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v); }
    /** Family, side and candle size: the same ideas, whatever is done with them afterwards. */
    String ideas() { return family.id + "." + (side > 0 ? "BUY" : "SELL") + "." + frame + "m" + (emaPeriod == 50 ? "" : "+ema=" + emaPeriod); }
    /** One learning set: both sides and all four commodities of the same rule, candle size and target. */
    String learning() { return family.id + "." + frame + "m." + num(targetR) + "R"; }
    String sideWord() { return side > 0 ? "Buy" : "Sell"; }

    static Plan parse(String text) {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("Empty strategy id"); var id = text.trim(); var p = id.split("\\+"); var m = java.util.regex.Pattern.compile("([a-z0-9-]+)\\.(BUY|SELL)\\.(\\d+)m\\.([0-9.]+)R").matcher(p[0]);
        if (!m.matches()) throw new IllegalArgumentException("\"" + id + "\" is not a strategy id (family.BUY.15m.2R)");
        var f = Family.of(m.group(1)); if (f == null) throw new IllegalArgumentException("Unknown strategy \"" + m.group(1) + "\" in \"" + id + "\"");
        int frame = number(m.group(3), id).intValue(); if (!FRAMES.contains(frame)) throw new IllegalArgumentException("Candles of " + frame + " minutes are not supported in \"" + id + "\"");
        double r = number(m.group(4), id), be = 2, net = 0.8; if (!TARGETS.contains(r)) throw new IllegalArgumentException("Target " + m.group(4) + "R is not supported in \"" + id + "\" (1.5, 2 or 3)");
        if (r <= 2) be = 1.5; if (r <= 1.5) be = 1; String stop = "own", trail = "none", exit = "none"; int hold = 90, ema = 50; boolean regime = !f.baseline, flow = false, higher = false; String mode = "off"; double slope = Double.NaN, adx = Double.NaN; int crosses = 0; var seen = new HashSet<String>();
        for (int i = 1; i < p.length; i++) {
            var q = p[i].split("=", 2); if (q.length != 2 || !seen.add(q[0])) throw new IllegalArgumentException("\"" + p[i] + "\" cannot be read in \"" + id + "\""); var v = q[1];
            switch (q[0]) {
                case "stop" -> stop = one(v, STOPS, id); case "trail" -> trail = one(v, TRAILS, id); case "exit" -> exit = one(v, EXITS, id);
                case "be" -> be = v.equals("off") ? 0 : range(v, 0.5, r, id); case "hold" -> hold = (int) range(v, 10, 600, id); case "net" -> net = range(v, 0.8, 3, id); case "ema" -> ema = (int) range(v, 10, 100, id);
                case "regime" -> { mode = one(v, List.of("on", "off", "breakout", "jumpy"), id); regime = !mode.equals("off"); if (!mode.equals("on") && !mode.equals("off") && f != Family.EMA50_CROSS) throw new IllegalArgumentException("regime=" + mode + " is only for ema50-cross, in \"" + id + "\""); }
                case "slope" -> slope = range(v, 0.05, 3, id); case "adx" -> adx = range(v, 10, 60, id); case "crosses" -> crosses = (int) range(v, 1, 40, id); case "htf" -> higher = one(v, List.of("on", "off"), id).equals("on"); case "flow" -> flow = one(v, List.of("on", "off"), id).equals("on");
                default -> throw new IllegalArgumentException("Unknown setting \"" + q[0] + "\" in \"" + id + "\"");
            }
        }
        if (ema != 50 && f != Family.EMA50_CROSS) throw new IllegalArgumentException("ema= is only for ema50-cross, in \"" + id + "\"");
        if ((Double.isFinite(slope) || Double.isFinite(adx) || crosses > 0 || higher) && f != Family.EMA50_CROSS) throw new IllegalArgumentException("slope=, adx=, crosses= and htf= are only for ema50-cross, in \"" + id + "\"");
        if (f == Family.EMA50_CROSS && regime && mode.equals("off")) mode = "on"; if (f != Family.EMA50_CROSS) mode = regime ? "on" : "off";
        return new Plan(id, f, m.group(2).equals("BUY") ? 1 : -1, frame, r, stop, be, trail, hold, exit, net, regime, flow, ema, mode, slope, adx, crosses, higher);
    }
    private static String one(String v, List<String> of, String id) { if (!of.contains(v)) throw new IllegalArgumentException("\"" + v + "\" must be one of " + of + " in \"" + id + "\""); return v; }
    private static Double number(String v, String id) { try { return Double.valueOf(v); } catch (NumberFormatException e) { throw new IllegalArgumentException("\"" + v + "\" is not a number in \"" + id + "\""); } }
    private static double range(String v, double lo, double hi, String id) { double x = number(v, id); if (!(x >= lo && x <= hi)) throw new IllegalArgumentException("\"" + v + "\" must be between " + num(lo) + " and " + num(hi) + " in \"" + id + "\""); return x; }

    /** Every family, buy and sell, 5 and 15 minutes, 1:1.5, 1:2 and 1:3. */
    static List<Plan> standard() { var l = new ArrayList<Plan>(); for (var f : Family.values()) for (int frame : FRAMES) for (int side : new int[]{1, -1}) for (double r : TARGETS) l.add(parse(base(f, side, frame, r))); return l; }
}
