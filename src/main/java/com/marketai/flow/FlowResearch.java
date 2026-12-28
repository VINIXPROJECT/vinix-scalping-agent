package com.marketai.flow;

import com.marketai.strategy.ShadowTracker;
import com.marketai.audit.Candles;
import java.time.Instant;
import java.util.*;

/** Research only: one common simulated fill for both filter policies. */
public final class FlowResearch {
    private FlowResearch() {}
    public static final String PREFIX = "Lab: Flow research ", PAIR = PREFIX + "paired", VERSION = "flow-research-v1";
    public static boolean research(String name) { return name != null && name.startsWith(PREFIX); }
    public record Point(Instant at, double price, Double delta, FlowSigns.Flow flow) {}
    public record Idea(String name, boolean put) {}
    static int sign(Point p, String name) { return p.flow().signs().stream().filter(s -> name.equals(s.name())).mapToInt(FlowSigns.Sign::dir).findFirst().orElse(0); }
    /** Conservative candidate rules, not calibrated probabilities. Price is spot; flow is futures. */
    public static List<Idea> ideas(Point old, Point prev, Point cur, double range, List<Zones.Zone> zones) {
        if (old == null || prev == null || cur == null || !(range > 0) || old.delta()==null || prev.delta()==null || cur.delta()==null || !Candles.day(old.at()).equals(Candles.day(cur.at())) || old.at().plusSeconds(240).isBefore(cur.at()) || !old.at().isBefore(prev.at()) || !prev.at().isBefore(cur.at())) return List.of();
        var out = new ArrayList<Idea>();
        for (int d : new int[]{1,-1}) {
            if (cur.delta()*d < .15 || FlowScalper.groups(cur.flow(), d<0)<2) continue;
            boolean move=(cur.price()-prev.price())*d > .2*range;
            if(move && prev.delta()*d>.15 && (prev.price()-old.price())*d>0) out.add(new Idea("FLOW_MOMENTUM",d<0));
            if(move && prev.delta()*d<-.15) out.add(new Idea("FLOW_REVERSAL",d<0));
            if(move && sign(prev,"average price")*d<=0 && sign(cur,"average price")==d) out.add(new Idea("VWAP_FLOW_RECLAIM",d<0));
            if(move && sign(prev,"busiest price")*d<=0 && sign(cur,"busiest price")==d) out.add(new Idea("POC_BREAKOUT",d<0));
            if(move && (prev.price()-old.price())*d<-.3*range && (prev.delta()-old.delta())*d>.2) out.add(new Idea("CVD_DIVERGENCE",d<0));
            if(move && Math.abs(prev.price()-old.price())<.2*range && prev.delta()*d<-.35) out.add(new Idea("FLOW_ABSORPTION",d<0));
            for(var z:zones) if(z.buy()==(d>0) && z.quality()>=60) {
                double edge=d>0?z.high():z.low(), far=d>0?z.low():z.high();
                if(move && (old.price()-edge)*d>0 && prev.price()>=z.low() && prev.price()<=z.high() && (cur.price()-edge)*d>0) {out.add(new Idea("ORDER_BLOCK_RETEST",d<0));break;}
                if(move && (old.price()-far)*d>0 && (prev.price()-far)*d<0 && (cur.price()-far)*d>0) {out.add(new Idea("LIQUIDITY_SWEEP",d<0));break;}
            }
        }
        return out.stream().distinct().toList();
    }
    public static boolean eligible(ShadowTracker.Shadow s) {
        return research(s.strategy) && VERSION.equals(s.version) && s.closed!=null && s.created!=null && s.facts!=null && !s.borrowedPremium && ("APPROVED".equals(s.riskStatus) || s.paperLimit || s.paperHours) && !ShadowTracker.overBudget(s) && s.riskScale==1 && s.quantity>0 && s.entry>s.premiumStop && s.premiumStop>0 && ShadowTracker.netInr(s)!=null && Double.isFinite(ShadowTracker.netR(s));
    }
    public static Map<String,Object> report(List<ShadowTracker.Shadow> closed) {
        var rows=closed.stream().filter(FlowResearch::eligible).sorted(Comparator.comparing(s->s.created)).toList();
        var pairs=rows.stream().filter(s->PAIR.equals(s.strategy)&&s.facts.containsKey("pairAccepted")).toList();
        var m=new LinkedHashMap<String,Object>(); double base=0, filtered=0, avoided=0, missed=0; int accepted=0;
        for(var s:pairs){double r=ShadowTracker.netR(s);base+=r;if(s.facts.get("pairAccepted")==1){filtered+=r;accepted++;}else if(r<0)avoided-=r;else missed+=r;}
        m.put("pairs",pairs.size());m.put("accepted",accepted);m.put("baselineR",base);m.put("filteredR",filtered);m.put("avoidedLossR",avoided);m.put("missedGainR",missed);
        var groups=new TreeMap<String,List<ShadowTracker.Shadow>>();for(var s:rows)if(!PAIR.equals(s.strategy))groups.computeIfAbsent(s.strategy+" / "+s.underlyingSymbol,k->new ArrayList<>()).add(s);
        var stats=new TreeMap<String,Object>();groups.forEach((k,v)->stats.put(k,Map.of("trades",v.size(),"meanR",v.stream().mapToDouble(ShadowTracker::netR).average().orElse(0))));m.put("strategies",stats);
        m.put("status","RESEARCH_ONLY");return m;
    }
}
