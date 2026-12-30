package com.marketai.crew;

import com.marketai.strategy.ShadowTracker;
import com.marketai.flow.*;
import com.marketai.ai.AiTrader;
import java.util.*;

/** Same-opportunity policy comparisons; never sum the variants as a portfolio. */
public final class ContributionReport {
    private ContributionReport(){}
    public record Pair(String id, Double baseline, Boolean accept, boolean missing, Double alternative){}
    public record Score(String agent,String cohort,int evaluated,int paired,int unavailable,int accepted,int rejected,int missedWins,int avoidedLosses,
                        Double unavailablePct,Double withoutR,Double withR,Double incrementalR,Double knownWithoutR,Double knownWithR,String status){}
    public static Score score(String agent,String cohort,List<Pair> rows){
        var seen=new HashSet<String>();int total=0,n=0,missing=0,accepted=0,rejected=0,missed=0,avoided=0,known=0;double base=0,with=0,kb=0,kw=0;
        for(var p:rows){if(p.id()==null||!seen.add(p.id()))continue;total++;if(p.missing()||p.accept()==null)missing++;
            if(p.baseline()==null||!Double.isFinite(p.baseline())||p.accept()==null)continue;
            double result=p.accept()?(p.alternative()==null?p.baseline():p.alternative()):0;
            if(!Double.isFinite(result))continue;n++;base+=p.baseline();with+=result;
            if(p.accept())accepted++;else{rejected++;if(p.baseline()>0)missed++;if(p.baseline()<0)avoided++;}
            if(!p.missing()){known++;kb+=p.baseline();kw+=result;}
        }
        return new Score(agent,cohort,total,n,missing,accepted,rejected,missed,avoided,total==0?null:100.0*missing/total,n==0?null:base/n,n==0?null:with/n,n==0?null:(with-base)/n,known==0?null:kb/known,known==0?null:kw/known,n==0?"NO_VERIFIED_PAIRS":n<30?"COLLECTING":"RESEARCH_ONLY");
    }
    static Double optionR(ShadowTracker.Shadow s){
        if(!ShadowTracker.trainable(s)||s.sellKey!=null||!(s.riskScale>0)||!(s.entry>s.premiumStop)||!(s.premiumStop>0)||s.quantity<=0)return null;
        double risk=(s.entry-s.premiumStop)*s.quantity*s.riskScale, r=s.asTradedPnlInr/risk;return Double.isFinite(r)?r:null;
    }
    private static String group(ShadowTracker.Shadow s){return Objects.toString(s.version,"unversioned")+" / "+Objects.toString(s.configId,"unrecorded config");}
    private static String opportunity(ShadowTracker.Shadow s){return s.id==null?null:s.id.toString();}
    public static List<Score> report(List<ShadowTracker.Shadow> closed){
        var groups=new TreeMap<String,List<Pair>>();
        for(var s:closed){
            if(s.id==null||s.facts==null)continue;
            if(FlowResearch.PAIR.equals(s.strategy))for(var rule:FlowRule.values()){
                if(rule.taken==null||!s.facts.containsKey(rule.taken))continue;
                Double v=s.facts.get(rule.taken);Boolean yes=v==null?null:v==1?Boolean.TRUE:v==0?Boolean.FALSE:null;
                boolean missing=Double.valueOf(1).equals(s.facts.get(rule.noData))||rule.tradeSeconds==0&&Double.valueOf(0).equals(s.facts.get("pairFlowOk"));
                groups.computeIfAbsent("Flow: "+rule.label+"\n"+group(s),k->new ArrayList<>()).add(new Pair(opportunity(s),optionR(s),yes,missing,null));
            }
            if(AiTrader.SCALP.equals(s.strategy)&&s.mlVersion!=null&&s.mlExpectedR!=null&&Double.isFinite(s.mlExpectedR)){
                groups.computeIfAbsent("ML positive-expectancy filter (hypothetical)\n"+group(s)+" / "+s.mlVersion,k->new ArrayList<>()).add(new Pair(opportunity(s),optionR(s),s.mlExpectedR>0,false,null));
            }
            if(AiTrader.SCALP.equals(s.strategy)&&s.exitAdvisedAt!=null&&s.exitAdvisedInr!=null&&Double.isFinite(s.exitAdvisedInr)&&s.actualExitAt!=null&&s.exitAdvisedAt.isBefore(s.actualExitAt)&&s.premiumStop>0&&s.entry>s.premiumStop&&s.quantity>0&&s.riskScale>0){
                double alternate=s.exitAdvisedInr/((s.entry-s.premiumStop)*s.quantity*s.riskScale);
                groups.computeIfAbsent("Exit advice (same trade)\n"+group(s),k->new ArrayList<>()).add(new Pair(opportunity(s),optionR(s),true,false,alternate));
            }
            if(AiTrader.SCALP.equals(s.strategy)&&s.lesson!=null){
                groups.computeIfAbsent("Lesson block (simulated)\n"+group(s),k->new ArrayList<>()).add(new Pair(opportunity(s),optionR(s),s.lesson!=3,false,null));
            }
        }
        var out=new ArrayList<Score>();groups.forEach((k,v)->{int i=k.indexOf('\n');out.add(score(k.substring(0,i),k.substring(i+1),v));});
        return out;
    }
}
