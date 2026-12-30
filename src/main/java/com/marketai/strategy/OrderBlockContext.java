package com.marketai.strategy;

import com.marketai.audit.Ohlcv;
import java.time.*;
import java.util.*;

/** Independent price-structure research; no volume or execution assumptions. */
public final class OrderBlockContext {
    private OrderBlockContext() {}
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    public record Zone(boolean bullish, double low, double high, Instant confirmed, boolean touched, double distanceRanges, int ageBars, double zoneWidthInRanges, int retestBars, boolean freshRetest) {}
    public static List<Zone> detect(List<Ohlcv> input, Instant now, double spot, double range) {
        return detect(input,now,spot,range,1);
    }
    public static List<Zone> detect(List<Ohlcv> input, Instant now, double spot, double range,int frame) {
        if(input==null||frame<1)return List.of();
        long step=frame*60L;
        if (!(Double.isFinite(spot) && spot > 0 && Double.isFinite(range) && range > 0)) return List.of();
        var day = now.atZone(IST).toLocalDate();
        var bars = new TreeMap<Instant,Ohlcv>();
        for (var b : input) if (b != null && b.time()!=null && b.time().atZone(IST).toLocalDate().equals(day)
                && !b.time().plusSeconds(step).isAfter(now) && valid(b)) bars.put(b.time(),b);
        var a = new ArrayList<>(bars.values());
        if (a.size()<16 || Duration.between(a.get(a.size()-1).time().plusSeconds(step),now).toSeconds()>Math.max(120,step)) return List.of();
        // Never bridge missing bars: evaluate only the latest continuous session suffix.
        int start=0;for(int i=1;i<a.size();i++)if(Duration.between(a.get(i-1).time(),a.get(i).time()).getSeconds()!=step)start=i;
        if(start>0)a=new ArrayList<>(a.subList(start,a.size()));
        var zones = new ArrayList<Zone>();
        for(int i=14;i+1<a.size();i++) {
            var b=a.get(i); if(b.close()==b.open()) continue;
            boolean bull=b.close()<b.open(); double avg=0, level=bull?b.high():b.low();
            for(int j=i-14;j<i;j++){var p=a.get(j);avg+=p.high()-p.low();if(j>=i-6)level=bull?Math.max(level,p.high()):Math.min(level,p.low());}
            avg/=14; if(!(avg>0) || b.high()-b.low()>2.5*avg)continue;
            int confirm=-1;
            for(int j=i+1;j<=Math.min(i+3,a.size()-1);j++){
                double c=a.get(j).close(); if(bull?c>level && c-b.low()>=1.8*avg:c<level && b.high()-c>=1.8*avg){confirm=j;break;}
            }
            if(confirm<0 || a.size()-1-confirm>60)continue;
            boolean invalid=false,touched=false;int retests=0;
            for(int j=confirm+1;j<a.size();j++){var p=a.get(j);if(bull?p.close()<b.low():p.close()>b.high()){invalid=true;break;}if(p.low()<=b.high()&&p.high()>=b.low()){touched=true;retests++;}}
            if(invalid || (bull?spot<b.low():spot>b.high()))continue;
            double dist=Math.max(0,Math.max(b.low()-spot,spot-b.high()))/range;
            int age=a.size()-1-confirm;double width=(b.high()-b.low())/range;
            if(Math.max(0,Math.max(b.low()-spot,spot-b.high()))/spot>0.015)continue;
            zones.add(new Zone(bull,b.low(),b.high(),a.get(confirm).time().plusSeconds(step),touched,dist,age,width,retests,touched&&age<3&&width>=0.5&&width<=1.5));
        }
        zones.sort(Comparator.comparingDouble(Zone::distanceRanges).thenComparing(Zone::confirmed,Comparator.reverseOrder()));
        return List.copyOf(zones.stream().limit(6).toList());
    }
    private static boolean valid(Ohlcv b){return Double.isFinite(b.open())&&Double.isFinite(b.close())&&Double.isFinite(b.high())&&Double.isFinite(b.low())&&b.low()>0&&b.high()>=Math.max(b.open(),b.close())&&b.low()<=Math.min(b.open(),b.close());}
}
