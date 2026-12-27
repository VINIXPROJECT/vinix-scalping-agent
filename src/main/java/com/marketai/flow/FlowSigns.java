package com.marketai.flow;

import java.util.*;

/**
 * Five signs of who is in control: price against the day's volume-weighted average, price against the day's busiest price, share of buyers in a hurry, their balance over the
 * day, and the waiting orders. Each sign points up, down or nowhere (too close to call). A sign without data is left out, it does not count against anyone. Pure.
 */
public final class FlowSigns {
    private FlowSigns() {}

    /** dir: 1 up, -1 down, 0 undecided. */
    public record Sign(String name, int dir) {}
    public record Flow(int side, int up, int down, List<Sign> signs) {
        public int n() { return signs.size(); }
        /** Signs that point the main way. */
        public int agree() { return Math.max(up, down); }
        /** Share of the signs that point this way, or null without signs. */
        public Double share(boolean forUp) { return signs.isEmpty() ? null : (forUp ? up : down) / (double) signs.size(); }
    }
    /** null = unknown. imbalance is waiting buyers minus sellers in percent of both. */
    public record Input(double price, Double vwap, Double poc, Double buyPct, Double delta, double volume, Double imbalance) {}

    static final double PRICE_BAND = 0.03, BUY_BAND = 1, BOOK_BAND = 2, DELTA_BAND = 0.001;

    public static Flow read(Input x) {
        var l = new ArrayList<Sign>();
        if (x.price() > 0 && x.vwap() != null && x.vwap() > 0) l.add(new Sign("average price", dir((x.price() / x.vwap() - 1) * 100, PRICE_BAND)));
        if (x.price() > 0 && x.poc() != null && x.poc() > 0) l.add(new Sign("busiest price", dir((x.price() / x.poc() - 1) * 100, PRICE_BAND)));
        if (x.buyPct() != null) l.add(new Sign("buyers", dir(x.buyPct() - 50, BUY_BAND)));
        if (x.delta() != null) l.add(new Sign("buying balance", dir(x.delta(), x.volume() * DELTA_BAND)));
        if (x.imbalance() != null) l.add(new Sign("waiting orders", dir(x.imbalance(), BOOK_BAND)));
        int up = 0, down = 0; for (var s : l) if (s.dir() > 0) up++; else if (s.dir() < 0) down++;
        return new Flow(Integer.compare(up, down), up, down, List.copyOf(l));
    }

    private static int dir(double v, double band) { return !Double.isFinite(v) || Math.abs(v) <= band ? 0 : v > 0 ? 1 : -1; }

    /** What "strong" means today: the level that only the strongest tenth reaches, never below a floor, so a sleepy market hands out no full marks. */
    public static double strongTenth(Collection<Double> values, double floor) {
        var v = values.stream().filter(Objects::nonNull).map(Math::abs).filter(d -> Double.isFinite(d) && d > 0).sorted().toList();
        return v.isEmpty() ? floor : Math.max(floor, v.get(Math.min(v.size() - 1, (int) Math.floor(v.size() * 0.9))));
    }

    /** 0-100: 40 for the signs, 20 buyers, 15 money behind them, 10 waiting orders, 15 distance from the average price. Compares stocks with each other today; not a chance of winning. */
    public static int strength(Flow f, Double buyPct, Double moneyCr, Double imbalance, Double vwapPct, double topBuy, double topMoney, double topBook, double topVwap) {
        if (f.n() == 0 || f.side() == 0) return 0;
        int s = f.side();
        return (int) Math.round(40.0 * f.agree() / f.n() + 20 * part(buyPct == null ? null : (buyPct - 50) * s, topBuy) + 15 * part(moneyCr == null ? null : moneyCr * s, topMoney)
                + 10 * part(imbalance == null ? null : imbalance * s, topBook) + 15 * part(vwapPct == null ? null : vwapPct * s, topVwap));
    }
    private static double part(Double v, double top) { return v == null || !(top > 0) ? 0 : Math.max(0, Math.min(1, v / top)); }
}
