package com.marketai.commodity;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.*;

/** Settings of the strategy lab (application.yml, "commodity.lab"). A wrong value never becomes something else in silence: it is listed in problems, and a wrong strategy is not run. */
@Component
public class LabConfig {
    /** What differs per commodity. marginPct = part of the contract's value a broker blocks, used only until Upstox gives the real figure. group = these move together. */
    public static final class Tune { public double minVolume = 0.8, maxStretch = 2.5, adxTrend = 22, maxSpreadPct = 0.15, marginPct = 0.2, spreadTicks = 1; public String group = ""; }

    public boolean enabled = true, feed = true, adaptiveVariants = true, filterVariants = true; public final Set<String> off = new TreeSet<>(); public final List<Plan> plans = new ArrayList<>(); public final List<String> problems = new ArrayList<>();
    public final Map<String, Tune> tune = new LinkedHashMap<>();
    public double capital = 500_000, openRisk = 6_000, depthBuffer = 2, minRoom = 0.6; public int freshSeconds = 5, maxSameGroup = 1, openingMinutes = 30, maxCrosses = 4, mlTrades = 500, mlDays = 30; public String modelDir = "data/local-ml/commodity", archiveDir = "data/commodity-candles";
    /* research: how the past days are divided. The last part stays closed until a strategy has passed the first two. */
    public double trainPart = 0.5, checkPart = 0.25; public double minProfitFactor = 1.3, maxDrawdownR = 15;

