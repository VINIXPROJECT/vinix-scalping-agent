package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.market.MarketTickService;
import com.marketai.phase4.Journal;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * Forward test without money: every recommendation is followed on live prices whether you approved,
 * rejected or let it expire. Outcome is decided on the UNDERLYING levels (stop, target, time stop,
 * square-off), scored in R. The option's bid at exit is recorded too. Only runs while the app runs;
 * a trade whose time stop passed while the app was off is marked "Not observed" and left out of the stats.
 * Rupee result: for a single option, (bid at exit - ask at entry) x quantity minus charges; for a spread,
 * the change in the spread's closing value (buy leg bid - sell leg ask) x quantity minus charges on both legs.
 */
@Service
public class ShadowTracker {
    public static class Shadow {
        public UUID id;
        public String symbol, optionKey, underlyingKey, underlyingSymbol, direction, status = "OPEN", outcome = "";
        public double entry, premiumStop, premiumTarget, underlyingEntry, underlyingStop, underlyingTarget;
        public double exitUnderlying, exitPremium, r;
        /** The Executioner's trailing-stop policy, measured next to the real exit: best price so far, whether it would have stopped out, and the R it would have given. */
        public double bestUnderlying;
        /** The furthest the index went against the trade. */
        public double worstUnderlying;
        /** After a stop the index is watched for 30 more minutes: was it watched at all, and did it reach the target after all (a stop that was too tight)? */
        public boolean afterStopSeen, rightAfterStop;
        /** What made the agent look (the scalper's events), and the option's implied volatility and time decay per minute at the entry; null when unknown. */
        public List<String> triggers;
        public Double ivAtEntry, thetaPerMinute;
        /** The kind of scalp (see ScalpFamily) and what the trade looked like at the entry (see WhatIf); null for other trades. */
        public String family;
        public Map<String, Double> facts;
        public boolean trailHit, trailTracked;
        public double trailExitPx, rTrail;
        public Instant created, timeStop, closed;
        /** True = no time limit: it ends at its stop or its target, and timeStop is only the end of the trading day. followUntil: when the option has been sold already, the index is watched this long for the record. */
        public boolean levelsOnly; public Instant followUntil;
        /** Bought and not sold yet. A trade whose option has left at its own stop or target is over, although the index is still watched. */
        public boolean holding() { return "OPEN".equals(status) && asTradedOutcome == null; }
        public int quantity;
        /** Lots at the entry; 0 in older records. */
        public int lots;
        public double pnlInr;
        public boolean pnlKnown;
        // spreads: buyKey/sellKey legs; entry = net debit (+) or net credit (-) per unit as value to close at entry
        public String strategy = "Breakout option", buyKey, sellKey;
        public double buyEntry, sellEntry;
        /** Filled in by stats() for a trade that is still open: where the option and the underlying are now, and the result if it were closed now (after charges). Display only. */
        public double liveBid, liveUnderlying, liveR, livePnlInr;
        /** 1 normally. For a one-lot paper follow whose stop risks more than the per-trade budget: budget / one-lot risk, so the rupee result is what a trade sized to the budget would have made. R is unchanged. */
        public double riskScale = 1.0;
        /** What a whole lot would have made or lost after charges, before any risk scaling (equals pnlInr when riskScale is 1). */
        public double pnlInrOneLot;
        /** True when the exit price came from a quote older than a minute (or none at all), so the rupee result is unverified. */
        public boolean exitStale;
        /** What the AI scalper saw when it took the trade (null for other trades): market regime, 5-minute trend and distance from VWAP in normal 1-minute ranges. */
        public String regime, trend5m;
        public Double vwapAtr;
        /** "RECLAIM" for a call bought on a reclaim after a failed breakdown; null otherwise. */
        public String setup;
        /** The option result as the live broker rules would have made it: the option's own stop or target counts too, whichever comes first. r and pnlInr above stay on the index levels. */
        public String asTradedOutcome;
        public double asTradedExit, asTradedPnlInr;
        // Optional observational evidence from the first actual premium exit, not the later underlying follow-up.
        public Instant actualExitAt;
        public Double actualExitIv, actualUnderlyingExit, actualBestUnderlying, actualWorstUnderlying, bestPremiumBid, worstPremiumBid;
        public Boolean portfolioAdmitted; public String portfolioReason, portfolioConfig; public Double portfolioPlannedLoss;
        public boolean asTradedKnown;
        /** What the trailing stop would have made in rupees (option bid at the moment it was hit). */
        public double trailExitPremium, trailPnlInr;
        public boolean trailPnlKnown;
        /** True when the option had no price history of its own at the entry, so a nearby strike stood in: such a trade could not have been a real order and does not count as proof. */
        public boolean borrowedPremium;
        /** How sure the AI said it was (null for fixed rules), the version of the logic that took the trade, the rule's id, and whether the option expired that day. */
        public Double confidence;
        public String version, ruleId;
        public Boolean expiryDay;
        /** What Scout or Strategist said against this trade when it was taken anyway ("Scout: results today"); null when they said nothing. */
        public String crewNote;
        /** For a trade that began with an EMA cross: the pair and direction ("50/200|DOWN"), and the name of that one cross. */
        public String crossTag, crossId;
        /** Joins the Hunter's pick with the setup that would have been first without it (see AgentScore). */
        public String pairId;
        /** The first time the exit watch said "leave now": when, why, the option's bid then, and the rupee result of leaving there. The trade itself goes on, so both results are known. */
        public Instant exitAdvisedAt;
        public String exitAdvisedWhy;
        public Double exitAdvisedPremium, exitAdvisedInr;
        /** Local scalper: evidence counted by the rules (0-100, not a chance of winning), and separately what a trained model said, when there was one. */
        public Double ruleScore, mlProbability, mlExpectedR;
        public String mlVersion;
        /** What the risk checks said when it was taken (see RISK_*), their reason, the money that was free at that moment, and whether a real order was meant ("LIVE") or not ("PAPER", "SHADOW"). Null for older trades: not recorded. */
        public String riskStatus, riskReason, intent;
        public Double capitalAtEntry;
        /** One lot was above the risk limit: an experiment that could not have been a trade. Kept apart from every normal result. */
        public boolean overBudget;
        /** One lot was above the real limits but inside the limits for paper trades: a normal paper result, never evidence for real money. */
        public boolean paperLimit;
        /** Was it an expiry day of this index when the trade began (even if the bought option ends later)? Null = not recorded. For comparing results only. */
        public Boolean indexExpiry;
        /** Bought after the hours in which a real order is allowed: a paper result only, never evidence for real money. */
        public boolean paperHours;
        /** Why it was taken, in words; null for older trades. */
        public String why;
        /** The settings the order-flow rules ran with (see flow/FlowConfigs); null for other and older trades. */
        public String configId;
        /** When the index was last priced while the trade was open, and the longest time without a price. A stop or target reached in such a gap is seen too late, so the result is not what it would have been. */
        public Instant lastSeen;
        public double unseenSeconds;
        /** For the exit rules on trial (ExitTrials): the option's delta and bid-ask gap at the entry, whether they are followed, and the result of each one that closed earlier. */
        public double deltaAtEntry, spreadAtEntry = -1;
        public boolean exitTrials;
        public Map<String, Double> exits;
        /** What the lessons said when it was taken: 0 nothing, 1 warning, 2 lower rank, 3 blocked. Null = not asked. */
        public Integer lesson;
        /** Set when the other side of a Claude/local comparison chose not to trade ("SKIP"). */
        public String pairOther;
    }

