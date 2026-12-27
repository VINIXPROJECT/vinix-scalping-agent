package com.marketai.ai;

import java.time.*;
import java.util.*;

/**
 * Watches an approved model on the paper trades made since it was loaded. WATCH = something looks worse; OFF = clearly worse, so the scalper goes back to the rules until a
 * newer model is approved. It never trains or approves anything. The limits are starting points. Pure.
 */
public final class ModelDriftMonitor {
    private ModelDriftMonitor() {}

    public enum State { NO_MODEL, LEARNING, OK, WATCH, OFF }
    public record Report(State state, int trades, List<String> why) {
        public boolean off() { return state == State.OFF; }
    }
    /** One finished trade the model had an opinion on. */
    public record Seen(double probability, double netR, double[] x) {}

    static final int MIN_TRADES = 30, WINDOW = 60, WATCH_DAYS = 60, MAX_DAYS = 120;
    static final double MAX_DRAWDOWN_R = 10, SHIFT = 1.0;

    /**
     * @param seen     trades in order of time, @param trainWinRate share of winners in training
     * @param mean,std what the features looked like in training (null = unknown), @param created when the model was trained (null = unknown)
     */
    public static Report check(List<Seen> seen, Double trainWinRate, double[] mean, double[] std, Instant created, Instant now) {
        var bad = new ArrayList<String>(); var warn = new ArrayList<String>();
        if (created != null) {
            long days = Duration.between(created, now).toDays();
            if (days > MAX_DAYS) bad.add("the model is " + days + " days old"); else if (days > WATCH_DAYS) warn.add("the model is " + days + " days old");
        }
        var l = seen.subList(Math.max(0, seen.size() - WINDOW), seen.size());
        int n = l.size();
        if (n >= MIN_TRADES) {
            double wins = l.stream().filter(s -> s.netR() > 0).count() / (double) n, avg = l.stream().mapToDouble(Seen::netR).average().orElse(0);
            double var = l.stream().mapToDouble(s -> (s.netR() - avg) * (s.netR() - avg)).sum() / (n - 1), se = Math.sqrt(var / n);
            double brier = l.stream().mapToDouble(s -> { double y = s.netR() > 0 ? 1 : 0; return (s.probability() - y) * (s.probability() - y); }).average().orElse(0), plain = wins * (1 - wins);
            double said = l.stream().mapToDouble(Seen::probability).average().orElse(0);
            if (avg + se < 0) bad.add(String.format(Locale.ROOT, "the last %d trades lost %.2f of the risk each", n, -avg)); else if (avg < 0) warn.add("the last trades lost money on average");
            if (brier > plain + 0.05) bad.add("its chances were clearly further off than a plain average"); else if (Math.abs(said - wins) > 0.12) warn.add(String.format(Locale.ROOT, "it said %.0f%% and %.0f%% won", said * 100, wins * 100));
            if (trainWinRate != null && wins < trainWinRate - 0.15) warn.add(String.format(Locale.ROOT, "%.0f%% won, %.0f%% in training", wins * 100, trainWinRate * 100));
            double sum = 0, peak = 0, dd = 0; for (var s : l) { sum += s.netR(); peak = Math.max(peak, sum); dd = Math.max(dd, peak - sum); }
            if (dd > MAX_DRAWDOWN_R) bad.add(String.format(Locale.ROOT, "it fell %.1f times the risk from its best point", dd));
            if (mean != null && std != null) {
                int moved = 0;
                for (int i = 0; i < mean.length; i++) {
                    double s = 0; int k = 0;
                    for (var t : l) if (i < t.x().length && Double.isFinite(t.x()[i])) { s += t.x()[i]; k++; }
                    if (k >= MIN_TRADES / 2 && std[i] > 1e-9 && Math.abs(s / k - mean[i]) > SHIFT * std[i]) moved++;
                }
                if (moved >= 4) bad.add(moved + " of the facts it uses look different from its training"); else if (moved >= 2) warn.add(moved + " of the facts it uses look different from its training");
            }
        }
        if (!bad.isEmpty()) return new Report(State.OFF, n, List.copyOf(bad));
        if (!warn.isEmpty()) return new Report(State.WATCH, n, List.copyOf(warn));
        return new Report(n < MIN_TRADES ? State.LEARNING : State.OK, n, List.of());
    }
}
