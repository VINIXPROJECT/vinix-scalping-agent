package com.marketai.audit;

/**
 * Round-trip trading cost for one option trade (buy then sell).
 * Rates are configuration and change over time. Defaults follow published Upstox/NSE option charges
 * as of Dec 2026: brokerage a flat INR 20/order (the "or 0.05%, whichever is lower" cap is for futures only, so the cap is 100% here), STT 0.15% of sell premium (from 1 Apr 2026),
 * NSE transaction charge 0.03552% of premium, SEBI INR 10/crore, stamp 0.003% on buy, GST 18%.
 * BSE (SENSEX) transaction charges differ; override audit.cost.* if you mainly trade BSE.
 */
public record CostModel(double brokeragePerOrder, double brokerageCapPct, double sttSellPct, double exchangePct,
                        double sebiPerCrore, double stampBuyPct, double gstPct) {

    public static CostModel defaults() {
        return new CostModel(20.0, 100, 0.15, 0.03552, 10.0, 0.003, 18.0);
    }

    /**
     * Intraday (MIS) share trades on NSE, per Upstox's published charges as of Dec 2026: brokerage INR 20 or 0.1%
     * per order (lower), STT 0.025% on sell, NSE transaction charge 0.00325%, SEBI INR 10/crore,
     * stamp 0.003% on buy, GST 18%.
     */
    public static CostModel equityIntraday() {
        return new CostModel(20.0, 0.1, 0.025, 0.00325, 10.0, 0.003, 18.0);
    }

    /** Charges for the instrument: intraday share rates for NSE_EQ/BSE_EQ keys, option rates otherwise. */
    public static CostModel forKey(String instrumentKey) {
        return instrumentKey != null && instrumentKey.contains("_EQ|") ? equityIntraday() : defaults();
    }

    private double brokerage(double value) {
        return Math.min(brokeragePerOrder, value * brokerageCapPct / 100.0);
    }

    public double roundTrip(double entry, double exit, int qty) {
        double buy = entry * qty, sell = exit * qty;
        double brokerage = brokerage(buy) + brokerage(sell);
        double txn = (buy + sell) * exchangePct / 100.0;
        double sebi = (buy + sell) * sebiPerCrore / 1e7;
        double stt = sell * sttSellPct / 100.0;
        double stamp = buy * stampBuyPct / 100.0;
        double gst = (brokerage + txn + sebi) * gstPct / 100.0;
        return brokerage + stt + txn + sebi + stamp + gst;
    }
}
