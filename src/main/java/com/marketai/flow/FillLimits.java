package com.marketai.flow;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** What the last look before a paper purchase asks of the option's quote and order book. levels and maxSlipPct are for the whole-order-book rule only; every other rule needs the full quantity at the best price. */
@Component
public record FillLimits(long maxDepthMs, long maxSkewMs, long maxDelayMs, int levels, double maxSlipPct) {
    public static final FillLimits DEFAULT = new FillLimits(3000, 1000, 1500, 5, 1.0);
    public FillLimits(@Value("${flow.fill.max-depth-age-ms:3000}") long maxDepthMs, @Value("${flow.fill.max-skew-ms:1000}") long maxSkewMs, @Value("${flow.fill.max-delay-ms:1500}") long maxDelayMs,
                      @Value("${flow.fill.levels:5}") int levels, @Value("${flow.fill.max-slippage-pct:1.0}") double maxSlipPct) {
        this.maxDepthMs = Math.max(200, Math.min(5000, maxDepthMs)); this.maxSkewMs = Math.max(0, Math.min(3000, maxSkewMs)); this.maxDelayMs = Math.max(100, Math.min(10_000, maxDelayMs));
        this.levels = Math.max(1, Math.min(30, levels)); this.maxSlipPct = Double.isFinite(maxSlipPct) ? Math.max(0, Math.min(5, maxSlipPct)) : 1;
    }
}
