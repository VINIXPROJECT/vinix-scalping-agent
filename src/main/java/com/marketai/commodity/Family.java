package com.marketai.commodity;

import java.time.Instant;
import java.util.*;

import static com.marketai.commodity.Regime.*;

/** The strategy families. Each looks at a buy; a sell is the same rule in the mirrored market. A family only proposes: hours, risk and the order are checked elsewhere, the same for all. */
public enum Family {
    // A plan with regime=on now really limits the cross to its trend; the baseline plans have regime off and stay unrestricted for research.
    EMA50_CROSS("ema50-cross", "50 EMA cross (first version)", true, EnumSet.of(TREND_UP)),
    EMA_FIB("ema-fib", "50 EMA with Fibonacci (first version)", true, EnumSet.allOf(Regime.class)),
    EMA20_PULLBACK("ema20-pullback", "Pullback to the 20 EMA", false, EnumSet.of(TREND_UP, BREAKOUT_TRANSITION)),
    VWAP("vwap", "VWAP won back or defended", false, EnumSet.of(TREND_UP, BREAKOUT_TRANSITION, SIDEWAYS)),
    EMA9_21("ema9-21", "9 EMA crosses the 21 EMA", false, EnumSet.of(TREND_UP, BREAKOUT_TRANSITION)),
    ORB("orb", "Break of the opening range", false, EnumSet.of(TREND_UP, BREAKOUT_TRANSITION, HIGH_VOLATILITY)),
    OI_BUILDUP("oi-buildup", "New positions build up", false, EnumSet.of(TREND_UP, BREAKOUT_TRANSITION)),
    SR_BREAKOUT("sr-breakout", "Break of a known level", false, EnumSet.of(TREND_UP, BREAKOUT_TRANSITION)),
    SWEEP("sweep", "False break that turns around", false, EnumSet.of(SIDEWAYS, TREND_UP, LOW_VOLATILITY, HIGH_VOLATILITY)),
    FLOW_MOMENTUM("flow-momentum", "Order flow in one direction", false, EnumSet.of(TREND_UP, BREAKOUT_TRANSITION)),
    RANGE("range", "Edge of a sideways range", false, EnumSet.of(SIDEWAYS, LOW_VOLATILITY));

    /** origin = the candle that started this idea, so one idea is one trade. stop in real prices. */
    record Setup(Family family, int side, int i, Instant origin, double price, double stop, String why, List<Check> own) { }

    public final String id, label; public final boolean baseline; final Set<Regime> fits;
    Family(String id, String label, boolean baseline, Set<Regime> fits) { this.id = id; this.label = label; this.baseline = baseline; this.fits = Collections.unmodifiableSet(fits); }
    static Family of(String id) { for (var f : values()) if (f.id.equals(id)) return f; return null; }
    /** These follow a move, so they need one: not in a sideways market, not against the bigger candles. */
    boolean trend() { return !baseline && this != RANGE && this != SWEEP && this != VWAP; }
    /** Needs the live feed, so it cannot be tested on past candles. */
    boolean live() { return this == FLOW_MOMENTUM; }
    boolean fits(Regime r, int side) { return fits.contains(side > 0 ? r : r.mirror()); }

    private record Raw(int from, double stop, String why, List<Check> own) { Raw(int from, double stop, String why) { this(from, stop, why, List.of()); } }

    /** The idea at candle i, or null. flow may be null. Pure. */
    Setup look(Tech base, int i, int side, CommodityConfig k, CommoditySpec spec, FlowView flow) {
        if (i < EmaFibStrategy.warmUp(k) || i >= base.n || !(base.s.atr[i] > 0)) return null;
        if (this == EMA_FIB) {
            var d = EmaFibStrategy.look(base.s, i, side, k, spec); if (!d.ready()) return null; return new Setup(this, side, i, d.crossAt(), d.price(), d.stop(), d.text(), d.checks());
        }
        var t = base.of(side); var r = raw(t, i, k, spec, flow == null ? null : flow.of(side)); if (r == null) return null;
        double stop = side * r.stop; stop = side > 0 ? spec.down(stop) : spec.up(stop); return new Setup(this, side, i, base.s.at[r.from], base.s.c[i], stop, side > 0 ? r.why : SellWords.of(r.why), r.own);
    }

