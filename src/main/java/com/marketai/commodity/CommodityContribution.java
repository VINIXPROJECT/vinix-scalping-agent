package com.marketai.commodity;

import com.marketai.crew.ContributionReport;
import java.time.*;
import java.util.*;
import java.util.function.Function;

/** Research only. Screen the same observed fill, not different strategy families pretending to be the same signal. */
final class CommodityContribution {
    private CommodityContribution() {}
    record Row(String method, ContributionReport.Score score, int unknownOutcome, int missingFeatureWithKnownOutcome, int knownMissedWins, int knownAvoidedLosses, String evidenceStatus) {}
    static Row summarize(String method,String agent,String cohort,List<ContributionReport.Pair> rows,int unknown){
        var seen=new HashSet<String>();int missing=0,yes=0,no=0,missed=0,avoided=0;
        for(var p:rows){if(p.id()==null||!seen.add(p.id())||p.baseline()==null||!Double.isFinite(p.baseline()))continue;if(p.missing()||p.accept()==null){missing++;continue;}if(p.accept())yes++;else{no++;if(p.baseline()>0)missed++;if(p.baseline()<0)avoided++;}}
        String status=yes+no==0?"NO_KNOWN_EVIDENCE":method.equals("MATCHED_EXIT_VARIANT")?"EXACT_FILL_PAIRS":yes==0||no==0?"NO_KNOWN_FILTER_VARIATION":"RESEARCH_ONLY";
        return new Row(method,ContributionReport.score(agent,cohort,rows),unknown,missing,missed,avoided,status);
    }
    record Filter(String label, Function<PaperTrade,Boolean> decision) {}
    static boolean verified(PaperTrade t) { return CommodityPortfolio.known(t)&&"VERIFIED".equals(t.exitQuality)&&t.riskInr>0&&Double.isFinite(t.riskInr)&&t.netInr!=null&&Double.isFinite(t.netInr/t.riskInr); }
    static Double result(PaperTrade t) { return verified(t)?t.netInr/t.riskInr:null; }
    static Double fact(PaperTrade t,String key){Double x=t.facts==null?null:t.facts.get(key);return x!=null&&Double.isFinite(x)?x:null;}
    static Boolean atLeast(PaperTrade t,String key,double min){var x=fact(t,key);return x==null?null:x>=min;}
    static Boolean positive(PaperTrade t,String key){var x=fact(t,key);return x==null?null:x>0;}
    static Boolean and(Boolean a,Boolean b){return a==null||b==null?null:a&&b;}
    static String opportunity(PaperTrade t) {return t.signalKey!=null?t.signalKey:t.id;}
    static String cohort(PaperTrade t){return t.version+" / "+t.configId+" / "+t.commodity;}
    static boolean standard(PaperTrade t){return t.configId!=null&&!t.configId.contains("+")&&Plan.VERSION.equals(t.version);}
    static List<Row> report(List<PaperTrade> closed,CommodityConfig k,LabConfig c){
        var groups=new TreeMap<String,List<PaperTrade>>();for(var t:closed)if(standard(t)&&opportunity(t)!=null)groups.computeIfAbsent(cohort(t),x->new ArrayList<>()).add(t);
        var out=new ArrayList<Row>();
        for(var e:groups.entrySet()){
            var sample=e.getValue();var first=sample.get(0);var tune=c.tune.get(first.commodity);if(tune==null)continue;
            var filters=List.of(new Filter("EMA direction and slope",t->and(positive(t,"ema50Distance"),positive(t,"emaSlope"))),
                new Filter("VWAP directional screen",t->atLeast(t,"vwapDistance",0)),
                new Filter("OI increase with price direction",t->and(atLeast(t,"directionalOiChangePct",k.buildupOiPct),atLeast(t,"directionalPriceMoveAtr",k.buildupPriceAtr))),
                new Filter("Relative volume screen",t->atLeast(t,"volume",tune.minVolume)),
                new Filter("Market regime directional screen",t->t.regime==null||"UNKNOWN".equals(t.regime)?null:(t.side>0?"TREND_UP":"TREND_DOWN").equals(t.regime)||"BREAKOUT_TRANSITION".equals(t.regime)),
                new Filter("Order flow confirmation",t->t.flowAgreed));
            for(var f:filters){
                // A missing feature is an explicit skip in this hypothetical policy; an unknown result is never counted as zero.
                var pairs=new ArrayList<ContributionReport.Pair>();var seen=new HashSet<String>();int unknown=0;
                for(var t:sample){if(!seen.add(opportunity(t)))continue;Boolean yes=f.decision.apply(t);Double r=result(t);if(r==null)unknown++;pairs.add(new ContributionReport.Pair(opportunity(t),r,Boolean.TRUE.equals(yes),yes==null||r==null,null));}
                out.add(summarize("HYPOTHETICAL_SCREEN_ON_OBSERVED_FILLS",f.label,e.getKey(),pairs,unknown));
            }
            var models=new TreeMap<String,List<PaperTrade>>();for(var t:sample)models.computeIfAbsent(Objects.toString(t.model,"NO_MODEL"),z->new ArrayList<>()).add(t);
            for(var m:models.entrySet()) { var pairs=new ArrayList<ContributionReport.Pair>(); var seen=new HashSet<String>(); int unknown=0;
                for(var t:m.getValue()){if(!seen.add(opportunity(t)))continue;Double r=result(t);if(r==null)unknown++;boolean missing=t.expectedR==null||!Double.isFinite(t.expectedR)||t.model==null;pairs.add(new ContributionReport.Pair(opportunity(t),r,!missing&&t.expectedR>0,missing||r==null,null));}
                out.add(summarize("HYPOTHETICAL_SCREEN_ON_OBSERVED_FILLS","ML positive expectancy",e.getKey()+" / "+m.getKey(),pairs,unknown));
            }
        }
        // Exact-fill exit variants: only one exit-policy change, identical signal, entry, original stop, target and risk.
        var base=new HashMap<String,PaperTrade>();for(var t:closed)if(standard(t)&&verified(t))base.putIfAbsent(match(t,t.configId),t);
        var variants=new TreeMap<String,List<ContributionReport.Pair>>();var unknowns=new HashMap<String,Integer>();
        for(var t:closed){if(t.configId==null||!Plan.VERSION.equals(t.version))continue;String[] p=t.configId.split("\\+");if(p.length!=2||!p[1].matches("(be|trail|exit|hold)=.+"))continue;
            String g=t.version+" / "+t.configId+" / "+t.commodity;var b=base.get(match(t,p[0]));Double a=null,r=null;
            if(b!=null&&verified(t)&&sameFill(b,t)){r=result(b);a=result(t);}else unknowns.merge(g,1,Integer::sum);
            // accept=null when not matched, so an unmatched exit cannot silently become the baseline outcome.
            variants.computeIfAbsent(g,x->new ArrayList<>()).add(new ContributionReport.Pair(opportunity(t),r,a==null?null:true,a==null,a));
        }
        variants.forEach((g,l)->out.add(summarize("MATCHED_EXIT_VARIANT","Exit policy",g,l,unknowns.getOrDefault(g,0))));
        return out;
    }
    static String match(PaperTrade t,String config){return config+"|"+t.version+"|"+t.commodity+"|"+t.contractKey+"|"+t.signalAt+"|"+t.side+"|"+origin(t);}
    static String origin(PaperTrade t){if(t.signalOrigin!=null)return t.signalOrigin.toString();if(t.signalKey==null)return "unknown";return t.signalKey.substring(t.signalKey.lastIndexOf('|')+1);}
    static boolean sameFill(PaperTrade a,PaperTrade b){return a.openedAt!=null&&b.openedAt!=null&&Math.abs(Duration.between(a.openedAt,b.openedAt).toMillis())<=2000&&Objects.equals(a.contractKey,b.contractKey)&&a.contractKey!=null&&a.signalAt!=null&&a.side==b.side&&a.lots==b.lots&&a.perPoint==b.perPoint&&Math.abs(a.entry-b.entry)<1e-8&&Math.abs(a.initialStop-b.initialStop)<1e-8&&Math.abs(a.target-b.target)<1e-8&&Math.abs(a.riskInr-b.riskInr)<1e-6;}
}