    /** Copies followed only to score Scout, Strategist and Hunter (see AgentScore). The same setup is usually a trade of its own too, so they are left out of every other count. */
    public static boolean isCrewCopy(String strategy) {
        return strategy != null && (strategy.startsWith(com.marketai.ai.AiTrader.CREW_SKIP_PREFIX) || strategy.startsWith(com.marketai.ai.AiTrader.CREW_PICK_PREFIX) || strategy.startsWith(com.marketai.ai.AiTrader.CREW_PASSED_PREFIX) || strategy.equals(com.marketai.ai.AiTrader.COMPARE) || strategy.equals(com.marketai.ai.AiTrader.FLOW_SCALP) || strategy.startsWith(com.marketai.ai.AiTrader.LAB_PREFIX));
    }

    /** Was the exit price a real, recent quote? VERIFIED counts as evidence, ESTIMATED (old quote) and UNOBSERVED never do. */
    public static String fillQuality(Shadow s) { return !s.pnlKnown ? "UNOBSERVED" : s.exitStale ? "ESTIMATED" : "VERIFIED"; }

    public static boolean verified(Shadow s) { return s.pnlKnown && !s.exitStale; }

    /** Followed with the exit rules on trial: what each rule that closed earlier made (null = no price of the option at that moment). */
    public synchronized void exitTrialsLast() { if (!items.isEmpty()) { var s = items.get(items.size() - 1); s.exitTrials = s.sellKey == null && s.entry > s.premiumStop && s.premiumStop > 0 && s.deltaAtEntry > 0 && s.spreadAtEntry >= 0; save(); } }
    public synchronized void factsLast(Map<String, Double> more) { if (!items.isEmpty()) { var s = items.get(items.size() - 1); if (s.facts == null) s.facts = new LinkedHashMap<>(); s.facts.putAll(more); save(); } }
    public synchronized void lessonLast(int level) { if (!items.isEmpty()) { items.get(items.size() - 1).lesson = level; save(); } }
    /** One tick of the exit rules on trial. True when one of them closed. */
    boolean trials(Shadow s, double px, boolean ce) {
        if (!s.exitTrials || s.asTradedOutcome != null) return false; double move = ExitTrials.breakevenMove(s.entry, s.quantity, s.spreadAtEntry, s.deltaAtEntry, s.optionKey); boolean any = false;
        for (var p : ExitTrials.ALL) {
            if (s.exits != null && s.exits.containsKey(p.id())) continue; double at = ExitTrials.stop(p, ce, s.underlyingEntry, s.underlyingStop, s.bestUnderlying, move); if (at == s.underlyingStop || !(ce ? px <= at : px >= at)) continue;
            var o = ticks.fresh(s.optionKey); if (s.exits == null) s.exits = new LinkedHashMap<>(); s.exits.put(p.id(), o == null || o.bid().signum() <= 0 ? null : net(s, o.bid().doubleValue()) / ((s.entry - s.premiumStop) * s.quantity)); any = true;
        }
        return any;
    }
    static final int MAX_UNSEEN = 60;
    /** Good enough to learn from: closed on a real, recent price of the option itself, watched without a longer gap, and not an experiment above the budget. Anything estimated, old or never observed is out. */
    public static boolean trainable(Shadow s) {
        return "CLOSED".equals(s.status) && !"Not observed".equals(s.outcome) && verified(s) && s.asTradedKnown && s.asTradedExit > 0 && Double.isFinite(s.asTradedPnlInr) && !s.borrowedPremium && !overBudget(s) && s.unseenSeconds <= MAX_UNSEEN && s.id != null && s.created != null && s.closed != null && !s.closed.isBefore(s.created);
    }
    /** Results of trades that no longer fit into the list, by strategy, version and settings. */
    public static class Sum { public String strategy, version, configId; public int trades, won; public double netInr, netR; public Instant from, to;
        public void add(Shadow s) { Double i = netInr(s); if (i == null) return; trades++; if (i > 0) won++; netInr += i; netR += ShadowTracker.netR(s); if (from == null || s.created != null && s.created.isBefore(from)) from = s.created; if (to == null || s.created != null && s.created.isAfter(to)) to = s.created; } }
    public record Archive(List<Sum> sums) {}
    private final List<Sum> archive = new ArrayList<>();
    static final int KEEP = 3000;
    private int first(boolean copies) { for (int i = 0; i < items.size(); i++) if ("CLOSED".equals(items.get(i).status) && (!copies || isCrewCopy(items.get(i).strategy))) return i; return -1; }
    /** The list has an end. Research copies leave first and are kept as totals, so many experiments can never push out the trades that count as proof. */
    private void trim() {
        boolean filed = false;
        while (items.size() > KEEP) {
            int i = first(true); if (i < 0) i = first(false); if (i < 0) i = 0; // a trade that is still open is only given up when there is nothing else
            var s = items.remove(i); if (!isCrewCopy(s.strategy) || !verified(s) || overBudget(s)) continue; filed = true;
            var sum = archive.stream().filter(a -> Objects.equals(a.strategy, s.strategy) && Objects.equals(a.version, s.version) && Objects.equals(a.configId, s.configId)).findFirst().orElse(null);
            if (sum == null) { sum = new Sum(); sum.strategy = s.strategy; sum.version = s.version; sum.configId = s.configId; archive.add(sum); } sum.add(s);
        }
        if (filed) try { journal.save("shadow-archive-v1", new Archive(List.copyOf(archive))); } catch (RuntimeException ignored) { }
    }
    public synchronized List<Sum> archived() { return List.copyOf(archive); }
    public synchronized void configLast(String id) { if (!items.isEmpty()) { items.get(items.size() - 1).configId = id; save(); } }

    /** Net rupees after charges the way live trading would have closed it, or null when the exit price is not verified. */
    public static Double netInr(Shadow s) {
        if (s.asTradedKnown) return s.asTradedPnlInr;
        return verified(s) ? s.pnlInr : null;
    }

    /** Net option result in units of the option risk; falls back to the index R when there is no verified option price. */
    public static double netR(Shadow s) {
        Double net = netInr(s);
        double risk = s.sellKey == null ? (s.entry - s.premiumStop) * s.quantity * s.riskScale : 0;
        return net == null || !(risk > 0) || !(s.premiumStop > 0) ? s.r : net / risk;
    }

    /**
     * What the losing-rule guard counts for this trade: the net option result, or null to leave the trade out. Without a verified option price
     * an index loss still counts against the rule, but an index win proves nothing and must not break a losing streak.
     */
    public static Double guardR(Shadow s) {
        Double net = netInr(s);
        if (net == null) return s.r < 0 ? s.r : null;
        double v = netR(s);
        return v * net > 0 ? v : net < 0 ? Math.min(v, -0.01) : Math.max(v, 0); // no option risk known: at least keep the sign of the money
    }

