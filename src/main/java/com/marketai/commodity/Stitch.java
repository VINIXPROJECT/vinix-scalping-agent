package com.marketai.commodity;

import com.marketai.audit.Ohlcv;

import java.time.*;
import java.util.*;

/**
 * One continuous row of candles from several contracts: on every day the contract the app would have traded that day (the nearest one with enough days left). Where it changes contract, the older
 * prices are moved by the gap between the two, so an average does not see a jump that never was; every trade opens and closes inside one day, so its result is not touched by that.
 */
final class Stitch {
    record Part(String key, LocalDate expiry, List<Ohlcv> bars) { }
    /** proxy = days on which only a later contract is known, because the one really traded then has expired and Upstox does not give it. */
    record Row(List<Ohlcv> bars, Map<LocalDate, LocalDate> expiry, int days, int proxyDays, int rolls, int gaps, List<String> keys) { }

    static Row join(List<Part> parts, int rollDays) {
        var byDay = new TreeMap<LocalDate, List<Part>>(); var cut = new HashMap<Part, TreeMap<LocalDate, List<Ohlcv>>>();
        for (var p : parts) { var m = new TreeMap<LocalDate, List<Ohlcv>>(); for (var b : p.bars) m.computeIfAbsent(b.time().atZone(MarketHours.IST).toLocalDate(), d -> new ArrayList<>()).add(b); cut.put(p, m); for (var d : m.keySet()) byDay.computeIfAbsent(d, x -> new ArrayList<>()).add(p); }
        var out = new ArrayList<Ohlcv>(); var exp = new LinkedHashMap<LocalDate, LocalDate>(); var keys = new LinkedHashSet<String>(); Part now = null; LocalDate before = null; int rolls = 0, proxy = 0, gaps = 0;
        for (var e : byDay.entrySet()) {
            var d = e.getKey(); Part best = null; for (var p : e.getValue()) { boolean ok = !p.expiry.isBefore(d.plusDays(rollDays)), had = best != null && !best.expiry.isBefore(d.plusDays(rollDays)); if (best == null || (ok ? !had || p.expiry.isBefore(best.expiry) : !had && p.expiry.isAfter(best.expiry))) best = p; }
            if (now != null && best != now) {
                rolls++; var a = cut.get(now).get(before); var b = cut.get(best).get(before);
                if (a != null && b != null) { double gap = b.get(b.size() - 1).close() - a.get(a.size() - 1).close(); out.replaceAll(x -> new Ohlcv(x.time(), x.open() + gap, x.high() + gap, x.low() + gap, x.close() + gap, x.volume(), x.oi())); } else gaps++;
            }
            int n = 0; for (var x : cut.get(best).get(d)) out.add(now != null && best != now && n++ < 12 ? new Ohlcv(x.time(), x.open(), x.high(), x.low(), x.close(), x.volume(), 0) : x); // open interest of two contracts cannot be compared
            exp.put(d, best.expiry); keys.add(best.key); if (Duration.between(d.atStartOfDay(), best.expiry.atStartOfDay()).toDays() > 40) proxy++; now = best; before = d;
        }
        return new Row(out, exp, exp.size(), proxy, rolls, gaps, List.copyOf(keys));
    }
}
