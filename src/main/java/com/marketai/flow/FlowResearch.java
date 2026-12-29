package com.marketai.flow;

import com.marketai.strategy.ShadowTracker;
import com.marketai.audit.Candles;
import java.time.Instant;
import java.util.*;

/** Research only: one common simulated fill for both filter policies. */
public final class FlowResearch {
    private FlowResearch() {}
    public static final String PREFIX = "Lab: Flow research ", PAIR = PREFIX + "paired", VERSION = "flow-research-v2";
    public static boolean research(String name) { return name != null && name.startsWith(PREFIX); }
    public record Point(Instant at, double price, Double delta, FlowSigns.Flow flow) {}
    public record Idea(String name, boolean put) {}
    public record Risk(String family, double stop, double target, int minutes, double score) {}
    public static Risk risk(Idea idea, Point cur, Point prev, double range, List<Zones.Zone> zones, boolean expiry) {
        if (!(range > 0) || !Double.isFinite(range) || cur == null || prev == null || cur.flow()==null || cur.delta()==null) return null;
        int d=idea.put()?-1:1; double price=cur.price(), distance=1.4*range, reward=1.6; int minutes=9;
        String family="OTHER";
        switch(idea.name()) {
            case "ORDER_BLOCK_RETEST", "LIQUIDITY_SWEEP" -> {
                var z=Zones.nearest(zones,!idea.put(),price,2*range); if(z==null)return null;
                double edge=idea.put()?z.high():z.low();
                if(idea.name().equals("LIQUIDITY_SWEEP")) edge=idea.put()?Math.max(edge,prev.price()):Math.min(edge,prev.price());
                distance=d*(price-edge)+.2*range; reward=idea.name().equals("LIQUIDITY_SWEEP")?2:1.8; minutes=idea.name().equals("LIQUIDITY_SWEEP")?10:12; family="RETEST";
            }
            case "FLOW_MOMENTUM" -> {distance=1.2*range;reward=1.8;minutes=6;family="BREAKOUT";}
            case "POC_BREAKOUT" -> {distance=1.3*range;reward=1.8;minutes=8;family="BREAKOUT";}
            case "VWAP_FLOW_RECLAIM" -> {distance=d*(price-prev.price())+.6*range;reward=1.7;minutes=10;family="RETEST";}
            case "CVD_DIVERGENCE", "FLOW_REVERSAL", "FLOW_ABSORPTION" -> {distance=d*(price-prev.price())+.5*range;reward=idea.name().equals("FLOW_ABSORPTION")?1.7:1.6;minutes=idea.name().equals("FLOW_REVERSAL")?8:idea.name().equals("FLOW_ABSORPTION")?12:10;family="RANGE";}
            default -> {return null;}
        }
        if(!Double.isFinite(distance)||distance<=0||distance>2.8*range)return null;
        distance=Math.max(.8*range,distance);
        int agree=idea.put()?cur.flow().down():cur.flow().up();
        double score=Math.min(.95,.40+.06*agree+.04*FlowScalper.groups(cur.flow(),idea.put())+.04*Math.min(1,Math.abs(cur.delta())));
        if(expiry){if(agree<4||Math.abs(cur.delta())<.25)return null;minutes=Math.min(minutes,6);}
        return new Risk(family,price-d*distance,price+d*distance*reward,minutes,score);
    }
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
            if(move && Math.abs(prev.price()-old.price())<.2*range && prev.delta()*d<-.45 && cur.delta()*d>.30 && (cur.price()-old.price())*d>.15*range) out.add(new Idea("FLOW_ABSORPTION",d<0));
            for(var z:zones) if(z.buy()==(d>0) && z.quality()>=60) {
                double edge=d>0?z.high():z.low(), far=d>0?z.low():z.high();
                if(move && (old.price()-edge)*d>0 && prev.price()>=z.low() && prev.price()<=z.high() && (cur.price()-edge)*d>0) {out.add(new Idea("ORDER_BLOCK_RETEST",d<0));break;}
                if(move && (old.price()-far)*d>0 && (prev.price()-far)*d<-.1*range && (cur.price()-edge)*d>.1*range && prev.delta()*d<-.15 && cur.delta()*d>.25) {out.add(new Idea("LIQUIDITY_SWEEP",d<0));break;}
            }
        }
        return out.stream().distinct().toList();
    }
    public static List<Idea> ideas(List<Point> history, double range, List<Zones.Zone> zones) {
        if(history.size()<3)return List.of();
        int n=history.size();var cur=history.get(n-1);var prev=history.get(n-2);
        var out=new ArrayList<>(ideas(history.get(n-3),prev,cur,range,zones));
        // Divergence needs a longer observed window, not just three adjacent samples.
        out.removeIf(i->i.name().equals("CVD_DIVERGENCE"));
        for(var old:history){long age=java.time.Duration.between(old.at(),prev.at()).toSeconds();
            if(age>=120&&age<=180&&Candles.day(old.at()).equals(Candles.day(cur.at())))
                for(var idea:ideas(old,prev,cur,range,zones))if(idea.name().equals("CVD_DIVERGENCE"))out.add(idea);
        }
        return out.stream().distinct().toList();
    }
    public static boolean eligible(ShadowTracker.Shadow s) {
        return ShadowTracker.verified(s) && research(s.strategy) && VERSION.equals(s.version) && s.closed!=null && s.created!=null && s.facts!=null && !s.borrowedPremium && ("APPROVED".equals(s.riskStatus) || s.paperLimit || s.paperHours) && !ShadowTracker.overBudget(s) && s.riskScale==1 && s.quantity>0 && s.entry>s.premiumStop && s.premiumStop>0 && ShadowTracker.netInr(s)!=null && Double.isFinite(ShadowTracker.netR(s));
    }
    public static Map<String,Object> report(List<ShadowTracker.Shadow> closed) {
        var rows=closed.stream().filter(FlowResearch::eligible).sorted(Comparator.comparing(s->s.created)).toList();
        var pairs=rows.stream().filter(s->PAIR.equals(s.strategy)&&s.facts.containsKey("pairAccepted")).toList();
        var m=new LinkedHashMap<String,Object>(); double base=0, filtered=0, avoided=0, missed=0; int accepted=0;
        for(var s:pairs){double r=ShadowTracker.netR(s);base+=r;if(s.facts.get("pairAccepted")==1){filtered+=r;accepted++;}else if(r<0)avoided-=r;else missed+=r;}
        m.put("pairs",pairs.size());m.put("accepted",accepted);m.put("baselineR",base);m.put("filteredR",filtered);m.put("avoidedLossR",avoided);m.put("missedGainR",missed);
        var groups=new TreeMap<String,List<ShadowTracker.Shadow>>();for(var s:rows)if(!PAIR.equals(s.strategy))groups.computeIfAbsent(s.strategy+" / "+s.underlyingSymbol,k->new ArrayList<>()).add(s);
        var stats=new TreeMap<String,Object>();groups.forEach((k,v)->{double equity=0,peak=0,dd=0;int streak=0,maxStreak=0,wins=0;for(var s:v){double r=ShadowTracker.netR(s);equity+=r;peak=Math.max(peak,equity);dd=Math.max(dd,peak-equity);if(r<0){streak++;maxStreak=Math.max(maxStreak,streak);}else{streak=0;if(r>0)wins++;}}stats.put(k,Map.of("trades",v.size(),"meanR",equity/v.size(),"netR",equity,"drawdownR",dd,"lossStreak",maxStreak,"wins",wins));});m.put("strategies",stats);
        m.put("status","RESEARCH_ONLY");return m;
    }
}
