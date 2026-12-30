package com.marketai.commodity;

import com.marketai.audit.Ohlcv;
import java.time.*;
import java.util.*;

/** A bounded, point-in-time snapshot. No order authority. Candidate generation reuses the lab registry. */
record CommodityMarketContext(String opportunity,Instant asOf,String commodity,CommodityData.Contract contract,
                              Map<String,Object> market, List<Map<String,Object>> candidates) {
    static List<Ohlcv> completed(List<Ohlcv> bars,int frame,Instant now){return bars.stream().filter(b->!b.time().plusSeconds(frame*60L).isAfter(now)).sorted(Comparator.comparing(Ohlcv::time)).toList();}
    static List<Ohlcv> aggregate(List<Ohlcv> bars,int from,int to,Instant now){
        if(to==from)return completed(bars,from,now);if(to<from||to%from!=0)return List.of();
        var buckets=new TreeMap<Long,List<Ohlcv>>();long size=to*60L;for(var b:completed(bars,from,now)){long start=Math.floorDiv(b.time().getEpochSecond()+19800,size)*size-19800;buckets.computeIfAbsent(start,x->new ArrayList<>()).add(b);}
        var out=new ArrayList<Ohlcv>();for(var e:buckets.entrySet()){var b=e.getValue();if(b.size()!=to/from||Instant.ofEpochSecond(e.getKey()+size).isAfter(now))continue;boolean complete=true;for(int j=0;j<b.size();j++)if(b.get(j).time().getEpochSecond()!=e.getKey()+j*from*60L)complete=false;if(complete)out.addAll(Tech.bigger(b,to));}return out;
    }
    static Map<String,Object> indicators(Tech t,int i){if(i<0)return Map.of("available",false);var s=t.s;int f=t.first[i];int prev=f-1,prevFrom=prev<0?-1:t.first[prev];int hi=t.resistance(i,s.c[i]),lo=t.support(i,s.c[i]);
        return CommodityDesk.mapOf("available",true,"at",s.at[i],"close",s.c[i],"ema9",n(t.e9[i]),"ema20",n(t.e20[i]),"ema21",n(t.e21[i]),"ema50",n(t.e50[i]),"emaSlope",n(t.slope[i]),"crosses",t.crosses[i],"atr",n(s.atr[i]),"adx",n(t.adx[i]),"rsi",n(s.rsi[i]),"vwap",n(t.vwap[i]),"atrPercentile",n(t.atrPct[i]),"openingHigh",n(t.orHigh[i]),"openingLow",n(t.orLow[i]),"dayHigh",t.highest(f,i),"dayLow",t.lowest(f,i),"previousHigh",prev<0?null:t.highest(prevFrom,prev),"previousLow",prev<0?null:t.lowest(prevFrom,prev),"resistance",hi<0?null:s.h[hi],"support",lo<0?null:s.l[lo],"relativeVolume",n(s.volumeRatio(i)),"oi",n(s.oi[i]));}
    static Double n(double d){return Double.isFinite(d)?d:null;}
    record Candidate(Plan plan,Family.Setup setup,LabRules.Scene scene,double entry,double stop,double target,List<Check> checks) {
        Map<String,Object> view(){return CommodityDesk.mapOf("id",plan.id(),"side",plan.side()>0?"BUY":"SELL","entry",entry,"stop",stop,"target",target,"origin",setup.origin(),"why",setup.why(),"checks",checks);}
        EmaFibStrategy.Decision decision(){return new EmaFibStrategy.Decision(EmaFibStrategy.State.READY,plan.side(),scene.t().s.at[scene.i()],setup.origin(),setup.price(),stop,target,scene.t().s.atr[scene.i()],null,checks,setup.why());}
    }
    static List<Candidate> candidates(CommoditySpec spec,Tech t,Tech higher,int i,CommodityConfig k,LabConfig c,FlowView flow,Integer dte,String event){
        if(i<0||t.frame!=5&&t.frame!=15)return List.of();var scene=LabRules.scene(spec,t,higher,i,c,flow,dte,event);if(scene.regime()==Regime.UNKNOWN)return List.of();var out=new ArrayList<Candidate>();
        for(var f:Family.values())for(int side:new int[]{1,-1}){
            if(f==Family.EMA_FIB)continue;double targetR=Plan.TARGETS.contains(k.targetR)?k.targetR:3;String id=Plan.base(f,side,t.frame,targetR)+(f==Family.EMA50_CROSS?"+regime=on+slope=0.5+crosses=3":"");if(c.off.contains(id)||c.off.contains(Plan.base(f,side,t.frame,targetR)))continue;
            var p=Plan.parse(id);var u=f.look(t,i,side,k,spec,flow);if(u==null)continue;double stop=LabRules.stop(p,u,scene),target=LabRules.target(p,u.price(),stop,spec);var checks=LabRules.before(p,u,scene,stop,k,c);
            if(checks.stream().allMatch(Check::passed)&&LabRules.after(p,u,scene,u.price(),stop,target,k,c).stream().allMatch(Check::passed))out.add(new Candidate(p,u,scene,u.price(),stop,target,List.copyOf(checks)));
        }return List.copyOf(out);
    }
}