    public static final String RISK_APPROVED = "APPROVED", RISK_REJECTED = "REJECTED", RISK_PENDING = "PENDING", RISK_NOT_EVALUATED = "NOT_EVALUATED", RISK_SHADOW_ONLY = "SHADOW_ONLY";
    /** Older records have only the scale. */
    public static boolean overBudget(Shadow s) { return s.overBudget || s.riskScale > 0 && s.riskScale < 1; }

    public record Snapshot(List<Shadow> items) {}

    private final MarketTickService ticks;
    private final Journal journal;
    private final List<Shadow> items = new ArrayList<>();

    @org.springframework.beans.factory.annotation.Autowired(required = false) private com.marketai.controller.NseOptionsController contracts;
    @org.springframework.beans.factory.annotation.Autowired(required = false) com.marketai.phase4.RunHealth health = new com.marketai.phase4.RunHealth();
    private Boolean indexExpiry(Shadow s) { try { return contracts == null ? null : contracts.expiresOn(s.underlyingKey, com.marketai.audit.Candles.day(s.created)); } catch (RuntimeException e) { return null; } }

    public ShadowTracker(MarketTickService ticks, Journal journal) {
        this.ticks = ticks;
        this.journal = journal;
        try { journal.load("shadow-trades-v1", Snapshot.class).ifPresent(s -> items.addAll(s.items())); } catch (RuntimeException ignored) { }
        try { journal.load("shadow-archive-v1", Archive.class).ifPresent(a -> archive.addAll(a.sums())); } catch (RuntimeException ignored) { }
    }

    private void save() { try { journal.save("shadow-trades-v1", new Snapshot(List.copyOf(items))); } catch (RuntimeException ignored) { } }

    public synchronized void track(UUID id, String symbol, String optionKey, String underlyingKey, String underlyingSymbol,
                                   TradePlanner.Plan p) {
        var s = new Shadow();
        s.id = id; s.symbol = symbol; s.optionKey = optionKey; s.underlyingKey = underlyingKey; s.underlyingSymbol = underlyingSymbol;
        s.direction = p.dir().name(); s.entry = p.entry(); s.premiumStop = p.premiumStop(); s.premiumTarget = p.premiumTarget();
        s.underlyingEntry = p.underlyingEntry(); s.underlyingStop = p.underlyingStop(); s.underlyingTarget = p.underlyingTarget();
        s.created = Instant.now(); s.timeStop = p.timeStop(); s.quantity = p.quantity(); s.indexExpiry = indexExpiry(s); s.lots = p.lots(); s.deltaAtEntry = Math.abs(p.delta());
        var q = ticks == null ? null : ticks.fresh(optionKey); if (q != null && q.bid() != null && q.ask() != null && q.bid().signum() > 0) s.spreadAtEntry = Math.max(0, q.ask().doubleValue() - q.bid().doubleValue());
        items.add(s);
        trim();
        save();
    }

    /** Same as track(), labelled with the strategy that produced it (e.g. "Scalp call", "Scalp shares"). */
    public synchronized void track(UUID id, String symbol, String optionKey, String underlyingKey, String underlyingSymbol,
                                   TradePlanner.Plan p, String strategy) {
        track(id, symbol, optionKey, underlyingKey, underlyingSymbol, p);
        items.get(items.size() - 1).strategy = strategy;
        save();
    }

    /** Follow a spread idea (advice) on both legs. */
    public synchronized void trackSpread(UUID id, String underlyingKey, String underlyingSymbol, SpreadPlanner.Plan p) {
        var s = new Shadow();
        s.id = id; s.strategy = p.name(); s.symbol = p.name() + " " + (long) p.buy().strike() + "/" + (long) p.sell().strike() + " " + p.buy().type();
        s.optionKey = p.buy().key(); s.buyKey = p.buy().key(); s.sellKey = p.sell().key();
        s.buyEntry = p.buy().price(); s.sellEntry = p.sell().price(); s.entry = p.buy().price() - p.sell().price();
        s.underlyingKey = underlyingKey; s.underlyingSymbol = underlyingSymbol; s.direction = p.dir().name();
        s.underlyingEntry = p.underlyingEntry(); s.underlyingStop = p.underlyingStop(); s.underlyingTarget = p.underlyingTarget();
        s.created = Instant.now(); s.timeStop = p.timeStop(); s.quantity = p.quantity(); s.indexExpiry = indexExpiry(s);
        items.add(s);
        trim();
        save();
    }

    private Instant lastEvidenceCheckpoint=Instant.EPOCH;
    @Scheduled(scheduler="protection",fixedDelay = 5000)
    public synchronized void update() {
        boolean changed = false, sampled = false;
        Instant now = Instant.now();
        int bad = 0;
        for (Shadow s : items) try { // an error with one trade never keeps the others from their stop, target or time
            if (!s.status.equals("OPEN")) { changed |= afterStop(s, now); continue; }
            var u = ticks.fresh(s.underlyingKey);
            if (u != null) { var seen = s.lastSeen == null ? s.created : s.lastSeen; if (seen != null) s.unseenSeconds = Math.max(s.unseenSeconds, java.time.Duration.between(seen, now).getSeconds()); s.lastSeen = now; }
            if (u == null) {
                if (now.isAfter(s.timeStop.plusSeconds(300))) { close(s, "Not observed", Double.NaN, now); changed = true; }
                continue;
            }
            double px = u.ltp().doubleValue();
            boolean ce = "CE".equals(s.direction);
            String out = null;
            if (s.sellKey == null && s.asTradedOutcome == null && s.premiumStop > 0 && s.premiumTarget > 0) { // the option's own levels, as the broker would act on them
                var o = ticks.fresh(s.optionKey);
                double bid = o == null ? 0 : o.bid().doubleValue();
                if (bid > 0 && !isStale(o, now)) {
                    sampled=true;
                    s.bestPremiumBid = s.bestPremiumBid == null ? bid : Math.max(s.bestPremiumBid, bid);
                    s.worstPremiumBid = s.worstPremiumBid == null ? bid : Math.min(s.worstPremiumBid, bid);
                    s.actualBestUnderlying = s.actualBestUnderlying == null ? px : ce ? Math.max(s.actualBestUnderlying, px) : Math.min(s.actualBestUnderlying, px);
                    s.actualWorstUnderlying = s.actualWorstUnderlying == null ? px : ce ? Math.min(s.actualWorstUnderlying, px) : Math.max(s.actualWorstUnderlying, px);
                }
                String hit = premiumHit(bid, s.premiumStop, s.premiumTarget);
                if (hit != null) { asTraded(s, hit, bid); actualExitEvidence(s, o, px, now); changed = true; }
            }
            if (s.sellKey == null && s.underlyingStop != s.underlyingEntry) {
                s.bestUnderlying = s.bestUnderlying == 0 ? px : (ce ? Math.max(s.bestUnderlying, px) : Math.min(s.bestUnderlying, px));
                s.worstUnderlying = s.worstUnderlying == 0 ? px : (ce ? Math.min(s.worstUnderlying, px) : Math.max(s.worstUnderlying, px));
                changed |= trials(s, px, ce);
                if (!s.trailHit) {
                    double ts = ExitPolicy.trailedStop(ce, s.underlyingEntry, s.underlyingStop, s.bestUnderlying);
                    if (ts != s.underlyingStop && (ce ? px <= ts : px >= ts)) {
                        s.trailHit = true; s.trailExitPx = px;
                        var o = ticks.fresh(s.optionKey);
                        if (o != null && o.bid().signum() > 0) { s.trailExitPremium = o.bid().doubleValue(); s.trailPnlInr = net(s, s.trailExitPremium) * s.riskScale; s.trailPnlKnown = true; }
                    }
                }
            }
            if (ce ? px <= s.underlyingStop : px >= s.underlyingStop) out = "Stop";
            else if (ce ? px >= s.underlyingTarget : px <= s.underlyingTarget) out = "Target";
            else out = over(s, now, Candles.isSession(now));
            if (out != null) { close(s, out, px, now); changed = true; }
        } catch (RuntimeException e) { bad++; health.fail("Paper exits", s.symbol == null ? s.underlyingSymbol : s.symbol, "following an open trade", e); }
        if (bad == 0) health.ok("Paper exits", 5);
        if (changed || sampled && java.time.Duration.between(lastEvidenceCheckpoint,now).toSeconds()>=30) { save(); lastEvidenceCheckpoint=now; }
    }

