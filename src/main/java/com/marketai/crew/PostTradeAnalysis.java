package com.marketai.crew;

import com.marketai.audit.Candles;
import com.marketai.audit.CostModel;
import com.marketai.strategy.ShadowTracker;
import com.marketai.commodity.PaperTrade;
import java.time.*;
import java.util.*;

/** Evidence, not causal attribution. Unobserved metrics are null; hypotheses never change a rule. */
public final class PostTradeAnalysis {
    private PostTradeAnalysis(){}
    public record Finding(String category,String confidence,String evidence){}
    public record Review(String id,String instrument,String strategy,String version,String family,String regime,String direction,Instant opened,Instant closed,
                         String outcome,String quality,Double netInr,Double netR,Double underlyingMfeR,Double underlyingMaeR,Double premiumMfeR,Double premiumMaeR,
                         Double costs,Double plannedLoss,Double actualLoss,Map<String,Double> entryFacts,Map<String,Double> exitFacts,List<Finding> findings){}
    private static Double finite(double d){return Double.isFinite(d)?d:null;}
    private static boolean positive(Double d){return d!=null&&Double.isFinite(d)&&d>0;}
    private static void finding(List<Finding> f,String category,String confidence,String evidence){f.add(new Finding(category,confidence,evidence));}
    private static String fmt(double x){return String.format(Locale.ROOT,"%.2f",x);}
    private static Map<String,Double> clean(Map<String,Double> source){var m=new LinkedHashMap<String,Double>();if(source!=null)source.forEach((k,v)->{if(v!=null&&Double.isFinite(v))m.put(k,v);});return m;}
    public static Review index(ShadowTracker.Shadow s,List<ShadowTracker.Shadow> history){
        var f=new ArrayList<Finding>();var facts=clean(s.facts);var end=new LinkedHashMap<String,Double>();
        if(s.entry>0)facts.put("entryPremium",s.entry);if(s.underlyingEntry>0)facts.put("entryUnderlying",s.underlyingEntry);if(s.underlyingStop>0)facts.put("underlyingStop",s.underlyingStop);if(s.underlyingTarget>0)facts.put("underlyingTarget",s.underlyingTarget);if(positive(s.ivAtEntry))facts.put("entryIv",s.ivAtEntry);if(positive(s.thetaPerMinute))facts.put("entryThetaPerMinute",s.thetaPerMinute);
        var out=s.asTradedOutcome==null?s.outcome:s.asTradedOutcome;var closed=s.actualExitAt==null?s.closed:s.actualExitAt;
        boolean observed=s.asTradedKnown&&Double.isFinite(s.asTradedPnlInr)&&s.asTradedExit>0&&!s.borrowedPremium&&(s.actualExitAt!=null||ShadowTracker.verified(s));
        Double net=observed?s.asTradedPnlInr:null,r=ContributionReport.optionR(s);double risk=Math.abs(s.underlyingEntry-s.underlyingStop),pr=s.entry-s.premiumStop;
        int side="PE".equals(s.direction)?-1:1;
        Double mfe=risk>0&&positive(s.actualBestUnderlying)?Math.max(0,side*(s.actualBestUnderlying-s.underlyingEntry)/risk):null;
        Double mae=risk>0&&positive(s.actualWorstUnderlying)?Math.max(0,side*(s.underlyingEntry-s.actualWorstUnderlying)/risk):null;
        Double pmfe=pr>0&&positive(s.bestPremiumBid)?Math.max(0,(s.bestPremiumBid-s.entry)/pr):null;
        Double pmae=pr>0&&positive(s.worstPremiumBid)?Math.max(0,(s.entry-s.worstPremiumBid)/pr):null;
        Double costs=observed&&s.quantity>0&&s.optionKey!=null?finite(CostModel.forKey(s.optionKey).roundTrip(s.entry,s.asTradedExit,s.quantity)*s.riskScale):null;
        Double planned=pr>0&&s.quantity>0&&s.optionKey!=null?finite((pr*s.quantity+CostModel.forKey(s.optionKey).roundTrip(s.entry,s.premiumStop,s.quantity))*s.riskScale):null;
        if(positive(s.actualUnderlyingExit))end.put("underlying",s.actualUnderlyingExit);if(positive(s.actualExitIv))end.put("iv",s.actualExitIv);if(observed)end.put("premium",s.asTradedExit);
        if(s.actualExitAt!=null&&s.created!=null)end.put("heldMinutes",Math.max(0,Duration.between(s.created,s.actualExitAt).toSeconds()/60.0));
        if(s.unseenSeconds>0)end.put("maxUnderlyingGapSeconds",s.unseenSeconds);
        if((s.exitStale&&s.actualExitAt==null)||!observed||s.unseenSeconds>60||s.borrowedPremium)finding(f,"Data failure","OBSERVED","Quote unavailable/estimated, borrowed premium, or underlying gap; do not use this outcome as verified evidence.");
        if(net!=null&&net<0){
            boolean stopped=out!=null&&out.toLowerCase(Locale.ROOT).contains("stop");
            if(stopped&&"BREAKOUT".equals(s.family)&&positive(s.actualUnderlyingExit)&&side*(s.actualUnderlyingExit-s.underlyingEntry)<0)finding(f,"False breakout","HYPOTHESIS","Breakout trade stopped after the index moved against entry; the broken level itself must be checked.");
            if(stopped&&s.afterStopSeen&&s.rightAfterStop)finding(f,"Stop too tight","HYPOTHESIS","Underlying reached original target after the stop within the existing follow-up window; later option P&L is not established.");
            if(stopped&&mae!=null&&mae>=1&&mfe!=null&&mfe<.2)finding(f,"Wrong market regime","HYPOTHESIS","Little favourable index movement before stop; review regime "+Objects.toString(s.regime,"unknown")+". Not proof of misclassification.");
            if(positive(s.actualUnderlyingExit)&&side*(s.actualUnderlyingExit-s.underlyingEntry)>0&&s.asTradedExit<=s.entry)finding(f,"Weak option momentum","OBSERVED","Underlying moved favourably but executable option premium did not rise.");
            if(costs!=null&&s.asTradedExit>=s.entry)finding(f,"Execution cost","OBSERVED","Non-negative gross premium movement, but net loss after estimated round-trip costs of INR "+fmt(costs)+".");
            if(planned!=null&&-net>planned+.01)finding(f,"Execution cost","OBSERVED","Actual net loss exceeded planned stop loss by INR "+fmt(-net-planned)+"; inspect adverse price movement and costs.");
            if(positive(s.ivAtEntry)&&positive(s.actualExitIv)&&s.actualExitIv<s.ivAtEntry)finding(f,"Volatility contraction","OBSERVED","IV fell from "+fmt(s.ivAtEntry)+" to "+fmt(s.actualExitIv)+"; contribution to loss not isolated.");
            if(positive(s.thetaPerMinute)&&end.containsKey("heldMinutes"))finding(f,"Time decay","HYPOTHESIS","Entry theta per minute "+fmt(s.thetaPerMinute)+", held "+fmt(end.get("heldMinutes"))+" minutes; theta is not measured realised decay.");
            Double ext=facts.get("extension");if(ext!=null&&ext>1.5)finding(f,"Late entry","HYPOTHESIS","Entry extension "+fmt(ext)+" normal ranges; review signal timing.");
            if("RANGE".equals(s.family)&&s.created!=null&&risk>0){long prior=history.stream().filter(p->p!=s&&p.created!=null&&p.created.isBefore(s.created)&&p.actualExitAt!=null&&p.actualExitAt.isBefore(s.created)&&Duration.between(p.actualExitAt,s.created).toMinutes()<=30&&Objects.equals(p.strategy,s.strategy)&&Objects.equals(p.underlyingSymbol,s.underlyingSymbol)&&Objects.equals(p.direction,s.direction)&&"RANGE".equals(p.family)&&p.asTradedKnown&&p.asTradedPnlInr<0&&Math.abs(p.underlyingStop-s.underlyingStop)<=.5*risk).count();if(prior>0)finding(f,"Repeated support failure","HYPOTHESIS",prior+" prior same-side range loss(es) near this stop within 30 minutes; stop proximity is a proxy, not a recorded support ID.");}
            if(mfe!=null&&mfe>0&&mfe<.5&&mae!=null&&mae>=1)finding(f,"Stop too wide","HYPOTHESIS","Trade reached its adverse risk with limited favourable excursion; compare shorter invalidation on paired paths.");
            if(mfe!=null&&mfe>=1&&out!=null&&!out.toLowerCase(Locale.ROOT).contains("target"))finding(f,"Poor target placement","HYPOTHESIS","Observed index MFE "+fmt(mfe)+"R without target exit; compare target/exit variants, not automatic threshold changes.");
        }
        if(f.isEmpty())finding(f,"Unclassified","UNKNOWN",net==null?"No verified option outcome":"No supported loss explanation in recorded evidence");
        return new Review(String.valueOf(s.id),s.symbol,s.strategy,s.version,s.family,s.regime,s.direction,s.created,closed,out,ShadowTracker.trainable(s)?"VERIFIED_RESEARCH":observed?"OBSERVED_NOT_TRAINABLE":"UNAVAILABLE",net,r,mfe,mae,pmfe,pmae,costs,planned,net==null?null:Math.max(0,-net),facts,end,List.copyOf(f));
    }
    public static Review commodity(PaperTrade t){return commodity(t,List.of());}
    public static Review commodity(PaperTrade t,List<PaperTrade> history){
        var f=new ArrayList<Finding>();var end=new LinkedHashMap<String,Double>();if(t.exit!=null&&Double.isFinite(t.exit))end.put("price",t.exit);
        boolean verified=!t.open()&&t.closedAt!=null&&!t.estimatedExit&&t.netInr!=null&&Double.isFinite(t.netInr)&&(t.configId==null?(t.exitQuality==null||"VERIFIED".equals(t.exitQuality)):"VERIFIED".equals(t.exitQuality));if(!verified)finding(f,"Data failure","OBSERVED","Exit estimated or net outcome unavailable.");
        if(verified&&t.netInr<0){if(t.grossInr!=null&&t.grossInr>=0&&t.costsInr!=null)finding(f,"Execution cost","OBSERVED","Gross gain lost after costs INR "+fmt(t.costsInr));if(t.riskInr>0&&-t.netInr>t.riskInr+.01)finding(f,"Execution cost","OBSERVED","Net loss exceeded recorded planned risk; inspect fill and costs.");if(t.exitReason!=null&&t.exitReason.toLowerCase(Locale.ROOT).contains("stop")&&t.mfeR<.2)finding(f,"Wrong market regime","HYPOTHESIS","Stopped with little favourable movement; review trend/whipsaw evidence.");}
        if(verified&&t.netInr<0){
            boolean stopped=t.exitReason!=null&&t.exitReason.toLowerCase(Locale.ROOT).contains("stop");
            if(stopped&&t.family!=null&&t.family.toLowerCase(Locale.ROOT).contains("break"))finding(f,"False breakout","HYPOTHESIS","Breakout-family futures position stopped; verify broken level and candle history.");
            if(t.atr>0&&t.signalPrice>0&&t.side*(t.entry-t.signalPrice)/t.atr>.5)finding(f,"Late entry","HYPOTHESIS","Execution moved more than half of recorded ATR from signal; inspect signal age.");
            if(stopped&&t.maeR>=1&&t.mfeR>0&&t.mfeR<.5)finding(f,"Stop too wide","HYPOTHESIS","Limited favourable excursion before full adverse risk; compare alternative stop paths.");
            if(t.mfeR>=1&&(t.exitReason==null||!t.exitReason.toLowerCase(Locale.ROOT).contains("target")))finding(f,"Poor target placement","HYPOTHESIS","Futures price reached at least 1R favourable excursion without target exit; compare exits.");
            if(t.openedAt!=null&&t.risk>0){long prior=history.stream().filter(p->p!=t&&p.closedAt!=null&&p.closedAt.isBefore(t.openedAt)&&Duration.between(p.closedAt,t.openedAt).toMinutes()<=30&&Objects.equals(t.commodity,p.commodity)&&Objects.equals(t.contractKey,p.contractKey)&&Objects.equals(t.configId,p.configId)&&Objects.equals(t.version,p.version)&&t.side==p.side&&p.netInr!=null&&p.netInr<0&&!p.estimatedExit&&p.exitReason!=null&&p.exitReason.toLowerCase(Locale.ROOT).contains("stop")&&Math.abs(p.initialStop-t.initialStop)<=.5*t.risk).count();if(prior>0)finding(f,"Repeated support failure","HYPOTHESIS",prior+" recent same-side stop(s) near the same level; verify actual support/resistance.");}
        }
        if(f.isEmpty())finding(f,"Unclassified","UNKNOWN","No supported loss explanation in saved evidence");
        return new Review(t.id,t.name,t.strategy,t.version,t.family,t.regime,t.side>0?"BUY":"SELL",t.openedAt,t.closedAt,t.exitReason,verified?"OBSERVED_PAPER":"ESTIMATED",verified?t.netInr:null,verified?t.netR:null,finite(t.mfeR),finite(t.maeR),null,null,t.costsInr,t.riskInr,verified?Math.max(0,-t.netInr):null,commodityFacts(t),end,List.copyOf(f));
    }
    private static Map<String,Double> commodityFacts(PaperTrade t){var m=clean(t.facts);if(t.signalPrice>0)m.put("signalPrice",t.signalPrice);if(t.entry>0)m.put("entryPrice",t.entry);if(t.initialStop>0)m.put("initialStop",t.initialStop);if(t.target>0)m.put("target",t.target);if(t.atr>0)m.put("atr",t.atr);return m;}
    /** No grand total: parallel strategies share opportunities. */
    public static List<Map<String,Object>> daily(List<Review> reviews){
        var groups=new TreeMap<String,List<Review>>();for(var r:reviews)groups.computeIfAbsent(Objects.toString(r.strategy(),"unknown")+" / "+Objects.toString(r.version(),"unversioned"),k->new ArrayList<>()).add(r);
        var out=new ArrayList<Map<String,Object>>();groups.forEach((k,l)->{var m=new LinkedHashMap<String,Object>();m.put("strategy",k);m.put("closed",l.size());var known=l.stream().filter(r->r.netInr()!=null).toList();m.put("known",known.size());m.put("netInr",known.isEmpty()?null:known.stream().mapToDouble(Review::netInr).sum());var rs=l.stream().filter(r->r.netR()!=null).toList();m.put("meanR",rs.isEmpty()?null:rs.stream().mapToDouble(Review::netR).average().orElse(0));var categories=new TreeMap<String,Long>();for(var r:l)for(var f:r.findings())categories.merge(f.category(),1L,Long::sum);m.put("findings",categories);out.add(m);});return out;
    }
}
