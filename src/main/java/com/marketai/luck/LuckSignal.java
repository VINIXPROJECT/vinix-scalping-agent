package com.marketai.luck;

import java.time.Instant;
import java.util.List;

/** One moment in which the order flow of the future pointed clearly one way, taken or not, with what happened afterwards. after… = how far the option's middle price moved; net60 = one lot bought at the ask and sold at the bid a minute later, after all charges. */
public class LuckSignal {
    public String id, symbol, option, name, result, reason, market; public boolean call; public Instant at; public double future, ask, mid, expected, breakeven, obi, ofi, cvdZ; public int lot; public double strike;
    public Double after1, after5, after30, after60, index1, index5, index60, net60;
    public List<LuckEngine.Check> checks = List.of();
}
