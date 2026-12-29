package com.marketai.crew;

import com.marketai.broker.ExecutionLedger;
import com.marketai.market.MarketTickService;
import com.marketai.paper.PaperController;
import com.marketai.phase4.Telegram;
import com.marketai.strategy.ExitPolicy;
import com.marketai.strategy.ShadowTracker;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

/**
 * The Executioner manages exits of REAL positions: it raises the underlying exit level (breakeven after +1R, then a trail 0.5R behind the best price)
 * with {@link ExitPolicy}. It only ever moves the level in the trade's favour, never touches the target, the time exit, the broker's own stop order or the
 * order quantities, and only acts once the policy is approved: 20 tracked trades with an average gain of 0.05R are only the first gate, the gain must also hold on later trades (ExitPolicy.approved).
 * Setting executioner.trailing=off disables it. Exits themselves are still carried out by the execution ledger, as before.
 */
@Service
public class Executioner {
    private final PaperController paper;
    private final ExecutionLedger ledger;
    private final MarketTickService ticks;
    private final ShadowTracker shadow;
    private final CrewBoard board;
    private final Telegram telegram;
    private final boolean enabled;
    private final Map<String, Double> best = new HashMap<>();
    private volatile ExitPolicy.Evidence evidence = new ExitPolicy.Evidence(0, 0, 0, false);

    public Executioner(PaperController paper, ExecutionLedger ledger, MarketTickService ticks, ShadowTracker shadow, CrewBoard board, Telegram telegram,
                       @Value("${executioner.trailing:auto}") String mode) {
        this.paper = paper; this.ledger = ledger; this.ticks = ticks; this.shadow = shadow; this.board = board; this.telegram = telegram;
        this.enabled = !"off".equalsIgnoreCase(mode);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false) com.marketai.phase4.RunHealth health = new com.marketai.phase4.RunHealth();
    static final String PART = "Executioner";
    /** Pure: drops the remembered best price of every trade that is not in openIds any more. */
    static void prune(Map<String, Double> best, java.util.Collection<String> openIds) { best.keySet().retainAll(openIds); }

    /** The scoreboard a live trade belongs to, from its setup name. Pure. */
    static String groupOf(String setup) {
        if (setup == null) return "rules";
        return setup.startsWith("AI scalp") ? "scalper" : setup.startsWith("AI idea") ? "ideas" : "rules";
    }

    public ExitPolicy.Evidence evidence() { return evidence; }

    public boolean enabled() { return enabled; }
    private volatile java.util.Set<String> approved = java.util.Set.of();
    public java.util.Set<String> approvedFor() { return approved; }

    @Scheduled(scheduler="protection",initialDelay = 60_000, fixedDelay = 5_000)
    public void tick() {
        try {
            evidence = ExitPolicy.evidence(shadow.closedAll());
            if (!enabled) { board.beat("Executioner", "Trailing stop is switched off (executioner.trailing=off). Exits follow the original stop, target and time exit."); health.ok(PART, 5); return; }
            var open = paper.openLiveTrades();
            prune(best, open.stream().map(t -> t.id.toString()).toList()); // forget trades that are no longer open
            var all = shadow.closedAll();
            var by = new HashMap<String, ExitPolicy.Evidence>();
            var approved = new java.util.HashSet<String>();
            for (String g : java.util.List.of("scalper", "ideas", "rules")) { by.put(g, ExitPolicy.evidence(all, g)); if (ExitPolicy.approved(all, g)) approved.add(g); }
            this.approved = java.util.Set.copyOf(approved);
            if (approved.isEmpty()) {
                board.beat("Executioner", "Trailing stop is measured on paper, not used on real trades yet: " + evidence.tracked() + " of " + ExitPolicy.MIN_TRADES
                        + " tracked trades" + (evidence.tracked() > 0 ? String.format(java.util.Locale.ROOT, ", %.2fR with it against %.2fR without", evidence.avgRTrail(), evidence.avgR()) : "") + "." + (by.values().stream().anyMatch(ExitPolicy.Evidence::proven) ? " The first gate is passed; it must now hold on later trades too." : ""));
                health.ok(PART, 5); return;
            }
            int moved = 0, bad = 0;
            for (var t : open) try {
                if (!approved.contains(groupOf(t.setup))) continue; // proven for this kind of strategy, not only on average
                var u = ticks.fresh(t.underlyingKey);
                if (u == null) continue;
                double px = u.ltp().doubleValue();
                boolean up = "CE".equals(t.direction);
                String id = t.id.toString();
                double b = best.merge(id, px, (o, n) -> up ? Math.max(o, n) : Math.min(o, n));
                double stop = ExitPolicy.trailedStop(up, t.underlyingEntry, t.underlyingStop, b);
                if (ledger.raiseUnderlyingStop(id, stop)) {
                    moved++;
                    try { telegram.send(String.format(java.util.Locale.ROOT, "EXECUTIONER: exit level for %s moved to %.2f (entry %.2f, best %.2f). It only moves in your favour.", t.underlyingSymbol, stop, t.underlyingEntry, b)); } catch (RuntimeException e) { health.fail(PART, t.underlyingSymbol, "sending the message", e); }
                }
            } catch (RuntimeException e) { bad++; health.fail(PART, t.underlyingSymbol, "moving the exit level of one position", e); } // the others go on; the stop at the broker is not touched
            board.beat("Executioner", String.format(java.util.Locale.ROOT, "Trailing stop is ON for %s. Watching %d open position(s)%s.",
                    String.join(", ", approved.stream().sorted().map(e -> switch (e) { case "scalper" -> "the AI scalper"; case "ideas" -> "AI ideas"; default -> "fixed rules"; }).toList()), open.size(), moved > 0 ? ", moved " + moved + " exit level(s)" : ""));
            if (bad == 0) health.ok(PART, 5);
        } catch (RuntimeException e) { health.fail(PART, "-", "the whole pass", e); }
    }
}