    /** What ends a trade when neither level was reached: "Time stop", "Day end", or null. Without a time limit only the end of the day does, or, once the option is sold, the end of the watch for the record. Pure. */
    static String over(Shadow s, Instant now, boolean session) {
        if (!s.levelsOnly) return !now.isBefore(s.timeStop) || !session ? "Time stop" : null;
        if (!now.isBefore(s.timeStop) || !session) return "Day end"; return s.asTradedOutcome != null && s.followUntil != null && !now.isBefore(s.followUntil) ? "Sold" : null;
    }

    /** Keeps watching the index for 30 minutes after a stop. Returns true when something new was learned. */
    private boolean afterStop(Shadow s, Instant now) {
        if (!"Stop".equals(s.outcome) || s.sellKey != null || s.rightAfterStop || s.closed == null || s.closed.plusSeconds(1800).isBefore(now) || !Candles.isSession(now)) return false;
        var u = ticks.fresh(s.underlyingKey);
        if (u == null) return false;
        double px = u.ltp().doubleValue(); boolean first = !s.afterStopSeen;
        s.afterStopSeen = true;
        if ("CE".equals(s.direction) ? px >= s.underlyingTarget : px <= s.underlyingTarget) s.rightAfterStop = true;
        return first || s.rightAfterStop;
    }

    /** How much of the distance to the stop the trade used at its worst moment: 0 = never against it, 1 = the whole stop. */
    static double worstShare(Shadow s) {
        double risk = Math.abs(s.underlyingEntry - s.underlyingStop);
        if (!(risk > 0) || s.worstUnderlying == 0) return 0;
        return Math.max(0, ("CE".equals(s.direction) ? s.underlyingEntry - s.worstUnderlying : s.worstUnderlying - s.underlyingEntry) / risk);
    }

    /** The kind of the last tracked scalp and its entry facts. */
    public synchronized void entrySetup(String family, Map<String, Double> facts) {
        if (items.isEmpty()) return;
        var s = items.get(items.size() - 1); s.family = family; s.facts = facts == null ? null : new LinkedHashMap<>(facts);
        save();
    }

    /** What started the last tracked trade, and the option's volatility and time decay then (see Shadow.triggers). */
    public synchronized void entryFacts(List<String> triggers, Double iv, Double thetaPerMinute) {
        if (items.isEmpty()) return;
        var s = items.get(items.size() - 1);
        s.triggers = triggers == null ? null : List.copyOf(triggers); s.ivAtEntry = iv; s.thetaPerMinute = thetaPerMinute;
        save();
    }

    /** "Premium stop", "Premium target" or null. No bid means nothing was reached. Pure. */
    static String premiumHit(double bid, double stop, double target) {
        if (!(bid > 0)) return null;
        return bid <= stop ? "Premium stop" : bid >= target ? "Premium target" : null;
    }

    private static double net(Shadow s, double exit) {
        return (exit - s.entry) * s.quantity - com.marketai.audit.CostModel.forKey(s.optionKey).roundTrip(s.entry, exit, s.quantity);
    }

    private static void asTraded(Shadow s, String outcome, double exit) {
        if (!(exit > 0) || s.quantity <= 0) return;
        s.asTradedOutcome = outcome; s.asTradedExit = exit; s.asTradedPnlInr = net(s, exit) * s.riskScale; s.asTradedKnown = true;
    }

    private void actualExitEvidence(Shadow s, com.marketai.domain.MarketTick o, double px, Instant now) {
        if (!s.asTradedKnown || isStale(o, now) || o.exchangeTime()==null || java.time.Duration.between(o.exchangeTime(),now).abs().toMillis()>10000 || java.time.Duration.between(o.receivedTime(),now).abs().toMillis()>5000) return;
        s.actualExitAt=now; s.actualUnderlyingExit=Double.isFinite(px)&&px>0?px:null;
        s.actualExitIv=o.iv()!=null&&o.iv().signum()>0?o.iv().doubleValue():null;
        reviewEvent(s,now);
    }

    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.crew.AgentIntelligence agentIntelligence;
    private void reviewEvent(Shadow s,Instant now) {
        if(agentIntelligence==null||s.id==null||s.sellKey!=null)return;
        try{String id="index-trade:"+s.id;Instant at=s.actualExitAt==null?now:s.actualExitAt;long from=System.nanoTime();var r=com.marketai.crew.PostTradeAnalysis.index(s,items);
            agentIntelligence.record(id,at,s.underlyingSymbol,"Exit management",s.strategy,s.actualExitAt==null?"UNAVAILABLE":"INFO",Objects.toString(r.outcome(),"unknown")+" | "+r.quality(),null);
            agentIntelligence.record(id,at,s.underlyingSymbol,"Post-trade analysis",s.strategy,"INFO",r.findings().stream().map(x->x.category()+": "+x.confidence()).collect(java.util.stream.Collectors.joining(", ")),(System.nanoTime()-from)/1e6);
        }catch(RuntimeException e){health.fail("Agent intelligence",s.symbol,"post-trade review",e);}
    }
    /** Record a separate paper-policy decision against the same already tracked research fill. Never place an order. */
    public synchronized com.marketai.crew.PortfolioStudy.Decision portfolio(UUID id, com.marketai.broker.RiskLimits limits, Instant now, String finalProblem) {
        var s=items.stream().filter(x->id.equals(x.id)).findFirst().orElse(null);if(s==null)return null;
        if(s.portfolioAdmitted!=null)return null;
        var d=com.marketai.crew.PortfolioStudy.decide(s,items,limits,now);if(finalProblem!=null&&d.admitted())d=new com.marketai.crew.PortfolioStudy.Decision(false,finalProblem,d.plannedLoss(),d.realized(),d.reserved(),d.trades());s.portfolioAdmitted=d.admitted();s.portfolioReason=d.reason();s.portfolioPlannedLoss=d.plannedLoss();s.portfolioConfig=limits.toString()+"; one correlated position; cooldown 15m; range stop proxy 30m; strict same-fill v1";
        try{journal.save("shadow-trades-v1",new Snapshot(List.copyOf(items)));}catch(RuntimeException e){s.portfolioAdmitted=false;s.portfolioReason="Portfolio decision could not be persisted";health.fail("Agent intelligence",s.symbol,"persisting portfolio",e);return new com.marketai.crew.PortfolioStudy.Decision(false,s.portfolioReason,d.plannedLoss(),d.realized(),d.reserved(),d.trades());}return d;
    }
    /** Build reports while holding the tracker lock: callers never inspect mutable positions concurrently. */
    public synchronized Map<String,Object> intelligence(Instant now) {
        var today=Candles.day(now);
        var closed=items.stream().filter(s->"CLOSED".equals(s.status)&&s.sellKey==null&&s.created!=null&&s.closed!=null).toList();
        var review=items.stream().filter(s->s.sellKey==null&&s.created!=null&&(s.actualExitAt!=null||"CLOSED".equals(s.status)&&s.closed!=null))
            .filter(s->Candles.day(s.actualExitAt!=null?s.actualExitAt:s.closed).equals(today))
            .map(s->com.marketai.crew.PostTradeAnalysis.index(s,items)).toList();
        var out=new LinkedHashMap<String,Object>();out.put("contribution",com.marketai.crew.ContributionReport.report(closed));out.put("portfolio",com.marketai.crew.PortfolioStudy.report(items,now));out.put("daily",com.marketai.crew.PostTradeAnalysis.daily(review));out.put("reviews",review.stream().sorted(Comparator.comparing(com.marketai.crew.PostTradeAnalysis.Review::closed).reversed()).limit(100).toList());return out;
    }

