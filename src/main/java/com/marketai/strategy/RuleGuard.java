package com.marketai.strategy;

import com.marketai.phase4.Journal;
import com.marketai.phase4.Telegram;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * Switches off an approved rule that stops working. An approval comes from history; this watches what the rule does now.
 * After approval, every signal the rule gives is followed without money (whether or not you approved it). A rule is switched off when
 * <ul>
 * <li>it loses {@code streak} signals in a row (default 4), or</li>
 * <li>its last {@code window} signals (default 8, at least {@code minTrades} = 5 of them) add up to {@code minSum} R or worse (default -2.5R).</li>
 * </ul>
 * A switched-off rule gives no suggestions. It comes back only when the strategy finder runs again AFTER the switch-off and approves
 * the index again on fresh data. There is no manual override on purpose: the point is to stop you from trading a failing rule.
 * R here is the net option result after charges in units of the option risk, so a rule that is right about the index but still loses money is
 * switched off too. A trade without a verified option price counts only when the index lost: an index win
 * alone cannot rescue a failing rule.
 */
@Service
public class RuleGuard {
    public record State(Instant windowStart, Instant revokedAt, String reason) {}
    private record Saved(Map<String, State> states) {}

    /** What the guard needs to know. The app feeds it from the strategy finder and the forward test; tests feed it directly. */
    interface Feed {
        Collection<String> approvedKeys();
        /** Label of the rule approved now for this underlying, or null. */
        String label(String key);
        String symbol(String key);
        /** When the finder last ran for this underlying, or null. */
        Instant ranAt(String key);
        /** R of each closed signal of the approved rule after {@code since}, oldest first. */
        List<Double> results(String key, Instant since);
    }

    private static final String KEY = "rule-guard-v1";
    private final Feed feed;
    private final Journal journal;
    private final Telegram alerts;
    private final int streak, window, minTrades;
    private final double minSum;
    private final Map<String, State> states = new LinkedHashMap<>();

    @Autowired
    public RuleGuard(ShadowTracker shadow, StrategyFinder finder, Journal journal, Telegram alerts,
                     @Value("${guard.losing-streak:4}") int streak, @Value("${guard.window-trades:8}") int window,
                     @Value("${guard.window-min-trades:5}") int minTrades, @Value("${guard.window-min-r:-2.5}") double minSum) {
        this(new Feed() {
            public Collection<String> approvedKeys() { return finder.approvedKeys(); }
            public String label(String key) { var v = finder.approved(key); return v == null ? null : v.label(); }
            public String symbol(String key) { var o = finder.outcome(key); return o == null ? key : o.symbol(); }
            public Instant ranAt(String key) { var o = finder.outcome(key); return o == null ? null : o.ranAt(); }
            public List<Double> results(String key, Instant since) { return shadow.closedRuleTrades(key, since).stream().map(ShadowTracker::guardR).filter(Objects::nonNull).toList(); }
        }, journal, alerts, streak, window, minTrades, minSum);
    }

    RuleGuard(Feed feed, Journal journal, Telegram alerts, int streak, int window, int minTrades, double minSum) {
        this.feed = feed; this.journal = journal; this.alerts = alerts;
        this.streak = Math.max(2, streak); this.window = Math.max(3, window); this.minTrades = Math.max(3, minTrades); this.minSum = minSum;
        try { if (journal != null) journal.load(KEY, Saved.class).ifPresent(s -> { if (s.states() != null) states.putAll(s.states()); }); } catch (RuntimeException ignored) { }
    }

    /** Pure rule: why these results (R per signal, oldest first) should switch the rule off, or null. */
    public static String verdict(List<Double> rs, int streak, int window, int minTrades, double minSum) {
        int n = rs.size();
        if (n >= streak) {
            boolean allLost = true;
            for (int i = n - streak; i < n; i++) if (!(rs.get(i) < 0)) { allLost = false; break; }
            if (allLost) return "Lost its last " + streak + " signals in a row";
        }
        int from = Math.max(0, n - window);
        double sum = 0;
        for (int i = from; i < n; i++) sum += rs.get(i);
        int used = n - from;
        if (used >= minTrades && sum <= minSum) return String.format(Locale.ROOT, "Its last %d signals add up to %.1fR", used, sum);
        return null;
    }

    private void save() { try { if (journal != null) journal.save(KEY, new Saved(new LinkedHashMap<>(states))); } catch (RuntimeException ignored) { } }

    private void say(String text) { try { if (alerts != null) alerts.send(text); } catch (RuntimeException ignored) { } }

    /** True when this underlying's approved rule is switched off right now. Checked fresh, so a loss counts at once. */
    public synchronized boolean blocked(String key) {
        evaluate(key);
        var s = states.get(key);
        return s != null && s.revokedAt() != null;
    }

    public synchronized String reason(String key) { var s = states.get(key); return s == null ? null : s.reason(); }

    private void evaluate(String key) {
        Instant now = Instant.now();
        var s = states.get(key);
        String label = feed.label(key), sym = feed.symbol(key);
        if (s == null) {
            if (label == null) return;
            states.put(key, new State(now, null, null)); save();
            return;
        }
        if (s.revokedAt() == null) {
            if (label == null) return; // nothing approved: nothing to guard
            String why = verdict(feed.results(key, s.windowStart()), streak, window, minTrades, minSum);
            if (why != null) {
                states.put(key, new State(s.windowStart(), now, why)); save();
                say("RULE SWITCHED OFF on " + sym + ": " + why + ". No more suggestions on " + sym + " until the strategy finder approves it again on fresh data.");
            }
        } else if (label != null && feed.ranAt(key) != null && feed.ranAt(key).isAfter(s.revokedAt())) {
            states.put(key, new State(now, null, null)); save();
            say("RULE BACK ON for " + sym + ": the strategy finder approved " + label + " again on fresh data.");
        }
    }

    @Scheduled(fixedDelay = 20_000, initialDelay = 20_000)
    public synchronized void sweep() {
        var keys = new LinkedHashSet<String>(feed.approvedKeys());
        keys.addAll(states.keySet());
        for (String k : keys) evaluate(k);
    }

    /** One row per guarded underlying for the dashboard. */
    public synchronized List<Map<String, Object>> status() {
        var rows = new ArrayList<Map<String, Object>>();
        var keys = new LinkedHashSet<String>(feed.approvedKeys());
        keys.addAll(states.keySet());
        for (String k : keys) {
            evaluate(k);
            var s = states.get(k);
            var m = new LinkedHashMap<String, Object>();
            m.put("key", k); m.put("symbol", feed.symbol(k));
            String label = feed.label(k);
            m.put("rule", label == null ? "Not approved now" : label);
            boolean off = s != null && s.revokedAt() != null;
            m.put("state", off ? "OFF" : label == null ? "NONE" : "ON");
            List<Double> rs = s == null ? List.of() : feed.results(k, s.windowStart());
            int from = Math.max(0, rs.size() - window);
            double sum = 0; for (int i = from; i < rs.size(); i++) sum += rs.get(i);
            int run = 0; for (int i = rs.size() - 1; i >= 0 && rs.get(i) < 0; i--) run++;
            m.put("signals", rs.size()); m.put("recentR", sum); m.put("losingRun", run);
            m.put("reason", off ? s.reason() : "");
            m.put("since", s == null ? null : (off ? s.revokedAt() : s.windowStart()).toString());
            rows.add(m);
        }
        return rows;
    }

    public Map<String, Object> limits() {
        return Map.of("losingStreak", streak, "window", window, "windowMinTrades", minTrades, "windowMinR", minSum);
    }
}
