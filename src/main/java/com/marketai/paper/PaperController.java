package com.marketai.paper;

import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;
import java.time.*;
import com.marketai.domain.OptionInstrument;

@RestController
@RequestMapping("/api/v1/paper")
public class PaperController {
    private final Map<UUID, Trade> trades = new LinkedHashMap<>();
    private final com.marketai.market.MarketTickService ticks;
    private boolean halted=true;
    private final com.marketai.broker.ExecutionLedger execution;
    public synchronized void armRecommendations(){halted=false;}
    @PostMapping("/kill") public synchronized Map<String,Object> kill(){halted=true;for(var t:trades.values())if(t.status.equals("PENDING")){t.status="EXPIRED";t.rejectionReason="Kill switch";}persist();return status();}
    public synchronized boolean halted(){return halted;}
    private final Map<String, Double> prices = new LinkedHashMap<>();
    private final Map<String,OptionInstrument> instruments=new LinkedHashMap<>();
    @org.springframework.beans.factory.annotation.Value("${autonomy.entry-tolerance:0.005}") private double entryTolerance=0.005;
    private boolean moved(double original,double latest){return Math.abs(latest-original)/original>Math.max(0,Math.min(.005,entryTolerance));}
    public synchronized boolean cooling(String key){return trades.values().stream().anyMatch(t->key.equals(t.instrument)&&t.created.plusSeconds(120).isAfter(Instant.now()));}
    private final com.marketai.broker.RiskLimits limits;
    private LocalDate day=LocalDate.now(ZoneId.of("Asia/Kolkata"));
    private int count=0;
    private double dailyPnl=0;
    private final com.marketai.phase4.Journal journal;
    public record Snapshot(Map<UUID,Trade> trades,Map<String,Double> prices,LocalDate day,int count,double dailyPnl){}
    public PaperController(com.marketai.phase4.Journal journal,com.marketai.market.MarketTickService ticks,com.marketai.broker.ExecutionLedger execution,com.marketai.broker.RiskLimits limits){this.limits=limits;this.execution=execution;this.ticks=ticks;this.journal=journal;journal.load("live-recommendations",Snapshot.class).ifPresent(s->{trades.putAll(s.trades()); for(Trade t:trades.values())if(t.contract!=null&&(t.status.equals("OPEN")||t.status.equals("PENDING")))instruments.put(t.instrument,t.contract); prices.keySet().retainAll(instruments.keySet());day=s.day();count=s.count();dailyPnl=s.dailyPnl();});}
    public synchronized boolean hasOpenPosition(){return trades.values().stream().anyMatch(t->t.status.equals("OPEN"));}
    /** Real positions in the market that came from an underlying-level strategy (for the Executioner). */
    public synchronized List<Trade> openLiveTrades(){sync();var out=new ArrayList<Trade>();for(Trade t:trades.values())if(("OPEN".equals(t.status)||"BROKER_SUBMITTED".equals(t.status))&&t.underlyingKey!=null&&t.underlyingEntry>0)out.add(t);return out;}
    /** Contracts of suggestions still waiting for approval: their prices must keep streaming until the suggestion is approved, rejected or expired. */
    public synchronized List<String> pendingInstruments(){expire();var out=new ArrayList<String>();for(Trade t:trades.values())if("PENDING".equals(t.status)&&t.instrument!=null)out.add(t.instrument);return out;}
    public synchronized boolean hasActiveTrade(){expire();return trades.values().stream().anyMatch(t->t.status.equals("OPEN")||t.status.equals("PENDING"));}
    private void persist(){journal.save("live-recommendations",new Snapshot(trades,prices,day,count,dailyPnl));}