    private void close(Shadow s, String outcome, double px, Instant now) {
        s.status = "CLOSED"; s.outcome = outcome; s.closed = now;
        if (!Double.isNaN(px)) {
            s.exitUnderlying = px;
            double risk = Math.abs(s.underlyingEntry - s.underlyingStop);
            s.r = risk > 0 ? ("CE".equals(s.direction) ? px - s.underlyingEntry : s.underlyingEntry - px) / risk : 0;
            if (s.sellKey == null && risk > 0 && s.bestUnderlying != 0) {
                s.trailTracked = true;
                s.rTrail = s.trailHit ? ("CE".equals(s.direction) ? s.trailExitPx - s.underlyingEntry : s.underlyingEntry - s.trailExitPx) / risk : s.r;
            }
            var cost = com.marketai.audit.CostModel.forKey(s.optionKey);
            if (s.sellKey == null) {
                var o = ticks.fresh(s.optionKey);
                if (o == null) o = ticks.lastKnown(s.optionKey);
                s.exitStale = isStale(o, now);
                s.exitPremium = o == null ? 0 : o.bid().doubleValue();
                if (s.exitPremium > 0 && s.quantity > 0) {
                    s.pnlInrOneLot = (s.exitPremium - s.entry) * s.quantity - cost.roundTrip(s.entry, s.exitPremium, s.quantity);
                    s.pnlInr = s.pnlInrOneLot * s.riskScale;
                    s.pnlKnown = true;
                    if (s.asTradedOutcome == null && !s.exitStale) { asTraded(s, outcome, s.exitPremium); actualExitEvidence(s, o, px, now); }
                    if (s.trailTracked && !s.trailHit && !s.exitStale) { s.trailExitPremium = s.exitPremium; s.trailPnlInr = s.pnlInr; s.trailPnlKnown = true; }
                }
            } else {
                var b = ticks.fresh(s.buyKey); if (b == null) b = ticks.lastKnown(s.buyKey);
                var x = ticks.fresh(s.sellKey); if (x == null) x = ticks.lastKnown(s.sellKey);
                if (b != null && x != null && b.bid().signum() > 0 && x.ask().signum() > 0 && s.quantity > 0) {
                    double buyExit = b.bid().doubleValue(), sellExit = x.ask().doubleValue();
                    s.exitPremium = buyExit - sellExit;
                    s.pnlInr = (s.exitPremium - s.entry) * s.quantity
                            - cost.roundTrip(s.buyEntry, buyExit, s.quantity) - cost.roundTrip(sellExit, s.sellEntry, s.quantity);
                    s.pnlKnown = true;
                }
            }
        }
        reviewEvent(s,now);
    }

    /**
     * Closed RULE signals on one underlying (not the AI's own ideas, not spread advice), oldest first, closed after {@code since}.
     * Includes signals you did not approve: the rule is judged on every signal it gave, not only the ones you took.
     */
    public synchronized List<Shadow> closedRuleTrades(String underlyingKey, Instant since) {
        var out = new ArrayList<Shadow>();
        for (var s : items) {
            if (!"CLOSED".equals(s.status) || "Not observed".equals(s.outcome) || s.closed == null || !s.closed.isAfter(since)) continue;
            if (!underlyingKey.equals(s.underlyingKey) || s.sellKey != null || com.marketai.ai.AiTrader.isIdea(s.strategy)) continue;
            out.add(s);
        }
        out.sort(Comparator.comparing((Shadow s) -> s.closed));
        return out;
    }

    /** Open single-leg paper trades (rules and AI ideas), for the AI exit watch. The objects are live: read them, do not change them. */
    public synchronized List<Shadow> openTrades() {
        var out = new ArrayList<Shadow>();
        for (var s : items) if ("OPEN".equals(s.status) && s.sellKey == null && s.created != null) out.add(s);
        return out;
    }

    /** Every single-leg trade (open or closed, observed) on one underlying that started on the given day, oldest first. For the live chart. */
    public synchronized List<Shadow> forUnderlyingOn(String underlyingKey, java.time.LocalDate day) {
        var out = new ArrayList<Shadow>();
        for (var s : items) {
            if (s.created == null || s.sellKey != null || underlyingKey == null || !underlyingKey.equals(s.underlyingKey)) continue;
            if ("Not observed".equals(s.outcome) || !com.marketai.audit.Candles.day(s.created).equals(day)) continue;
            out.add(s);
        }
        out.sort(Comparator.comparing((Shadow s) -> s.created));
        return out;
    }

    /** Every closed, observed trade of any kind (rules, AI, paper tiers, expiry), oldest first. */
    public synchronized List<Shadow> closedAll() {
        var out = new ArrayList<Shadow>();
        for (var s : items) {
            if (!"CLOSED".equals(s.status) || "Not observed".equals(s.outcome) || s.closed == null || s.created == null || s.sellKey != null) continue;
            out.add(s);
        }
        out.sort(Comparator.comparing((Shadow s) -> s.closed));
        return out;
    }

    /** Every trade that started on this day, open or closed (the evening report must not miss any). */
    public synchronized List<Shadow> startedOn(java.time.LocalDate day) {
        var out = new ArrayList<Shadow>();
        for (var s : items) if (s.created != null && Candles.day(s.created).equals(day)) out.add(s);
        out.sort(Comparator.comparing((Shadow s) -> s.created));
        return out;
    }

    /** Closed RULE signals on every underlying, oldest first (same filter as above, no underlying filter). */
    public synchronized List<Shadow> closedRuleTrades() {
        var out = new ArrayList<Shadow>();
        for (var s : items) {
            if (!"CLOSED".equals(s.status) || "Not observed".equals(s.outcome) || s.closed == null || s.created == null) continue;
            if (s.sellKey != null || com.marketai.ai.AiTrader.isIdea(s.strategy)) continue;
            out.add(s);
        }
        out.sort(Comparator.comparing((Shadow s) -> s.closed));
        return out;
    }

