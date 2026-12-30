package com.marketai.commodity;

import com.marketai.crew.PostTradeAnalysis;
import com.marketai.phase4.Journal;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;

/** Off the execution path. Reports use the lab's recorded closed outcomes, never change a strategy or order. */
@Service
public class CommodityIntelligence {
    private final LabDesk lab;private final CommodityMl ml;private final CommodityConfig k;private final LabConfig c;private final Journal journal;
    private volatile Map<String,Object> report=Map.of("status","COLLECTING","promotionEnabled",false);
    private static final String KEY="commodity-adaptive-v1-";
    public CommodityIntelligence(LabDesk lab,CommodityMl ml,CommodityConfig k,LabConfig c,Journal journal){this.lab=lab;this.ml=ml;this.k=k;this.c=c;this.journal=journal;}
    public Map<String,Object> view(){return report;}
    @Scheduled(scheduler="agents",initialDelay=75000,fixedDelay=60000)
    public synchronized void refresh(){
        try{
            var now=Instant.now();var day=now.atZone(MarketHours.IST).toLocalDate();var closed=lab.closedTrades();if(lab.problem()!=null&&lab.problem().startsWith("Saved lab trades"))throw new IllegalStateException("Lab history incomplete");var frozen=journal.load(KEY+day,CommodityAdaptive.Frozen.class).orElse(null);
            if(frozen==null){frozen=CommodityAdaptive.choose(closed,now,c,lab.off());journal.save(KEY+day,frozen);}
            var histories=new HashMap<String,List<PaperTrade>>();for(var t:closed)if(t.configId!=null)histories.computeIfAbsent(t.version+"|"+t.configId,x->new ArrayList<>()).add(t);
            var daily=new ArrayList<PostTradeAnalysis.Review>();for(var t:closed)if(t.closedAt!=null&&t.closedAt.atZone(MarketHours.IST).toLocalDate().equals(day))daily.add(PostTradeAnalysis.commodity(t,histories.getOrDefault(t.version+"|"+t.configId,List.of())));
            var by=new TreeMap<String,List<PaperTrade>>();for(var t:closed)if(t.closedAt!=null&&t.closedAt.atZone(MarketHours.IST).toLocalDate().equals(day))by.computeIfAbsent(t.version+" / "+t.configId,x->new ArrayList<>()).add(t);
            var perPlan=new ArrayList<Map<String,Object>>();by.forEach((id,l)->perPlan.add(CommodityDesk.mapOf("config",id,"closed",l.size(),"verified",CommodityAdaptive.evidence(l),"netInr",l.stream().filter(CommodityContribution::verified).mapToDouble(t->t.netInr).sum())));
            var r=new LinkedHashMap<String,Object>();r.put("status","RESEARCH_ONLY");r.put("at",now);r.put("promotionEnabled",false);r.put("contribution",CommodityContribution.report(closed,k,c));r.put("adaptive",frozen);r.put("forward",CommodityAdaptive.forward(frozen,closed));
            var previous=new ArrayList<Map<String,Object>>();for(int days=1;days<=30;days++){var old=journal.load(KEY+day.minusDays(days),CommodityAdaptive.Frozen.class).orElse(null);if(old!=null)previous.add(CommodityDesk.mapOf("day",old.day(),"recordedAt",old.recordedAt(),"results",CommodityAdaptive.forward(old,closed)));}r.put("forwardHistory",previous);r.put("ml",ml.status(closed));r.put("labDaily",perPlan);r.put("labReviews",daily.stream().sorted(Comparator.comparing(PostTradeAnalysis.Review::closed).reversed()).limit(100).toList());r.put("labReviewCount",daily.size());r.put("labRejections",lab.reasons());r.put("note","Filter comparisons are hypothetical on observed lab fills, not full filter removals. Missing features skip only in the hypothetical policy; missing outcomes are excluded. This is not the current ML fallback policy. Exit variants require identical fills. Adaptive candidates freeze once per IST day; past selection is not untouched validation or approval. No automatic promotion.");report=Collections.unmodifiableMap(r);
        }catch(RuntimeException e){org.slf4j.LoggerFactory.getLogger(getClass()).warn("Commodity intelligence report unavailable",e);var r=new LinkedHashMap<>(report);r.put("status","UNAVAILABLE");r.put("problem","Research report failed; last report may be stale. Trading authority unchanged.");report=Collections.unmodifiableMap(r);}
    }
}
