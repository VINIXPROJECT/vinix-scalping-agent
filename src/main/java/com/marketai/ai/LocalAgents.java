package com.marketai.ai;

import java.util.*;

/** Pure local agents: fixed rules in Java, no AI call. Scores count evidence; they are not chances of winning. */
public final class LocalAgents {
    private LocalAgents() {}
    public static final String VERSION = "local-v4"; // v4: one option-price rule per kind of trade, and older breaks need a strong candle too. local-v3 goes on on paper (LocalRules.OLD)
    static double n(Map<?,?> m, String k) { return m.get(k) instanceof Number x && Double.isFinite(x.doubleValue()) ? x.doubleValue() : Double.NaN; }
    static Map<?,?> map(Object o) { return o instanceof Map<?,?> m ? m : Map.of(); }
    static List<?> list(Object o) { return o instanceof List<?> l ? l : List.of(); }
    static ScalpAi.Decision skip(String code, String why) { return new ScalpAi.Decision(false,0,"",Double.NaN,Double.NaN,0,"LOCAL: "+why,false,code); }

    /**
     * One look of the local scalper: which setups are there (LocalStrategySelector), is there an option that confirms it (LocalOptionRanker), then buy, wait or skip.
     * confidence carries the rule score / 100 so the shared checks can read it; it is not a chance of winning. A skipped setup keeps its levels, so the skip can be followed.
     */
    public static ScalpAi.Decision scalp(Map<String,Object> d, boolean puts) { return scalp(d,puts,LocalRules.NOW); }
    public static ScalpAi.Decision scalp(Map<String,Object> d, boolean puts, LocalRules rules) {
        var waited=map(d.get("waitedFor"));
        ScalpAi.Decision skipped=null, waiting=null;
        for (var s : LocalStrategySelector.evaluate(d, puts, rules)) {
            boolean turn=ScalpAi.RECLAIM.equals(s.family())||ScalpAi.REJECTION.equals(s.family());
            if (s.status()==LocalStrategySelector.Status.READY) {
                var o=LocalOptionRanker.best(d,s.put(),s.family(),s.minutes(),rules);
                if (o.option()==null) { if (skipped==null) skipped=not(d,s,"PREMIUM_NOT_CONFIRMING",s.why()+", but "+o.refusal()); continue; }
                return new ScalpAi.Decision(true,s.score()/100.0,(String)o.option().get("id"),s.stop(),s.target(),s.minutes(),
                        "LOCAL "+name(s)+": "+s.why()+" (rule score "+s.score()+" of 100, not a chance of winning)",s.put(),null,turn?s.family():null,false,Double.NaN,0,turn?null:s.family());
            }
            if (s.status()==LocalStrategySelector.Status.WAIT && waiting==null && waited.isEmpty())
                waiting=new ScalpAi.Decision(false,0,"",Double.NaN,Double.NaN,0,"LOCAL "+name(s)+": "+s.why(),s.put(),null,null,true,s.trigger(),8,s.family());
            if (s.status()==LocalStrategySelector.Status.NO && skipped==null && Double.isFinite(s.stop())) skipped=not(d,s,s.code(),s.why());
        }
        if (waiting!=null) return waiting;
        if (skipped!=null) return skipped;
        var first=LocalStrategySelector.evaluate(d,puts,rules).get(0);
        return new ScalpAi.Decision(false,0,"",Double.NaN,Double.NaN,0,"LOCAL: "+first.why(),first.put(),first.code()==null?"NO_CONFIRMATION":first.code(),null);
    }
    static String name(LocalStrategySelector.Setup s) { return com.marketai.strategy.ScalpFamily.rules(s.family()).label().toLowerCase(Locale.ROOT)+(s.put()?" put":" call"); }
    /** A skip that still says which trade was left out: levels, side and kind, for the follow-up of skipped trades. */
    private static ScalpAi.Decision not(Map<String,Object> d, LocalStrategySelector.Setup s, String code, String why) {
        return new ScalpAi.Decision(false,s.score()/100.0,"",s.stop(),s.target(),s.minutes(),"LOCAL "+name(s)+": "+why,s.put(),code,null,false,Double.NaN,0,s.family());
    }
    static double hunterScore(Map<?,?> c) {
        double entry=n(c,"entry"), risk=entry-n(c,"premiumStop"), reward=n(c,"premiumTarget")-entry, strength=n(c,"strengthAtr");
        return risk>0 && reward>0 && Double.isFinite(strength)?reward/risk+Math.min(3,strength):Double.NEGATIVE_INFINITY;
    }
    static boolean exit(Map<String,Object> d) {
        var p=map(d.get("position")); double spot=n(p,"underlyingNow"), e9=n(d,"ema9"), e20=n(d,"ema20"), vw=n(d,"vwap");
        String dir=String.valueOf(p.get("direction"));
        return n(p,"minutesHeld")>=3 && n(p,"optionChangePct")<0 && (dir.startsWith("CE ")?spot<vw&&spot<e9&&e9<e20:dir.startsWith("PE ")&&spot>vw&&spot>e9&&e9>e20);
    }
}