    /** A quote is unverified when there is none or it was received more than a minute before the exit. */
    static boolean isStale(com.marketai.domain.MarketTick t, Instant now) {
        return t == null || t.receivedTime() == null || t.receivedTime().isBefore(now.minusSeconds(60));
    }

    /** Stores what the AI saw on the last tracked trade (see Shadow.regime). */
    public synchronized void annotateLast(String regime, String trend5m, Double vwapAtr, String setup) {
        if (items.isEmpty()) return;
        var s = items.get(items.size() - 1);
        s.regime = regime; s.trend5m = trend5m; s.vwapAtr = vwapAtr; s.setup = setup;
        save();
    }

    /** Labels the last tracked trade for the evidence tables (see Shadow.confidence, version, ruleId, expiryDay). Null = leave as is. */
    public synchronized void tagLast(String version, String ruleId, Double confidence, Boolean expiryDay) {
        if (items.isEmpty()) return;
        var s = items.get(items.size() - 1);
        if (version != null) s.version = version;
        if (ruleId != null) s.ruleId = ruleId;
        if (confidence != null) s.confidence = confidence;
        if (expiryDay != null) s.expiryDay = expiryDay;
        save();
    }

    /** Notes on the last tracked trade that Scout or Strategist would have skipped it. */
    public synchronized void crewNoteLast(String note) { if (items.isEmpty() || note == null) return; items.get(items.size() - 1).crewNote = note; save(); }

    /** Every trade of the last days, open or closed, spreads too, newest first, with live prices filled in. Read only. */
    public synchronized List<Shadow> since(java.time.LocalDate day) {
        refreshLive(); var out = new ArrayList<Shadow>();
        for (var s : items) if (s.created != null && !Candles.day(s.created).isBefore(day)) out.add(s);
        Collections.reverse(out); return out;
    }
    /** Writes the risk decision on the trade just followed. It records; it decides nothing. */
    public synchronized void decisionLast(String status, String reason, Double capital, String intent, boolean overBudget) {
        if (items.isEmpty()) return; var s = items.get(items.size() - 1);
        s.riskStatus = status; s.riskReason = reason == null || reason.length() <= 300 ? reason : reason.substring(0, 300); s.capitalAtEntry = capital; s.intent = intent; s.overBudget = overBudget; save();
    }
    public synchronized void crossLast(String tag, String id) { if (!items.isEmpty()) { var s = items.get(items.size() - 1); s.crossTag = tag; s.crossId = id; save(); } }
    /** The last trade has no time limit. minutes: how long the index is still watched after the option has been sold. */
    public synchronized void levelsOnlyLast(int minutes) { if (items.isEmpty()) return; var s = items.get(items.size() - 1); s.levelsOnly = true; s.followUntil = s.created.plusSeconds(60L * minutes); save(); }
    public synchronized void paperHoursLast() { if (!items.isEmpty()) { items.get(items.size() - 1).paperHours = true; save(); } }
    public synchronized void paperLimitLast() { if (!items.isEmpty()) { items.get(items.size() - 1).paperLimit = true; save(); } }
    public synchronized void whyLast(String why) { if (items.isEmpty()) return; items.get(items.size() - 1).why = why == null || why.length() <= 600 ? why : why.substring(0, 600); }

    /** The rule score and the model's estimate (null = no model) of the last tracked trade. */
    public synchronized void scoresLast(Double ruleScore, Double probability, Double expectedR, String version) {
        if (items.isEmpty()) return;
        var s = items.get(items.size() - 1); s.ruleScore = ruleScore; s.mlProbability = probability; s.mlExpectedR = expectedR; s.mlVersion = version; save();
    }

    /** The other side of this comparison did not trade. */
    public synchronized void pairSkipped(String pairId) { for (var s : items) if (pairId.equals(s.pairId)) { s.pairOther = "SKIP"; save(); } }

    /** Joins the last tracked copy with its counterpart (see Shadow.pairId). */
    public synchronized void pairLast(String pairId) { if (items.isEmpty()) return; items.get(items.size() - 1).pairId = pairId; save(); }

    /** The exit watch said "leave now" at this bid. Only the first time counts, and only while the trade could still be left. The trade is not closed or changed. */
    public synchronized boolean exitAdvice(String id, double bid, String why, Instant now) {
        for (var s : items) {
            if (!String.valueOf(s.id).equals(id)) continue;
            if (!canStillLeave(s) || s.exitAdvisedInr != null || !(bid > 0) || s.quantity <= 0) return false;
            s.exitAdvisedAt = now; s.exitAdvisedWhy = why; s.exitAdvisedPremium = bid; s.exitAdvisedInr = net(s, bid) * s.riskScale;
            save();
            return true;
        }
        return false;
    }

    /** Open, and the option's own stop or target has not ended it yet. */
    public static boolean canStillLeave(Shadow s) { return "OPEN".equals(s.status) && s.sellKey == null && s.asTradedOutcome == null; }

    /** Marks the last tracked trade as entered on a nearby strike's price history (see Shadow.borrowedPremium). */
    public synchronized void borrowedLast() { if (items.isEmpty()) return; items.get(items.size() - 1).borrowedPremium = true; save(); }

    /** Sizes the last tracked trade to the per-trade risk budget (see Shadow.riskScale). No effect when one lot already fits. */
    public synchronized void scaleLast(double scale) {
        if (items.isEmpty() || !(scale > 0 && scale < 1)) return;
        items.get(items.size() - 1).riskScale = scale;
        save();
    }

    /** True when a trade on a DIFFERENT index is still open: the indices move together, so a second call would be the same bet counted twice. */
    public synchronized boolean otherIndexOpen(String underlyingKey) {
        return otherIndexOpen(items, underlyingKey);
    }

    static boolean otherIndexOpen(List<Shadow> all, String underlyingKey) {
        if (underlyingKey == null || !underlyingKey.contains("_INDEX|")) return false;
        for (var s : all) {
            if (!s.holding() || s.underlyingKey == null || isCrewCopy(s.strategy)) continue; // an option sold at its own stop or target no longer blocks; a copy that only scores an agent is not a position
            if (s.underlyingKey.contains("_INDEX|") && !s.underlyingKey.equals(underlyingKey)) return true;
        }
        return false;
    }

    /** Which scoreboard a strategy label belongs to: the AI scalper, the AI's own ideas, or the fixed rules. */
    static String groupOf(String strategy) {
        if (strategy == null) return "rules";
        if (isCrewCopy(strategy)) return "crew"; // scored in their own table, never counted twice
        if (strategy.startsWith(com.marketai.ai.AiTrader.SCALP)) return "scalper";
        if (strategy.equals(com.marketai.ai.AiTrader.IDEA) || strategy.equals(com.marketai.ai.AiTrader.BIG)) return "ideas";
        return "rules";
    }