    public LabConfig() { defaults(); plans.addAll(Plan.standard()); addAdaptiveVariants(); addFilterVariants(); }
    private void defaults() {
        for (var s : CommoditySpec.ALL) tune.put(s.id(), new Tune()); for (var s : CommoditySpec.ALL) tune.get(s.id()).adxTrend = Regime.adxDefault(s.id()); var g = tune.get("NATGAS"); g.marginPct = 0.35; g.maxSpreadPct = 0.2; g.group = "energy"; g.maxStretch = 3;
        var c = tune.get("CRUDE"); c.marginPct = 0.4; c.maxSpreadPct = 0.08; c.group = "energy"; var a = tune.get("GOLD"); a.marginPct = 0.12; a.maxSpreadPct = 0.06; a.group = "metals"; var z = tune.get("ZINC"); z.marginPct = 0.15; z.group = "metals"; z.minVolume = 0.6;
    }
    @Autowired
    public LabConfig(Environment env) {
        defaults(); enabled = yes(env, "enabled", enabled); feed = yes(env, "live-feed", feed); capital = num(env, "capital", capital, 10_000, 1e9); openRisk = num(env, "max-open-risk", openRisk, 500, 1e7); maxSameGroup = (int) num(env, "max-same-group", maxSameGroup, 1, 4);
        depthBuffer = num(env, "depth-buffer", depthBuffer, 1, 20); freshSeconds = (int) num(env, "quote-max-age-seconds", freshSeconds, 1, 30); minRoom = num(env, "min-room", minRoom, 0, 1); openingMinutes = (int) num(env, "opening-range-minutes", openingMinutes, 15, 120); maxCrosses = (int) num(env, "max-crosses", maxCrosses, 1, 40);
        mlTrades = (int) num(env, "learning.min-trades", mlTrades, 100, 1e6); mlDays = (int) num(env, "learning.min-days", mlDays, 10, 1000); modelDir = text(env, "learning.dir", modelDir); archiveDir = text(env, "archive-dir", archiveDir);
        trainPart = num(env, "research.train-part", trainPart, 0.3, 0.7); checkPart = num(env, "research.check-part", checkPart, 0.1, 0.4); if (trainPart + checkPart > 0.9) { problems.add("commodity.lab.research: at least 10% of the days must stay closed for the last test; the normal parts are used"); trainPart = 0.5; checkPart = 0.25; }
        minProfitFactor = num(env, "research.min-profit-factor", minProfitFactor, 1, 5); maxDrawdownR = num(env, "research.max-drawdown-r", maxDrawdownR, 1, 100);
        for (var s : CommoditySpec.ALL) { var t = tune.get(s.id()); var p = s.id().toLowerCase(Locale.ROOT) + "."; t.minVolume = num(env, p + "min-volume", t.minVolume, 0, 5); t.maxStretch = num(env, p + "max-stretch", t.maxStretch, 0.5, 10); t.adxTrend = num(env, p + "adx-trend", t.adxTrend, 10, 60); t.maxSpreadPct = num(env, p + "max-spread-pct", t.maxSpreadPct, 0.01, 2); t.marginPct = num(env, p + "margin-pct", t.marginPct, 0.02, 1); t.spreadTicks = num(env, p + "test-spread-ticks", t.spreadTicks, 0, 50); }
        adaptiveVariants=yes(env,"adaptive-research-variants",adaptiveVariants); filterVariants=yes(env,"filter-research-variants",filterVariants); plans.addAll(Plan.standard()); addAdaptiveVariants(); addFilterVariants(); var known=List.copyOf(plans); for (var x : list(env, "switched-off")) { var f = Family.of(x); if (f != null) for (var p : known) { if (p.family() == f) off.add(p.id()); } else if (known.stream().anyMatch(p -> p.id().equals(x))) off.add(x); else problems.add("commodity.lab.switched-off: unknown strategy \"" + x + "\""); }
        for(var p:known)if(p.id().contains("+")&&off.contains(p.id().split("\\+")[0]))off.add(p.id()); for (var x : list(env, "extra")) try { var p = Plan.parse(x); if (plans.stream().noneMatch(q -> q.id().equals(p.id()))) plans.add(p); } catch (IllegalArgumentException e) { problems.add("commodity.lab.extra: " + e.getMessage() + ". It is not run."); }
    }
    /** Bounded one-change exit experiments, without modifying any existing standard plan. */
    private void addAdaptiveVariants(){if(!adaptiveVariants)return;for(int frame:Plan.FRAMES)for(int side:new int[]{1,-1})for(String change:List.of("exit=momentum","hold=30")){String base=Plan.base(Family.EMA50_CROSS,side,frame,2);String id=base+"+"+change;if(plans.stream().noneMatch(p->p.id().equals(id)))plans.add(Plan.parse(id));if(off.contains(base))off.add(id);}}
    /** The 50 EMA cross with one filter at a time, then combined, on the same entries, stops and 1:2 targets as its baseline. Paper research only; never promoted by itself. */
    static final List<String> FILTERS = List.of("regime=on", "regime=breakout", "regime=jumpy", "slope=0.25", "slope=0.5", "slope=0.75", "regime=on+adx=20", "regime=on+adx=22", "regime=on+adx=25", "crosses=2", "crosses=3", "crosses=4", "regime=on+slope=0.5+crosses=3", "htf=on", "regime=on+slope=0.5+crosses=3+htf=on");
    private void addFilterVariants(){if(!filterVariants)return;for(int frame:Plan.FRAMES)for(int side:new int[]{1,-1})for(String f:FILTERS){String base=Plan.base(Family.EMA50_CROSS,side,frame,2);String id=base+"+"+f;if(plans.stream().noneMatch(p->p.id().equals(id)))plans.add(Plan.parse(id));if(off.contains(base))off.add(id);}}
    private static String text(Environment e, String k, String d) { var v = e.getProperty("commodity.lab." + k); return v == null || v.isBlank() ? d : v.trim(); }
    private static List<String> list(Environment e, String k) { return Arrays.stream(text(e, k, "").split(",")).map(String::trim).filter(x -> !x.isEmpty()).toList(); }
    private double num(Environment e, String k, double d, double lo, double hi) {
        var v = text(e, k, "" + d); try { double x = Double.parseDouble(v); if (x >= lo && x <= hi) return x; } catch (NumberFormatException ignored) { } problems.add("commodity.lab." + k + ": \"" + v + "\" is not allowed; " + d + " is used"); return d;
    }
    private boolean yes(Environment e, String k, boolean d) { var v = text(e, k, "" + d).toLowerCase(Locale.ROOT); if (v.equals("true") || v.equals("false")) return v.equals("true"); problems.add("commodity.lab." + k + ": \"" + v + "\" must be true or false; switched off to be safe"); return false; }
}
