package com.marketai.flow;

import java.util.Locale;

/**
 * The order-flow rules that are compared on paper: four ways to confirm, three limits for the age of the last known trade, and one that may fill from the whole order book. Every rule judges for itself and none can authorize an order. Data that is missing is always a no, and it is told apart from signs that
 * really point elsewhere.
 */
public enum FlowRule {
    /** The baseline: four of five signs over the whole time the app has watched today. */
    STRICT("4 of 5", null, "pairAccepted", "pairNoDataStrict", null),
    /** Three of five and the last minute; five unknown minutes are let through, but marked. */
    THREE("3 of 5", "THREE_OF_FIVE", "pairThree", "pairNoDataThree", FlowResearch.VERSION),
    /** Three of five, and both the last minute and the last five minutes must be known and point the trade's way. */
    FIVE("3 of 5 and 5 minutes", "THREE_OF_FIVE_5M", "pairFive", "pairNoDataFive", "flow-three-5m-v1"),
    /** Four of five like the baseline, but buying and selling are read from the last five minutes only. */
    ROLLING("4 of 5, last 5 minutes", "ROLLING_FOUR_OF_FIVE", "pairRolling", "pairNoDataRolling", "flow-rolling-v1"),
    /** The baseline's signs, with its own fixed limit for the age of the last trade with a known side. They look for trades of their own, so the three meet exactly the same moments. */
    FRESH15("4 of 5, trade under 15 s", "FOUR_OF_FIVE_15S", "pairFresh15", "pairNoDataFresh15", "flow-fresh15-v1", 15, false),
    FRESH30("4 of 5, trade under 30 s", "FOUR_OF_FIVE_30S", "pairFresh30", "pairNoDataFresh30", "flow-fresh30-v1", 30, false),
    FRESH45("4 of 5, trade under 45 s", "FOUR_OF_FIVE_45S", "pairFresh45", "pairNoDataFresh45", "flow-fresh45-v1", 45, false),
    /** Exactly the signs of FRESH45; only the purchase differs: the quantity may come from several levels of the order book, at their average price and within the largest slippage allowed. */
    DEPTH("4 of 5, whole order book", "FOUR_OF_FIVE_DEPTH", null, null, "flow-depth-v1", 45, true);

    public static final int WIDEST = 45;
    /** 0 = the configured limit. */
    public final int tradeSeconds; public final boolean wholeBook;

    public final String label, id, taken, noData, version;
    FlowRule(String label, String id, String taken, String noData, String version) { this(label, id, taken, noData, version, 0, false); }
    FlowRule(String label, String id, String taken, String noData, String version, int tradeSeconds, boolean wholeBook) { this.tradeSeconds = tradeSeconds; this.wholeBook = wholeBook; this.label = label; this.id = id; this.taken = taken; this.noData = noData; this.version = version; }
    /** The name its own paper trades carry. The baseline's own trades are those of the order-flow scalper. */
    public String strategy() { return id == null ? com.marketai.ai.AiTrader.FLOW_SCALP : FlowResearch.PREFIX + id; }
    public static FlowRule of(String strategy) { for (var r : values()) if (r.strategy().equals(strategy)) return r; return null; }

    /** code = null when the rule agrees. seen and need are what was there and what the rule asks for. missing = refused for lack of data, not for what the data says. */
    public record Verdict(String code, String seen, String need, boolean missing) { public boolean ok() { return code == null; } }
    static final Verdict YES = new Verdict(null, null, null, false);

    /** Judged on evidence of one moment, with this rule's own limit for the age of the last known trade. */
    public Verdict judge(FlowBoard.EntryFlow e, boolean put, int configuredSeconds) { return judge(e == null ? null : e.within(tradeSeconds > 0 ? tradeSeconds : configuredSeconds), put); }
    private boolean four() { return this != THREE && this != FIVE; }
    public Verdict judge(FlowBoard.EntryFlow e, boolean put) {
        if (e != null && tradeSeconds > 0) e = e.within(tradeSeconds);
        if (e == null) return new Verdict("NO_FLOW", "nothing", "order flow", true);
        if (e.problem() != null) return new Verdict(e.problem(), e.seen(), e.need(), true);
        var f = this == ROLLING ? e.rolling() : e.flow(); if (f == null) return new Verdict("NO_FLOW", "nothing", "order flow", true);
        var used = this == ROLLING ? new FlowBoard.EntryFlow(f, e.recentDelta(), null, e.delta5(), e.quality()) : e;
        String code = four() ? FlowScalper.entryBlocker(used, put) : FlowScalper.threeBlocker(used, put);
        if (code == null && this == FIVE) code = e.delta5() == null ? "DELTA_5M_UNKNOWN" : e.delta5() * (put ? -1 : 1) > .1 ? null : "DELTA_5M_NOT_CONFIRMING";
        if (code == null) return YES;
        int with = put ? f.down() : f.up(), against = put ? f.up() : f.down(), least = four() ? FlowScalper.MIN_SIGNS : 3, gone = FlowScalper.SIGNS - f.n(); double d = put ? -1 : 1;
        if (code.startsWith("DELTA_5M")) return new Verdict(code, share(e.delta5(), d), code.endsWith("AGAINST") ? "not below -10%" : "above +10%", e.delta5() == null);
        if (code.startsWith("DELTA_")) return new Verdict(code, share(e.recentDelta(), d), "above +10%", e.recentDelta() == null);
        if (code.equals("INSUFFICIENT_FLOW_GROUPS")) return new Verdict(code, FlowScalper.groups(f, put) + " kinds of signs", "2 kinds", false);
        return new Verdict(code, with + " agree, " + against + " disagree, " + (f.n() - with - against) + " undecided, " + gone + " not available", least + " agree" + (least == 3 ? ", at most 1 disagrees" : ""), with < least && with + gone >= least);
    }
    /** Passes, but the last five minutes are not known: weaker than a full yes, never counted as a sign for the trade. */
    public static boolean degraded(FlowBoard.EntryFlow e) { return e != null && e.problem() == null && e.delta5() == null; }
    private static String share(Double v, double d) { return v == null ? "not known" : String.format(Locale.ROOT, "%+.0f%%", v * d * 100); }
}