    /** Finished-trade totals for each scoreboard, plus how many are still open. */
    private Map<String, Object> groups(List<Shadow> closed) {
        var out = new LinkedHashMap<String, Object>();
        for (String g : List.of("scalper", "ideas", "rules")) {
            var c = closed.stream().filter(s -> groupOf(s.strategy).equals(g)).toList();
            var priced = c.stream().filter(ShadowTracker::verified).toList();
            var traded = c.stream().filter(s -> netInr(s) != null).toList();
            var m = new LinkedHashMap<String, Object>();
            m.put("finished", c.size());
            m.put("open", items.stream().filter(s -> s.status.equals("OPEN") && groupOf(s.strategy).equals(g)).count());
            m.put("wins", c.stream().filter(s -> s.r > 0).count());
            m.put("totalR", c.stream().mapToDouble(s -> s.r).sum());
            m.put("totalPnlInr", priced.stream().mapToDouble(s -> s.pnlInr).sum());
            m.put("verified", priced.size());
            m.put("estimated", c.stream().filter(s -> s.pnlKnown && s.exitStale).count());
            m.put("oneLotPnlInr", priced.stream().mapToDouble(s -> s.riskScale < 1 ? s.pnlInrOneLot : s.pnlInr).sum());
            m.put("scaled", priced.stream().filter(s -> s.riskScale < 1).count());
            m.put("asTradedInr", traded.isEmpty() ? null : traded.stream().mapToDouble(ShadowTracker::netInr).sum());
            m.put("netWinPct", traded.isEmpty() ? null : 100.0 * traded.stream().filter(s -> netInr(s) > 0).count() / traded.size());
            m.putAll(metrics(c));
            out.put(g, m);
        }
        return out;
    }

    /** Performance numbers for a set of finished trades. A number that cannot be worked out is left out (null), never shown as zero. */
    static Map<String, Object> metrics(List<Shadow> finished) {
        var m = new LinkedHashMap<String, Object>();
        var c = new ArrayList<>(finished);
        c.sort(Comparator.comparing((Shadow s) -> s.closed == null ? Instant.EPOCH : s.closed));
        var priced = c.stream().filter(ShadowTracker::verified).toList(); // an old quote at the exit is an estimate, not a result
        double win = priced.stream().filter(s -> s.pnlInr > 0).mapToDouble(s -> s.pnlInr).sum();
        double loss = -priced.stream().filter(s -> s.pnlInr < 0).mapToDouble(s -> s.pnlInr).sum();
        long wins = priced.stream().filter(s -> s.pnlInr > 0).count(), losses = priced.stream().filter(s -> s.pnlInr < 0).count();
        m.put("profitFactor", loss > 0 ? win / loss : null);
        m.put("avgWinInr", wins > 0 ? win / wins : null);
        m.put("avgLossInr", losses > 0 ? -loss / losses : null);
        double cum = 0, peak = 0, dd = 0;
        for (var s : priced) { cum += s.pnlInr; peak = Math.max(peak, cum); dd = Math.max(dd, peak - cum); }
        m.put("maxDrawdownInr", priced.isEmpty() ? null : dd);
        int streak = 0, worst = 0;
        for (var s : c) { if (s.r <= 0) { streak++; worst = Math.max(worst, streak); } else streak = 0; }
        m.put("worstLosingStreak", c.isEmpty() ? null : worst);
        m.put("expectancyR", c.isEmpty() ? null : c.stream().mapToDouble(s -> s.r).sum() / c.size());
        var held = c.stream().filter(s -> s.created != null && s.closed != null).mapToDouble(s -> java.time.Duration.between(s.created, s.closed).toSeconds() / 60.0).toArray();
        m.put("avgHoldMinutes", held.length == 0 ? null : java.util.Arrays.stream(held).average().orElse(0));
        m.put("targetHitPct", c.isEmpty() ? null : 100.0 * c.stream().filter(s -> "Target".equals(s.outcome)).count() / c.size());
        m.put("stopHitPct", c.isEmpty() ? null : 100.0 * c.stream().filter(s -> "Stop".equals(s.outcome)).count() / c.size());
        m.put("staleExits", c.stream().filter(s -> s.exitStale).count());
        return m;
    }

    /** Totals per group of finished trades; a trade whose group is null is left out. Pure. */
    static List<Map<String, Object>> slices(List<Shadow> closed, java.util.function.Function<Shadow, String> by) {
        var g = new TreeMap<String, List<Shadow>>();
        for (var s : closed) { String k = by.apply(s); if (k != null && !k.equals("null")) g.computeIfAbsent(k, x -> new ArrayList<>()).add(s); }
        var out = new ArrayList<Map<String, Object>>();
        g.forEach((k, l) -> {
            var priced = l.stream().filter(s -> netInr(s) != null).toList();
            var m = new LinkedHashMap<String, Object>();
            m.put("name", k); m.put("trades", l.size()); m.put("verified", priced.size());
            m.put("netWins", priced.stream().filter(s -> netInr(s) > 0).count());
            m.put("netInr", priced.stream().mapToDouble(ShadowTracker::netInr).sum());
            m.put("totalR", l.stream().mapToDouble(s -> s.r).sum());
            out.add(m);
        });
        return out;
    }

