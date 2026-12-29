package com.marketai.flow;

import com.marketai.strategy.ShadowTracker;
import com.marketai.audit.Candles;
import java.time.Instant;
import java.util.*;

/** Research only: one common simulated fill for both filter policies. */
public final class FlowResearch {
    private FlowResearch() {}
    public static final String PREFIX = "Lab: Flow research ", PAIR = PREFIX + "paired", THREE = PREFIX + "THREE_OF_FIVE", VERSION = "flow-research-v3"; // v3: buying and selling is judged on the last minutes, so its numbers do not mix with those of v2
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
            case "THREE_OF_FIVE", "THREE_OF_FIVE_5M", "ROLLING_FOUR_OF_FIVE", "FOUR_OF_FIVE_15S", "FOUR_OF_FIVE_30S", "FOUR_OF_FIVE_45S", "FOUR_OF_FIVE_DEPTH" -> {distance=1.3*range;reward=1.6;minutes=8;family="RETEST";}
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
    /** The three-of-five rule looking for its own trades: no setup of the normal scalper is needed. The signs must pass (FlowScalper.threeBlocker) and the index itself must have moved that way since the last look. */
    public static Idea three(Point prev, Point cur, FlowBoard.EntryFlow e, double range) { return own(FlowRule.THREE, prev, cur, e, range); }
    /** The same for every rule that looks for trades of its own. Null = no trade. */
    public static Idea own(FlowRule rule, Point prev, Point cur, FlowBoard.EntryFlow e, double range) {
        if (prev == null || cur == null || !(range > 0) || !prev.at().isBefore(cur.at()) || prev.at().plusSeconds(150).isBefore(cur.at())) return null;
        for (boolean put : new boolean[]{false, true}) if (rule.judge(e, put).ok() && (cur.price() - prev.price()) * (put ? -1 : 1) > .2 * range) return new Idea(rule.id, put);
        return null;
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
    /** Every rule on trial counts its own version, so changing one never mixes its old and new trades and never touches the others. */
    public static String version(String strategy) { var r = FlowRule.of(strategy); return r == null || r.version == null ? VERSION : r.version; }
    public static boolean eligible(ShadowTracker.Shadow s) {
        return ShadowTracker.verified(s) && research(s.strategy) && version(s.strategy).equals(s.version) && s.closed!=null && s.created!=null && s.facts!=null && !s.borrowedPremium && ("APPROVED".equals(s.riskStatus) || s.paperLimit || s.paperHours) && !ShadowTracker.overBudget(s) && s.riskScale==1 && s.quantity>0 && s.entry>s.premiumStop && s.premiumStop>0 && ShadowTracker.netInr(s)!=null && Double.isFinite(ShadowTracker.netR(s));
    }
    private static boolean is(ShadowTracker.Shadow s,String fact){return Double.valueOf(1).equals(s.facts.get(fact));}
    /** One rule on one list of trades. All numbers are for the whole list; the ones that start with known leave out the setups the rule could not judge for lack of data. */
    private static Map<String,Object> policy(String name, List<ShadowTracker.Shadow> all, java.util.function.Predicate<ShadowTracker.Shadow> takes, java.util.function.Predicate<ShadowTracker.Shadow> blind) {
        double net=0,base=0,knownBase=0,avoided=0,missed=0,blindAvoided=0,blindMissed=0;int n=0,won=0,noData=0,refused=0,missedWins=0;
        for(var s:all){double r=ShadowTracker.netR(s);base+=r;boolean no=!takes.test(s),dark=no&&blind.test(s);if(!dark)knownBase+=r;
            if(!no){n++;net+=r;if(r>0)won++;}else{if(dark)noData++;else refused++;if(r<0){avoided-=r;if(dark)blindAvoided-=r;}else if(r>0){missed+=r;missedWins++;if(dark)blindMissed+=r;}}}
        var m=new LinkedHashMap<String,Object>();m.put("name",name);m.put("setups",all.size());m.put("known",all.size()-noData);m.put("taken",n);m.put("won",won);m.put("noData",noData);m.put("refused",refused);m.put("netR",net);m.put("meanR",n==0?null:net/n);m.put("perSetupR",all.isEmpty()?null:net/all.size());
        m.put("everySetupR",base);m.put("knownEverySetupR",knownBase);m.put("avoidedLossR",avoided);m.put("missedGainR",missed);m.put("missedWins",missedWins);m.put("knownAvoidedLossR",avoided-blindAvoided);m.put("knownMissedGainR",missed-blindMissed);return m;
    }
    /** Verified and inside the budget, whatever the version: for the history, which never mixes versions. */
    static boolean counted(ShadowTracker.Shadow s) { return s.strategy != null && (research(s.strategy) || com.marketai.ai.AiTrader.FLOW_SCALP.equals(s.strategy)) && "CLOSED".equals(s.status) && ShadowTracker.verified(s) && !ShadowTracker.overBudget(s) && !s.borrowedPremium && ShadowTracker.netInr(s) != null; }
    /** One line for every strategy, version and set of settings, with its own first and last day. Never added up. */
    public static List<Map<String,Object>> records(List<ShadowTracker.Shadow> closed, List<ShadowTracker.Sum> archive) {
        var all=new LinkedHashMap<String,ShadowTracker.Sum>();
        for(var a:archive){var x=new ShadowTracker.Sum();x.strategy=a.strategy;x.version=a.version;x.configId=a.configId;x.trades=a.trades;x.won=a.won;x.netInr=a.netInr;x.netR=a.netR;x.from=a.from;x.to=a.to;all.put(a.strategy+"|"+a.version+"|"+a.configId,x);}
        for(var s:closed)if(counted(s))all.computeIfAbsent(s.strategy+"|"+s.version+"|"+s.configId,k->{var x=new ShadowTracker.Sum();x.strategy=s.strategy;x.version=s.version;x.configId=s.configId;return x;}).add(s);
        return all.values().stream().filter(x->x.trades>0&&(research(x.strategy)||com.marketai.ai.AiTrader.FLOW_SCALP.equals(x.strategy))).sorted(Comparator.comparing((ShadowTracker.Sum x)->x.to,Comparator.nullsFirst(Comparator.naturalOrder())).reversed()).map(x->{var m=new LinkedHashMap<String,Object>();var r=FlowRule.of(x.strategy);m.put("rule",r!=null?r.label:PAIR.equals(x.strategy)?"Same-setup comparison":x.strategy.substring(PREFIX.length()));m.put("version",x.version);m.put("config",x.configId==null?FlowConfigs.BEFORE:x.configId);m.put("from",x.from==null?null:Candles.day(x.from).toString());m.put("to",x.to==null?null:Candles.day(x.to).toString());m.put("trades",x.trades);m.put("won",x.won);m.put("netInr",x.netInr);m.put("netR",x.netR);m.put("meanR",x.netR/x.trades);return (Map<String,Object>)m;}).toList();
    }
    /** Money tied up and money at risk of the open paper trades: per strategy, per index and direction, and together. */
    public static Map<String,Object> exposure(List<ShadowTracker.Shadow> open, double capital, Double paperCapital) {
        class Part{int n;double money,risk;void add(double a,double b){n++;money+=a;risk+=b;}Map<String,Object> view(){return Map.of("trades",n,"money",money,"risk",risk);}}
        var by=new TreeMap<String,Part>();var side=new TreeMap<String,Part>();var total=new Part();var options=new HashMap<String,Set<String>>();int unknown=0;
        for(var s:open){double money=s.entry*s.quantity,risk=(s.entry-s.premiumStop)*s.quantity;if(s.sellKey!=null||!(money>0)||!(s.premiumStop>0)||!(risk>0)){unknown++;continue;}
            var r=FlowRule.of(s.strategy);by.computeIfAbsent(r!=null?"Order flow: "+r.label:PAIR.equals(s.strategy)?"Order flow: same-setup comparison":s.strategy.startsWith(PREFIX)?"Order flow: "+s.strategy.substring(PREFIX.length()):s.strategy,k->new Part()).add(money,risk);
            side.computeIfAbsent(s.underlyingSymbol+("PE".equals(s.direction)?" falling":" rising"),k->new Part()).add(money,risk);total.add(money,risk);options.computeIfAbsent(s.optionKey,k->new HashSet<>()).add(s.strategy);}
        var m=new LinkedHashMap<String,Object>();var a=new LinkedHashMap<String,Object>();by.forEach((k,v)->a.put(k,v.view()));var b=new LinkedHashMap<String,Object>();side.forEach((k,v)->b.put(k,v.view()));
        m.put("strategies",a);m.put("sides",b);m.put("total",total.view());m.put("sameOption",options.values().stream().filter(x->x.size()>1).count());m.put("notCounted",unknown);m.put("capital",capital);m.put("paperCapital",paperCapital);return m;
    }
    /** The same signal, the same moment, the same signs, and only the purchase differs: whole order book against best price. */
    private static Map<String,Object> purchase(List<ShadowTracker.Shadow> rows) {
        java.util.function.Function<FlowRule,Map<String,ShadowTracker.Shadow>> of=rule->{var m=new HashMap<String,ShadowTracker.Shadow>();for(var s:rows)if(rule.strategy().equals(s.strategy)&&s.facts.get("oppAt")!=null)m.put(s.underlyingKey+"|"+s.direction+"|"+s.facts.get("oppAt"),s);return m;};
        var deep=of.apply(FlowRule.DEPTH);var best=of.apply(FlowRule.FRESH45);int both=0,onlyDeep=0,onlyBest=0;double d=0,b=0,extra=0;
        for(var e:deep.entrySet()){double r=ShadowTracker.netR(e.getValue());var o=best.get(e.getKey());if(o!=null){both++;d+=r;b+=ShadowTracker.netR(o);}else{onlyDeep++;extra+=r;}}for(var k:best.keySet())if(!deep.containsKey(k))onlyBest++;
        var m=new LinkedHashMap<String,Object>();m.put("both",both);m.put("bookR",d);m.put("bestR",b);m.put("onlyBook",onlyDeep);m.put("onlyBookR",extra);m.put("onlyBest",onlyBest);return m;
    }
    public static Map<String,Object> report(List<ShadowTracker.Shadow> closed) { return report(closed, null); }
    /** config = only trades made under this set of settings, so every rule is measured on the same setups in the same time; null = all. */
    public static Map<String,Object> report(List<ShadowTracker.Shadow> closed, String config) {
        var rows=closed.stream().filter(s->config==null||config.equals(s.configId)).filter(FlowResearch::eligible).sorted(Comparator.comparing(s->s.created)).toList();
        var pairs=rows.stream().filter(s->PAIR.equals(s.strategy)&&s.facts.containsKey("pairAccepted")).toList();
        var m=new LinkedHashMap<String,Object>(); double base=0, filtered=0, avoided=0, missed=0; int accepted=0;
        for(var s:pairs){double r=ShadowTracker.netR(s);base+=r;if(s.facts.get("pairAccepted")==1){filtered+=r;accepted++;}else if(r<0)avoided-=r;else missed+=r;}
        m.put("pairs",pairs.size());m.put("accepted",accepted);m.put("baselineR",base);m.put("filteredR",filtered);m.put("avoidedLossR",avoided);m.put("missedGainR",missed);
        // every rule on the same trades and the same fill. A setup whose order flow was unknown stays in: a rule that cannot see trades nothing, and that costs or saves money too
        var all=new ArrayList<Map<String,Object>>(); all.add(policy("Every setup",pairs,s->true,s->false)); for(var rule:FlowRule.values())if(rule.taken!=null){var own=pairs.stream().filter(s->s.facts.containsKey(rule.taken)).toList();all.add(policy(rule.label,own,s->is(s,rule.taken),s->is(s,rule.noData)||rule.tradeSeconds==0&&Double.valueOf(0).equals(s.facts.get("pairFlowOk"))));}
        m.put("compare",all); long blind=pairs.stream().filter(s->!is(s,"pairFlowOk")).count(); m.put("unknown",blind); m.put("availablePct",pairs.isEmpty()?null:(pairs.size()-blind)*100.0/pairs.size());
        var own=new ArrayList<Map<String,Object>>(); for(var rule:FlowRule.values())if(rule!=FlowRule.STRICT){var mine=rows.stream().filter(s->rule.strategy().equals(s.strategy)).toList();var x=policy(rule.label,mine,s->true,s->false);x.put("alsoStrict",mine.stream().filter(s->is(s,"strictToo")).count());x.put("degraded",mine.stream().filter(s->is(s,"flowDegraded")).count());own.add(x);} m.put("own",own); m.put("purchase",purchase(rows)); m.put("config",config); m.put("from",rows.isEmpty()?null:Candles.day(rows.get(0).created).toString()); m.put("to",rows.isEmpty()?null:Candles.day(rows.get(rows.size()-1).created).toString());
        var groups=new TreeMap<String,List<ShadowTracker.Shadow>>();for(var s:rows)if(!PAIR.equals(s.strategy))groups.computeIfAbsent(s.strategy+" / "+s.underlyingSymbol,k->new ArrayList<>()).add(s);
        var stats=new TreeMap<String,Object>();groups.forEach((k,v)->{double equity=0,peak=0,dd=0;int streak=0,maxStreak=0,wins=0;for(var s:v){double r=ShadowTracker.netR(s);equity+=r;peak=Math.max(peak,equity);dd=Math.max(dd,peak-equity);if(r<0){streak++;maxStreak=Math.max(maxStreak,streak);}else{streak=0;if(r>0)wins++;}}stats.put(k,Map.of("trades",v.size(),"meanR",equity/v.size(),"netR",equity,"drawdownR",dd,"lossStreak",maxStreak,"wins",wins));});m.put("strategies",stats);
        m.put("status","RESEARCH_ONLY");return m;
    }
}