    public static class Trade {
        public UUID id=UUID.randomUUID();
        public String instrument, status="PENDING";
        public OptionInstrument contract;
        public double entry, stop, target, pnl, exit;
        public int quantity;
        public String analysis;
        /** Saved when the suggestion is made: the risk checks' decision, the free money, and whether it was meant as a real order. */
        public String riskStatus, riskReason, intent; public Double capitalAtEntry;
        /** What was suggested; entry and quantity above become the broker's fill once there is one. */
        public double plannedEntry; public int plannedQuantity;
        public String rejectionReason;
        public Instant created=Instant.now();
        public String reason="Manual live quote candidate; not a validated strategy signal";
        // Set for strategy (underlying-level) recommendations; null/0 for manual and momentum candidates.
        public String setup, direction, underlyingKey, underlyingSymbol;
        public double underlyingEntry, underlyingStop, underlyingTarget;
        public Instant timeStop;
        // Broker lifecycle (filled from the execution ledger) and spread advice details.
        public Instant closed;
        public String spreadName, spreadKind;
        public List<Map<String,Object>> legs;
        public double maxProfit, maxLoss, breakeven;
    }
    /** Spread idea from the strategy: shown on the dashboard, never ordered by the app. */
    public record Advice(String instrument,String name,String kind,List<Map<String,Object>> legs,int quantity,double net,double maxProfit,double maxLoss,double breakeven,String direction,String underlyingKey,String underlyingSymbol,double underlyingEntry,double underlyingStop,double underlyingTarget,Instant timeStop,String reason){}
    public synchronized Trade advice(Advice a){rollover();var c=instruments.get(a.instrument());if(c==null)throw bad("Unknown live instrument");
        Trade t=new Trade();t.instrument=a.instrument();t.contract=c;t.status="ADVICE";t.entry=a.net();t.quantity=a.quantity();t.spreadName=a.name();t.spreadKind=a.kind();t.legs=a.legs();
        t.maxProfit=a.maxProfit();t.maxLoss=a.maxLoss();t.breakeven=a.breakeven();t.setup=a.name();t.direction=a.direction();t.underlyingKey=a.underlyingKey();t.underlyingSymbol=a.underlyingSymbol();
        t.underlyingEntry=a.underlyingEntry();t.underlyingStop=a.underlyingStop();t.underlyingTarget=a.underlyingTarget();t.timeStop=a.timeStop();t.reason=a.reason();trades.put(t.id,t);persist();return t;}
    /** Moves approved trades through OPEN and CLOSED from their broker fills; counts realized P&L once. */
    private void sync(){
        for(Trade t:trades.values()){
            if(!t.status.equals("BROKER_SUBMITTED")&&!t.status.equals("OPEN"))continue;
            var os=execution.ordersFor(t.id.toString());if(os.isEmpty())continue;
            int bq=0,sq=0;double bv=0,sv=0;boolean buyWorking=false;
            for(var o:os){if(o.side().equals("BUY")){bq+=o.filled();bv+=o.filled()*o.average();if(!com.marketai.broker.ExecutionLedger.terminalStatus(o.status()))buyWorking=true;}else{sq+=o.filled();sv+=o.filled()*o.average();}}
            if(bq==0){if(!buyWorking){t.status="NOT_FILLED";t.rejectionReason="The buy order was not filled and was cancelled";}continue;}
            double in=bv/bq;t.entry=round(in);t.quantity=bq;
            if(sq>=bq){double out=sv/sq;t.exit=round(out);t.pnl=round((out-in)*bq);t.status="CLOSED";t.closed=Instant.now();dailyPnl+=t.pnl;}
            else{t.status="OPEN";var q=ticks.fresh(t.instrument);double realized=sq>0?(sv/sq-in)*sq:0;if(q!=null&&q.bid().signum()>0)t.pnl=round(realized+(q.bid().doubleValue()-in)*(bq-sq));}
        }
    }
    /** Exact levels from the strategy: premium stop/target, quantity and the underlying levels that decide the exit. */
    public record Plan(String instrument,double stop,double target,int quantity,String setup,String direction,String underlyingKey,String underlyingSymbol,double underlyingEntry,double underlyingStop,double underlyingTarget,Instant timeStop){}
    public double capital(){return limits.capital();}
    public synchronized boolean remotePaperAllowed(){return !halted&&!liveOrdersOn()&&!Boolean.TRUE.equals(execution.status().get("emergencyHalt"))&&!Boolean.TRUE.equals(dayStop().get("paused"))&&riskAvailable()>0&&freeCapital()>0;}
    /** True while the live-orders switch is on (real Upstox orders). The AI pilot never acts then. */
    public boolean liveOrdersOn(){return Boolean.TRUE.equals(execution.status().get("liveSwitch"));}
    /**
     * Today's loss stop. Counts closed app trades plus what open positions have lost so far (gains on open positions are not counted,
     * so a paper profit never hides a loss). Paused when the loss reaches the daily limit or the trade count reaches its limit.
     */
    private volatile java.util.function.Supplier<String> pauseSource=()->null;
    /** Another part of the app (the losing-streak pause) can switch new suggestions and approvals off; it returns the reason, or null. */
    public void setPauseSource(java.util.function.Supplier<String> source){pauseSource=source==null?()->null:source;}
    /** Every app trade of now, as last updated; and the money not tied up in open ones. Reads only: nothing is refreshed or saved. */
    public synchronized List<Trade> current(){return List.copyOf(trades.values());}
    public synchronized double freeCapital(){double used=0;for(Trade t:trades.values())if("OPEN".equals(t.status)||"BROKER_SUBMITTED".equals(t.status))used+=t.entry*t.quantity;return limits.capital()-used;}
    /** Closed app trades, with their final P&L from the broker fills. */
    public synchronized List<Trade> closedTrades(){sync();var out=new ArrayList<Trade>();for(Trade t:trades.values())if("CLOSED".equals(t.status)&&t.closed!=null)out.add(t);return out;}
    public synchronized Map<String,Object> dayStop(){rollover();sync();
        double open=0;for(Trade t:trades.values())if(t.status.equals("OPEN")&&t.pnl<0)open+=t.pnl;
        double net=dailyPnl+open-chargesToday();double limit=limits.loss(); // brokerage and taxes are lost money too
        boolean lossHit=net<=-limit;boolean tradesHit=count>=limits.trades();
        var m=new LinkedHashMap<String,Object>();
        m.put("pnl",round(net));m.put("realized",round(dailyPnl));m.put("limit",limit);m.put("remaining",round(Math.max(0,limit+net)));
        m.put("usedPct",limit>0?Math.min(100,Math.max(0,round(-net/limit*100))):0);
        m.put("trades",count);m.put("tradeLimit",limits.trades());m.put("riskPerTrade",limits.risk());
        String streakReason=pauseSource.get();
        m.put("paused",lossHit||tradesHit||streakReason!=null);m.put("lossStreak",streakReason!=null);
        m.put("reason",streakReason!=null?streakReason:lossHit?"Today's loss reached the limit of INR "+Math.round(limit):tradesHit?"Today's trade count reached the limit of "+limits.trades():"");
        return m;}
    public synchronized double riskAvailable(){rollover();return availableRisk();}
    public synchronized String statusOf(UUID id){Trade t=trades.get(id);return t==null?"UNKNOWN":t.status;}
    private double round(double v){return Math.round(v*100.0)/100.0;}
    private void rollover(){LocalDate now=LocalDate.now(ZoneId.of("Asia/Kolkata")); if(!now.equals(day)){day=now;count=0;dailyPnl=0; for(Trade t:trades.values()) if(t.status.equals("PENDING")){t.status="EXPIRED";t.rejectionReason="Trading day changed";}}}
    private ResponseStatusException bad(String message){return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);}
    @GetMapping
    public synchronized Map<String,Object> status() {
        rollover();
        expire();
        sync();
        refreshQuotes();
        persist();
        double openPnl=0,inUse=0,charges=0;var previews=new LinkedHashMap<String,Object>();var today=LocalDate.now(ZoneId.of("Asia/Kolkata"));
        for(Trade t:trades.values()){
            if("OPEN".equals(t.status)||"BROKER_SUBMITTED".equals(t.status)){inUse+=t.entry*t.quantity;if("OPEN".equals(t.status))openPnl+=t.pnl;}
            var cost=com.marketai.audit.CostModel.forKey(t.instrument);
            if("CLOSED".equals(t.status)&&t.closed!=null&&t.exit>0&&t.closed.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate().equals(today))charges+=cost.roundTrip(t.entry,t.exit,t.quantity);
            if("PENDING".equals(t.status)&&t.entry>0&&t.quantity>0)previews.put(t.id.toString(),preview(cost,t.entry,t.stop,t.target,t.quantity));
        }
        return Map.ofEntries(
            Map.entry("dailyTradeLimit", limits.trades()),
            Map.entry("dailyLossLimit", limits.loss()),
            Map.entry("riskPerTrade", limits.risk()),
            Map.entry("riskLeftToday", round(Math.max(0,limits.loss()+dailyPnl+openPnl))),
            Map.entry("capitalInUse", round(inUse)),
            Map.entry("chargesToday", round(charges)),
            Map.entry("netPnlAfterCharges", round(dailyPnl-charges)),
            Map.entry("marketOpen", com.marketai.autonomy.UniverseScanner.session()),
            Map.entry("previews", previews),
            Map.entry("mode", "LIVE_RECOMMENDATION"),
            Map.entry("serverTime", Instant.now().toString()),
            Map.entry("prices", new LinkedHashMap<>(prices)),
            Map.entry("contracts", contracts()),
            Map.entry("trades", List.copyOf(trades.values())),
            Map.entry("capital", limits.capital()),
            Map.entry("dailyPnl", round(dailyPnl)),
            Map.entry("dailyTrades", count),
            Map.entry("affordability", affordability()),
            Map.entry("halted", halted),
            Map.entry("displayQuotes", displayQuotes())
        );
    }
    public synchronized void watch(List<OptionInstrument> selected){
        var keep=new HashSet<String>(); for(Trade t:trades.values())if(t.status.equals("OPEN")||t.status.equals("PENDING"))keep.add(t.instrument);
        for(var c:selected){String k=c.instrumentKey();keep.add(k);instruments.put(k,c);}
        instruments.keySet().retainAll(keep);prices.keySet().retainAll(keep);persist();
    }
    /**
     * Scalp mode: makes a stock tradable as shares (intraday). Kept as an instrument with type EQ, lot 1,
     * the NSE tick for its price and no expiry (today), so the same recommendation and approval path is used.
     */
    public synchronized OptionInstrument registerShares(String key,String symbol,double price,double tick){
        var c=new OptionInstrument(key,symbol,symbol+" shares (intraday)",java.math.BigDecimal.ZERO,LocalDate.now(ZoneId.of("Asia/Kolkata")),"EQ",1,price,"UPSTOX_LIVE",java.math.BigDecimal.valueOf(tick));
        instruments.put(key,c);refreshQuotes();persist();return c;}
    public synchronized void addWatch(OptionInstrument c){if(!instruments.containsKey(c.instrumentKey())&&instruments.size()>=100)throw bad("Watchlist full; reload a chain to replace it");instruments.put(c.instrumentKey(),c);persist();}
    /** Shares have no open interest; options must have some. */
    public synchronized boolean liquid(String key){var t=ticks.fresh(key);return t!=null&&t.volume()>0&&(key.contains("_EQ|")||t.openInterest()>0)&&t.bid().signum()>0&&t.ask().compareTo(t.bid())>=0&&t.ask().subtract(t.bid()).doubleValue()/t.ask().doubleValue()<=.02;} 
    /** Estimated brokerage and taxes of the trades closed today. */
    private double chargesToday(){double sum=0;var today=LocalDate.now(ZoneId.of("Asia/Kolkata"));for(Trade t:trades.values())if("CLOSED".equals(t.status)&&t.closed!=null&&t.exit>0&&t.entry>0&&t.quantity>0&&t.closed.atZone(ZoneId.of("Asia/Kolkata")).toLocalDate().equals(today))sum+=com.marketai.audit.CostModel.forKey(t.instrument).roundTrip(t.entry,t.exit,t.quantity);return sum;}
    private double availableRisk(){return Math.max(0,Math.min(limits.risk(),limits.loss()+dailyPnl-chargesToday()));}
    public synchronized Map<String,LotSizing.Budget> affordability(){rollover();var result=new LinkedHashMap<String,LotSizing.Budget>();for(var e:prices.entrySet())result.put(e.getKey(),LotSizing.budget(e.getValue(),instruments.get(e.getKey()).lotSize(),limits.capital(),availableRisk()));return result;}
    @GetMapping("/affordability") public synchronized Map<String,LotSizing.Budget> budgets(){return affordability();}
    private Map<String,OptionInstrument> contracts(){var result=new LinkedHashMap<String,OptionInstrument>(); for(String key:instruments.keySet())result.put(key,instruments.get(key));return result;}
    public synchronized void annotate(UUID id,String reason,String analysis){Trade t=trades.get(id);if(t!=null){t.reason=reason;t.analysis=analysis;persist();}}
    @PostMapping("/candidate") public synchronized Trade candidate(@RequestParam(name="instrument") String instrument){rollover(); refreshQuotes(); expire(); if(execution.busy()||halted||!com.marketai.autonomy.UniverseScanner.session()||!liquid(instrument))throw bad("Live recommendations halted or quote unavailable"); if((boolean)dayStop().get("paused")) throw bad("Daily risk limit reached"); if(!prices.containsKey(instrument)||instruments.get(instrument).expiryDate().isBefore(day)) throw bad("Unknown or stale live instrument"); if(trades.values().stream().anyMatch(t->t.status.equals("PENDING")||t.status.equals("OPEN"))) throw bad("Resolve existing candidate or position first"); Trade t=new Trade(); t.instrument=instrument; t.contract=instruments.get(instrument); t.entry=prices.get(instrument); t.stop=round(t.entry*.95); t.target=round(t.entry*1.10); var budget=LotSizing.budget(t.entry,t.contract.lotSize(),limits.capital(),availableRisk()); t.quantity=budget.quantity(); if(t.quantity<1) throw bad("Cannot fund one lot: required risk INR "+budget.riskPerLot()+", available INR "+budget.availableRisk()+", capital per lot INR "+budget.capitalPerLot()+", conservative maximum premium INR "+budget.maximumPremium()); t.intent=liveOrdersOn()?"LIVE":"PAPER";t.capitalAtEntry=freeCapital();t.plannedEntry=t.entry;t.plannedQuantity=t.quantity; trades.put(t.id,t); persist(); return t;}
    /** Strategy candidate: same safety checks as candidate(), but stop, target and size come from the plan. */
    public synchronized Trade candidate(Plan p){rollover(); refreshQuotes(); expire(); String instrument=p.instrument(); if(execution.busy()||halted||!com.marketai.autonomy.UniverseScanner.session()||!liquid(instrument))throw bad("Live recommendations halted or quote unavailable"); if((boolean)dayStop().get("paused")) throw bad("Daily risk limit reached"); if(!prices.containsKey(instrument)||instruments.get(instrument).expiryDate().isBefore(day)) throw bad("Unknown or stale live instrument"); if(trades.values().stream().anyMatch(t->t.status.equals("PENDING")||t.status.equals("OPEN"))) throw bad("Resolve existing candidate or position first");
        double entry=prices.get(instrument); if(!(p.stop()>0)||p.stop()>=entry||p.target()<=entry)throw bad("Plan levels no longer valid at the current ask "+entry);
        var c=instruments.get(instrument); int allowed=LotSizing.quantity(entry,p.stop(),c.lotSize(),limits.capital(),availableRisk()); int qty=Math.min(p.quantity(),allowed); if(qty<1)throw bad("Cannot fund one lot within risk limits at the current ask");
        Trade t=new Trade(); t.instrument=instrument; t.contract=c; t.entry=entry; t.stop=p.stop(); t.target=p.target(); t.quantity=qty;
        t.setup=p.setup(); t.direction=p.direction(); t.underlyingKey=p.underlyingKey(); t.underlyingSymbol=p.underlyingSymbol(); t.underlyingEntry=p.underlyingEntry(); t.underlyingStop=p.underlyingStop(); t.underlyingTarget=p.underlyingTarget(); t.timeStop=p.timeStop();
        t.intent=liveOrdersOn()?"LIVE":"PAPER";t.capitalAtEntry=freeCapital();t.plannedEntry=entry;t.plannedQuantity=qty;
        trades.put(t.id,t); persist(); return t;}
    /** The decision of the pre-trade audit for this suggestion; written once by the agent that asked for it. */
    public synchronized void risk(UUID id,String status,String reason){Trade t=trades.get(id);if(t==null)return;t.riskStatus=status;t.riskReason=reason;persist();}
    @PostMapping("/{id}/approve") public synchronized Trade approve(@PathVariable(name="id") UUID id){
        String streakReason=pauseSource.get(); if(streakReason!=null)throw bad("Paused: "+streakReason); Trade t=pending(id); if(halted||!liquid(t.instrument))throw bad("Halted or quote unavailable");
        if(!t.instrument.startsWith("NSE_FO|")&&!t.instrument.startsWith("NSE_EQ|"))throw bad("Live orders are only enabled for NSE options and NSE shares. If you agree with this SENSEX/BSE recommendation, place it yourself in Upstox.");
        revalidate(t); // the price may have moved since the suggestion was made
        if(t.target>0&&t.entry>0){var pv=preview(com.marketai.audit.CostModel.forKey(t.instrument),t.entry,t.stop,t.target,t.quantity);if(((Number)pv.get("netIfTarget")).doubleValue()<=0)throw bad("Charges would eat the whole gain at the target: not ordering");}
        if(t.entry*t.quantity>freeCapital()+0.01)throw bad("Not enough free capital for this trade: not ordering");
        var exits=t.underlyingKey==null?com.marketai.broker.ExecutionLedger.ExitPlan.legacy():new com.marketai.broker.ExecutionLedger.ExitPlan(t.stop/t.entry,t.target/t.entry,t.underlyingKey,t.direction,t.underlyingStop,t.underlyingTarget,t.timeStop==null?0:t.timeStop.toEpochMilli());
        try {execution.buy(id.toString(),t.instrument,t.quantity,t.contract.lotSize(),t.entry,t.contract.tickSize(),exits);} catch(IllegalStateException e){throw bad(e.getMessage());} t.status="BROKER_SUBMITTED";t.intent="LIVE";count++;persist();return t;
    }
    /** What a pending suggestion would earn or lose after charges: at the target, and at the stop-loss (buying and selling at those prices). Pure. */
    private static double r2(double v){return Math.round(v*100.0)/100.0;}
    static Map<String,Object> preview(com.marketai.audit.CostModel cost,double entry,double stop,double target,int qty){
        double cT=cost.roundTrip(entry,target,qty),cS=cost.roundTrip(entry,stop,qty);
        var m=new LinkedHashMap<String,Object>();
        m.put("chargesIfTarget",r2(cT));m.put("netIfTarget",r2((target-entry)*qty-cT));
        m.put("chargesIfStop",r2(cS));m.put("netIfStop",r2((stop-entry)*qty-cS));
        return m;
    }
    /** Checked again at the moment of ordering: the underlying must have a fresh price that is still between the stop and the target. */
    private void revalidate(Trade t){
        if(t.underlyingKey==null||!(t.underlyingStop>0)||!(t.underlyingTarget>0))return;
        var u=ticks.fresh(t.underlyingKey);
        if(u==null)throw bad("No fresh price for the underlying: not ordering");
        if(!stillBetween("PE".equals(t.direction),u.ltp().doubleValue(),t.underlyingStop,t.underlyingTarget))throw bad("The price has already reached the stop or the target: not ordering");
    }
    static boolean stillBetween(boolean put,double px,double stop,double target){return put?(px<stop&&px>target):(px>stop&&px<target);}
    @PostMapping("/{id}/reject") public synchronized Trade reject(@PathVariable(name="id") UUID id){Trade t=pending(id);t.status="REJECTED";persist();return t;}
    public synchronized void expirePending(String reason){for(var t:trades.values())if(t.status.equals("PENDING")){t.status="EXPIRED";t.rejectionReason=reason;}persist();}
    private Map<String,Object> displayQuotes(){var out=new LinkedHashMap<String,Object>();for(String k:instruments.keySet()){var t=ticks.lastKnown(k);if(t!=null)out.put(k,Map.of("ltp",t.ltp(),"ask",t.ask(),"exchangeTime",t.exchangeTime().toString(),"stale",!prices.containsKey(k)));}return out;}
    private void expire(){for(Trade t:trades.values())if(t.status.equals("PENDING")&&!Instant.now().isBefore(t.created.plusSeconds(60))){t.status="EXPIRED";t.rejectionReason="Candidate approval window of 60 seconds expired";}}
    private Trade pending(UUID id){expire();Trade t=trades.get(id);if(t==null)throw bad("Candidate not found");if(!t.status.equals("PENDING")){persist();throw bad(t.rejectionReason!=null?t.rejectionReason:"Candidate is already "+t.status);}return t;}
    private void refreshQuotes(){prices.clear();if(!com.marketai.autonomy.UniverseScanner.session())return;for(String k:instruments.keySet()){var t=ticks.fresh(k);if(t!=null&&t.ask().signum()>0)prices.put(k,t.ask().doubleValue());}}
    @PostMapping("/{id}/close") public synchronized Trade closePosition(@PathVariable(name="id") UUID id){throw bad("No live execution support; manage broker positions in Upstox");}
    @PostMapping("/tick") public synchronized Map<String,Object> tick(){rollover();expire();sync();refreshQuotes();return status();}
}
