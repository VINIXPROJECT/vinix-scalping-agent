package com.marketai.broker;

import com.marketai.phase4.Journal;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;

/**
 * Measures how well real orders are carried out: the price that was expected, the price that was paid, how long Upstox took, and orders that were refused, half filled or not
 * filled. It never places, changes or cancels an order. Its only effect is to hold back NEW automatic orders after clearly bad fills (blocker()).
 * Everything here is best effort: a failure in this class must never disturb an order, so callers ignore its exceptions.
 */
@Service
public class ExecutionQualityMonitor {
    public static class Fill {
        public String tag, side, instrument, kind, status, day;
        /** expected = the price when the trade was decided; limit = the order's own price; paid = the average fill. */
        public double expected, limit, paid;
        public int quantity, filled;
        public long sentAt, answeredAt, filledAt;
        public boolean unclear;
    }
    public record Snapshot(List<Fill> items) {}

    static final int KEEP = 200, MIN_FILLS = 5, MAX_REFUSED = 3;
    static final double MAX_SLIP_PCT = 1.5;
    private static final String KEY = "execution-quality-v1";
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final Journal journal;
    private final List<Fill> items = new ArrayList<>();

    public ExecutionQualityMonitor(Journal journal) {
        this.journal = journal;
        try { journal.load(KEY, Snapshot.class).ifPresent(s -> items.addAll(s.items())); } catch (RuntimeException ignored) { }
    }
    private void save() { try { journal.save(KEY, new Snapshot(List.copyOf(items))); } catch (RuntimeException ignored) { } }

    public synchronized void sent(String tag, String side, String instrument, String kind, int quantity, double expected, double limit, long now) {
        var f = new Fill(); f.tag = tag; f.side = side; f.instrument = instrument; f.kind = kind; f.quantity = quantity; f.expected = expected; f.limit = limit; f.sentAt = now; f.status = "SENT";
        f.day = Instant.ofEpochMilli(now).atZone(IST).toLocalDate().toString();
        items.add(f); while (items.size() > KEEP) items.remove(0);
        save();
    }

    public synchronized void answered(String tag, boolean clear, long now) {
        for (var f : items) if (f.tag.equals(tag)) { f.answeredAt = now; f.unclear = !clear; save(); return; }
    }

    /** Copies status and fills from the ledger's own orders. */
    public synchronized void update(List<ExecutionLedger.Order> orders, long now) {
        boolean changed = false;
        for (var o : orders) for (var f : items) {
            if (!f.tag.equals(o.tag()) || o.status().equals(f.status) && o.filled() == f.filled) continue;
            if (o.filled() > f.filled) f.filledAt = now;
            f.status = o.status(); f.filled = o.filled(); f.paid = o.average(); changed = true;
        }
        if (changed) save();
    }

    /** How much worse than expected the fill was, in percent of the expected price (plus = worse), or null when nothing was filled. Pure. */
    static Double slipPct(Fill f) {
        if (f.filled <= 0 || !(f.paid > 0) || !(f.expected > 0)) return null;
        return ("BUY".equals(f.side) ? f.paid - f.expected : f.expected - f.paid) / f.expected * 100;
    }

    /** The price each order was expected to get when it was sent, by its tag. */
    public synchronized Map<String, Double> expected() { var m = new HashMap<String, Double>(); for (var f : items) if (f.expected > 0) m.put(f.tag, f.expected); return m; }

    /** Why new automatic orders should wait today, or null. */
    public synchronized String blocker() { return blocker(items, LocalDate.now(IST).toString()); }

    static String blocker(List<Fill> all, String day) {
        long refused = all.stream().filter(f -> day.equals(f.day) && "rejected".equals(f.status)).count();
        if (refused >= MAX_REFUSED) return "Upstox refused " + refused + " orders today";
        var last = all.stream().filter(f -> "BUY".equals(f.side)).map(ExecutionQualityMonitor::slipPct).filter(Objects::nonNull).toList();
        if (last.size() < MIN_FILLS) return null;
        double avg = last.subList(last.size() - MIN_FILLS, last.size()).stream().mapToDouble(d -> d).average().orElse(0);
        return avg > MAX_SLIP_PCT ? String.format(Locale.ROOT, "the last %d buys were filled %.1f%% worse than planned", MIN_FILLS, avg) : null;
    }

    public synchronized Map<String, Object> status() {
        var m = new LinkedHashMap<String, Object>();
        for (String side : List.of("BUY", "SELL")) {
            var l = items.stream().filter(f -> side.equals(f.side)).toList();
            var slips = l.stream().map(ExecutionQualityMonitor::slipPct).filter(Objects::nonNull).toList();
            var waits = l.stream().filter(f -> f.answeredAt > f.sentAt).mapToLong(f -> f.answeredAt - f.sentAt).toArray();
            var s = new LinkedHashMap<String, Object>();
            s.put("orders", l.size()); s.put("filled", slips.size());
            s.put("avgSlipPct", slips.isEmpty() ? null : slips.stream().mapToDouble(d -> d).average().orElse(0));
            s.put("avgAnswerMs", waits.length == 0 ? null : Math.round(Arrays.stream(waits).average().orElse(0)));
            s.put("refused", l.stream().filter(f -> "rejected".equals(f.status)).count());
            s.put("partly", l.stream().filter(f -> f.filled > 0 && f.filled < f.quantity).count());
            s.put("unclear", l.stream().filter(f -> f.unclear).count());
            m.put(side.toLowerCase(Locale.ROOT), s);
        }
        m.put("blocker", blocker());
        return m;
    }
}
