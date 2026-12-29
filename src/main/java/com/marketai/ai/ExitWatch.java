package com.marketai.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.audit.AuditData;
import com.marketai.audit.Candles;
import com.marketai.broker.ExecutionLedger;
import com.marketai.chart.ChartData;
import com.marketai.market.MarketTickService;
import com.marketai.paper.PaperController;
import com.marketai.phase4.Telegram;
import com.marketai.strategy.AgentScore;
import com.marketai.strategy.ShadowTracker;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The AI exit watch. About once a minute it looks at every open position (real ones and paper ones) together with the underlying's latest
 * 5-minute candles, VWAP and EMAs, and answers one thing: HOLD, or EXIT because the picture has clearly turned against the trade.
 *
 * It can only make an exit EARLIER. It never widens or removes a stop, never touches the target, the broker's own stop order or the quantity, and never
 * opens or adds to anything. If the AI is slow, wrong or silent, nothing changes: the Upstox stop and the rule-based exits are untouched.
 * Paper trades: the trade is never closed early. The first EXIT answer is written on the trade with the price at that moment, so the scoreboard knows both results:
 * leaving when told, and staying to the normal end (see AgentScore). After that the trade is not asked about again.
 * Semi and Full (crew AI LIVE): for REAL positions an EXIT answer raises the underlying exit level to the current price (via the execution ledger, in the trade's
 * favour only), so the ledger's normal exit runs on its next 5-second check.
 */
@Service
public class ExitWatch {
    public static final int MAX_PER_TICK = 2, KEEP = 200;
    static final Duration MIN_HOLD = Duration.ofMinutes(2), ASK_EVERY = Duration.ofMinutes(3), JUDGE_AFTER = Duration.ofMinutes(15);

    public record Pos(String id, String label, boolean real, String optionKey, String underlyingKey, String underlyingSymbol, String direction,
                      double uEntry, double uStop, double uTarget, double premiumEntry, Instant since) { }

    public static final class Advice {
        public final Instant at; public final String id, label, direction, reason; public final boolean real;
        @com.fasterxml.jackson.annotation.JsonIgnore final String optionKey;
        public final double underlyingAt, premiumAt;
        public volatile boolean acted;
        public volatile Double premiumLater;
        public volatile String verdict = "waiting";
        Advice(Instant at, String id, String label, String direction, boolean real, double underlyingAt, double premiumAt, String reason, String optionKey) {
            this.optionKey = optionKey; this.at = at; this.id = id; this.label = label; this.direction = direction; this.real = real; this.underlyingAt = underlyingAt; this.premiumAt = premiumAt; this.reason = reason;
        }
    }

    private final AiTrader ai;
    private final CrewBrain brain;
    private final ShadowTracker shadow;
    private final PaperController paper;
    private final ExecutionLedger ledger;
    private final MarketTickService ticks;
    private final AuditData data;
    private final Telegram telegram;
    private final Map<String, Instant> asked = new HashMap<>();
    private final List<Advice> advices = new ArrayList<>();
    private int holds;
    private volatile String note = "waiting for the first open position";

    public ExitWatch(AiTrader ai, CrewBrain brain, ShadowTracker shadow, PaperController paper, ExecutionLedger ledger, MarketTickService ticks,
                     AuditData data, Telegram telegram) {
        this.ai = ai; this.brain = brain; this.shadow = shadow; this.paper = paper; this.ledger = ledger; this.ticks = ticks; this.data = data; this.telegram = telegram;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false) com.marketai.phase4.RunHealth health = new com.marketai.phase4.RunHealth();
    static final String PART = "Exit watch";
    // ------------------------------------------------------------------ pure helpers (tested)
    /** True only for a clear EXIT answer. Anything else (HOLD, empty, odd text, no answer) means hold. */
    static boolean wantsExit(JsonNode r) { return r != null && "EXIT".equalsIgnoreCase(r.path("action").asText("").trim()); }

    static String reasonOf(JsonNode r) {
        String s = r == null ? "" : r.path("reason").asText("").trim();
        return s.length() > 200 ? s.substring(0, 200) : s;
    }

    /** The underlying level that makes the ledger exit right away: just on the losing side of the price, so it can only tighten. */
    static double tightenedStop(boolean ce, double px) { return ce ? px * 1.0002 : px * 0.9998; }

    /** right: the option price fell by more than 0.5% after the EXIT advice (leaving was better); wrong: it rose by more than 0.5%. */
    static String verdict(double premiumAt, double premiumLater) {
        if (!(premiumAt > 0) || !(premiumLater > 0)) return "unknown";
        double ch = premiumLater / premiumAt - 1;
        return ch < -0.005 ? "right" : ch > 0.005 ? "wrong" : "neutral";
    }

