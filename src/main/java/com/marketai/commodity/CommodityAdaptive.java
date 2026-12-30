package com.marketai.commodity;

import java.time.*;
import java.util.*;

/** Daily frozen, research-only recommendation. Selection on earlier days, validation on later days, no automatic activation. */
final class CommodityAdaptive {
    private CommodityAdaptive(){}
    static final String VERSION="commodity-adaptive-v1";
    record Evidence(int trades,int days,Double meanR,Double profitFactor,double drawdownR){}
    record Candidate(String context,String configId,LocalDate split,Evidence train,Evidence validation,String status){}
    record Frozen(String version,LocalDate day,Instant recordedAt,List<Candidate> candidates){}
    static String context(PaperTrade t){return t.commodity+" / "+t.regime+" / "+(t.side>0?"BUY":"SELL");}
    static Evidence evidence(Collection<PaperTrade> rows){
        var l=rows.stream().filter(CommodityContribution::verified).sorted(Comparator.comparing((PaperTrade t)->t.closedAt)).toList();double sum=0,w=0,loss=0,peak=0,dd=0;var days=new HashSet<LocalDate>();var ids=new HashSet<String>();int n=0;
        for(var t:l){if(!ids.add(CommodityContribution.opportunity(t)))continue;double r=t.netInr/t.riskInr;sum+=r;w+=Math.max(0,r);loss+=Math.max(0,-r);peak=Math.max(peak,sum);dd=Math.max(dd,peak-sum);days.add(t.openedAt.atZone(MarketHours.IST).toLocalDate());n++;}
        return new Evidence(n,days.size(),n==0?null:sum/n,loss>0?w/loss:null,dd);
    }
    static boolean good(Evidence e,int n,int days,LabConfig c){return e.trades>=n&&e.days>=days&&e.meanR!=null&&e.meanR>0&&(e.profitFactor==null||e.profitFactor>c.minProfitFactor)&&e.drawdownR<=c.maxDrawdownR;}
    static Frozen choose(List<PaperTrade> all,Instant now,LabConfig c,Set<String> disabled){
        LocalDate today=now.atZone(MarketHours.IST).toLocalDate();Instant cutoff=today.atStartOfDay(MarketHours.IST).toInstant();var groups=new TreeMap<String,List<PaperTrade>>();
        for(var t:all)if(CommodityContribution.standard(t)&&CommodityContribution.verified(t)&&t.openedAt!=null&&t.regime!=null&&!"UNKNOWN".equals(t.regime)&&t.closedAt.isBefore(cutoff)&&!disabled.contains(t.configId))groups.computeIfAbsent(context(t),x->new ArrayList<>()).add(t);
        var out=new ArrayList<Candidate>();int trainN=(int)Math.ceil(c.mlTrades*.7),valN=Math.max(1,c.mlTrades-trainN),trainDays=(int)Math.ceil(c.mlDays*.7),valDays=Math.max(1,c.mlDays-trainDays);
        for(var g:groups.entrySet()){
            var dates=g.getValue().stream().map(t->t.openedAt.atZone(MarketHours.IST).toLocalDate()).distinct().sorted().toList();
            if(dates.size()<c.mlDays){out.add(new Candidate(g.getKey(),null,null,null,null,"COLLECTING: "+dates.size()+"/"+c.mlDays+" context days"));continue;}
            LocalDate split=dates.get(Math.min(dates.size()-1,(int)Math.floor(dates.size()*.7)));Instant boundary=split.atStartOfDay(MarketHours.IST).toInstant();
            var configs=new TreeMap<String,List<PaperTrade>>();for(var t:g.getValue())configs.computeIfAbsent(t.configId,x->new ArrayList<>()).add(t);
            String best=null;Evidence bestE=null;for(var e:configs.entrySet()){
                // Trades crossing the split are excluded from selection and validation.
                var train=evidence(e.getValue().stream().filter(t->t.closedAt.isBefore(boundary)).toList());
                if(good(train,trainN,trainDays,c)&&(bestE==null||train.meanR>bestE.meanR)){best=e.getKey();bestE=train;}
            }
            if(best==null){out.add(new Candidate(g.getKey(),null,split,null,null,"NO_TRAINING_CANDIDATE"));continue;}
            var validation=evidence(configs.get(best).stream().filter(t->!t.openedAt.isBefore(boundary)).toList());
            out.add(new Candidate(g.getKey(),best,split,bestE,validation,good(validation,valN,valDays,c)?"PAPER_CANDIDATE_ONLY":"VALIDATION_FAILED_OR_INSUFFICIENT"));
        }
        return new Frozen(VERSION,today,now,List.copyOf(out));
    }
    static List<Map<String,Object>> forward(Frozen f,List<PaperTrade> all){var out=new ArrayList<Map<String,Object>>();for(var c:f.candidates)if("PAPER_CANDIDATE_ONLY".equals(c.status)){
        var rows=all.stream().filter(t->CommodityContribution.standard(t)&&t.openedAt!=null&&!t.openedAt.isBefore(f.recordedAt)&&t.openedAt.atZone(MarketHours.IST).toLocalDate().equals(f.day)&&Objects.equals(t.configId,c.configId)&&context(t).equals(c.context)).toList();
        out.add(CommodityDesk.mapOf("context",c.context,"configId",c.configId,"observed",rows.size(),"verified",evidence(rows),"unknown",rows.stream().filter(t->!CommodityContribution.verified(t)).count()));
    }return out;}
}
