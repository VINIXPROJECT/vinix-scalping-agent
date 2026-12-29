package com.marketai.audit;

import com.marketai.broker.RiskLimits;
import com.marketai.controller.NseOptionsController;
import com.marketai.controller.NseOptionsController.Contract;
import com.marketai.domain.OptionInstrument;
import com.marketai.market.MarketTickService;
import com.marketai.paper.LotSizing;
import com.marketai.phase4.Journal;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Glue between live state (ticks, contract master, cached candles, reference data) and the pure Auditor.
 * audit() never blocks on HTTP. While data is loading it returns a BLOCK report marked pending().
 * Every approved report is written to the journal (agent_events, kind PRE_TRADE_AUDIT) before a
 * candidate is created; if that write fails, no candidate is created.
 */
@Service
public class AuditService {
    private final AuditData data;
    private final AuditReference reference;
    private final MarketTickService ticks;
    private final NseOptionsController nse;
    private final Journal journal;
    private final FundsCache funds;
    private final RiskLimits limits;
    private final AuditConfig cfg;
    private final Auditor auditor;
    private final String vixKey;
    private final int maxPerScan;
    private final Map<String, AuditReport> latest = Collections.synchronizedMap(new LinkedHashMap<String, AuditReport>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, AuditReport> e) { return size() > 60; }
    });
    private final Map<String, Instant> journaled = new ConcurrentHashMap<>();
    private List<Contract> indexedFrom;
    private Map<String, Contract> byKey = Map.of();

    public AuditService(AuditData data, AuditReference reference, MarketTickService ticks, NseOptionsController nse,
                        Journal journal, RiskLimits limits, Environment env, FundsCache funds) {
        this.funds = funds;
        this.data = data;
        this.reference = reference;
        this.ticks = ticks;
        this.nse = nse;
        this.journal = journal;
        this.limits = limits;
        this.cfg = new AuditConfig(env::getProperty);
        this.auditor = new Auditor(cfg);
        this.vixKey = env.getProperty("audit.vix-key", "NSE_INDEX|India VIX");
        this.maxPerScan = Integer.parseInt(env.getProperty("audit.max-per-scan", "3"));
    }

    /** The least win per rupee at risk, after charges, for a trade on paper (audit.paper-min-net-rr). A real order needs min-net-rr. */
    public double paperMinNetRR() { return cfg.paperMinNetRR; }
    /** The same sums as in the safety check, on the price that would really be paid: null when charges, slippage and the gap between bid and ask leave enough, otherwise why not. Pure apart from the settings. */
    public String costProblem(double entry, double stop, double target, int quantity, double bid, double ask) { return costProblem(cfg, entry, stop, target, quantity, bid, ask); }
    static String costProblem(AuditConfig cfg, double entry, double stop, double target, int quantity, double bid, double ask) {
        double slip = cfg.slippageBps / 10000.0, gap = Math.max(0, ask - bid) * quantity, gain = (target - entry) * quantity, loss = (entry - stop) * quantity;
        double gainCost = cfg.cost.roundTrip(entry, target, quantity) + (entry + target) * slip * quantity + gap, lossCost = cfg.cost.roundTrip(entry, stop, quantity) + (entry + stop) * slip * quantity + gap;
        if (!(gain > gainCost) || !(loss > 0)) return "the gain at the target does not cover the charges any more"; double share = gainCost / gain, rr = (gain - gainCost) / (loss + lossCost);
        return share > cfg.maxCostShare ? String.format(java.util.Locale.ROOT, "charges are %.0f%% of the gain, at most %.0f%%", share * 100, cfg.maxCostShare * 100) : rr < cfg.paperMinNetRR ? String.format(java.util.Locale.ROOT, "win after all costs is %.2f times the loss, needs %.1f", rr, cfg.paperMinNetRR) : null;
    }
    public int maxPerScan() { return Math.max(1, maxPerScan); }

    private synchronized Contract contract(String key) {
        var catalog = nse.catalog();
        if (catalog != indexedFrom) {
            var m = new HashMap<String, Contract>(catalog.size() * 2);
            for (var c : catalog) m.put(c.key(), c);
            byKey = m;
            indexedFrom = catalog;
        }
        return byKey.get(key);
    }

    public List<AuditReport> latest() {
        synchronized (latest) { var l = new ArrayList<>(latest.values()); Collections.reverse(l); return l; }
    }

    public Map<String, Object> status() {
        return Map.of("data", data.status(), "reference", reference.status(), "maxPerScan", maxPerScan(), "funds", funds.status());
    }

    /** Builds the instrument and budget from the contract master and a fresh tick, then audits it. */
    public AuditReport evaluate(String key) {
        var c = contract(key);
        if (c == null) throw new NoSuchElementException("Unknown instrument key");
        var tick = ticks.fresh(key);
        var inst = new OptionInstrument(c.key(), c.symbol(), c.symbol() + " " + c.strike() + " " + c.type() + " " + c.expiry(),
                BigDecimal.valueOf(c.strike()), LocalDate.parse(c.expiry()), c.type(), c.lotSize(), null, "UPSTOX_LIVE", c.tickSize());
        var budget = tick == null ? null : LotSizing.budget(tick.ask().doubleValue(), c.lotSize(), limits.capital(), limits.risk());
        return audit(inst, budget);
    }

    /** Strategy plan: exact entry, stop, target and size, the underlying exit levels and the history evidence. */
    public record PlanInput(double stop, double target, int quantity, double underlyingStop, double underlyingTarget,
                            int timeStopMinute, Check evidence, boolean adviceOnly) {}

    public AuditReport audit(OptionInstrument option, LotSizing.Budget budget) { return audit(option, budget, null); }

    public AuditReport audit(OptionInstrument option, PlanInput plan) { return audit(option, null, plan); }

    private AuditReport audit(OptionInstrument option, LotSizing.Budget budget, PlanInput plan) {
        Instant now = Instant.now();
        String key = option.instrumentKey();
        var cached = latest.get(key);
        if (plan == null && cached != null && !cached.pending() && cached.at().plusSeconds(15).isAfter(now)) return cached;

        var c = contract(key);
        if (c == null) return remember(AuditReport.of(key, option.tradingSymbol(), option.underlying(),
                List.of(Check.block("DATA", "contract", "Contract not found in the instrument master")), "", now), false);
        String ukey = c.underlying();
        boolean index = ukey.contains("_INDEX|");
        var tick = ticks.fresh(key);
        var opt = data.get(key, false);
        var und = data.get(ukey, true);
        var vix = data.get(vixKey, true);
        if (opt == null || und == null)
            return AuditReport.pending(key, option.tradingSymbol(), c.symbol(), "Historical and intraday candles are still loading; retried next scan", now);

        double bid = 0, ask = 0, ltp = 0, delta = 0;
        long bq = 0, aq = 0;
        if (tick != null) {
            bid = tick.bid().doubleValue(); ask = tick.ask().doubleValue(); ltp = tick.ltp().doubleValue();
            bq = tick.bidQty(); aq = tick.askQty();
            delta = tick.delta() == null ? 0 : tick.delta().doubleValue();
        }
        // Same entry/stop/target arithmetic as PaperController.candidate(), so the plan matches the candidate.
        double entry = ask;
        double stop = plan != null ? plan.stop() : Math.round(entry * (100 - cfg.stopPct)) / 100.0;
        double target = plan != null ? plan.target() : Math.round(entry * (100 + cfg.targetPct)) / 100.0;
        int qty = tick == null ? 0 : plan != null ? plan.quantity() : budget == null ? 0 : budget.quantity();
        var in = new AuditInputs(key, option.tradingSymbol(), ukey, c.symbol(), index, c.type(), LocalDate.parse(c.expiry()), c.lotSize(),
                tick != null, bid, ask, ltp, bq, aq, delta, qty, entry, stop, target, now,
                opt.minutes(), und.minutes(), und.daily(), vix == null ? List.of() : vix.minutes(), vix == null ? List.of() : vix.daily(),
                index ? Set.of() : reference.banned(), reference.events(), index ? null : reference.fundamentals(c.symbol()),
                !index && reference.fundamentalsLoaded(),
                plan == null ? null : plan.evidence(), plan == null ? 0 : plan.underlyingStop(), plan == null ? 0 : plan.underlyingTarget(),
                plan == null ? -1 : plan.timeStopMinute(),
                funds.available(), plan != null && plan.adviceOnly());
        return remember(auditor.audit(in), true);
    }

    /**
     * Buying shares (intraday) in scalp mode: the same gate, with the stock as both the instrument and the
     * underlying, delta 1, lot 1, intraday share charges and no expiry.
     */
    public AuditReport auditShares(String stockKey, String symbol, PlanInput plan) {
        Instant now = Instant.now();
        var tick = ticks.fresh(stockKey);
        var und = data.get(stockKey, true);
        var vix = data.get(vixKey, true);
        if (und == null)
            return AuditReport.pending(stockKey, symbol + " shares", symbol, "Historical and intraday candles are still loading; retried next scan", now);
        double bid = 0, ask = 0, ltp = 0;
        long bq = 0, aq = 0;
        if (tick != null) { bid = tick.bid().doubleValue(); ask = tick.ask().doubleValue(); ltp = tick.ltp().doubleValue(); bq = tick.bidQty(); aq = tick.askQty(); }
        var in = new AuditInputs(stockKey, symbol + " shares", stockKey, symbol, false, "EQ", null, 1,
                tick != null, bid, ask, ltp, bq, aq, 1.0, tick == null ? 0 : plan.quantity(), ask, plan.stop(), plan.target(), now,
                und.minutes(), und.minutes(), und.daily(), vix == null ? List.of() : vix.minutes(), vix == null ? List.of() : vix.daily(),
                reference.banned(), reference.events(), reference.fundamentals(symbol), reference.fundamentalsLoaded(),
                plan.evidence(), plan.underlyingStop(), plan.underlyingTarget(), plan.timeStopMinute(),
                funds.available(), false);
        return remember(auditor.audit(in), true);
    }

    private AuditReport remember(AuditReport r, boolean persist) {
        latest.put(r.instrumentKey(), r);
        if (!persist) return r;
        if (r.approved()) {
            journal.event("PRE_TRADE_AUDIT", r); // fail closed: no audit trail, no recommendation
        } else {
            Instant last = journaled.get(r.instrumentKey());
            if (last == null || last.plusSeconds(300).isBefore(r.at())) {
                try { journal.event("PRE_TRADE_AUDIT", r); journaled.put(r.instrumentKey(), r.at()); } catch (RuntimeException ignored) { }
            }
        }
        return r;
    }
}
