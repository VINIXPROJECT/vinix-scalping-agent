package com.marketai.crew;

import com.marketai.audit.Candles;
import com.marketai.audit.CostModel;
import com.marketai.strategy.ShadowTracker;
import com.marketai.broker.RiskLimits;
import java.time.*;
import java.util.*;

/** Separate risk-constrained PAPER comparison. Does not route, resize or cancel any order. */
public final class PortfolioStudy {
    private PortfolioStudy(){}
    public record Decision(boolean admitted,String reason,double plannedLoss,double realized,double reserved,int trades){}
    static double risk(ShadowTracker.Shadow s){if(s.quantity<=0||!(s.entry>s.premiumStop)||!(s.premiumStop>0)||s.optionKey==null)return Double.NaN;return (s.entry-s.premiumStop)*s.quantity+CostModel.forKey(s.optionKey).roundTrip(s.entry,s.premiumStop,s.quantity);}
    public static Decision decide(ShadowTracker.Shadow candidate,List<ShadowTracker.Shadow> history,RiskLimits limits,Instant now){
        var day=Candles.day(now);double realized=0,reserved=0,capital=0;int count=0;boolean unknown=false,open=false;
        var recent=new ArrayList<ShadowTracker.Shadow>();
        for(var s:history){if(!Boolean.TRUE.equals(s.portfolioAdmitted)||Objects.equals(s.id,candidate.id)||s.created==null)continue;
            if(Candles.day(s.created).equals(day))count++;
            if(s.holding()){open=true;double r=risk(s);if(!Double.isFinite(r))unknown=true;else reserved+=r;capital+=s.entry*s.quantity;}
            else {Instant end=s.actualExitAt!=null?s.actualExitAt:s.closed;if(end==null){unknown=true;continue;}if(!Candles.day(end).equals(day))continue;
                if(!s.asTradedKnown||!Double.isFinite(s.asTradedPnlInr)||s.actualExitAt==null){unknown=true;continue;}realized+=s.asTradedPnlInr;
                if(Objects.equals(candidate.underlyingSymbol,s.underlyingSymbol)&&Objects.equals(candidate.direction,s.direction))recent.add(s);}
        }
        double loss=risk(candidate);String no=null;
        if(!candidate.holding())no="Opportunity already ended before admission";
        else if(ShadowTracker.overBudget(candidate)||candidate.borrowedPremium||candidate.paperLimit||candidate.paperHours||!"APPROVED".equals(candidate.riskStatus))no="Not an approved, in-budget opportunity";
        else if(unknown)no="Portfolio outcome unavailable";
        else if(!Double.isFinite(loss)||loss<=0)no="Risk unavailable";
        else if(count>=limits.trades())no="Daily trade limit";
        else if(open)no="Correlated position already open";
        else if(capital+candidate.entry*candidate.quantity>limits.capital())no="Capital limit";
        else if(loss>limits.risk())no="Per-trade risk limit including costs";
        else if(loss+reserved>limits.loss()+Math.min(0,realized))no="Remaining daily loss budget";
        recent.sort(Comparator.comparing((ShadowTracker.Shadow s)->s.actualExitAt).reversed());
        if(no==null&&recent.size()>=2&&recent.get(0).asTradedPnlInr<0&&recent.get(1).asTradedPnlInr<0&&now.isBefore(recent.get(0).actualExitAt.plusSeconds(900)))no="Two same-side losses: 15-minute cooldown";
        if(no==null&&"RANGE".equals(candidate.family))for(var p:recent){if(p.asTradedPnlInr<0&&"RANGE".equals(p.family)&&p.asTradedOutcome!=null&&p.asTradedOutcome.toLowerCase(Locale.ROOT).contains("stop")&&Duration.between(p.actualExitAt,now).toMinutes()<30&&Math.abs(p.underlyingStop-candidate.underlyingStop)<=.5*Math.abs(candidate.underlyingEntry-candidate.underlyingStop)){no="Recent range stop near the same level (study proxy)";break;}}
        return new Decision(no==null,no==null?"Admitted to independent risk-constrained paper study":no,Double.isFinite(loss)?loss:0,realized,reserved,count);
    }
    public static Map<String,Object> report(List<ShadowTracker.Shadow> all,Instant now){
        var day=Candles.day(now);var l=all.stream().filter(s->s.portfolioAdmitted!=null&&s.created!=null&&Candles.day(s.created).equals(day)).toList();var a=l.stream().filter(s->Boolean.TRUE.equals(s.portfolioAdmitted)).toList();
        var m=new LinkedHashMap<String,Object>();m.put("evaluated",l.size());m.put("admitted",a.size());m.put("blocked",l.size()-a.size());m.put("open",a.stream().filter(ShadowTracker.Shadow::holding).count());m.put("knownClosed",a.stream().filter(s->!s.holding()&&s.asTradedKnown&&s.actualExitAt!=null).count());var done=a.stream().filter(s->!s.holding()&&s.asTradedKnown&&s.actualExitAt!=null).toList();m.put("netInr",done.isEmpty()?null:done.stream().mapToDouble(s->s.asTradedPnlInr).sum());var reasons=new TreeMap<String,Long>();l.stream().filter(s->Boolean.FALSE.equals(s.portfolioAdmitted)).forEach(s->reasons.merge(Objects.toString(s.portfolioReason,"Unknown"),1L,Long::sum));m.put("reasons",reasons);m.put("reservedLoss",a.stream().filter(ShadowTracker.Shadow::holding).filter(s->s.portfolioPlannedLoss!=null).mapToDouble(s->s.portfolioPlannedLoss).sum());m.put("unknownClosed",a.stream().filter(s->!s.holding()&&(!s.asTradedKnown||s.actualExitAt==null)).count());return m;
    }
}