    /** What the AI claimed (its confidence) against what happened, per band of confidence. Only verified option results count. Pure. */
    public static List<Map<String, Object>> confidenceBands(List<Shadow> closed) {
        double[] from = {0.0, 0.6, 0.7, 0.8};
        String[] name = {"Under 60%", "60-70%", "70-80%", "80% and up"};
        var out = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < from.length; i++) {
            double lo = from[i], hi = i + 1 < from.length ? from[i + 1] : 1.01;
            var l = closed.stream().filter(s -> s.confidence != null && s.confidence >= lo && s.confidence < hi && netInr(s) != null).toList();
            if (l.isEmpty()) continue;
            var m = new LinkedHashMap<String, Object>();
            m.put("band", name[i]); m.put("trades", l.size());
            m.put("claimedPct", 100 * l.stream().mapToDouble(s -> s.confidence).average().orElse(0));
            m.put("wonPct", 100.0 * l.stream().filter(s -> netInr(s) > 0).count() / l.size());
            out.add(m);
        }
        return out;
    }

    /** A copy that only compares rules on the same setups. Many of them can come from one trade idea. */
    static boolean copy(String strategy) { return com.marketai.flow.FlowResearch.research(strategy) || com.marketai.ai.AiTrader.LAB_RULES.equals(strategy) || com.marketai.ai.AiTrader.COMPARE.equals(strategy) || strategy != null && (strategy.startsWith(com.marketai.ai.AiTrader.CREW_SKIP_PREFIX) || strategy.startsWith(com.marketai.ai.AiTrader.CREW_PICK_PREFIX) || strategy.startsWith(com.marketai.ai.AiTrader.CREW_PASSED_PREFIX)); }
    /**
     * What the order-flow lab rules and the rule sets made today (the order-flow scalper itself has its own line on the page) when every purchase counts once. Copies are the same option at the same entry price, bought within a minute of each other; when they ended
     * differently (another stop or target), their average counts. Trades above the paper limits are left out, as in the results by strategy.
     */
    static Map<String, Object> labOnce(List<Shadow> all, Instant now) {
        var today = com.marketai.audit.Candles.day(now); var groups = new ArrayList<List<Shadow>>(); int copies = 0;
        for (var s : all) {
            if (!com.marketai.flow.FlowResearch.research(s.strategy) && !com.marketai.ai.AiTrader.LAB_RULES.equals(s.strategy)) continue;
            if (!"CLOSED".equals(s.status) || s.closed == null || s.created == null || !today.equals(com.marketai.audit.Candles.day(s.closed)) || overBudget(s) || netInr(s) == null) continue;
            copies++; List<Shadow> home = null;
            for (var g : groups) { var f = g.get(0); if (java.util.Objects.equals(f.optionKey, s.optionKey) && java.util.Objects.equals(f.symbol, s.symbol) && Math.abs(f.entry - s.entry) < 1e-9 && Math.abs(java.time.Duration.between(f.created, s.created).toSeconds()) <= 60) { home = g; break; } }
            if (home == null) groups.add(home = new ArrayList<>()); home.add(s);
        }
        double net = 0; int won = 0, lost = 0;
        for (var g : groups) { double x = g.stream().mapToDouble(s -> netInr(s)).average().orElse(0); net += x; if (x > 0) won++; else if (x < 0) lost++; }
        var m = new LinkedHashMap<String, Object>(); m.put("purchases", groups.size()); m.put("copies", copies); m.put("won", won); m.put("lost", lost); m.put("netInr", net); return m;
    }
    /**
     * The trades the pages and the daily rules look at, newest first: everything that is open, everything of today that is not a copy, and the latest 50 with and without copies. The copies
     * once pushed the day's own trades out of a plain list of 50, so that results of the day, and a rule that stops after a loss, missed them. all = oldest first.
     */
    static List<Shadow> latest(List<Shadow> all, Instant now) {
        var today = com.marketai.audit.Candles.day(now); var out = new ArrayList<Shadow>(); int any = 0, own = 0;
        for (int i = all.size() - 1; i >= 0; i--) {
            var s = all.get(i); boolean c = copy(s.strategy), ofToday = s.created != null && today.equals(com.marketai.audit.Candles.day(s.created)) || s.closed != null && today.equals(com.marketai.audit.Candles.day(s.closed));
            boolean in = any < 50 || "OPEN".equals(s.status) || !c && (ofToday || own < 50);
            any++; if (!c) own++; if (in) out.add(s);
        }
        return out;
    }

    /** The AI scalper's own confidence record, for its prompt. Empty until 10 trades carry a confidence. */
    public synchronized List<Map<String, Object>> scalperConfidence() {
        var l = items.stream().filter(s -> "CLOSED".equals(s.status) && !"Not observed".equals(s.outcome) && groupOf(s.strategy).equals("scalper") && s.confidence != null).toList();
        return l.size() < 10 ? List.of() : confidenceBands(l);
    }

    /** Live view of the open single-leg trades for the dashboard. */
    private void refreshLive() {
        for (var s : items) {
            if (!"OPEN".equals(s.status) || s.sellKey != null) continue;
            var o = ticks.fresh(s.optionKey);
            if (o == null) o = ticks.lastKnown(s.optionKey);
            var u = ticks.fresh(s.underlyingKey);
            if (u == null) u = ticks.lastKnown(s.underlyingKey);
            s.liveBid = o == null ? 0 : o.bid().doubleValue();
            s.liveUnderlying = u == null ? 0 : u.ltp().doubleValue();
            double risk = Math.abs(s.underlyingEntry - s.underlyingStop);
            s.liveR = risk > 0 && s.liveUnderlying > 0 ? ("CE".equals(s.direction) ? s.liveUnderlying - s.underlyingEntry : s.underlyingEntry - s.liveUnderlying) / risk : 0;
            s.livePnlInr = s.asTradedKnown ? s.asTradedPnlInr /* the option has left at its own stop or target: what it costs now is no longer this trade's result */ : s.liveBid > 0 && s.quantity > 0 ? ((s.liveBid - s.entry) * s.quantity - com.marketai.audit.CostModel.forKey(s.optionKey).roundTrip(s.entry, s.liveBid, s.quantity)) * s.riskScale : 0;
        }
    }

    public synchronized Map<String, Object> stats() {
        refreshLive();
        var closed = items.stream().filter(s -> s.status.equals("CLOSED") && !s.outcome.equals("Not observed") && !isCrewCopy(s.strategy)).toList();
        int wins = (int) closed.stream().filter(s -> s.r > 0).count();
        double total = closed.stream().mapToDouble(s -> s.r).sum();
        var byOutcome = new TreeMap<String, Long>();
        for (var s : closed) byOutcome.merge(s.outcome, 1L, Long::sum);
        var m = new LinkedHashMap<String, Object>();
        m.put("tracked", items.size());
        m.put("open", items.stream().filter(s -> s.status.equals("OPEN")).count());
        m.put("closed", closed.size());
        m.put("winRatePct", closed.isEmpty() ? 0 : 100.0 * wins / closed.size());
        m.put("avgR", closed.isEmpty() ? 0 : total / closed.size());
        m.put("totalR", total);
        m.put("byOutcome", byOutcome);
        var priced = closed.stream().filter(ShadowTracker::verified).toList();
        double inr = priced.stream().mapToDouble(s -> s.pnlInr).sum();
        m.put("pricedClosed", priced.size());
        m.put("estimatedClosed", closed.stream().filter(s -> s.pnlKnown && s.exitStale).count());
        m.put("totalPnlInr", inr);
        m.put("avgPnlInr", priced.isEmpty() ? 0 : inr / priced.size());
        m.put("groups", groups(closed));
        var byStrategy = new TreeMap<String, Map<String, Object>>();
        for (var s : closed) {
            var g = byStrategy.computeIfAbsent(s.strategy == null ? "Breakout option" : s.strategy, k -> new LinkedHashMap<>(Map.of("count", 0, "wins", 0, "totalR", 0.0, "totalPnlInr", 0.0)));
            g.put("count", (Integer) g.get("count") + 1);
            if (s.r > 0) g.put("wins", (Integer) g.get("wins") + 1);
            g.put("totalR", (Double) g.get("totalR") + s.r);
            if (verified(s)) g.put("totalPnlInr", (Double) g.get("totalPnlInr") + s.pnlInr);
            Double net = netInr(s); // as live trading would have closed it: this is the number that counts as proof
            if (net != null) { g.merge("netInr", net, (a, b) -> (Double) a + (Double) b); g.merge("verified", 1, (a, b) -> (Integer) a + (Integer) b); }
        }
        m.put("byStrategy", byStrategy);
        var scalps = closed.stream().filter(s -> groupOf(s.strategy).equals("scalper")).toList();
        m.put("scalperByIndex", slices(scalps, s -> s.underlyingSymbol));
        m.put("scalperByRegime", slices(scalps, s -> s.regime));
        m.put("scalperBySetup", slices(scalps, s -> s.setup != null ? s.setup : (s.family == null ? "" : ScalpFamily.rules(s.family).label() + ", ") + ("PE".equals(s.direction) ? "Put" : "Call").toLowerCase(Locale.ROOT)));
        m.put("scalperByVersion", slices(scalps, s -> s.version == null ? "older versions" : s.version));
        m.put("confidence", confidenceBands(scalps));
        m.put("byExpiryDay", slices(closed, s -> s.expiryDay == null ? null : s.expiryDay ? "Expiry day" : "Other days"));
        m.put("recent", latest(items, Instant.now())); m.put("labToday", labOnce(items, Instant.now()));
        return m;
    }
}