    private Raw raw(Tech t, int i, CommodityConfig k, CommoditySpec spec, FlowView flow) {
        var s = t.s; double a = s.atr[i], c = s.c[i], o = s.o[i], range = s.h[i] - s.l[i], vr = s.volumeRatio(i); boolean up = c > o;
        switch (this) {
            case EMA50_CROSS -> {
                var d = CrossStrategy.look(s, i, 1, k, new CommoditySpec("", "", List.of(), 1, 1e-4, "", "", "")); if (d.checks().size() < 2 || !d.checks().get(1).passed()) return null;
                int x = i; while (x > 0 && !s.at[x].equals(d.crossAt())) x--; return new Raw(x, s.c[x], d.checks().get(1).text());
            }
            case EMA20_PULLBACK -> {
                if (!(t.e20[i] > t.e50[i]) || !(t.e20[i] > t.e20[i - 3]) || !up || c <= t.e20[i] || c <= s.h[i - 1]) return null;
                int b = i; boolean touch = false; for (int j = i - 4; j <= i; j++) { if (s.l[j] < s.l[b]) b = j; if (s.l[j] <= t.e20[j] + 0.15 * a) touch = true; if (s.c[j] < t.e50[j]) return null; }
                boolean away = false; for (int j = i - 24; j < i - 1; j++) if (s.h[j] - t.e20[j] >= 0.75 * a) away = true;
                return touch && away ? new Raw(b, s.l[b] - 0.15 * a, "Came back to the 20 EMA and turned up again") : null;
            }
            case VWAP -> {
                int f = t.first[i]; if (!up || i - f < 60 / t.frame + 2 || !(vr >= 1) || c - o < 0.4 * range) return null; int under = 0, over = 0; for (int j = Math.max(f, i - 8); j < i; j++) if (s.c[j] < t.vwap[j]) under++; else over++;
                if (s.c[i - 1] <= t.vwap[i - 1] && c > t.vwap[i] && under >= 3) return new Raw(i, t.lowest(i - 2, i) - 0.15 * a, "Closed above the day's average price again");
                return over >= 6 && s.l[i] <= t.vwap[i] + 0.1 * a && c > t.vwap[i] && c > s.c[i - 1] ? new Raw(i, s.l[i] - 0.25 * a, "Touched the day's average price and held it") : null;
            }
            case EMA9_21 -> {
                int x = -1; for (int j = i; j > i - 3; j--) if (t.e9[j] > t.e21[j] && t.e9[j - 1] <= t.e21[j - 1]) { x = j; break; }
                return x > 0 && up && t.e9[i] > t.e21[i] && c > t.e9[i] && t.e21[i] >= t.e21[i - 3] ? new Raw(x, t.lowest(i - 4, i) - 0.15 * a, "The 9 EMA crossed above the 21 EMA") : null;
            }
            case ORB -> {
                int f = t.first[i]; double hi = t.orHigh[i], lo = t.orLow[i]; if (!Double.isFinite(hi) || i - f > 240 / t.frame || !(c > hi) || !(vr >= 1.2) || hi - lo > 6 * a) return null;
                for (int j = f; j < i; j++) if (Double.isFinite(t.orHigh[j]) && s.c[j] > hi) return null; return new Raw(f, Math.max((hi + lo) / 2, c - 2 * a), "First close above the opening range");
            }
            case OI_BUILDUP -> {
                var b = Buildup.read(s, i, k); if (!b.clear() || b.side() <= 0 || !up || c <= s.h[i - 1]) return null; var p = Buildup.read(s, i - 1, k); return p.clear() && p.side() > 0 ? null : new Raw(i, t.lowest(i - 4, i) - 0.15 * a, b.text());
            }
            case SR_BREAKOUT -> {
                int j = t.resistance(i - 1, s.c[i - 1]); return j >= 0 && c > s.h[j] + 0.1 * a && up && vr >= 1.3 ? new Raw(j, s.h[j] - 0.5 * a, "Closed above an earlier top with volume") : null;
            }
            case SWEEP -> {
                int j = t.support(i - 1, s.c[i - 1]); if (j < 0 || !(range > 0)) return null; double level = s.l[j], wick = Math.min(o, c) - s.l[i];
                boolean held = flow == null || flow.d(60) == null || flow.d(60) > -0.2; return s.l[i] < level - 0.05 * a && c > level && wick >= 0.5 * range && vr >= 1.2 && held ? new Raw(j, s.l[i] - 0.1 * a, "Broke an earlier bottom and closed back above it") : null;
            }
            case FLOW_MOMENTUM -> {
                if (flow == null || flow.d(60) == null || flow.d(300) == null || !Boolean.TRUE.equals(flow.ready())) return null;
                return flow.d(60) >= 0.2 && flow.d(300) >= 0.15 && (flow.book() == null || flow.book() >= -0.1) && up && c > t.e20[i] && c > t.vwap[i] ? new Raw(i, t.lowest(i - 4, i) - 0.15 * a, String.format(Locale.ROOT, "Estimated buying pressure %.0f%% in 1 minute, %.0f%% in 5", flow.d(60) * 100, flow.d(300) * 100)) : null;
            }
            case RANGE -> {
                double hi = t.highest(i - 40, i - 1); int b = i - 40; for (int j = i - 40; j < i; j++) if (s.l[j] < s.l[b]) b = j; double lo = s.l[b];
                return hi - lo >= 3 * a && s.l[i] <= lo + 0.4 * a && c > lo && up && c > s.c[i - 1] && s.rsi[i] < 48 && s.rsi[i] > s.rsi[i - 1] ? new Raw(b, Math.min(lo, s.l[i]) - 0.3 * a, "Turned up at the lower edge of the range") : null;
            }
            default -> { return null; }
        }
    }
}