    // ------------------------------------------------------------------ the loop
    @Scheduled(scheduler="agents",initialDelay = 150_000, fixedDelay = 60_000)
    public void tick() {
        try {
            Instant now = Instant.now();
            judgeOld(now);
            boolean on = brain.active() && brain.on(AgentScore.EXIT_WATCH);
            if (!on || !Candles.isSession(now)) { health.ok(PART, 0); note = on ? "market closed" : "off (AI trader off, crew AI off or the exit watch switched off)"; return; }
            var open = positions();
            if (open.isEmpty()) { note = "no open positions"; health.ok(PART, 60); return; }
            int n = 0, bad = 0;
            for (var p : open) {
                if (n >= MAX_PER_TICK) break;
                if (Duration.between(p.since(), now).compareTo(MIN_HOLD) < 0) continue;
                Instant last = asked.get(p.id());
                if (last != null && Duration.between(last, now).compareTo(ASK_EVERY) < 0) continue;
                asked.put(p.id(), now);
                n++;
                try { check(p, now); } catch (RuntimeException e) { bad++; health.fail(PART, p.label(), "looking at one position", e); } // the next position is still looked at; stops and targets run elsewhere
            }
            asked.keySet().retainAll(open.stream().map(Pos::id).toList());
            note = "watching " + open.size() + " open position(s)" + (bad > 0 ? ", " + bad + " could not be looked at" : ""); if (bad == 0) health.ok(PART, 60);
        } catch (RuntimeException e) { note = "error, trying again in a minute; stops and targets are not affected"; health.fail(PART, "-", "the whole pass", e); }
    }

    private List<Pos> positions() {
        var out = new ArrayList<Pos>();
        var real = new java.util.HashSet<String>();
        for (var t : paper.openLiveTrades()) {
            real.add(t.id.toString());
            out.add(new Pos(t.id.toString(), (t.underlyingSymbol == null ? t.instrument : t.underlyingSymbol) + " " + t.direction, true, t.instrument, t.underlyingKey,
                    t.underlyingSymbol, t.direction, t.underlyingEntry, t.underlyingStop, t.underlyingTarget, t.entry, t.created));
        }
        for (var s : shadow.openTrades()) {
            if (ShadowTracker.isCrewCopy(s.strategy) || !ShadowTracker.canStillLeave(s) || s.exitAdvisedInr != null) continue; // a copy, already ended on the option's own levels, or already answered
            if (real.contains(String.valueOf(s.id)) || s.underlyingKey == null || s.optionKey == null || s.direction == null) continue;
            out.add(new Pos(String.valueOf(s.id), s.symbol + " " + s.direction, false, s.optionKey, s.underlyingKey, s.underlyingSymbol, s.direction,
                    s.underlyingEntry, s.underlyingStop, s.underlyingTarget, s.entry, s.created));
        }
        return out;
    }

