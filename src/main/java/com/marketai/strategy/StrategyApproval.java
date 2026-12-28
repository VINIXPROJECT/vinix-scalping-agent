package com.marketai.strategy;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Decides whether a strategy may place a REAL order BY ITSELF. It never stops paper trades, and it never stops an order you approve with a click.
 * A strategy is judged on its own forward-test record, in net option rupees after charges, using verified quotes and whole lots only:
 *   PAPER      not enough evidence yet
 *   APPROVED   enough trades on enough days, positive, profit factor and drawdown inside the limits
 *   SUSPENDED  had enough trades but fails a limit, or its latest trades lost money
 * The record belongs to one version of the logic: when the version changes, the evidence starts again.
 */
@Service
public class StrategyApproval {
    public enum State { PAPER, APPROVED, SUSPENDED }

    public record Verdict(State state, String why, int trades, int days, double netInr, Double profitFactor, double drawdownInr) {
        public boolean approved() { return state == State.APPROVED; }
    }

    public record Limits(int minTrades, int minDays, double minProfitFactor, double maxDrawdownInr, int recent) { }

    private final ShadowTracker shadow;
    private final Limits limits;
    private final boolean required;
    @Value("${approval.min-trades-per-index:15}") private int minPerIndex = 15;
    @Autowired(required = false) private OptionBacktest optionTest;

    @Autowired
    public StrategyApproval(ShadowTracker shadow, @Value("${approval.required:true}") boolean required, @Value("${approval.min-trades:50}") int minTrades,
                            @Value("${approval.min-days:10}") int minDays, @Value("${approval.min-profit-factor:1.3}") double minPf,
                            @Value("${approval.max-drawdown-inr:6000}") double maxDd) {
        this.shadow = shadow; this.required = required; this.limits = new Limits(Math.max(20, minTrades), Math.max(1, minDays), minPf, maxDd, 10);
    }

    public boolean required() { return required; }
    public Limits limits() { return limits; }

    /** Pure: trades = finished trades of ONE strategy version, any order. */
    public static Verdict judge(List<ShadowTracker.Shadow> trades, Limits l) {
        var ok = new ArrayList<ShadowTracker.Shadow>();
        for (var s : trades) if (s.riskScale >= 1 && !s.paperLimit && !s.paperHours && ShadowTracker.netInr(s) != null && s.closed != null) ok.add(s);
        ok.sort(Comparator.comparing((ShadowTracker.Shadow s) -> s.closed));
        double net = 0, win = 0, loss = 0, peak = 0, dd = 0;
        var days = new HashSet<java.time.LocalDate>();
        for (var s : ok) {
            double v = ShadowTracker.netInr(s);
            net += v; if (v > 0) win += v; else loss -= v;
            peak = Math.max(peak, net); dd = Math.max(dd, peak - net);
            days.add(com.marketai.audit.Candles.day(s.closed));
        }
        Double pf = loss > 0 ? win / loss : null;
        int n = ok.size();
        double recent = 0;
        for (int i = Math.max(0, n - l.recent()); i < n; i++) recent += ShadowTracker.netInr(ok.get(i));
        State st; String why;
        if (n < l.minTrades()) { st = State.PAPER; why = n + " of " + l.minTrades() + " verified whole-lot paper trades"; }
        else if (days.size() < l.minDays()) { st = State.PAPER; why = "Only " + days.size() + " of " + l.minDays() + " different trading days"; }
        else if (net <= 0) { st = State.SUSPENDED; why = String.format(Locale.ROOT, "Lost INR %.0f after charges over %d trades", -net, n); }
        else if (pf != null && pf < l.minProfitFactor()) { st = State.SUSPENDED; why = String.format(Locale.ROOT, "Profit factor %.2f is below %.2f", pf, l.minProfitFactor()); }
        else if (dd > l.maxDrawdownInr()) { st = State.SUSPENDED; why = String.format(Locale.ROOT, "Drawdown INR %.0f is above INR %.0f", dd, l.maxDrawdownInr()); }
        else if (recent < 0) { st = State.SUSPENDED; why = String.format(Locale.ROOT, "Its last %d trades lost INR %.0f", l.recent(), -recent); }
        else { st = State.APPROVED; why = String.format(Locale.ROOT, "INR %.0f after charges over %d trades", net, n); }
        return new Verdict(st, why, n, days.size(), net, pf, dd);
    }

    /**
     * The AI scalper on one index. Only what it could really order counts: plain calls of this version that were entered on the option's own prices.
     * Puts and the two reversal setups are paper only, so their results neither help nor hurt. Two bars: the full one over all indices together,
     * and a smaller one on this index alone and on this kind of trade alone (see ScalpFamily), so what it loses on stays on paper while the rest can be cleared.
     * A null index or kind is not checked.
     */
    public Verdict scalper(String version, String underlyingKey, String family) { return scalper(shadow.closedAll(), version, underlyingKey, family, limits, Math.max(10, minPerIndex)); }

