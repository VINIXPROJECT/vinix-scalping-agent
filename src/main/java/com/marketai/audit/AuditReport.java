package com.marketai.audit;

import java.time.Instant;
import java.util.List;

/**
 * Result of the pre-trade audit. plan is the exact trade plan (entry limit, stop, target, quantity,
 * time stop, underlying invalidation level); it is empty when the audit BLOCKs.
 */
public record AuditReport(String instrumentKey, String symbol, String underlying, Status overall,
                          List<Check> checks, String plan, Instant at, boolean pending) {

    public static AuditReport of(String key, String symbol, String underlying, List<Check> checks, String plan, Instant at) {
        Status s = Status.PASS;
        for (Check c : checks) s = s.worse(c.status());
        return new AuditReport(key, symbol, underlying, s, List.copyOf(checks), s == Status.BLOCK ? "" : plan, at, false);
    }

    /** Fail-closed placeholder used while data is still loading. */
    public static AuditReport pending(String key, String symbol, String underlying, String reason, Instant at) {
        return new AuditReport(key, symbol, underlying, Status.BLOCK,
                List.of(Check.block("DATA", "loading", reason)), "", at, true);
    }

    public boolean approved() { return overall != Status.BLOCK; }

    public List<Check> blockers() { return checks.stream().filter(c -> c.status() == Status.BLOCK).toList(); }

    public List<Check> warnings() { return checks.stream().filter(c -> c.status() == Status.WARN).toList(); }

    /** One-line summary: first blocker, or the warning count. */
    public String headline() {
        var b = blockers();
        if (!b.isEmpty()) return b.get(0).label() + ": " + b.get(0).reason()
                + (b.size() > 1 ? " (+" + (b.size() - 1) + " more blockers)" : "");
        int w = warnings().size();
        return w == 0 ? "all checks passed" : w + " warning(s): " + warnings().get(0).label() + ": " + warnings().get(0).reason();
    }

    /** Full multi-line text, also fed to the AI explainer. */
    public String toText() {
        var sb = new StringBuilder("PRE-TRADE AUDIT ").append(overall).append(" for ").append(symbol).append('\n');
        if (!plan.isEmpty()) sb.append("PLAN: ").append(plan).append('\n');
        for (Check c : checks) sb.append(c.status()).append(' ').append(c.label()).append(": ").append(c.reason()).append('\n');
        return sb.toString();
    }
}
