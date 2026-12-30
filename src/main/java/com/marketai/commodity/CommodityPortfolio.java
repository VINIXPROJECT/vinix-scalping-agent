package com.marketai.commodity;

import java.time.*;
import java.util.*;

/** The main paper account only. Lab accounts never share this ledger. All admissions are made under the desk lock. */
final class CommodityPortfolio {
    static final String VERSION = "commodity-portfolio-v1";
    private CommodityPortfolio() {}
    record Snapshot(double realizedToday, double unrealizedLoss, double reservedRisk, double dailyLeft,
                    double equity, double freeMargin, double usedMargin, double drawdown, int tradesToday,
                    int open, boolean unknown, boolean staleMarks) {}
    record Admission(List<Check> checks, double margin, String marginSource) {}
    static boolean finite(double x) { return Double.isFinite(x); }
    static boolean positive(double x) { return finite(x) && x > 0; }
    static boolean known(PaperTrade t) { return !t.open() && t.closedAt != null && t.netInr != null && finite(t.netInr) && !t.estimatedExit && (t.exitQuality == null || "VERIFIED".equals(t.exitQuality)); }
    static String group(String id) { return switch(id) { case "CRUDE", "NATGAS" -> "energy"; case "GOLD", "ZINC" -> "metals"; default -> id; }; }
    static Snapshot snapshot(CommodityConfig k, List<PaperTrade> all, Instant now) {
        var day = now.atZone(MarketHours.IST).toLocalDate(); double today=0, realized=0, peak=0, marked=0, reserved=0, margin=0; int n=0, open=0; boolean unknown=false, stale=false;
        var closed=all.stream().filter(t->!t.open()&&t.closedAt!=null&&!t.closedAt.isAfter(now)).sorted(Comparator.comparing(t->t.closedAt)).toList();
        for(var t:closed) { boolean same=day.equals(t.closedAt.atZone(MarketHours.IST).toLocalDate()); if(!known(t)&&same) unknown=true;
            double x=t.netInr!=null&&finite(t.netInr)?t.netInr:0; if(!known(t)) x=Math.min(0,x); realized+=x; peak=Math.max(peak,realized); if(same)today+=x; }
        for(var t:all) {
            if(t.openedAt==null){unknown=true;continue;} if(t.openedAt.isAfter(now))continue;
            if(day.equals(t.openedAt.atZone(MarketHours.IST).toLocalDate()))n++;
            if(!t.open()&&t.closedAt==null){unknown=true;continue;} if(!Account.openAt(t,now))continue; open++;
            CommoditySpec s; try {s=CommoditySpec.of(t.commodity);}catch(IllegalArgumentException e){unknown=true;continue;} if((t.side!=1&&t.side!=-1)||!positive(t.entry)||!positive(t.stop)||!positive(t.last)||!positive(t.riskInr)||t.lots!=1||t.perPoint!=s.perPoint()){unknown=true;continue;}
            if(t.portfolioMarkAt==null||t.portfolioMarkAt.isAfter(now)||Duration.between(t.portfolioMarkAt,now).getSeconds()>k.portfolioMarkSeconds)stale=true;
            double mark=t.gross(t.last)-Risk.directionalCosts(s,k,t.side,t.entry,t.last);
            double fill=TradeManager.slip(t,t.stop,k,s), stop=t.gross(fill)-Risk.directionalCosts(s,k,t.side,t.entry,fill);
            if(!finite(mark)||!finite(stop)){unknown=true;continue;}
            marked+=Math.max(0,-mark); reserved+=Math.max(0,Math.max(-mark,-stop));
            // Legacy positions or missing broker margins reserve full contract value, never zero.
            margin+=positive(t.marginInr)?t.marginInr:t.entry*s.perPoint()*t.lots;
        }
        double equity=k.portfolioCapital+realized-marked;
        return new Snapshot(today,marked,reserved,Math.max(0,k.dailyLoss+Math.min(0,today)-reserved),equity,Math.max(0,equity-margin),margin,Math.max(0,peak-realized+marked),n,open,unknown,stale);
    }
    static Admission check(CommodityConfig k,List<PaperTrade> all,CommoditySpec s,String contract,int side,Instant origin,double entry,double stop,double atr,double risk,Double brokerMargin,Instant now) {
        var p=snapshot(k,all,now);var checks=new ArrayList<Check>();
        boolean limits=positive(k.portfolioCapital)&&positive(k.dailyLoss)&&positive(k.portfolioOpenRisk)&&positive(k.portfolioMaxDrawdown)&&k.portfolioMaxPositions>0&&k.portfolioMaxGroup>0&&k.portfolioConsecutiveLosses>0&&k.portfolioCooldownMinutes>0&&k.portfolioMarkSeconds>0&&k.portfolioQuoteSeconds>0&&finite(k.portfolioMaxDepthTicks)&&k.portfolioMaxDepthTicks>=0&&finite(k.portfolioInvalidationAtr)&&k.portfolioInvalidationAtr>=0;
        checks.add(Check.of("Portfolio configuration",limits,"Capital, risk, drawdown and loss controls must be valid"));
        checks.add(Check.of("Portfolio data",!p.unknown&&!p.staleMarks,"Unknown outcome: "+p.unknown+", stale open marks: "+p.staleMarks));
        boolean actual=Account.fits(s,entry,brokerMargin);double margin=actual?brokerMargin:entry*s.perPoint();String source=actual?"BROKER":"FULL_NOTIONAL_FALLBACK";
        checks.add(Check.of("Portfolio capital and margin",positive(margin)&&positive(p.equity)&&margin<=p.freeMargin,source+": needs "+Risk.inr(margin)+", free "+Risk.inr(p.freeMargin)));
        checks.add(Check.of("Portfolio daily risk",positive(risk)&&risk<=p.dailyLeft&&p.realizedToday>-k.dailyLoss,"Remaining including open risk "+Risk.inr(p.dailyLeft)+", new "+Risk.inr(risk)));
        checks.add(Check.of("Portfolio aggregate risk",positive(risk)&&p.reservedRisk+risk<=k.portfolioOpenRisk,"Reserved plus new "+Risk.inr(p.reservedRisk+risk)+", max "+Risk.inr(k.portfolioOpenRisk)));
        checks.add(Check.of("Portfolio drawdown",positive(risk)&&p.drawdown+Math.max(0,p.reservedRisk-p.unrealizedLoss)+risk<=k.portfolioMaxDrawdown,"Current drawdown plus proposed risk "+Risk.inr(p.drawdown+Math.max(0,p.reservedRisk-p.unrealizedLoss)+risk)+", max "+Risk.inr(k.portfolioMaxDrawdown)));
        long group=all.stream().filter(t->t.openedAt!=null&&Account.openAt(t,now)&&group(s.id()).equals(group(t.commodity))).count();
        checks.add(Check.of("Portfolio correlated exposure",p.open<k.portfolioMaxPositions&&group<k.portfolioMaxGroup,"Open "+p.open+"/"+k.portfolioMaxPositions+", "+group(s.id())+" "+group+"/"+k.portfolioMaxGroup));
        checks.add(Check.of("Portfolio trade count",p.tradesToday<k.maxTradesPerDay,"Today "+p.tradesToday+"/"+k.maxTradesPerDay));
        var prior=all.stream().filter(t->!t.open()&&t.closedAt!=null&&!t.closedAt.isAfter(now)&&s.id().equals(t.commodity)&&t.side==side).sorted(Comparator.comparing((PaperTrade t)->t.closedAt).reversed()).toList();
        int streak=0;Instant latest=null;for(var t:prior){if(!known(t)||t.netInr>=0)break;if(latest==null)latest=t.closedAt;streak++;}
        Instant until=latest==null?null:latest.plusSeconds(60L*k.portfolioCooldownMinutes);
        checks.add(Check.of("Portfolio consecutive loss pause",streak<k.portfolioConsecutiveLosses||until==null||!now.isBefore(until),streak+" consecutive same-side losses; cooldown until "+until));
        // Stop proximity is a proxy for the failed zone, not an invented support/resistance ID. Do not compare prices across rolled contracts.
        var failed=prior.stream().filter(t->known(t)&&t.netInr<0&&Objects.equals(contract,t.contractKey)&&t.exitReason!=null&&t.exitReason.toLowerCase(Locale.ROOT).contains("stop")&&t.closedAt.atZone(MarketHours.IST).toLocalDate().equals(now.atZone(MarketHours.IST).toLocalDate())).findFirst().orElse(null);
        boolean fresh=failed==null||origin!=null&&origin.isAfter(failed.closedAt)&&positive(atr)&&Math.abs(stop-failed.initialStop)>k.portfolioInvalidationAtr*atr;
        // A stopped trade in either direction ends the old setup: the next one must start from a cross after that stop.
        var anyStop=all.stream().filter(t->!t.open()&&t.closedAt!=null&&!t.closedAt.isAfter(now)&&s.id().equals(t.commodity)&&known(t)&&t.netInr<0&&t.exitReason!=null&&t.exitReason.toLowerCase(Locale.ROOT).contains("stop")&&t.closedAt.atZone(MarketHours.IST).toLocalDate().equals(now.atZone(MarketHours.IST).toLocalDate())).map(t->t.closedAt).max(Comparator.naturalOrder()).orElse(null);
        fresh=fresh&&(anyStop==null||origin!=null&&origin.isAfter(anyStop));
        int lost=lossesToday(all,s.id(),now);
        checks.add(Check.of("Commodity losses today",lost<k.dailyLossesEach,lost+" of "+k.dailyLossesEach+" losing trades in "+s.name()+" today, buys and sells together"+(lost>=k.dailyLossesEach?"; no new entry here until the next trading day":"")));
        checks.add(Check.of("Portfolio fresh setup",fresh,anyStop!=null&&(origin==null||!origin.isAfter(anyStop))?"The cross must come after the last stop in "+s.name()+" at "+anyStop:failed==null?"No failed same-side zone today":"New cross must postdate "+failed.closedAt+" and stop must differ from "+failed.initialStop+" by more than "+k.portfolioInvalidationAtr+" ATR"));
        return new Admission(List.copyOf(checks),margin,source);
    }
    /** Finished losing trades of one commodity on today's trading day, both directions. Counted from the saved trades, so it survives a restart and starts again the next day. */
    static int lossesToday(List<PaperTrade> all,String id,Instant now){var day=now.atZone(MarketHours.IST).toLocalDate();return (int)all.stream().filter(t->id.equals(t.commodity)&&!t.open()&&t.closedAt!=null&&!t.closedAt.isAfter(now)&&t.closedAt.atZone(MarketHours.IST).toLocalDate().equals(day)&&(t.netInr==null||!Double.isFinite(t.netInr)||t.netInr<0)).count();}
    /** Depth has only the quote request timestamp in this feed, not an independent exchange timestamp. Both sides must be executable. */
    static CommodityBroker.Fill fill(CommoditySpec s,CommodityConfig k,int side,CommodityBroker.Quote q,Depth.Unit unit,Instant now){
        if(k.portfolioQuoteSeconds<=0||!finite(k.portfolioMaxDepthTicks)||k.portfolioMaxDepthTicks<0||!finite(k.slippageTicks)||k.slippageTicks<0||q==null||!q.fresh(now,CommodityBroker.TRADED_WITHIN)||Duration.between(q.seenAt(),now).getSeconds()>=k.portfolioQuoteSeconds)return new CommodityBroker.Fill(null,"Final quote missing or stale");
        if(!finite(q.spreadPct())||q.spreadPct()>k.maxSpreadPct)return new CommodityBroker.Fill(null,"Final spread missing or too wide");
        if(q.depth()==null||q.depth().problem()!=null||unit==null||unit.value()==null)return new CommodityBroker.Fill(null,"Final depth missing, invalid or quantity units unknown");
        if(Math.abs(q.depth().bids().get(0).price()-q.bid())>1e-8||Math.abs(q.depth().asks().get(0).price()-q.ask())>1e-8)return new CommodityBroker.Fill(null,"Final quote and depth disagree");
        var f=q.depth().take(side,1,unit.value(),1); if(f.price()==null)return new CommodityBroker.Fill(null,f.problem());
        double best=side>0?q.ask():q.bid();if(side*(f.price()-best)>k.portfolioMaxDepthTicks*s.tick()+1e-8)return new CommodityBroker.Fill(null,"Depth execution exceeds slippage cap");
        double px=f.price()+side*k.slippageTicks*s.tick();if(!positive(px))return new CommodityBroker.Fill(null,"Invalid executable price");return new CommodityBroker.Fill(side>0?s.up(px):s.down(px),null);
    }
}