    private void check(Pos p, Instant now) {
        var u = ticks.fresh(p.underlyingKey());
        var o = ticks.fresh(p.optionKey());
        if (u == null || o == null || o.bid().signum() <= 0) return;
        double uNow = u.ltp().doubleValue(), premium = o.bid().doubleValue();
        var d = new LinkedHashMap<String, Object>();
        var pos = new LinkedHashMap<String, Object>();
        pos.put("underlying", p.underlyingSymbol());
        pos.put("direction", p.direction() + " (CE = bought a call, PE = bought a put)");
        pos.put("minutesHeld", Duration.between(p.since(), now).toMinutes());
        pos.put("underlyingEntry", p.uEntry()); pos.put("underlyingNow", uNow);
        pos.put("underlyingStop", p.uStop()); pos.put("underlyingTarget", p.uTarget());
        pos.put("optionEntry", p.premiumEntry()); pos.put("optionNow", premium);
        pos.put("optionChangePct", p.premiumEntry() > 0 ? Math.round((premium / p.premiumEntry() - 1) * 1000) / 10.0 : null);
        d.put("position", pos);
        try {
            var pack = data.get(p.underlyingKey(), true, 60);
            var c = pack == null ? null : ChartData.build(pack.minutes(), pack.daily(), now, uNow);
            if (c != null) {
                var bars = new ArrayList<List<Object>>();
                for (var b : c.bars().subList(Math.max(0, c.bars().size() - 8), c.bars().size())) bars.add(List.of(b.o(), b.h(), b.l(), b.c()));
                d.put("last5mCandlesOpenHighLowClose", bars);
                d.put("vwap", c.ai().vwap()); d.put("ema9", c.ai().ema9()); d.put("ema20", c.ai().ema20());
                d.put("prevDayHigh", c.prevHigh()); d.put("prevDayLow", c.prevLow());
            }
        } catch (RuntimeException e) { health.fail(PART, p.label(), "reading the candles", e); }
        String task = """
                You are the exit watcher on a small intraday options crew. One trade is open and its stop and target are already in place. Your only job: say whether
                the picture has CLEARLY turned against the trade so that leaving now is better than waiting for the stop. Typical signs: the underlying has lost VWAP and both EMAs
                turned against the trade, or strong candles are closing against it. A normal pullback, a quiet candle or a small loss is NOT a reason: answer HOLD.
                You cannot move or remove a stop, change the target, add to the trade or open a new one. When unsure, answer HOLD. Use only the facts given.
                Schema: {"action":"HOLD"|"EXIT","reason":"<=25 words"}""";
        var r = ai.local() ? new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("action",LocalAgents.exit(d)?"EXIT":"HOLD").put("reason","Local exit: adverse EMA and average-price alignment") : ai.crewCall(task, d, 300, ClaudeApi.Job.WATCH);
        if (r == null) return;
        if (!wantsExit(r)) { synchronized (this) { holds++; } return; }
        var a = new Advice(now, p.id(), p.label(), p.direction(), p.real(), uNow, premium, reasonOf(r), p.optionKey());
        try { // the price after the answer, because that is when one could have left
            var after = ticks.fresh(p.optionKey());
            if (after != null && after.bid().signum() > 0) shadow.exitAdvice(p.id(), after.bid().doubleValue(), a.reason, Instant.now());
        } catch (RuntimeException e) { health.fail(PART, p.label(), "writing the advice down", e); }
        boolean ce = "CE".equals(p.direction());
        if (!ai.local() && p.real() && brain.mode() == CrewBrain.Mode.LIVE) {
            boolean moved = false;
            try { moved = ledger.raiseUnderlyingStop(p.id(), tightenedStop(ce, uNow)); } catch (RuntimeException e) { health.fail(PART, p.label(), "moving the exit level", e); }
            a.acted = moved;
            try { telegram.send("EXIT WATCH: the AI asked to leave " + p.label() + " early" + (moved ? " and the exit has been triggered." : " (the exit level was already at or past the price).") + " Reason: " + a.reason); } catch (RuntimeException e) { health.fail(PART, p.label(), "sending the message", e); }
        }
        synchronized (this) { advices.add(a); while (advices.size() > KEEP) advices.remove(0); }
    }

    /** Judges old EXIT advice against where the option price went 15 minutes later. */
    synchronized void judgeOld(Instant now) {
        for (var a : advices) {
            if (a.premiumLater != null || Duration.between(a.at, now).compareTo(JUDGE_AFTER) < 0) continue;
            var q = ticks.fresh(a.optionKey);
            if (q == null) q = ticks.lastKnown(a.optionKey);
            if (q == null || q.bid().signum() <= 0) { a.verdict = "unknown"; continue; }
            a.premiumLater = q.bid().doubleValue();
            a.verdict = verdict(a.premiumAt, a.premiumLater);
        }
    }

    // ------------------------------------------------------------------ status
    public synchronized Map<String, Object> status() {
        int exits = advices.size(), right = 0, wrong = 0, neutral = 0, acted = 0;
        for (var a : advices) { switch (a.verdict) { case "right" -> right++; case "wrong" -> wrong++; case "neutral" -> neutral++; default -> { } } if (a.acted) acted++; }
        var m = new LinkedHashMap<String, Object>();
        m.put("mode", brain.mode().name());
        m.put("note", note);
        m.put("holdAnswers", holds);
        m.put("exitAdvice", exits);
        m.put("exitsTriggered", acted);
        m.put("judged", right + wrong + neutral);
        m.put("rightToLeave", right); m.put("wrongToLeave", wrong); m.put("neutral", neutral);
        m.put("reading", exits == 0 ? "No exit advice yet." : String.format(Locale.ROOT, "%d exit advice so far; judged 15 minutes later: %d right to leave, %d wrong, %d neutral.", exits, right, wrong, neutral));
        var recent = new ArrayList<Advice>(advices);
        java.util.Collections.reverse(recent);
        m.put("recent", recent.subList(0, Math.min(15, recent.size())));
        return m;
    }
}