    static List<ShadowTracker.Shadow> plainCalls(List<ShadowTracker.Shadow> all, String version) {
        return all.stream().filter(s -> com.marketai.ai.AiTrader.SCALP.equals(s.strategy) && version.equals(s.version) && "CE".equals(s.direction) && s.setup == null && ScalpFamily.live(s.family) && !s.borrowedPremium).toList();
    }

    static Verdict scalper(List<ShadowTracker.Shadow> all, String version, String underlyingKey, String family, Limits l, int minPerIndex) {
        var calls = plainCalls(all, version);
        var whole = judge(calls, l);
        var small = new Limits(minPerIndex, Math.min(5, l.minDays()), 1.0, l.maxDrawdownInr(), l.recent());
        var here = underlyingKey == null ? null : judge(calls.stream().filter(s -> underlyingKey.equals(s.underlyingKey)).toList(), small);
        var kind = family == null ? null : judge(calls.stream().filter(s -> family.equals(s.family)).toList(), small);
        if (kind != null && !kind.approved()) kind = new Verdict(kind.state(), kind.why() + " (" + ScalpFamily.rules(family).label().toLowerCase(Locale.ROOT) + ")", kind.trades(), kind.days(), kind.netInr(), kind.profitFactor(), kind.drawdownInr());
        if (here == null) here = kind == null ? whole : kind;
        else if (kind != null && (kind.state() == State.SUSPENDED || here.approved())) here = here.state() == State.SUSPENDED ? here : kind;
        if (here.state() == State.SUSPENDED) return here; // it loses here, whatever the total says
        if (!whole.approved()) return new Verdict(whole.state(), whole.why() + " (all indices together)", here.trades(), here.days(), here.netInr(), here.profitFactor(), here.drawdownInr());
        return here;
    }

    /** Every index is its own market with its own record; single stocks share one, kept apart from the indices. */
    static String market(String underlyingKey) { return underlyingKey != null && underlyingKey.contains("_INDEX|") ? underlyingKey : "STOCKS"; }

    /** One fixed rule (by its id) on one index: a good record on NIFTY says nothing about BANKNIFTY. Expiry-day trades are a separate rule, with "expiry:" in front of the id. */
    public Verdict rule(String ruleId, String underlyingKey) {
        var v = judge(ofRule(shadow.closedAll(), ruleId, underlyingKey), limits);
        String against = v.approved() && optionTest != null ? optionTest.against(ruleId, underlyingKey) : null;
        return against == null ? v : new Verdict(State.SUSPENDED, against, v.trades(), v.days(), v.netInr(), v.profitFactor(), v.drawdownInr());
    }

    static List<ShadowTracker.Shadow> ofRule(List<ShadowTracker.Shadow> all, String ruleId, String underlyingKey) {
        return all.stream().filter(s -> ruleId != null && ruleId.equals(s.ruleId) && s.underlyingKey != null && market(underlyingKey).equals(market(s.underlyingKey))).toList();
    }

    /** null = this may place a real order by itself; otherwise why not. */
    public String blocker(Verdict v) { return !required || v.approved() ? null : (v.state() == State.SUSPENDED ? "suspended: " : "still on paper: ") + v.why(); }

    public List<Map<String, Object>> status(String scalperVersion) {
        var out = new ArrayList<Map<String, Object>>();
        for (var i : List.of(new String[]{"NSE_INDEX|Nifty 50", "NIFTY"}, new String[]{"NSE_INDEX|Nifty Bank", "BANKNIFTY"}, new String[]{"BSE_INDEX|SENSEX", "SENSEX"}))
            out.add(row("AI scalper calls (" + scalperVersion + ") on " + i[1], scalper(scalperVersion, i[0], null)));
        for (String f : List.of(ScalpFamily.BREAKOUT, ScalpFamily.PULLBACK, ScalpFamily.RETEST))
            out.add(row("AI scalper calls: " + ScalpFamily.rules(f).label().toLowerCase(Locale.ROOT), scalper(scalperVersion, null, f)));
        var seen = new TreeMap<String, ShadowTracker.Shadow>(); // one row per rule and index
        for (var s : shadow.closedAll()) if (s.ruleId != null && s.underlyingKey != null) seen.putIfAbsent(s.ruleId + "|" + market(s.underlyingKey), s);
        for (var one : seen.values()) {
            String id = one.ruleId, on = market(one.underlyingKey).equals("STOCKS") ? "stocks" : one.underlyingSymbol;
            var v = StrategyFinder.variant(id.startsWith("expiry:") ? id.substring(7) : id);
            out.add(row((id.startsWith("expiry:") ? "Expiry day: " : "") + (v == null ? id : v.label()) + " on " + on, rule(id, one.underlyingKey)));
        }
        return out;
    }

    private static Map<String, Object> row(String name, Verdict v) {
        var m = new LinkedHashMap<String, Object>();
        m.put("name", name); m.put("state", v.state().name()); m.put("why", v.why()); m.put("trades", v.trades()); m.put("days", v.days());
        m.put("netInr", v.netInr()); m.put("profitFactor", v.profitFactor()); m.put("drawdownInr", v.drawdownInr());
        return m;
    }
}
