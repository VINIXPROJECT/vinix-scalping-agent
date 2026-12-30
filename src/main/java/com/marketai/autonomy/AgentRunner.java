package com.marketai.autonomy;

import com.marketai.paper.PaperController;
import com.marketai.ai.AnalysisQueue;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import java.util.*;
import java.time.Instant;

@RestController
@RequestMapping("/api/v1/autonomy")
public class AgentRunner {
    private final PaperController paper;
    private final CandleWarmup warmup;
    private final UniverseScanner universe;
    private int cycle;
    private final com.marketai.market.MarketTickService ticks;
    private final Map<String,Instant> seen=new HashMap<>();
    private List<Map<String,Object>> diagnostics=List.of();
    private List<Map<String,Object>> rankings=List.of();
    private final AnalysisQueue ai;
    private final ObjectMapper mapper;
    private final com.marketai.phase4.Telegram telegram;
    private final com.marketai.audit.AuditService audit;
    private final com.marketai.strategy.StrategyService strategy;
    private final com.marketai.strategy.ShadowTracker shadow;
    private final com.marketai.audit.AuditData data;
    private final Map<String,java.time.LocalDate> usedToday=new HashMap<>();
    private List<Map<String,Object>> setups=List.of();
    private final Map<String,List<Double>> history = new LinkedHashMap<>();
    private volatile boolean running;
    private boolean prepareRequested;
    private String note="Stopped";
    private String explanation="";
    private Instant lastScan;
    private UUID latestCandidate;
    public AgentRunner(PaperController paper,AnalysisQueue ai,ObjectMapper mapper,com.marketai.phase4.Telegram telegram,UniverseScanner universe,com.marketai.market.MarketTickService ticks,CandleWarmup warmup,com.marketai.audit.AuditService audit,com.marketai.strategy.StrategyService strategy,com.marketai.strategy.ShadowTracker shadow,com.marketai.audit.AuditData data,com.marketai.strategy.StrategyFinder finder,com.marketai.phase4.Journal journal,com.marketai.ai.AiTrader aiTrader,com.marketai.strategy.RuleGuard guard,com.marketai.ai.ContextAgent context,com.marketai.ai.PickerAgent picker,com.marketai.strategy.LossStreak lossStreak,com.marketai.strategy.AutoTrade autoTrade,com.marketai.strategy.AiPilot pilot,com.marketai.strategy.RuleResearcher researcher,com.marketai.strategy.ExpiryLive expiryLive,com.marketai.crew.CrewBoard board,com.marketai.crew.Lessons lessons,com.marketai.crew.NewsFeed news,com.marketai.ai.CrewBrain brain,@org.springframework.beans.factory.annotation.Value("${ai.desk.enabled:true}") boolean deskOn,com.marketai.ai.ScalpAi scalper){this.scalper=scalper;universe.setRetained(paper::pendingInstruments);this.brain=brain;this.news=news;this.deskOn=deskOn;this.board=board;this.lessons=lessons;this.expiryLive=expiryLive;this.researcher=researcher;this.pilot=pilot;this.autoTrade=autoTrade;this.lossStreak=lossStreak;this.picker=picker;this.context=context;this.guard=guard;this.aiTrader=aiTrader;this.journal=journal;universe.setExtraPriority(()->{var l=new ArrayList<String>(finder.approvedKeys());l.addAll(finder.watchKeys());return l;});try{journal.load("agent-autostart-v1",AutoStartSetting.class).ifPresent(x->autoStart=x.on());}catch(RuntimeException ignored){}this.finder=finder;this.strategy=strategy;this.shadow=shadow;this.data=data;this.audit=audit;this.warmup=warmup;this.ticks=ticks;this.universe=universe;this.paper=paper;this.ai=ai;this.mapper=mapper;this.telegram=telegram;}
    @GetMapping public synchronized Map<String,Object> status(){var m=new LinkedHashMap<String,Object>();m.put("running",running);m.put("mode","LIVE_RECOMMENDATION");m.put("note",note);m.put("explanation",explanation);m.put("lastScan",lastScan==null?"Never":lastScan.toString());m.put("universe",universe.status());m.put("rankings",rankings);m.put("diagnostics",diagnostics);m.put("setups",setups);m.put("strategyMode",strategy.mode());m.put("autoStart",autoStart);m.put("autoStartedAt",autoStartedAt==null?null:autoStartedAt.toString());return m;}

    /*
     * After every Upstox login the strategy is set to Scalp (LOGIN_MODE); you can still switch by hand until the next login.
     * Auto start: when the login becomes valid, connect the feed and start the agent,
     * once per login. Stopping the agent by hand is respected until the next login (or app restart with a valid login).
     * Live orders are NOT turned on here: they stay a deliberate choice in the Broker tab.
     */
    private record AutoStartSetting(boolean on){}
    private volatile boolean autoStart=true;
    private boolean autoStartDone,loginModeDone;
    static final String LOGIN_MODE="scalp";
    /** The strategy to switch to after a login, or null to leave it. Today's own pick of the AI pilot is kept. */
    static String modeAfterLogin(String current,boolean pilotPickedToday){return pilotPickedToday||LOGIN_MODE.equals(current)?null:LOGIN_MODE;}
    /** A login that is really gone, not just a check that failed for a moment: that must not undo your own choice of the day. */
    static boolean loggedOut(String auth){return "TOKEN_MISSING".equals(auth)||"INVALID_OR_EXPIRED".equals(auth);}
    private Instant autoStartedAt;
    @PostMapping("/autostart") public synchronized Map<String,Object> setAutoStart(@RequestParam(name="on") boolean on){
        autoStart=on;if(!on)autoStartDone=false;
        try{journal.save("agent-autostart-v1",new AutoStartSetting(on));}catch(RuntimeException ignored){}
        return status();
    }
    @Scheduled(initialDelay=10000,fixedDelay=5000) public synchronized void autoStartAfterLogin(){
        String auth;try{auth=universe.authentication();}catch(RuntimeException e){return;}
        if(loggedOut(auth))loginModeDone=false;
        if("VALID".equals(auth)&&!loginModeDone){
            String m=modeAfterLogin(strategy.mode(),pilot.on()&&pilot.pickedToday(com.marketai.audit.Candles.day(Instant.now()).toString()));
            if(m!=null)strategy.setMode(m);
            loginModeDone=true;
        }
        if(!autoStart)return;
        if(!"VALID".equals(auth)){autoStartDone=false;return;}
        if(autoStartDone||running){autoStartDone=true;return;}
        prepareRequested=true; // maintainFeed() connects the market feed
        if(!universe.ready()){note="Logged in: connecting the market feed, then the agent starts automatically";return;}
        try{
            start();
            autoStartDone=true;autoStartedAt=Instant.now();
            note="Started automatically after Upstox login (strategy: "+strategy.modeLabel()+"). "+note;
            telegram.send("Agent started automatically after Upstox login. Strategy: "+strategy.modeLabel()+". Live orders: unchanged, see Settings, Trading mode.");
        }catch(RuntimeException e){note="Automatic start failed: "+e.getMessage()+"; retrying";}
    }
    @PostMapping("/prepare") public synchronized Map<String,Object> prepare(){prepareRequested=true;return status();}
    private boolean feedWasUp,feedDownAlerted;
    /** Telegram when the market feed drops during the session and again when it is back. New buys are already blocked without a fresh price. */
    private void feedWatch(){
        boolean up=universe.connected();
        if(!UniverseScanner.session()){feedWasUp=up;feedDownAlerted=false;return;}
        if(feedWasUp&&!up&&!feedDownAlerted){feedDownAlerted=true;telegram.send("VINIX: MARKET FEED DISCONNECTED. No new orders until prices are back; the app is reconnecting. Protective stops already placed at the broker stay in place.");}
        else if(up&&feedDownAlerted){feedDownAlerted=false;telegram.send("VINIX: Market feed is back.");}
        feedWasUp=up;
    }
    @Scheduled(fixedDelay=5000) public synchronized void maintainFeed(){
        if(!prepareRequested && !running && !universe.hasBrokerExposure())return;
        try {
            feedWatch();
            if(!"VALID".equals(universe.authentication())){
                if(running){running=false;paper.kill();}
                universe.stopLive("Login required or validation unavailable");
                note="Authentication unavailable; start again after login";
                return;
            }
            universe.prepareFeed();
            if(flowBoard!=null&&UniverseScanner.session()){var now=Instant.now();flowBoard.watchFutures(now);for(String f:flowBoard.futuresToAsk(now)){boolean sent=universe.askAgain(f);flowBoard.futureAsked(f,sent,Instant.now());flowCount(sent?"future asked again":"future could not be asked",now);}}
        } catch(Exception e){note="Live feed preparation failed; retrying";}
    }
    @PostMapping("/start") public synchronized Map<String,Object> start(){if(!universe.ready())throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"Valid authentication and connected market feed required");paper.armRecommendations();running=true;note=UniverseScanner.session()?"Waiting for fresh NSE quotes":"Waiting for market opening";return status();}
    @PostMapping("/stop") public synchronized Map<String,Object> stop(){prepareRequested=false;running=false;paper.kill();if(!universe.hasBrokerExposure())universe.stopLive("Stopped");note="New entries stopped; broker protection continues";return status();}
    @Scheduled(fixedDelayString="${autonomy.scan-ms:5000}") public void scheduled(){scan();}
    @Scheduled(fixedDelay=30000) public void research(){if(running)universe.liveResearch();}
    /** Slow AI and news calls must not freeze the dashboard: the lock is released while they run (see offLock), so a scan that is already running is not started twice. */
    private boolean scanBusy;
    private final java.util.concurrent.ExecutorService offLockPool=java.util.concurrent.Executors.newCachedThreadPool(r->{var t=new Thread(r,"agent-ai-call");t.setDaemon(true);return t;});
    /** Runs a slow call on another thread and waits for it with wait(), which gives the AgentRunner lock back to status(), start() and stop() in the meantime. Must be called from inside scan(). */
    private <T> T offLock(java.util.concurrent.Callable<T> call){return OffLock.call(this,offLockPool,call);}
    @PostMapping("/scan") public synchronized Map<String,Object> scan(){
        if(scanBusy)return status();
        scanBusy=true;
        try{return scanBody();}finally{scanBusy=false;}
    }
    private Map<String,Object> scanBody(){
        if(paper.halted()&&running){prepareRequested=false;running=false;if(!universe.hasBrokerExposure())universe.stopLive("Kill switch");}
        if(!running){if(paper.hasOpenPosition())paper.tick();return status();}
        if(!"VALID".equals(universe.authentication())){running=false;paper.kill();universe.stopLive("Authentication unavailable");note="Login required; restart manually";return status();}
        try {
            if(!UniverseScanner.session()||!universe.connected()){history.clear();seen.clear();diagnostics=List.of();rankings=List.of();paper.expirePending("Market closed or feed disconnected");note=!UniverseScanner.session()?"Waiting for market opening":"Reconnecting market feed";return status();}
            lastScan=Instant.now();
            var selected=universe.rotate();
            universe.sampleLive();
            paper.watch(selected);
            if(!universe.connected()||!UniverseScanner.session()){history.clear();seen.clear();diagnostics=List.of();rankings=List.of();note="Waiting for live feed or regular session";return status();}
            var state=paper.tick();
            if(strategy.orbFamily())return orbScan(state);
            setups=List.of();
            @SuppressWarnings("unchecked") var prices=(Map<String,Double>)state.get("prices");
            var details=new ArrayList<Map<String,Object>>(); var ranked=new ArrayList<Map<String,Object>>(); var budgets=paper.affordability(); int skipped=0; var eligible=new ArrayList<String>(); var scores=new HashMap<String,Double>();
            for(var e:prices.entrySet()){
                var h=warmup.closes(e.getKey());var tick=ticks.fresh(e.getKey());if(tick==null)continue;
                var result=Momentum.evaluate(h);String why=h.size()<21?"Warming up":!budgets.get(e.getKey()).affordable()?"Risk budget":!paper.liquid(e.getKey())?"Live liquidity":paper.cooling(e.getKey())?"120s cooldown":!result.eligible()?"Momentum not qualified":"Eligible";
                var contract=((Map<?,?>)state.get("contracts")).get(e.getKey());
                String label=contract instanceof com.marketai.domain.OptionInstrument c?c.tradingSymbol():e.getKey();
                var budget=budgets.get(e.getKey());
                var metrics=Momentum.metrics(h);
                var detail=new LinkedHashMap<String,Object>();
                detail.put("instrument",label);detail.put("instrumentKey",e.getKey());
                detail.put("side",contract instanceof com.marketai.domain.OptionInstrument c?c.optionType():"");
                detail.put("volume",tick.volume());detail.put("oi",tick.openInterest());detail.put("ltp",tick.ltp());detail.put("samples",h.size());detail.put("premium",e.getValue());detail.put("reason",why);
                detail.put("ema9",metrics==null?null:metrics.ema9());detail.put("ema20",metrics==null?null:metrics.ema20());
                detail.put("rsi",metrics==null?null:metrics.rsi());detail.put("score",metrics==null?null:result.score());
                detail.put("riskPerLot",budget.riskPerLot());detail.put("availableRisk",budget.availableRisk());
                detail.put("affordable",budget.affordable());detail.put("eligibleLots",budget.eligibleLots());
                details.add(Collections.unmodifiableMap(detail));
                if(!why.equals("Eligible")){skipped++;continue;}ranked.add(Map.of("instrument",label,"premium",e.getValue(),"score",result.score(),"lots",budgets.get(e.getKey()).eligibleLots(),"instrumentKey",e.getKey()));eligible.add(e.getKey());scores.put(e.getKey(),result.score());
            }
            diagnostics=List.copyOf(details);
            rankings=ranked.stream().sorted(Comparator.<Map<String,Object>>comparingDouble(r->((Number)r.get("score")).doubleValue()).reversed()).limit(10).toList();
            if(eligible.isEmpty()){note="No qualifying opportunity; "+skipped+" contracts filtered. See scanner diagnostics.";return status();}
            if(paper.hasActiveTrade()){note="Monitoring existing candidate or position";return status();}
            // PRE-TRADE AUDIT GATE: highest momentum score first; the first candidate the audit does not BLOCK is used.
            eligible.sort(Comparator.<String>comparingDouble(k->scores.get(k)).reversed());
            String best=null; com.marketai.audit.AuditReport report=null; var blocked=new LinkedHashMap<String,String>(); int audited=0;
            for(String key:eligible){
                if(audited>=audit.maxPerScan())break;
                var inst=(com.marketai.domain.OptionInstrument)((Map<?,?>)state.get("contracts")).get(key);
                if(inst==null)continue;
                audited++;
                var rep=audit.audit(inst,budgets.get(key));
                if(rep.approved()){best=key;report=rep;break;}
                blocked.put(key,rep.headline());
            }
            if(!blocked.isEmpty()){
                var patched=new ArrayList<Map<String,Object>>();
                for(var d:details){var key=(String)d.get("instrumentKey");if(blocked.containsKey(key)){var m=new LinkedHashMap<String,Object>(d);m.put("reason","Audit BLOCK: "+blocked.get(key));patched.add(Collections.unmodifiableMap(m));}else patched.add(d);}
                diagnostics=List.copyOf(patched);
            }
            if(best==null){note=audited==0?"No qualifying opportunity":"Audit gate blocked "+blocked.size()+" of "+eligible.size()+" candidate(s). First: "+blocked.values().stream().findFirst().orElse("data loading");return status();}
            double score=scores.get(best);
            var trade=paper.candidate(best);
            trade.reason="PLAN: "+report.plan()+" | Momentum score "+String.format(java.util.Locale.ROOT,"%.1f",score)+" | Pre-trade audit "+report.overall()+": "+report.headline();
            note="Candidate awaits manual approval: "+trade.contract.tradingSymbol()+" (audit "+report.overall()+")";
            latestCandidate=trade.id;
            String reason=trade.reason;
            explanation="AI analysis pending; Java rationale available.";
            paper.annotate(trade.id,reason,explanation);
            String input=mapper.writeValueAsString(Map.of("mode","LIVE_RECOMMENDATION","instrument",trade.contract,"entry",trade.entry,"stop",trade.stop,"target",trade.target,"ruleScore",score,"preTradeAudit",report.toText()));
            if(!ai.submit(input,result->{
                paper.annotate(trade.id,reason,result);
                synchronized(this){if(trade.id.equals(latestCandidate)) explanation=result;}
            })) {explanation="AI queue busy; use Java rationale.";paper.annotate(trade.id,reason,explanation);}
            telegram.send("NEW SUGGESTION: "+report.plan()+" | Audit "+report.overall()+": "+report.headline()+". Approve on the dashboard within 60 seconds. Nothing is ordered until you do.");
        } catch(Exception e){note="Scan skipped: "+e.getMessage();}
        return status();
    }

    private final com.marketai.strategy.StrategyFinder finder;
    private final com.marketai.phase4.Journal journal;
    private final com.marketai.ai.AiTrader aiTrader;
    private final com.marketai.strategy.RuleGuard guard;
    private final com.marketai.ai.ContextAgent context;
    private final com.marketai.ai.PickerAgent picker;
    private final com.marketai.ai.CrewBrain brain; // AI for Scout, Strategist and Hunter: Shadow first, only ever narrows
    private final com.marketai.ai.ScalpAi scalper; // AI scalper: calls on NIFTY, BANKNIFTY and SENSEX decided by the AI
    private final com.marketai.strategy.LossStreak lossStreak;
    private final com.marketai.strategy.AutoTrade autoTrade;
    private final com.marketai.strategy.RuleResearcher researcher; // AI-proposed index rules followed on paper (watch) and confirmed ones
    private final com.marketai.crew.CrewBoard board; // the crew dashboard: what each agent last did and why each trade was or was not taken
    private final com.marketai.crew.Lessons lessons; // the Chronicler's notebook and skip filters
    private final com.marketai.crew.NewsFeed news; // headlines for the news analyst
    private final boolean deskOn; // ai.desk.enabled: bull, bear, market, news and portfolio manager look at every trade the judge would take
    private volatile com.marketai.ai.Desk lastDesk; private volatile String lastDeskFor="";
    private final com.marketai.strategy.ExpiryLive expiryLive; // real orders for expiry-day cheap calls (armed by typing LIVE)
    private final com.marketai.strategy.AiPilot pilot; // AI pilot: on paper, the AI judge decides every suggestion and its own ideas are followed
    private volatile java.time.LocalDate lossAlertDay;
    private volatile Map<String,List<com.marketai.strategy.OptionPicker.Candidate>> lastByU=Map.of();
    /** The underlyings the rule scanner watched in its last scan (what the active strategy covers); the AI helpers look at the same ones. */
    private volatile Set<String> scanned=Set.of();
    private Map<String,List<com.marketai.strategy.OptionPicker.Candidate>> scoped(Map<String,List<com.marketai.strategy.OptionPicker.Candidate>> all){
        var keep=scanned;if(keep.isEmpty())return all;
        var m=new LinkedHashMap<String,List<com.marketai.strategy.OptionPicker.Candidate>>();
        for(var e:all.entrySet())if(keep.contains(e.getKey()))m.put(e.getKey(),e.getValue());
        return m;
    }
    private volatile Map<String,com.marketai.domain.OptionInstrument> lastMeta=Map.of();
    private record Ready(String ukey,String usym,com.marketai.strategy.OrbSetup.Signal sig,com.marketai.strategy.OptionPicker.Candidate opt,com.marketai.strategy.TradePlanner.Plan plan){}

    /** Opening-range breakout on the underlying -> option by delta/liquidity -> plan -> audit -> candidate. */
    /** Follows untested rules on paper (one lot or the planned size), never suggested and never traded. Returns a short note for the scanner row. */
    /** What each desk member last said, for the Crew page cards. */
    private void deskBeats(com.marketai.ai.Desk d,String usym){
        try{
            board.beat("Bull researcher",String.format(java.util.Locale.ROOT,"%s, strength %.0f%%: %s",usym,d.bull().strength()*100,d.bull().text()));
            board.beat("Bear researcher",String.format(java.util.Locale.ROOT,"%s, strength %.0f%%: %s",usym,d.bear().strength()*100,d.bear().text()));
            board.beat("Market analyst",usym+" "+d.market().view()+": "+d.market().note());
            board.beat("News analyst",usym+": tone "+d.news().tone()+", risk "+d.news().risk()+". "+d.news().note());
            board.beat("Portfolio manager",usym+" "+d.oneLine());
        }catch(RuntimeException ignored){}
    }

    /** One line per agent for the crew dashboard: the checklist behind a candidate, in the order the agents saw it. */
    private void crewTrace(Ready r,com.marketai.audit.AuditReport rep,com.marketai.ai.AiTrader.Judgement j,String ruleLabel,String outcome,String route){
        try{
            var steps=new ArrayList<com.marketai.crew.CrewBoard.Step>();
            var dataChecks=rep==null?List.<com.marketai.audit.Check>of():rep.checks().stream().filter(c->"DATA".equals(c.category())||"EVENTS".equals(c.category())).toList();
            String sv=dataChecks.stream().anyMatch(c->c.status()==com.marketai.audit.Status.BLOCK)?"BLOCK":dataChecks.stream().anyMatch(c->c.status()==com.marketai.audit.Status.WARN)?"WARN":"OK";
            steps.add(com.marketai.crew.CrewBoard.step("Scout",sv,dataChecks.isEmpty()?"Live data checked.":dataChecks.size()+" data and event checks: "+dataChecks.stream().filter(c->c.status()!=com.marketai.audit.Status.PASS).map(c->c.name()+" "+c.reason()).findFirst().orElse("all clear")));
            steps.add(com.marketai.crew.CrewBoard.step("Strategist","OK",ruleLabel+" on "+r.usym()+" ("+strategy.focus()+" focus)"));
            steps.add(com.marketai.crew.CrewBoard.step("Hunter","OK",r.sig().status()+String.format(java.util.Locale.ROOT,"; risk %.1f points, target %.1f points",r.sig().riskPts(),Math.abs(r.sig().target()-r.sig().entryRef()))));
            steps.add(com.marketai.crew.CrewBoard.step("Analyst",j==null?"INFO":j.take()?"OK":"BLOCK",j==null?"AI judge off or no answer.":String.format(java.util.Locale.ROOT,"%s, confidence %.0f%%, size %.0f%%: %s",j.take()?"TAKE":"SKIP",j.confidence()*100,j.sizeFraction()*100,j.reason())));
            var dk=lastDesk;
            if(dk!=null&&r.usym().equals(lastDeskFor)){
                steps.add(com.marketai.crew.CrewBoard.step("Bull researcher","INFO",String.format(java.util.Locale.ROOT,"For (strength %.0f%%): %s",dk.bull().strength()*100,dk.bull().text())));
                steps.add(com.marketai.crew.CrewBoard.step("Bear researcher","INFO",String.format(java.util.Locale.ROOT,"Against (strength %.0f%%): %s",dk.bear().strength()*100,dk.bear().text())));
                steps.add(com.marketai.crew.CrewBoard.step("Market analyst","INFO",dk.market().view()+": "+dk.market().note()));
                steps.add(com.marketai.crew.CrewBoard.step("News analyst","NONE".equals(dk.news().risk())?"OK":"WARN","Tone "+dk.news().tone()+", risk "+dk.news().risk()+": "+dk.news().note()));
                steps.add(com.marketai.crew.CrewBoard.step("Portfolio manager","PROCEED".equals(dk.manager().decision())?"OK":"SKIP".equals(dk.manager().decision())?"BLOCK":"WARN",dk.oneLine()));
            }
            if(rep!=null){
                var risk=rep.checks().stream().filter(c->"RISK".equals(c.category())||"LIVE".equals(c.category())||"HISTORY".equals(c.category())).toList();
                steps.add(com.marketai.crew.CrewBoard.step("Guardian",rep.overall()==com.marketai.audit.Status.BLOCK?"BLOCK":rep.overall()==com.marketai.audit.Status.WARN?"WARN":"OK",
                        "Pre-trade audit "+rep.overall()+" ("+rep.checks().size()+" checks, "+risk.size()+" on risk, liquidity and history): "+rep.headline()));
            }
            steps.add(com.marketai.crew.CrewBoard.step("Executioner",outcome.startsWith("Placed")||outcome.startsWith("Suggested")?"OK":"INFO",String.format(java.util.Locale.ROOT,"%s: entry %.2f, stop %.2f, target %.2f, %d units. %s",r.opt().symbol(),r.plan().entry(),r.plan().premiumStop(),r.plan().premiumTarget(),r.plan().quantity(),route)));
            board.add(new com.marketai.crew.CrewBoard.Trace(java.util.UUID.randomUUID().toString(),Instant.now(),r.usym(),r.opt().symbol(),outcome,steps));
        }catch(RuntimeException ignored){}
    }

    private String paperTier(String ukey,String usym,List<com.marketai.strategy.StrategyFinder.Variant> variants,String prefix,List<com.marketai.audit.Ohlcv> minutes,
                             List<com.marketai.audit.Ohlcv> daily,Instant now,java.time.LocalDate today,List<com.marketai.strategy.OptionPicker.Candidate> opts,
                             Map<String,com.marketai.domain.OptionInstrument> meta,com.marketai.strategy.StrategyConfig cfg){
        var notes=new ArrayList<String>();
        boolean expiry=com.marketai.ai.AiTrader.EXPIRY_PREFIX.equals(prefix); // expiry-day calls: cheap premium, one lot, paper only
        String tag=expiry?"X|":"";
        for(var v:variants){
            try{
                var sig=v.rule().at(minutes,daily,now);
                if(!sig.active()||now.isAfter(sig.validUntil()))continue;
                String useKey="T|"+tag+v.id()+"|"+ukey+"|"+(v.multiPerDay()?String.valueOf(sig.breakoutStart()):String.valueOf(sig.dir()));
                if(usedToday.containsKey(useKey))continue;
                String own="T|"+tag+v.id()+"|"+ukey+"|";
                if(usedToday.keySet().stream().filter(k->k.startsWith(own)).count()>=v.maxPerDay())continue;
                var ut=ticks.fresh(ukey);double spot=ut!=null?ut.ltp().doubleValue():sig.spot();
                boolean ce=sig.dir()==com.marketai.strategy.OrbSetup.Dir.CE;
                if(ce?spot>sig.entryRef()+cfg.chaseR*sig.riskPts():spot<sig.entryRef()-cfg.chaseR*sig.riskPts())continue; // moved too far
                if(ce?spot<=sig.stop():spot>=sig.stop())continue;
                double mn=v.callsOnly()?cfg.scalpMinDelta:cfg.minDelta,mx=v.callsOnly()?cfg.scalpMaxDelta:cfg.maxDelta;
                if(expiry&&!ce){notes.add(v.id()+": calls only");continue;}
                var pick=expiry?com.marketai.strategy.OptionPicker.pickExpiry(opts,today,cfg.expiryMinPremium,cfg.expiryMaxPremium,cfg.expiryMaxSpreadPct)
                        :com.marketai.strategy.OptionPicker.pick(opts,sig.dir(),today,mn,mx,cfg.maxSpreadPct,cfg.avoidExpiryDay);
                if(pick.chosen()==null){notes.add(v.id()+": "+pick.reason());continue;}
                var inst=meta.get(pick.chosen().key());double tk=inst==null||inst.tickSize()==null?0.05:inst.tickSize().doubleValue();
                var plan=com.marketai.strategy.TradePlanner.plan(sig,pick.chosen(),tk,paper.capital(),paper.riskAvailable(),cfg.stopBuffer,v.timeStopMinutes(),cfg.squareOffMinute,now);
                boolean paperFit=false;String realNo=plan.reason();
                if(!plan.ok()&&paperLimits!=null){var one=paperLimits.oneLot(plan,sig,pick.chosen(),tk,cfg.stopBuffer,v.timeStopMinutes(),cfg.squareOffMinute,now);if(one!=null){plan=one;paperFit=true;}}
                double riskScale=1.0; // < 1 when one lot risks more than the per-trade budget: the rupee result is then scaled to the budget
                if(!plan.ok()&&plan.premiumStop()>0&&plan.premiumStop()<plan.entry()){
                    double perLot=(plan.entry()-plan.premiumStop())*pick.chosen().lotSize();
                    riskScale=Math.min(1.0,paper.riskAvailable()/perLot);
                    plan=com.marketai.strategy.TradePlanner.plan(sig,pick.chosen(),tk,1e9,perLot*1.001,cfg.stopBuffer,v.timeStopMinutes(),cfg.squareOffMinute,now);
                }
                if(!plan.ok()){notes.add(v.id()+": "+plan.reason());continue;}
                if(expiry&&plan.lots()>1){ // expiry day: never more than one lot
                    double perLot=(plan.entry()-plan.premiumStop())*pick.chosen().lotSize();
                    plan=com.marketai.strategy.TradePlanner.plan(sig,pick.chosen(),tk,1e9,perLot*1.001,cfg.stopBuffer,v.timeStopMinutes(),cfg.squareOffMinute,now);
                    riskScale=Math.min(riskScale,paper.riskAvailable()/Math.max(1e-9,perLot));
                    if(!plan.ok()){notes.add(v.id()+": "+plan.reason());continue;}
                }
                if(shadow.otherIndexOpen(ukey)){notes.add(v.id()+": waits, a trade on another index is open");continue;} // the indices move together: one bet, not two
                usedToday.put(useKey,today);
                if(expiry){
                    String dayS=today.toString();
                    boolean lost=false;
                    try{@SuppressWarnings("unchecked")var rec=(List<com.marketai.strategy.ShadowTracker.Shadow>)shadow.stats().get("recent");lost=com.marketai.strategy.ExpiryLive.lostToday(rec,com.marketai.ai.AiTrader.EXPIRY_LIVE_PREFIX,today);}catch(RuntimeException ignored){}
                    String block=expiryLive.blocker(dayS,paper.liveOrdersOn(),Boolean.TRUE.equals(paper.dayStop().get("paused")),lost);
                    if(block==null){String w=autoBlocker("expiry:"+v.id(),ukey);if(w!=null)block=w;}
                    if(block==null&&(paperFit||riskScale<1))block="one lot is above the real limits"; // never a real order from a paper-sized plan
                    if(block==null&&!paper.hasActiveTrade()&&inst!=null){
                        var rep=audit.audit(inst,new com.marketai.audit.AuditService.PlanInput(plan.premiumStop(),plan.premiumTarget(),plan.quantity(),plan.underlyingStop(),plan.underlyingTarget(),
                                com.marketai.audit.Candles.minuteOfDay(plan.timeStop()),com.marketai.audit.Check.warn("HISTORY","setup-backtest","Expiry-day cheap call: not history-tested; you armed it live for today"),false));
                        if(!rep.approved()){notes.add(v.id()+": live blocked by the audit ("+rep.headline()+"); followed on paper");}
                        else{
                            var trade=paper.candidate(new PaperController.Plan(plan.optionKey(),plan.premiumStop(),plan.premiumTarget(),plan.quantity(),"Expiry day (live)",sig.dir().name(),ukey,usym,plan.underlyingEntry(),plan.underlyingStop(),plan.underlyingTarget(),plan.timeStop()));
                            shadow.track(trade.id,trade.contract.tradingSymbol(),plan.optionKey(),ukey,usym,plan,com.marketai.ai.AiTrader.EXPIRY_LIVE_PREFIX+v.label());approved(trade.id,rep);shadow.tagLast(null,"expiry:"+v.id(),null,true);
                            String why="PLAN: "+rep.plan()+" | Expiry-day cheap call (premium cap INR "+(int)cfg.expiryMaxPremium+", one lot): "+v.label()+flowText(ukey,true)+" | Pre-trade audit "+rep.overall()+": "+rep.headline();
                            paper.annotate(trade.id,why,"Expiry-day live order");latestCandidate=trade.id;
                            try{paper.approve(trade.id);expiryLive.placed(dayS);note="Expiry-day order placed: "+trade.contract.tradingSymbol()+" x "+trade.quantity;
                                telegram.send("EXPIRY-DAY ORDER PLACED: "+why);notes.add("LIVE order placed: "+v.id());}
                            catch(RuntimeException e){note="Expiry-day order not sent ("+e.getMessage()+")";telegram.send("Expiry-day order for "+trade.contract.tradingSymbol()+" was not sent: "+e.getMessage());notes.add(v.id()+": order not sent: "+e.getMessage());}
                            continue;
                        }
                    }else if(!"not armed".equals(block)&&block!=null)notes.add(v.id()+": live skipped ("+block+")");
                }
                shadow.track(java.util.UUID.randomUUID(),pick.chosen().symbol(),plan.optionKey(),ukey,usym,plan,prefix+v.label());
                shadow.scaleLast(riskScale);if(paperFit)paperFit(realNo,"SHADOW");else decided(riskScale<1?"SHADOW_ONLY":"NOT_EVALUATED",riskScale<1?"one lot is above the risk limit":"followed in the background; the risk checks were not run","SHADOW",riskScale<1);shadow.tagLast(null,(expiry?"expiry:":"")+v.id(),null,today.equals(pick.chosen().expiry()));
                notes.add("paper trade started: "+v.id());
            }catch(RuntimeException e){notes.add(v.id()+": "+e.getMessage());}
        }
        return String.join("; ",notes);
    }

    private Map<String,Object> orbScan(Map<String,Object> state) throws Exception {
        var cfg=strategy.config(); Instant now=Instant.now(); var today=com.marketai.audit.Candles.day(now);
        var dayStop=paper.dayStop();
        if(Boolean.TRUE.equals(dayStop.get("paused"))){
            boolean streakPause=Boolean.TRUE.equals(dayStop.get("lossStreak"));
            note=streakPause?"Paused: "+dayStop.get("reason"):"Paused for today: "+dayStop.get("reason")+". New suggestions start again tomorrow.";
            if(!streakPause&&!today.equals(lossAlertDay)){lossAlertDay=today;telegram.send("PAUSED FOR TODAY: "+dayStop.get("reason")+" (P&L INR "+dayStop.get("pnl")+"). No more suggestions until tomorrow.");}
            return status();
        }
        String mode=strategy.mode(); boolean spreadMode=mode.endsWith("-spread"); boolean scalpMode=strategy.scalp(); boolean autoMode=strategy.autoFamily(),indexFocus=strategy.indexFocus()||"indices".equals(strategy.focus());
        double minDelta=scalpMode?cfg.scalpMinDelta:cfg.minDelta,maxDelta=scalpMode?cfg.scalpMaxDelta:cfg.maxDelta;
        int timeStopMinutes=scalpMode?cfg.scalpTimeStopMinutes:cfg.timeStopMinutes;
        var spreadKind=mode.equals("credit-spread")?com.marketai.strategy.SpreadPlanner.Kind.CREDIT:com.marketai.strategy.SpreadPlanner.Kind.DEBIT;
        usedToday.values().removeIf(d->!d.equals(today));
        @SuppressWarnings("unchecked") var prices=(Map<String,Double>)state.get("prices");
        var contracts=(Map<?,?>)state.get("contracts");
        var byU=new LinkedHashMap<String,List<com.marketai.strategy.OptionPicker.Candidate>>();
        var meta=new HashMap<String,com.marketai.domain.OptionInstrument>();
        for(String k:prices.keySet()){
            var c=strategy.contract(k);var tick=ticks.fresh(k);var inst=contracts.get(k);
            if(c==null||tick==null||!(inst instanceof com.marketai.domain.OptionInstrument oi))continue;
            meta.put(k,oi);
            double delta=tick.delta()==null?0:tick.delta().doubleValue();
            byU.computeIfAbsent(c.underlying(),x->new ArrayList<>()).add(new com.marketai.strategy.OptionPicker.Candidate(k,oi.tradingSymbol(),c.type(),java.time.LocalDate.parse(c.expiry()),c.strike(),c.lotSize(),tick.bid().doubleValue(),tick.ask().doubleValue(),delta,tick.openInterest()));
        }
        lastByU=Map.copyOf(byU);lastMeta=Map.copyOf(meta); // for the AI trader's own ideas
        var underlyings=new LinkedHashSet<String>(cfg.underlyings);
        if(autoMode){underlyings.addAll(finder.approvedKeys());underlyings.addAll(finder.watchKeys());} // Auto: approved stocks too (their option chains are streamed with priority)
        int stocks=0;for(String u:byU.keySet())if(!autoMode&&!underlyings.contains(u)&&stocks<cfg.maxStockUnderlyings){underlyings.add(u);stocks++;}
        aiTrader.setFocus(strategy.focus());
        underlyings.removeIf(u->!strategy.inFocus(u)); // one group at a time: the indices (calls) or the stocks
        if(scalpMode)underlyings.removeIf(u->noWeekly(u));
        scanned=Set.copyOf(underlyings);
        var rows=new ArrayList<Map<String,Object>>();var details=new ArrayList<Map<String,Object>>();var ready=new ArrayList<Ready>();
        double riskLeft=paper.riskAvailable();
        for(String ukey:underlyings){
            String usym=strategy.symbolOf(ukey);
            var row=new LinkedHashMap<String,Object>();row.put("key",ukey);row.put("symbol",usym);
            var pack=data.get(ukey,true,10); // refreshed every 10 s so breakouts are seen quickly
            if(pack==null){row.put("status","Loading candles");rows.add(row);continue;}
            // Auto mode: each index uses the variant the strategy finder approved for it; none approved = no suggestions.
            var variant=autoMode?(indexFocus&&ukey.contains("_INDEX|")?finder.approvedCalls(ukey):finder.approved(ukey)):null; // index focus: calls-only rule for the indices
            String expiryNote="";
            if(cfg.expiryDayPaper&&ukey.contains("_INDEX|")&&byU.getOrDefault(ukey,List.of()).stream().anyMatch(c->today.equals(c.expiry())&&"CE".equalsIgnoreCase(c.type()))){
                // Expiry day for this index: its rules also run on paper with a cheap call (premium cap), one lot, never suggested or ordered.
                var xv=new ArrayList<com.marketai.strategy.StrategyFinder.Variant>();
                if(variant!=null)xv.add(variant);
                xv.addAll(com.marketai.strategy.StrategyFinder.secondTier());
                String xn=paperTier(ukey,usym,xv,com.marketai.ai.AiTrader.EXPIRY_PREFIX,pack.minutes(),com.marketai.audit.Candles.before(pack.daily(),today),now,today,byU.getOrDefault(ukey,List.of()),meta,cfg);
                expiryNote=" | expiry day, paper only (calls up to INR "+(int)cfg.expiryMaxPremium+"): "+(xn.isEmpty()?"waiting for a signal":xn);
            }
            if(autoMode&&variant==null){
                // Paper tiers: a watch rule (rejected, but positive on unseen months) or, for an index, fixed untested rules. Followed on paper only, never suggested.
                var wv=finder.watch(ukey);boolean idx=ukey.contains("_INDEX|");
                var tier=wv!=null?List.of(wv):idx?com.marketai.strategy.StrategyFinder.secondTier():List.<com.marketai.strategy.StrategyFinder.Variant>of();
                String prefix=wv!=null?com.marketai.ai.AiTrader.WATCH_PREFIX:com.marketai.ai.AiTrader.TIER2_PREFIX;
                String note2=tier.isEmpty()?"":paperTier(ukey,usym,tier,prefix,pack.minutes(),com.marketai.audit.Candles.before(pack.daily(),today),now,today,byU.getOrDefault(ukey,List.of()),meta,cfg);
                var aiWatch=idx?researcher.watchVariants(ukey):List.<com.marketai.strategy.StrategyFinder.Variant>of(); // rules the AI researcher proposed and the history tests passed
                if(!aiWatch.isEmpty()){String n3=paperTier(ukey,usym,aiWatch,com.marketai.ai.AiTrader.WATCH_PREFIX,pack.minutes(),com.marketai.audit.Candles.before(pack.daily(),today),now,today,byU.getOrDefault(ukey,List.of()),meta,cfg);note2=(note2.isEmpty()?"":note2+"; ")+"AI researcher rules: "+aiWatch.size()+" on paper"+(n3.isEmpty()?"":" ("+n3+")");}
                row.put("status","No approved strategy: "+(indexFocus&&idx?finder.evidenceCalls(ukey):finder.evidence(ukey)).reason()+expiryNote+(tier.isEmpty()&&note2.isEmpty()?"":" | paper only: "+(wv!=null?"watching "+wv.label():"second-tier rules")+(note2.isEmpty()?"":" ("+note2+")")));
                rows.add(row);continue;
            }
            if(autoMode&&guard.blocked(ukey)){row.put("status","Rule switched off: "+guard.reason(ukey)+". Waits for the strategy finder to approve it again.");rows.add(row);continue;}
            if(variant!=null)row.put("variant",variant.label());
            boolean sc=variant!=null?variant.multiPerDay():scalpMode; // several signals a day: keyed per breakout
            boolean scalpDelta=variant!=null?variant.callsOnly():scalpMode;
            double mnD=scalpDelta?cfg.scalpMinDelta:cfg.minDelta,mxD=scalpDelta?cfg.scalpMaxDelta:cfg.maxDelta;
            int tsM=variant!=null?variant.timeStopMinutes():timeStopMinutes;
            int perDay=variant!=null?variant.maxPerDay():cfg.scalpMaxPerUnderlying;
            var sig=variant!=null?variant.rule().at(pack.minutes(),com.marketai.audit.Candles.before(pack.daily(),today),now)
                    :scalpMode?com.marketai.strategy.ScalpSetup.evaluate(pack.minutes(),now,cfg.scalp,cfg.scalpFilters,cfg.scalpExtra)
                    :com.marketai.strategy.OrbSetup.evaluate(pack.minutes(),com.marketai.audit.Candles.before(pack.daily(),today),now,cfg.params);
            var ut=ticks.fresh(ukey);double spot=ut!=null?ut.ltp().doubleValue():sig.spot();
            row.put("spot",spot);row.put("orHigh",sig.orHigh());row.put("orLow",sig.orLow());row.put("atr5",sig.atr5());
            String status=sig.status();
            var opts=byU.getOrDefault(ukey,List.of());
            com.marketai.strategy.OptionPicker.Pick pick=null;
            if(sig.active()){
                boolean ce=sig.dir()==com.marketai.strategy.OrbSetup.Dir.CE;
                row.put("direction",sig.dir().name());row.put("stop",sig.stop());row.put("target",sig.target());
                boolean chase=ce?spot>sig.entryRef()+cfg.chaseR*sig.riskPts():spot<sig.entryRef()-cfg.chaseR*sig.riskPts();
                boolean atStop=ce?spot<=sig.stop():spot>=sig.stop();
                String useKey=sc?ukey+"|"+sig.breakoutStart():ukey+"|"+sig.dir();
                long doneToday=usedToday.keySet().stream().filter(k->k.startsWith(ukey+"|")).count();
                if(usedToday.containsKey(useKey))status+=sc?"; this breakout was already recommended":"; already recommended today";
                else if(sc&&doneToday>=perDay)status+="; "+doneToday+" signals on "+usym+" already today (limit "+perDay+")";
                else if(now.isAfter(sig.validUntil()))status+="; entry window has passed";
                else if(chase)status+="; price moved too far since the breakout";
                else if(atStop)status+="; price is already back at the stop";
                else{
                    boolean index=ukey.contains("_INDEX|");
                    boolean sharesAllowed=scalpMode&&!index&&ukey.startsWith("NSE_EQ|")&&!"call".equals(cfg.scalpStockInstrument);
                    boolean tryCall=!(sharesAllowed&&"shares".equals(cfg.scalpStockInstrument));
                    String callFail=null;
                    if(tryCall){
                        pick=com.marketai.strategy.OptionPicker.pick(opts,sig.dir(),today,mnD,mxD,cfg.maxSpreadPct,cfg.avoidExpiryDay);
                        if(pick.chosen()==null)callFail=pick.reason();
                        else{
                            var inst=meta.get(pick.chosen().key());double tickSize=inst.tickSize()==null?0.05:inst.tickSize().doubleValue();
                            var plan=com.marketai.strategy.TradePlanner.plan(sig,pick.chosen(),tickSize,paper.capital(),riskLeft,cfg.stopBuffer,tsM,cfg.squareOffMinute,now);
                            boolean sizeOnly=spreadMode&&!plan.ok()&&plan.premiumStop()>0&&plan.premiumStop()<plan.entry(); // spreads are sized separately
                            if(!plan.ok()&&!sizeOnly)callFail=plan.reason();
                            else if(paper.cooling(plan.optionKey()))callFail="option is cooling down";
                            else{status+="; ready: "+pick.chosen().symbol();ready.add(new Ready(ukey,usym,sig,pick.chosen(),plan));}
                        }
                    }
                    if((callFail!=null||!tryCall)&&sharesAllowed){
                        // Scalp on a stock: buy the shares when no call fits (or when shares are preferred).
                        var st=ticks.fresh(ukey);
                        String pre=callFail==null?"":"call: "+callFail+"; ";
                        if(st==null||st.ask().signum()<=0||st.bid().signum()<=0)status+="; "+pre+"shares: no live bid/ask";
                        else{
                            double ask=st.ask().doubleValue();
                            var sp=com.marketai.strategy.TradePlanner.planShares(sig,ukey,ask,com.marketai.strategy.TradePlanner.shareTick(ask),paper.capital(),riskLeft,tsM,cfg.squareOffMinute,now);
                            if(!sp.ok())status+="; "+pre+"shares: "+sp.reason();
                            else if(paper.cooling(ukey))status+="; shares are cooling down";
                            else{
                                status+="; ready: "+usym+" shares";
                                ready.add(new Ready(ukey,usym,sig,new com.marketai.strategy.OptionPicker.Candidate(ukey,usym,"EQ",today,0,1,st.bid().doubleValue(),ask,1.0,0),sp));
                            }
                        }
                    }
                    else if(callFail!=null)status+="; "+callFail;
                }
            }
            row.put("status",status);rows.add(row);
            for(var c:opts){
                var d=new LinkedHashMap<String,Object>();var t=ticks.fresh(c.key());
                String why=pick!=null?pick.reasons().getOrDefault(c.key(),"Not considered"):sig.active()?"Signal on "+usym+", not tradable now":"No signal on "+usym;
                if("Chosen".equals(why))why="Eligible";
                d.put("instrument",c.symbol());d.put("instrumentKey",c.key());d.put("side",c.type());d.put("volume",t==null?0:t.volume());d.put("oi",c.openInterest());d.put("ltp",t==null?null:t.ltp());
                d.put("samples",null);d.put("premium",c.ask());d.put("reason",why);d.put("ema9",null);d.put("ema20",null);d.put("rsi",null);d.put("score",Math.abs(c.delta()));
                d.put("riskPerLot",null);d.put("availableRisk",riskLeft);d.put("affordable",true);d.put("eligibleLots",null);
                details.add(Collections.unmodifiableMap(d));
            }
        }
        setups=List.copyOf(rows);diagnostics=List.copyOf(details);
        try{
            long loading=rows.stream().filter(m->String.valueOf(m.get("status")).startsWith("Loading")).count();
            board.beat("Scout","Watching "+rows.size()+" underlyings"+(loading>0?"; "+loading+" still loading candles":"; data flowing")+". Next scan in a few seconds."+brain.scoutLine());
            board.beat("Strategist",strategy.modeLabel()+", "+strategy.focus()+" focus; "+finder.approvedKeys().size()+" approved rule(s)."+brain.strategistLine());
            board.beat("Hunter",(ready.isEmpty()?"No setup ready right now.":ready.size()+" setup(s) ready: "+ready.stream().map(Ready::usym).distinct().limit(4).toList())+brain.hunterLine()+scalper.line());
        }catch(RuntimeException ignored){}
        // ---- Crew AI (Scout and Strategist): names underlyings to watch out for or sit out. The trade is taken and marked; it is dropped only when skipping has clearly saved money (CrewBrain.followSkip).
        if(brain.active()&&!ready.isEmpty()){
            var crewClosed=shadow.closedAll();boolean paperOnly=!paper.liveOrdersOn();var drop=new ArrayList<Ready>();
            for(var r:ready){
                String why=brain.skipReason(r.usym(),now);if(why==null)continue;
                try{if(brain.firstToday("skip|"+r.ukey()+"|"+r.sig().dir()))shadow.track(java.util.UUID.randomUUID(),r.opt().symbol(),r.plan().optionKey(),r.ukey(),r.usym(),r.plan(),com.marketai.ai.CrewBrain.SKIP_PREFIX+why);}catch(RuntimeException ignored){}
                if(brain.followSkip(why,crewClosed,paperOnly)){drop.add(r);usedToday.put(r.ukey()+"|"+r.sig().dir(),today);board.add(new com.marketai.crew.CrewBoard.Trace(java.util.UUID.randomUUID().toString(),Instant.now(),r.usym(),r.opt().symbol(),"Skipped by the crew AI",List.of(com.marketai.crew.CrewBoard.step(why.startsWith("Strategist")?"Strategist":"Scout","BLOCK",why))));}
            }
            ready.removeAll(drop);
        }
        ready.sort(Comparator.comparing((Ready r)->indexFocus&&r.ukey().contains("_INDEX|")?0:1).thenComparing(Comparator.comparingDouble((Ready r)->r.sig().strengthAtr()).reversed())); // index focus: indices first
        rankings=ready.stream().map(r->Map.<String,Object>of("instrument",r.opt().symbol(),"premium",r.plan().entry(),"score",r.sig().strengthAtr(),"lots",r.plan().lots(),"instrumentKey",r.opt().key())).toList();
        if(ready.isEmpty()){note="Watching "+rows.size()+" underlyings for "+(autoMode?"each index's approved strategy":scalpMode?"a 1-minute scalp breakout":"an opening-range breakout")+". Nothing is tradable right now.";return status();}
        if(!spreadMode&&paper.hasActiveTrade()){note="Monitoring existing candidate or position";return status();}
        // ---- Crew AI (Hunter): when several setups are ready, it names the one to look at first. Paper puts its pick first; real orders wait for proof (CrewBrain.followPick).
        if(brain.active()&&ready.size()>=2){
            var cands=new ArrayList<Map<String,Object>>();
            for(var r:ready.subList(0,Math.min(5,ready.size()))){var c=new LinkedHashMap<String,Object>();c.put("symbol",r.usym());c.put("direction",r.sig().dir().name());c.put("strengthAtr",r2(r.sig().strengthAtr()));c.put("entry",r2(r.plan().entry()));c.put("premiumStop",r2(r.plan().premiumStop()));c.put("premiumTarget",r2(r.plan().premiumTarget()));c.put("lots",r.plan().lots());cands.add(c);}
            var pick=offLock(()->brain.hunt(cands,Instant.now()));
            if(pick!=null){
                Ready first=ready.get(0),pr=null;for(var r:ready)if(r.usym().equals(pick.symbol())){pr=r;break;}
                if(pr!=null&&pr!=first){
                    boolean sameGroup=!indexFocus||pr.ukey().contains("_INDEX|")==first.ukey().contains("_INDEX|");
                    try{if(sameGroup&&brain.firstToday("pick|"+pr.ukey()+"|"+pr.sig().dir())){ // both are followed, so the pick is compared with what would have been first
                        String pair=java.util.UUID.randomUUID().toString();
                        shadow.track(java.util.UUID.randomUUID(),pr.opt().symbol(),pr.plan().optionKey(),pr.ukey(),pr.usym(),pr.plan(),com.marketai.ai.CrewBrain.PICK_PREFIX+pick.reason());shadow.pairLast(pair);
                        shadow.track(java.util.UUID.randomUUID(),first.opt().symbol(),first.plan().optionKey(),first.ukey(),first.usym(),first.plan(),com.marketai.ai.CrewBrain.PASSED_PREFIX+first.usym());shadow.pairLast(pair);
                    }}catch(RuntimeException ignored){}
                    if(sameGroup&&brain.followPick(shadow.closedAll(),!paper.liveOrdersOn())){ready.remove(pr);ready.add(0,pr);}
                }
            }
        }
        Ready chosen=null;com.marketai.audit.AuditReport report=null;var blocked=new LinkedHashMap<String,String>();int audited=0;
        com.marketai.strategy.SpreadPlanner.Plan spread=null;
        ready.sort(Comparator.comparingInt((Ready r)->lessons.rule(r.usym(),r.sig().dir().name(),now).level()==com.marketai.crew.LessonRules.Level.PENALTY?1:0)); // a losing group waits behind the others; the order stays as it was otherwise
        for(var r:ready){
            if(audited++>=audit.maxPerScan())break;
            String avoidWhy=lessons.avoid(r.usym(),r.sig().dir().name(),now); // the Chronicler's skip filter (only ever skips more)
            if(avoidWhy!=null){
                blocked.put(r.usym(),"Lesson filter: "+avoidWhy);
                try{shadow.track(java.util.UUID.randomUUID(),r.opt().symbol(),r.plan().optionKey(),r.ukey(),r.usym(),r.plan(),com.marketai.ai.AiTrader.FILTERED_PREFIX+"lesson filter");shadow.lessonLast(3);}catch(RuntimeException ignored){} // still followed on paper, so a wrong filter can fade out
                usedToday.put(r.ukey()+"|"+r.sig().dir(),today);
                board.add(new com.marketai.crew.CrewBoard.Trace(java.util.UUID.randomUUID().toString(),Instant.now(),r.usym(),r.opt().symbol(),"Skipped by lesson filter",List.of(com.marketai.crew.CrewBoard.step("Chronicler","BLOCK",avoidWhy))));
                continue;
            }
            int tsMin=com.marketai.audit.Candles.minuteOfDay(r.plan().timeStop());
            int auditQty=spreadMode?Math.max(r.plan().quantity(),r.opt().lotSize()):r.plan().quantity();
            var input=new com.marketai.audit.AuditService.PlanInput(r.plan().premiumStop(),r.plan().premiumTarget(),auditQty,r.plan().underlyingStop(),r.plan().underlyingTarget(),tsMin,autoMode?(indexFocus&&r.ukey().contains("_INDEX|")?finder.evidenceCalls(r.ukey()):finder.evidence(r.ukey())):strategy.evidence(r.ukey()),spreadMode);
            var rep="EQ".equals(r.opt().type())?audit.auditShares(r.ukey(),r.usym(),input):audit.audit(meta.get(r.opt().key()),input);
            if(!rep.approved()){blocked.put(r.usym(),rep.headline());crewTrace(r,rep,null,"Rule signal","Blocked by the audit","Not ordered.");continue;}
            if(spreadMode){
                var sp=com.marketai.strategy.SpreadPlanner.plan(spreadKind,r.sig(),byU.getOrDefault(r.ukey(),List.of()),today,cfg.avoidExpiryDay,cfg.spread,riskLeft,cfg.timeStopMinutes,cfg.squareOffMinute,now);
                if(!sp.ok()){blocked.put(r.usym(),"Spread: "+sp.reason());continue;}
                spread=sp;
            }
            chosen=r;report=rep;break;
        }
        if(!blocked.isEmpty()){
            var patched=new ArrayList<Map<String,Object>>();
            for(var row:rows){var m=new LinkedHashMap<String,Object>(row);if(blocked.containsKey((String)row.get("symbol")))m.put("status",row.get("status")+"; audit BLOCK: "+blocked.get((String)row.get("symbol")));patched.add(m);}
            setups=List.copyOf(patched);
        }
        if(chosen==null){note="Audit blocked "+blocked.size()+" breakout(s). First: "+blocked.values().stream().findFirst().orElse("data loading");return status();}
        if(spread!=null)return adviseSpread(chosen,spread,report,today);
        var p=chosen.plan();var sig=chosen.sig();
        boolean shares="EQ".equals(chosen.opt().type());
        if(shares)paper.registerShares(chosen.ukey(),chosen.usym(),p.entry(),com.marketai.strategy.TradePlanner.shareTick(p.entry()));
        var cv=autoMode?(indexFocus&&chosen.ukey().contains("_INDEX|")?finder.approvedCalls(chosen.ukey()):finder.approved(chosen.ukey())):null;
        boolean chosenScalp=cv!=null?cv.multiPerDay():scalpMode;
        String setupName=cv!=null?"Auto: "+cv.label()+" ("+chosen.usym()+")":chosenScalp?(shares?"Scalp shares":"Scalp call"):"Opening-range breakout";
        // ---- Support / resistance: Target 1 and Target 2 (advice), and the room-to-target picture for the AI judge.
        boolean upSide=sig.dir()==com.marketai.strategy.OrbSetup.Dir.CE;
        com.marketai.strategy.Levels.Targets lt=null;List<Map<String,Object>> nearLv=List.of();
        try{
            var lpack=data.get(chosen.ukey(),true,10);
            if(lpack!=null){
                var five=com.marketai.audit.Candles.aggregate(lpack.minutes(),5,now);var dly=com.marketai.audit.Candles.before(lpack.daily(),today);
                if(five.size()>=15&&dly.size()>=5){
                    double atrL=sig.atr5();var lv=com.marketai.strategy.Levels.find(five,dly,today,atrL);
                    lt=com.marketai.strategy.Levels.plan(upSide,p.underlyingEntry(),p.underlyingStop(),p.underlyingTarget(),lv,atrL);
                    nearLv=com.marketai.strategy.Levels.nearest(lv,p.underlyingEntry(),2);
                }
            }
        }catch(RuntimeException ignored){}
        // ---- AI judge (OpenAI): SHADOW = opinion recorded and followed by the forward test only; LIVE (once proven) = it decides.
        var aiMode=aiTrader.mode();
        com.marketai.ai.AiTrader.Judgement judgement=null;
        lastDesk=null;
        boolean aiLive=false;
        String aiNote="";
        if(aiMode!=com.marketai.ai.AiTrader.Mode.OFF){
            var ctx=new LinkedHashMap<String,Object>();
            ctx.put("time",now.atZone(com.marketai.audit.Candles.IST).toLocalTime().withNano(0).toString());
            ctx.put("underlying",chosen.usym());ctx.put("rule",setupName);ctx.put("direction",sig.dir().name()+(sig.dir()==com.marketai.strategy.OrbSetup.Dir.CE?" (expects up)":" (expects down)"));
            ctx.put("underlyingPrice",sig.spot());ctx.put("signalPrice",sig.entryRef());ctx.put("stop",sig.stop());ctx.put("target",sig.target());ctx.put("riskPoints",sig.riskPts());
            ctx.put("setup",sig.status());ctx.put("instrument",chosen.opt().symbol());ctx.put("ask",p.entry());ctx.put("plannedQuantity",p.quantity());
            ctx.put("preTradeAudit",report.toText());
            ctx.put("historyEvidence",(autoMode?(indexFocus&&chosen.ukey().contains("_INDEX|")?finder.evidenceCalls(chosen.ukey()):finder.evidence(chosen.ukey())):strategy.evidence(chosen.ukey())).reason());
            ctx.put("yourRecentTrades",aiMemory());
            ctx.put("journalLessons",lessons.promptLines(10)); // the Chronicler's notebook; an active FILTER line means the app already skips that setup
            ctx.put("nearbyLevels",nearLv);
            try{var ps=lossStreak.activeStudy(now);if(ps!=null)ctx.put("pauseStudy",ps);}catch(RuntimeException ignored){}
            if(lt!=null){var lm=new LinkedHashMap<String,Object>();lm.put("target1",r2(lt.target1()));lm.put("target1Why",lt.why1());lm.put("target2",r2(lt.target2()));lm.put("room",lt.note());ctx.put("levelTargets",lm);}
            judgement=offLock(()->aiTrader.judge(ctx));
            lastDesk=null;lastDeskFor=chosen.usym();
            if(deskOn&&judgement!=null&&judgement.take()){ // the research desk can only skip or shrink what the judge would take
                try{
                    var dctx=new LinkedHashMap<String,Object>(ctx);
                    var jv=new LinkedHashMap<String,Object>();jv.put("decision","TAKE");jv.put("confidence",judgement.confidence());jv.put("sizeFraction",judgement.sizeFraction());jv.put("reason",judgement.reason());
                    dctx.put("judgeVerdict",jv);final String deskSym=chosen.usym();dctx.put("headlines",offLock(()->news.headlinesFor(deskSym,8)));
                    var desk=offLock(()->aiTrader.desk(dctx));
                    if(desk!=null){
                        lastDesk=desk;judgement=desk.applyTo(judgement);deskBeats(desk,chosen.usym());
                        aiTrader.log("DESK",chosen.usym(),desk.manager().decision(),desk.manager().reason());
                    }
                }catch(RuntimeException ignored){}
            }
            if(!running||paper.halted())return status(); // Stop or Kill was pressed while the AI was thinking
            aiLive=!aiTrader.local()&&((aiTrader.judgeLive(shadow.stats())&&!pilot.holdsLive(paper.liveOrdersOn(),com.marketai.audit.Candles.day(Instant.now()).toString()))||pilot.active(paper.liveOrdersOn()));
            aiNote=judgement==null?"AI judge: no answer":String.format(java.util.Locale.ROOT,"AI judge: %s (confidence %.0f%%, size %.0f%%): %s",judgement.take()?"TAKE":"SKIP",judgement.confidence()*100,judgement.sizeFraction()*100,judgement.reason());
            aiTrader.log("JUDGE",chosen.usym(),judgement==null?"No answer":judgement.take()?"TAKE":"SKIP",(aiLive?"[live] ":"[shadow] ")+(judgement==null?"OpenAI gave no usable answer":judgement.reason()));
            if(aiLive&&(judgement==null||!judgement.take())){
                usedToday.put(chosenScalp?chosen.ukey()+"|"+sig.breakoutStart():chosen.ukey()+"|"+sig.dir(),today);
                shadow.track(java.util.UUID.randomUUID(),chosen.opt().symbol(),p.optionKey(),chosen.ukey(),chosen.usym(),p,com.marketai.ai.AiTrader.SKIPPED);decided(report.approved()?"APPROVED":"REJECTED",report.headline(),"SHADOW",false);
                note="AI skipped "+chosen.usym()+" "+sig.dir()+": "+(judgement==null?"no answer from OpenAI (skips when unsure)":judgement.reason());
                crewTrace(chosen,report,judgement,setupName,"Skipped by the AI","Not ordered; followed on paper to check the skip.");
                telegram.send("AI SKIPPED "+setupName+" on "+chosen.usym()+": "+(judgement==null?"no answer":judgement.reason()));
                return status();
            }
            if(aiLive){
                boolean up=sig.dir()==com.marketai.strategy.OrbSetup.Dir.CE;
                double[] lv=com.marketai.ai.AiTrader.tightened(up,p.underlyingEntry(),p.underlyingStop(),p.underlyingTarget(),judgement.stop(),judgement.target());
                int lot=Math.max(1,chosen.opt().lotSize());
                int qty=Math.max(lot,(int)Math.floor(p.quantity()*judgement.sizeFraction()/lot)*lot);
                p=new com.marketai.strategy.TradePlanner.Plan(p.ok(),p.reason(),p.optionKey(),p.dir(),p.entry(),p.premiumStop(),p.premiumTarget(),qty,qty/lot,p.delta(),p.underlyingEntry(),lv[0],lv[1],Math.abs(p.underlyingEntry()-lv[0]),p.timeStop());
            }
        }
        String levelsText="";
        if(lt!=null){
            double[] aiT=judgement==null?null:com.marketai.ai.AiTrader.validTargets(upSide,p.underlyingEntry(),p.underlyingStop(),p.underlyingTarget(),judgement.target1(),judgement.target2());
            levelsText=aiT!=null
                ?String.format(java.util.Locale.ROOT,"LEVELS (AI): Target 1 %.2f, Target 2 %.2f. %s. Book part at Target 1 if you like; the automatic exit closes everything at the final target, the stop or the time exit.",aiT[0],aiT[1],lt.note())
                :lt.text();
        }
        var trade=paper.candidate(new PaperController.Plan(p.optionKey(),p.premiumStop(),p.premiumTarget(),p.quantity(),aiLive?"AI: "+setupName:setupName,p.dir().name(),chosen.ukey(),chosen.usym(),p.underlyingEntry(),p.underlyingStop(),p.underlyingTarget(),p.timeStop()));
        usedToday.put(chosenScalp?chosen.ukey()+"|"+sig.breakoutStart():chosen.ukey()+"|"+sig.dir(),today);
        if(aiMode!=com.marketai.ai.AiTrader.Mode.OFF)shadow.track(trade.id,trade.contract.tradingSymbol(),p.optionKey(),chosen.ukey(),chosen.usym(),p,judgement!=null&&judgement.take()?com.marketai.ai.AiTrader.TOOK:com.marketai.ai.AiTrader.SKIPPED);
        else if(chosenScalp||cv!=null)shadow.track(trade.id,trade.contract.tradingSymbol(),p.optionKey(),chosen.ukey(),chosen.usym(),p,setupName);
        else shadow.track(trade.id,trade.contract.tradingSymbol(),p.optionKey(),chosen.ukey(),chosen.usym(),p);
        shadow.lessonLast(lessons.rule(chosen.usym(),chosen.sig().dir().name(),now).level().ordinal());
        approved(trade.id,report);
        shadow.tagLast(null,cv==null?null:cv.id(),null,today.equals(chosen.opt().expiry()));
        shadow.crewNoteLast(brain.skipReason(chosen.usym(),now)); // taken although Scout or Strategist would have skipped it
        String autoHeld=autoTrade.on()&&cv!=null?autoBlocker(cv.id(),chosen.ukey()):null;boolean autoGo=autoTrade.on()&&cv!=null&&autoHeld==null; // a rule without an approved paper record waits for your click
        if(autoHeld!=null)aiNote=(aiNote.isEmpty()?"":aiNote+" | ")+"Not placed by itself, the rule is "+autoHeld;
        double targetR=cv!=null?cv.targetR():chosenScalp?cfg.scalp.targetR():cfg.params.targetR();
        String pickNote="";
        try{var pk=picker.pickFor(chosen.ukey(),Instant.now());if(pk!=null)pickNote="Picker: #"+pk.rank()+" pick, leans "+pk.lean().toLowerCase(java.util.Locale.ROOT)+" ("+pk.reason()+")";}catch(RuntimeException ignored){}
        String reason="PLAN: "+report.plan()+" | Setup: "+sig.status()+" on "+chosen.usym()+String.format(java.util.Locale.ROOT,", risk %.2f points to %.2f, target %.2f (%.1fR)",sig.riskPts(),sig.stop(),sig.target(),targetR)+flowText(chosen.ukey(),upSide)+" | Pre-trade audit "+report.overall()+": "+report.headline()+(levelsText.isEmpty()?"":" | "+levelsText)+(pickNote.isEmpty()?"":" | "+pickNote)+(aiNote.isEmpty()?"":" | "+aiNote);
        trade.reason=reason;
        note="Candidate awaits manual approval: "+trade.contract.tradingSymbol()+" (audit "+report.overall()+")";
        latestCandidate=trade.id;
        crewTrace(chosen,report,judgement,setupName,aiLive?"Placed by the AI":autoGo?"Placed by auto-trading":"Suggested",aiLive?"AI is live: order goes out by itself.":autoGo?"Auto-trading on: order goes out by itself.":"Waits for your approval (60 s).");
        explanation="AI analysis pending; Java rationale available.";
        paper.annotate(trade.id,reason,explanation);
        var aiInput=new LinkedHashMap<String,Object>();aiInput.put("mode","LIVE_RECOMMENDATION");aiInput.put("setup",cv!=null?"Strategy finder's approved rule: "+cv.label():chosenScalp?"1-minute momentum scalp (buy only): "+setupName:"Opening-range breakout on the underlying");aiInput.put("instrument",trade.contract);
        aiInput.put("entry",trade.entry);aiInput.put("stop",trade.stop);aiInput.put("target",trade.target);aiInput.put("underlying",chosen.usym());aiInput.put("underlyingStop",p.underlyingStop());aiInput.put("underlyingTarget",p.underlyingTarget());aiInput.put("preTradeAudit",report.toText());
        if(!ai.submit(mapper.writeValueAsString(aiInput),result->{paper.annotate(trade.id,reason,result);synchronized(this){if(trade.id.equals(latestCandidate))explanation=result;}})){explanation="AI queue busy; use Java rationale.";paper.annotate(trade.id,reason,explanation);}
        if(aiLive){
            try{paper.approve(trade.id);note="AI placed the order: "+trade.contract.tradingSymbol()+" x "+trade.quantity;
                telegram.send("AI ORDER PLACED: "+report.plan()+" | "+aiNote);}
            catch(RuntimeException e){note="AI chose to take "+trade.contract.tradingSymbol()+" but the order was not sent ("+e.getMessage()+"); approve it yourself within 60 s";
                telegram.send("AI wanted to buy "+trade.contract.tradingSymbol()+" but: "+e.getMessage());}
            return status();
        }
        if(autoGo){
            // Auto-trading: only the strategy finder's approved rule is placed by itself, through the same approve step as a click.
            try{paper.approve(trade.id);note="Auto-trading placed the order: "+trade.contract.tradingSymbol()+" x "+trade.quantity;
                autoTrade.placed(trade.contract.tradingSymbol()+" x "+trade.quantity,java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).toString());
                telegram.send("AUTO ORDER PLACED: "+report.plan()+" | Audit "+report.overall()+": "+report.headline()+(levelsText.isEmpty()?"":" | "+levelsText)+(pickNote.isEmpty()?"":" | "+pickNote)+(aiNote.isEmpty()?"":" | "+aiNote));}
            catch(RuntimeException e){note="Auto-trading chose "+trade.contract.tradingSymbol()+" but the order was not sent ("+e.getMessage()+"); approve it yourself within 60 s";
                telegram.send("Auto-trading wanted to buy "+trade.contract.tradingSymbol()+" but: "+e.getMessage()+". You can still approve it on the dashboard within 60 seconds.");}
            return status();
        }
        telegram.send("NEW SUGGESTION: "+report.plan()+" | Audit "+report.overall()+": "+report.headline()+(levelsText.isEmpty()?"":" | "+levelsText)+(pickNote.isEmpty()?"":" | "+pickNote)+(aiNote.isEmpty()?"":" | "+aiNote)+". Approve on the dashboard within 60 seconds. Nothing is ordered until you do.");
        return status();
    }

    private record Snap(List<Map<String,Object>> snap,Map<String,Double> spotBy,Map<String,Double> atrBy,Map<String,String> keyOf){}
    /** Compact picture of every watched underlying (shared by the AI trader's ideas and the context agent). */
    private Snap buildSnapshot(Instant now,java.time.LocalDate today,Map<String,List<com.marketai.strategy.OptionPicker.Candidate>> byU){
        var snap=new ArrayList<Map<String,Object>>();var spotBy=new HashMap<String,Double>();var atrBy=new HashMap<String,Double>();var keyOf=new HashMap<String,String>();
            for(String k:byU.keySet()){
                var pack=data.get(k,true,60);if(pack==null)continue;
                var five=com.marketai.audit.Candles.aggregate(pack.minutes(),5,now);var t5=com.marketai.audit.Candles.forDay(five,today);if(t5.size()<3||five.size()<22)continue;
                double atr=com.marketai.audit.Candles.averageRange(five.subList(five.size()-21,five.size()-1),20);
                var t=ticks.fresh(k);double spot=t!=null?t.ltp().doubleValue():t5.get(t5.size()-1).close();
                var closes=com.marketai.audit.Candles.closes(five.subList(Math.max(0,five.size()-60),five.size()));
                var before=com.marketai.audit.Candles.before(pack.daily(),today);if(before.isEmpty())continue;var pd=before.get(before.size()-1);
                var tm=com.marketai.audit.Candles.forDay(pack.minutes(),today);
                double hi=-1e18,lo=1e18;for(var b:tm){hi=Math.max(hi,b.high());lo=Math.min(lo,b.low());}
                String sym=strategy.symbolOf(k);
                var m=new LinkedHashMap<String,Object>();m.put("symbol",sym);m.put("price",r2(spot));m.put("vwap",r2(com.marketai.strategy.ScalpSetup.sessionVwap(tm)));
                m.put("prevHigh",r2(pd.high()));m.put("prevLow",r2(pd.low()));m.put("prevClose",r2(pd.close()));
                m.put("open",r2(tm.isEmpty()?spot:tm.get(0).open()));m.put("dayHigh",r2(hi));m.put("dayLow",r2(lo));
                m.put("ema9_5m",r2(com.marketai.audit.Candles.ema(closes,9)));m.put("ema20_5m",r2(com.marketai.audit.Candles.ema(closes,20)));m.put("atr5",r2(atr));
                var last=new ArrayList<List<Double>>();for(var b:t5.subList(Math.max(0,t5.size()-8),t5.size()))last.add(List.of(r2(b.open()),r2(b.high()),r2(b.low()),r2(b.close())));
                m.put("last5mOHLC",last);
                snap.add(m);spotBy.put(k,spot);atrBy.put(k,atr);keyOf.put(sym.toUpperCase(java.util.Locale.ROOT),k);
            }
        return new Snap(snap,spotBy,atrBy,keyOf);
    }

    // ---- Context agent (shadow only): labels the underlyings GO / CAUTION / SKIP before the rules; never blocks anything.
    private Instant lastContext=Instant.EPOCH;
    @Scheduled(scheduler="agents",initialDelay=90000,fixedDelay=30000) public void contextLabels(){
        try{
            if(!running||!context.active()||!strategy.orbFamily())return;
            Instant now=Instant.now();int mod=com.marketai.audit.Candles.minuteOfDay(now);
            if(!com.marketai.audit.Candles.isSession(now)||mod<9*60+20||mod>14*60+30)return;
            if(lastContext.plusSeconds(60L*context.minutes()).isAfter(now))return;
            var byU=scoped(lastByU);if(byU.isEmpty())return;
            lastContext=now;
            var sn=buildSnapshot(now,com.marketai.audit.Candles.day(now),byU);
            if(sn.snap().isEmpty())return;
            for(var m:sn.snap()){double o=(Double)m.get("open"),pc=(Double)m.get("prevClose");m.put("gapPct",pc>0?r2((o-pc)/pc*100):0.0);}
            var keyBySymbol=new HashMap<String,String>(sn.keyOf());
            context.refresh(sn.snap(),keyBySymbol,now); // AI call outside any lock
        }catch(RuntimeException ignored){}
    }

    // ---- Stock picker agent (shadow only): ranks the best underlyings to focus on; never blocks or changes anything.
    private Instant lastPick=Instant.EPOCH;
    @Scheduled(scheduler="agents",initialDelay=100000,fixedDelay=30000) public void pickStocks(){
        try{
            if(!running||!picker.active())return;
            Instant now=Instant.now();int mod=com.marketai.audit.Candles.minuteOfDay(now);
            if(!com.marketai.audit.Candles.isSession(now)||mod<9*60+25||mod>14*60)return;
            if(lastPick.plusSeconds(60L*picker.minutes()).isAfter(now))return;
            var byU=scoped(lastByU);if(byU.isEmpty())return;
            lastPick=now;
            var sn=buildSnapshot(now,com.marketai.audit.Candles.day(now),byU);
            if(sn.snap().isEmpty())return;
            for(var m:sn.snap()){double o=(Double)m.get("open"),pc=(Double)m.get("prevClose");m.put("gapPct",pc>0?r2((o-pc)/pc*100):0.0);}
            picker.refresh(sn.snap(),new HashMap<String,String>(sn.keyOf()),now); // AI call outside any lock
        }catch(RuntimeException ignored){}
    }


    // ---- Crew AI brief (Scout and Strategist): one AI call every half hour (ai.crew-brain.minutes) names underlyings to watch out for and rules to sit out. Narrows only.
    private Instant lastBrief=Instant.EPOCH;
    private final Map<String,Double> briefSpot=new HashMap<>();
    /** The brief is out of date when an index has moved 0.4% since it was written (at most one early refresh every 10 minutes). */
    private boolean bigMoveSince(Instant brief,Instant now){
        if(brief.plusSeconds(600).isAfter(now))return false;
        for(var e:briefSpot.entrySet()){var t=ticks.fresh(e.getKey());if(t!=null&&e.getValue()>0&&Math.abs(t.ltp().doubleValue()/e.getValue()-1)>=0.004)return true;}
        return false;
    }
    @Scheduled(scheduler="agents",initialDelay=110000,fixedDelay=30000) public void crewBrief(){
        try{
            if(!running||!brain.briefWanted())return;
            Instant now=Instant.now();int mod=com.marketai.audit.Candles.minuteOfDay(now);
            if(!com.marketai.audit.Candles.isSession(now)||mod<9*60+25||mod>14*60+30)return;
            if(lastBrief.plusSeconds(60L*brain.minutes()).isAfter(now)&&!bigMoveSince(lastBrief,now))return;
            var byU=scoped(lastByU);if(byU.isEmpty())return;
            lastBrief=now;briefSpot.clear();for(String k:strategy.config().underlyings){var t=ticks.fresh(k);if(t!=null)briefSpot.put(k,t.ltp().doubleValue());}
            var sn=buildSnapshot(now,com.marketai.audit.Candles.day(now),byU);
            if(sn.snap().isEmpty())return;
            var heads=new LinkedHashMap<String,List<String>>();var rules=new LinkedHashMap<String,String>();
            for(var m:sn.snap()){
                double o=(Double)m.get("open"),pc=(Double)m.get("prevClose");m.put("gapPct",pc>0?r2((o-pc)/pc*100):0.0);
                String sym=(String)m.get("symbol");heads.put(sym,news.headlinesFor(sym,3));
                String k=sn.keyOf().get(sym.toUpperCase(java.util.Locale.ROOT));var v=k==null?null:finder.approved(k);rules.put(sym,v==null?"none":v.label());
            }
            brain.refreshBrief(sn.snap(),heads,rules,now); // AI call outside any lock
        }catch(RuntimeException ignored){}
    }

    // ---- AI trader's own ideas: every ai.trader.idea-minutes during 09:30-14:30 while the agent runs.
    private Instant lastIdeas=Instant.EPOCH;
    private final Map<String,Instant> lastIdeaFor=new HashMap<>();
    @Scheduled(scheduler="agents",initialDelay=60000,fixedDelay=30000) public void aiIdeas(){
        try{
            if(!running||aiTrader.mode()==com.marketai.ai.AiTrader.Mode.OFF||!strategy.orbFamily()||strategy.mode().endsWith("-spread"))return;
            Instant now=Instant.now();int mod=com.marketai.audit.Candles.minuteOfDay(now);
            if(!com.marketai.audit.Candles.isSession(now)||mod<9*60+30||mod>14*60+30)return;
            if(lastIdeas.plusSeconds(60L*aiTrader.ideaMinutes()).isAfter(now))return;
            lastIdeas=now;aiTrader.setFocus(strategy.focus());
            var cfg=strategy.config();var today=com.marketai.audit.Candles.day(now);var byU=lastByU;var meta=lastMeta;
            var sn=buildSnapshot(now,today,byU);var snap=new ArrayList<>(sn.snap());snap.removeIf(m->{String kk=sn.keyOf().get(String.valueOf(m.get("symbol")).toUpperCase(java.util.Locale.ROOT));return kk==null||!strategy.inFocus(kk);});var spotBy=sn.spotBy();var atrBy=sn.atrBy();var keyOf=sn.keyOf();
            if(snap.isEmpty())return;
            double availRisk=paper.riskAvailable();
            for(var m:snap){ // tell the AI what one lot would risk, so it can prefer trades that fit
                String kk=keyOf.get(String.valueOf(m.get("symbol")).toUpperCase(java.util.Locale.ROOT));if(kk==null)continue;
                var pk=com.marketai.strategy.OptionPicker.pick(byU.getOrDefault(kk,List.of()),com.marketai.strategy.OrbSetup.Dir.CE,today,cfg.minDelta,cfg.maxDelta,cfg.maxSpreadPct,cfg.avoidExpiryDay);
                if(pk.chosen()==null)continue;
                double oneLot=pk.chosen().lotSize()*Math.abs(pk.chosen().delta())*atrBy.get(kk)*cfg.stopBuffer;
                m.put("oneLotRiskInr",Math.round(oneLot));m.put("fitsBudget",oneLot<=availRisk);
            }
            var budget=new LinkedHashMap<String,Object>();budget.put("riskPerTradeInr",Math.round(availRisk));budget.put("capitalInr",Math.round(paper.capital()));
            boolean idxFocus="indices".equals(strategy.focus());
            budget.put("focus",idxFocus?"Index call options only: propose only CE ideas on the indices shown":"Stocks only");
            var ideas=aiTrader.propose(snap,aiMemory(),budget); // AI call outside the scan lock
            if(ideas.isEmpty()){ // say so: an empty answer used to leave no trace and looked like nothing was running
                String err=aiTrader.lastError();
                aiTrader.log("IDEA","-",err==null||err.isBlank()?"None":"No answer",err==null||err.isBlank()?"Looked at "+snap.size()+" underlyings ("+snap.stream().map(x->String.valueOf(x.get("symbol"))).collect(java.util.stream.Collectors.joining(", "))+"): no trade worth taking right now. Next look in "+aiTrader.ideaMinutes()+" min":"The AI call failed: "+err);
            }
            synchronized(this){
                for(var idea:ideas){
                    String k=keyOf.get(idea.underlying().toUpperCase(java.util.Locale.ROOT));
                    if(k==null){aiTrader.log("IDEA",idea.underlying(),"Rejected","Not in the snapshot");continue;}
                    String bad=com.marketai.ai.AiTrader.invalid(idea,spotBy.get(k),atrBy.get(k));
                    if(bad!=null){aiTrader.log("IDEA",idea.underlying(),"Rejected",bad+" | "+idea.reason());continue;}
                    if("indices".equals(strategy.focus())&&!"CE".equals(idea.direction())){aiTrader.log("IDEA",idea.underlying(),"Rejected","Index focus: call options only");continue;}
                    if(shadow.otherIndexOpen(k)){aiTrader.log("IDEA",idea.underlying(),"Waits","A trade on another index is open; the indices move together");continue;}
                    String dupKey=k+"|"+idea.direction();
                    if(lastIdeaFor.getOrDefault(dupKey,Instant.EPOCH).plusSeconds(1800).isAfter(now)){aiTrader.log("IDEA",idea.underlying(),"Repeat","Same idea within 30 minutes");continue;}
                    lastIdeaFor.put(dupKey,now);
                    var dir="CE".equals(idea.direction())?com.marketai.strategy.OrbSetup.Dir.CE:com.marketai.strategy.OrbSetup.Dir.PE;
                    double spot=spotBy.get(k);
                    var sig=new com.marketai.strategy.OrbSetup.Signal(true,dir,"AI idea: "+idea.reason(),spot,0,0,atrBy.get(k),spot,idea.stop(),idea.target(),Math.abs(spot-idea.stop()),now,now.plusSeconds(120),idea.confidence());
                    var pick=com.marketai.strategy.OptionPicker.pick(byU.getOrDefault(k,List.of()),dir,today,cfg.minDelta,cfg.maxDelta,cfg.maxSpreadPct,cfg.avoidExpiryDay);
                    if(pick.chosen()==null){aiTrader.log("IDEA",idea.underlying(),"No option",pick.reason());continue;}
                    var inst=meta.get(pick.chosen().key());double tick=inst==null||inst.tickSize()==null?0.05:inst.tickSize().doubleValue();
                    var plan=com.marketai.strategy.TradePlanner.plan(sig,pick.chosen(),tick,paper.capital(),paper.riskAvailable(),cfg.stopBuffer,idea.timeStopMinutes(),cfg.squareOffMinute,now);
                    if(!plan.ok()){
                        if(plan.premiumStop()>0&&plan.premiumStop()<plan.entry()){ // only the size is the problem: follow ONE lot on paper, never trade it
                            int lot=pick.chosen().lotSize();double perLot=(plan.entry()-plan.premiumStop())*lot;
                            var paperPlan=com.marketai.strategy.TradePlanner.plan(sig,pick.chosen(),tick,1e9,perLot*1.001,cfg.stopBuffer,idea.timeStopMinutes(),cfg.squareOffMinute,now);
                            if(paperPlan.ok()){
                                String psym=strategy.symbolOf(k);
                                shadow.track(java.util.UUID.randomUUID(),pick.chosen().symbol(),paperPlan.optionKey(),k,psym,paperPlan,com.marketai.ai.AiTrader.BIG);
                                shadow.scaleLast(paper.riskAvailable()/perLot);decided("SHADOW_ONLY",plan.reason(),"SHADOW",true);
                                aiTrader.log("IDEA",psym,"Paper (too big)",plan.reason()+" | followed as one lot on paper: "+idea.direction()+" "+pick.chosen().symbol()+": "+idea.reason());
                                continue;
                            }
                        }
                        aiTrader.log("IDEA",idea.underlying(),"Not sized",plan.reason());continue;
                    }
                    String sym=strategy.symbolOf(k);
                    boolean ideaProof=!paper.liveOrdersOn()||!aiTrader.requireProof()||aiTrader.readiness(shadow.stats()).get(2).ready(); // the pilot is armed on the judge's record; the AI's own ideas need their own
                    boolean live=ideaProof&&((aiTrader.ideasLive(shadow.stats())&&!pilot.holdsLive(paper.liveOrdersOn(),today.toString()))||pilot.active(paper.liveOrdersOn()))&&!Boolean.TRUE.equals(paper.dayStop().get("paused"));
                    if(!live||paper.hasActiveTrade()||inst==null){
                        shadow.track(java.util.UUID.randomUUID(),pick.chosen().symbol(),plan.optionKey(),k,sym,plan,com.marketai.ai.AiTrader.IDEA);decided("NOT_EVALUATED","followed on paper; the risk checks were not run","PAPER",false);
                        aiTrader.log("IDEA",sym,live?"Shadow (a trade is already open)":"Shadow",idea.direction()+" "+pick.chosen().symbol()+String.format(java.util.Locale.ROOT,", stop %.2f, target %.2f: ",idea.stop(),idea.target())+idea.reason());
                        continue;
                    }
                    var rep=audit.audit(inst,new com.marketai.audit.AuditService.PlanInput(plan.premiumStop(),plan.premiumTarget(),plan.quantity(),plan.underlyingStop(),plan.underlyingTarget(),
                            com.marketai.audit.Candles.minuteOfDay(plan.timeStop()),com.marketai.audit.Check.warn("HISTORY","setup-backtest","AI idea: not history-tested; trades live because its shadow record is profitable"),false));
                    if(!rep.approved()){aiTrader.log("IDEA",sym,"Audit blocked",rep.headline());continue;}
                    var trade=paper.candidate(new PaperController.Plan(plan.optionKey(),plan.premiumStop(),plan.premiumTarget(),plan.quantity(),"AI idea",dir.name(),k,sym,plan.underlyingEntry(),plan.underlyingStop(),plan.underlyingTarget(),plan.timeStop()));
                    shadow.track(trade.id,trade.contract.tradingSymbol(),plan.optionKey(),k,sym,plan,com.marketai.ai.AiTrader.IDEA);approved(trade.id,rep);
                    String reason="PLAN: "+rep.plan()+" | AI idea ("+String.format(java.util.Locale.ROOT,"%.0f%%",idea.confidence()*100)+" confidence): "+idea.reason()+flowText(k,"CE".equals(dir.name()))+" | Pre-trade audit "+rep.overall()+": "+rep.headline();
                    paper.annotate(trade.id,reason,"AI idea from OpenAI");latestCandidate=trade.id;
                    try{paper.approve(trade.id);note="AI placed its own trade: "+trade.contract.tradingSymbol()+" x "+trade.quantity;aiTrader.log("IDEA",sym,"ORDER PLACED",reason);telegram.send("AI ORDER PLACED (own idea): "+reason);}
                    catch(RuntimeException e){note="AI idea waiting for your approval: "+trade.contract.tradingSymbol()+" ("+e.getMessage()+")";aiTrader.log("IDEA",sym,"Not sent",e.getMessage());}
                    break; // one live position at a time
                }
            }
        }catch(Exception e){aiTrader.log("IDEA","-","Error",String.valueOf(e.getMessage()));}
    }
    /** The underlyings being watched right now (symbol to instrument key), for the live chart. */
    public Map<String,String> watched(){var m=new LinkedHashMap<String,String>();for(String k:lastByU.keySet())m.put(strategy.symbolOf(k),k);return m;}
    private static double r2(double v){return Math.round(v*100)/100.0;}

    /** The AI's own last 15 closed trades (shadow or live): what it decided and how it ended, so it can learn. */
    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> aiMemory(){
        var out=new ArrayList<Map<String,Object>>();
        try{
            var recent=(List<com.marketai.strategy.ShadowTracker.Shadow>)shadow.stats().get("recent");
            for(var x:recent){
                if(out.size()>=15)break;
                if(x.strategy==null||!x.strategy.startsWith("AI ")||!"CLOSED".equals(x.status))continue;
                var m=new LinkedHashMap<String,Object>();
                m.put("when",x.created==null?"":x.created.atZone(com.marketai.audit.Candles.IST).toLocalDateTime().withNano(0).toString());
                m.put("kind",x.strategy);m.put("underlying",x.underlyingSymbol);m.put("direction",x.direction);
                m.put("result",x.outcome);m.put("r",r2(x.r));if(x.pnlKnown)m.put("rupees",Math.round(x.pnlInr));
                out.add(m);
            }
        }catch(RuntimeException ignored){}
        return out;
    }


    // ---- AI scalper: the AI reads the 1-minute EMA9/EMA21, DEMA, VWAP and price action of NIFTY, BANKNIFTY and SENSEX and decides on its own
    // whether to buy a call. The code only computes the indicators, notices events worth a look and checks the answer; it never decides the trade.
    private final Map<String,String> scalpSeen=new HashMap<>(); // underlying -> last candle already looked at
    @org.springframework.beans.factory.annotation.Value("${ai.scalper.look-every-candle:true}") private boolean lookEveryCandle=true;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.strategy.SkipTracker skipTracker;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.strategy.StrategyApproval approval;
    private final com.marketai.strategy.PendingSetups pendingSetups=new com.marketai.strategy.PendingSetups();
    private long seenBrain;
    /** Levels the AI scalper is waiting for, for the dashboard. */
    public String scalpVersion(){return scalper.version();}
    public List<Map<String,Object>> waitingSetups(){return pendingSetups.view();}
    /** Watches those levels on live prices every 3 seconds, so a quick touch between two looks is not missed. No AI, no orders. */
    @Scheduled(scheduler="protection",initialDelay=130000,fixedDelay=3000) public void watchPending(){
        try{Instant now=Instant.now();for(var w:flowPending==null?List.of(pendingSetups):List.of(pendingSetups,flowPending))for(var p:w.view()){String k=strategy.config().underlyings.stream().filter(u->strategy.symbolOf(u).equals(p.get("symbol"))).findFirst().orElse(null);if(k==null)continue;var t=ticks.fresh(k);if(t!=null)w.price(k,t.ltp().doubleValue(),now);}own(o->o.round(OWN_LEVEL,now));}catch(RuntimeException ignored){}
    }
    /** null = this fixed rule may place a real order by itself; otherwise why it may not (StrategyApproval). */
    /** Why this rule may not order by itself on this underlying, or null. No approval service = no real order (fail closed). */
    private String autoBlocker(String ruleId,String underlyingKey){return approval==null?NO_APPROVAL:orElse(approval.blocker(approval.rule(ruleId,underlyingKey)),fillProblem());}
    private static String orElse(String a,String b){return a!=null?a:b;}
    /** New automatic orders wait after clearly bad fills or several refused orders (ExecutionQualityMonitor). */
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.broker.ExecutionQualityMonitor orderQuality;
    private String fillProblem(){try{return orderQuality==null?null:orderQuality.blocker();}catch(RuntimeException e){return null;}}
    private static final String NO_APPROVAL="the approval check is not available";
    /** At most three AI looks at the same moment (one per index), so a slow answer for one index does not hold up the others. */
    private final java.util.concurrent.ExecutorService scalpPool=java.util.concurrent.Executors.newFixedThreadPool(3,x->{var t=new Thread(x,"ai-scalper");t.setDaemon(true);return t;});
    private record Look(String k,String sym,com.marketai.strategy.ScalpIndicators.Snap snap,List<com.marketai.strategy.OptionPicker.Candidate> list,Map<String,com.marketai.domain.OptionInstrument> meta,
                        java.util.concurrent.Future<com.marketai.ai.ScalpAi.Decision> answer,String events,double minutesLeft,Instant at,double origin){
        /** origin = the index price the signal was given at. A signal that is asked again gets a new picture but keeps its time and this price, so it can never creep away from where it started. */
        Look(String k,String sym,com.marketai.strategy.ScalpIndicators.Snap snap,List<com.marketai.strategy.OptionPicker.Candidate> list,Map<String,com.marketai.domain.OptionInstrument> meta,java.util.concurrent.Future<com.marketai.ai.ScalpAi.Decision> answer,String events,double minutesLeft,Instant at){this(k,sym,snap,list,meta,answer,events,minutesLeft,at,snap.spot());}
        Look now(com.marketai.strategy.ScalpIndicators.Snap picture,double minutes){return new Look(k,sym,picture,list,meta,answer,events,minutes,at,origin);}
    }
    /** The option the AI could have bought in the direction the averages point: used to follow a skip as a pretend trade. */
    private void simulateSkip(com.marketai.strategy.SkipTracker.Look l,com.marketai.strategy.ScalpIndicators.Snap snap,List<com.marketai.strategy.OptionPicker.Candidate> list){
        String lean=com.marketai.strategy.SkipTracker.leanOf(Boolean.TRUE.equals(snap.data().get("ema9AboveEma21")),l.vwapAtr);
        var c=lean==null?null:list.stream().filter(x->lean.equalsIgnoreCase(x.type())).findFirst().orElse(null);
        com.marketai.strategy.SkipTracker.simulate(l,lean,c==null?null:c.key(),c==null?0:c.ask(),c==null?0:c.lotSize());
    }
    /** Stores one look of the AI scalper in a fixed shape; the tracker later measures what the index did. Never throws. */
    private void recordLook(String k,String sym,com.marketai.strategy.ScalpIndicators.Snap snap,String decision,String code,String reason,double minutesLeft,Instant now,List<com.marketai.strategy.OptionPicker.Candidate> list){
        try{
            if(skipTracker==null||snap==null)return;
            var l=lookOf(k,sym,snap,decision,code,reason,minutesLeft,now);
            if("SKIP".equals(decision)||"REJECTED".equals(decision))simulateSkip(l,snap,list);
            skipTracker.record(l);
        }catch(RuntimeException ignored){}
    }
    private static com.marketai.strategy.SkipTracker.Look lookOf(String k,String sym,com.marketai.strategy.ScalpIndicators.Snap snap,String decision,String code,String reason,double minutesLeft,Instant now){
            var l=new com.marketai.strategy.SkipTracker.Look();
            var d=snap.data();
            l.at=now;l.symbol=sym;l.underlyingKey=k;l.decision=decision;l.code=code;l.reason=reason==null?null:(reason.length()>300?reason.substring(0,300):reason);
            l.regime=String.valueOf(d.get("regime"));l.trend5m=String.valueOf(d.get("trend5m"));
            l.spot=snap.spot();l.atr1=snap.range1();l.minutesLeft=minutesLeft;
            l.vwapAtr=d.get("priceVsVwapInRanges") instanceof Number n?n.doubleValue():null;
            l.failedBreakout=Boolean.TRUE.equals(d.get("failedBreakoutAbove"));l.failedBreakdown=Boolean.TRUE.equals(d.get("failedBreakdownBelow"));
            return l;
    }
    /** Only with strategy.scalp.weekly-only=true: an index with monthly options only (Bank Nifty) is left out. */
    private boolean noWeekly(String key){return strategy.config().scalpWeeklyOnly&&key.contains("_INDEX|")&&!universe.weekly(key);}
    @Scheduled(scheduler="agents",initialDelay=130000,fixedDelay=20000) public void aiScalp(){
        try{
            if(!running||!scalper.enabled()||aiTrader.mode()==com.marketai.ai.AiTrader.Mode.OFF){flowIdle=!running?"the agent is stopped":!scalper.enabled()?"the scalper is switched off":"the trading rules are switched off";health.ok("Scalper",0);return;}
            Instant now=Instant.now();
            if(!com.marketai.audit.Candles.isSession(now)){flowIdle="the market is closed";health.ok("Scalper",0);return;}
            var cfg=strategy.config();int mod=com.marketai.audit.Candles.minuteOfDay(now);
            final long passGeneration=aiTrader.brainChanges();
            if(aiTrader.brainChanges()!=seenBrain){seenBrain=aiTrader.brainChanges();pendingSetups.clear();compareCtx.clear();compareIdOf.clear();} // switched between your own agents and Claude: waits of the other side are dropped
            int lastEntry=aiTrader.local()?cfg.scalpPaperLastEntry:cfg.scalp.latestEntryMinute(); // after the real-order hours the Java rules go on, on paper only
            if(mod>lastEntry){flowIdle="the hours for new trades are over";health.ok("Scalper",0);return;}
            var today=com.marketai.audit.Candles.day(now);
            flowIdle=mod<cfg.scalp.startMinute()?"new trades start at "+cfg.scalp.startMinute()/60+":"+String.format("%02d",cfg.scalp.startMinute()%60):!aiTrader.local()?"the free rules are not the ones that run":flowBoard==null?"order flow is not available":null;
            if(mod<cfg.scalp.startMinute()){for(String k:cfg.underlyings)if(k.contains("_INDEX|"))sampleScalpOptions(lastByU.getOrDefault(k,List.of()),now,today);return;} // collect option prices early, so the first look already knows how they moved
            var looks=new ArrayList<Look>();var flowLooks=new ArrayList<Look>();
            var confidence=shadow.scalperConfidence();
            for(String k:cfg.underlyings){
                if(!k.contains("_INDEX|"))continue;
                if(noWeekly(k)){own(o->o.busy(strategy.symbolOf(k),"It has monthly options only, and the scalpers trade weekly options",now));continue;}
                var byU=lastByU;var meta=lastMeta;var all=byU.getOrDefault(k,List.of());
                sampleScalpOptions(all,now,today); // every liquid contract near the money, not only the ones offered: a newly offered one then already has its price history
                var calls=com.marketai.ai.ScalpAi.shortlist(all,today,cfg.avoidExpiryDay,cfg.maxSpreadPct,12,c->scalpLiquid(c),"CE");
                var puts=scalper.puts()?com.marketai.ai.ScalpAi.shortlist(all,today,cfg.avoidExpiryDay,cfg.maxSpreadPct,12,c->scalpLiquid(c),"PE"):List.<com.marketai.strategy.OptionPicker.Candidate>of();
                var wide=new ArrayList<>(calls);wide.addAll(puts);
                Double iv=indexIv(wide);if(iv!=null&&ivHistory!=null)ivHistory.record(k,today,iv,now);
                if(wide.isEmpty()){flowBlocked(k,"NO_OPTION_QUOTES");continue;} // no usable option quotes yet: nothing to choose from
                if(wide.stream().allMatch(c->premiumMove(c,now)==null)){scalper.note(strategy.symbolOf(k)+": collecting option prices, the first look comes about 4 minutes after the start");flowBlocked(k,"NO_OPTION_HISTORY");continue;} // any buy would be refused: do not spend an AI call
                var pack=data.get(k,true,10);if(pack==null){flowBlocked(k,"NO_INDEX_CANDLES");continue;}
                var tk=ticks.fresh(k);
                String sym=strategy.symbolOf(k);
                var snap=com.marketai.strategy.ScalpIndicators.build(sym,pack.minutes(),pack.daily(),now,tk==null?Double.NaN:tk.ltp().doubleValue());
                if(snap==null){flowBlocked(k,"NO_PICTURE");continue;}
                var ranked=new ArrayList<>(com.marketai.strategy.OptionRank.rank(calls,this::greeksOf,snap.range1(),paper.riskAvailable(),scalper.puts()?3:4));ranked.addAll(com.marketai.strategy.OptionRank.rank(puts,this::greeksOf,snap.range1(),paper.riskAvailable(),3));
                var list=new ArrayList<com.marketai.strategy.OptionPicker.Candidate>();var rating=new HashMap<String,com.marketai.strategy.OptionRank.Ranked>();for(var x:ranked){list.add(x.c());rating.put(x.c().key(),x);}
                keepWarm(list);
                double minsLeft=lastEntry-mod;
                var waited=pendingSetups.take(k,now);
                boolean hit=waited!=null&&waited.status()==com.marketai.strategy.PendingSetups.Status.TRIGGERED;
                if(waited!=null&&!hit){recordLook(k,sym,snap,"EXPIRED",null,"The level "+r2(waited.trigger)+" was not reached in time",minsLeft,now,list);aiTrader.log("SCALP",sym,"Wait ended","Level "+r2(waited.trigger)+" was not reached in time | "+waited.reason);}
                if(!hit&&snap.events().isEmpty()&&!lookEveryCandle)continue;
                String candleId=String.valueOf(snap.data().get("lastCandleEnds"));
                boolean local=aiTrader.local(); // Java rules cost nothing, so every finished candle is looked at
                if(anomalies!=null&&(hit||!candleId.equals(scalpSeen.get(k)))){
                    String odd=anomalies.look(sym,snap.data(),tk!=null,mod,now);
                    if(odd!=null){scalpSeen.put(k,candleId);if(flowSeen!=null)flowSeen.put(k,candleId);flowBlocked(k,"ODD_MARKET_DATA");own(o->o.odd(sym,"This candle is left alone: "+odd.substring(odd.indexOf(':')+2),now));scalper.note(sym+": no new trade, "+odd.substring(odd.indexOf(':')+2));continue;}
                }
                own(o->o.ready(sym,snap.data(),now));
                if(local)flowLook(flowLooks,k,sym,snap,list,meta,rating,candleId,today,minsLeft,now);
                flowResearchLook(k,sym,snap,list,meta,rating,candleId,today,cfg,minsLeft,now); rulesLook(k,sym,snap,list,meta,rating,candleId,today,cfg,minsLeft,now);
                labLook(k,sym,snap,list,meta,rating,candleId,today,cfg,minsLeft,now); // paper tests: VWAP and EMA crossover
                // ^ flowLook: the second paper scalper looks for itself, also while this one is busy
                if(!hit&&candleId.equals(scalpSeen.get(k)))continue; // this candle was already looked at
                if(!hit&&!local&&pendingSetups.get(k)!=null&&snap.events().isEmpty())continue; // waiting for a level and nothing new happened: no need to ask again
                if(!scalper.mayCall(k,now,lastEntry,!snap.events().isEmpty(),hit)||!scalper.mayTake(k,now)){own(o->o.busy(sym,"The trades it may take by this time of day are used up",now));continue;}
                var open=openScalps(now);
                if(open.size()>=maxOpenScalps()||open.stream().anyMatch(o->k.equals(o.get("key")))){own(o->o.busy(sym,open.stream().anyMatch(x->k.equals(x.get("key")))?"Already in a paper trade on this index":"No new look: a paper trade on another index is open",now));continue;} // no stacking on one index move
                var in=new LinkedHashMap<String,Object>(snap.data());
                in.put("options",optionsFor(list,rating,now));
                if(iv!=null&&ivHistory!=null){var pc=ivHistory.percentile(k,today,iv);if(pc!=null)in.put("ivPercentile",Math.round(pc));}
                var notes=lessons==null?List.<String>of():lessons.scalperLines(8);if(!notes.isEmpty())in.put("lessons",notes);
                var budget=new LinkedHashMap<String,Object>();budget.put("riskPerTradeInr",Math.round(paper.riskAvailable()));budget.put("capitalInr",Math.round(paper.capital()));
                in.put("riskBudget",budget);
                var openView=new ArrayList<Map<String,Object>>();for(var o:open){var m=new LinkedHashMap<String,Object>();m.put("underlying",o.get("symbol"));m.put("minutesOpen",o.get("minutesOpen"));openView.add(m);}
                in.put("openScalps",openView);
                in.put("yourRecentScalps",scalpMemory());
                if(!confidence.isEmpty())in.put("yourConfidenceRecord",confidence);
                in.put("minutesLeftForNewScalps",lastEntry-mod);
                if(hit){var w=new LinkedHashMap<String,Object>();w.put("direction",waited.put?"PUT":"CALL");w.put("level",r2(waited.trigger));w.put("askedMinutesAgo",java.time.Duration.between(waited.at,now).toMinutes());w.put("yourReason",waited.reason);in.put("waitedFor",w);}
                list.stream().map(c->c.expiry()).filter(Objects::nonNull).findFirst().ifPresent(e->in.put("daysToExpiry",(double)java.time.temporal.ChronoUnit.DAYS.between(today,e)));
                com.marketai.ai.ScalpAi.Decision approved=null;
                if(!local){
                    if(!remoteIndexAllowed(now)){scalper.note(sym+": main paper risk or mode blocks paid request");continue;}
                    var candidate=scalper.decideByRules(in);approved=candidate;String reason=remoteCandidateProblem(k,snap,candidate,list,meta,cfg,now);
                    if(reason!=null){scalper.note(sym+": no approved candidate; no Claude request: "+reason);continue;}
                    in.put("approvedLocalCandidate",Map.of("optionId",candidate.optionId(),"direction",candidate.put()?"PE":"CE","stop",candidate.stop(),"target",candidate.target(),"family",Objects.toString(candidate.family(),"")));
                    var last=pack.minutes().stream().filter(b->!b.time().plusSeconds(60).isAfter(now)).map(com.marketai.audit.Ohlcv::time).max(Comparator.naturalOrder()).orElse(null);
                    if(last==null||java.time.Duration.between(last.plusSeconds(60),now).toSeconds()>120){scalper.note(sym+": stale completed candle; no Claude request");continue;}
                }
                // Tredye-style structural evidence is advisory; never a standalone entry trigger.
                var blocks=com.marketai.strategy.OrderBlockContext.detect(pack.minutes(),now,snap.spot(),snap.range1());
                if(!blocks.isEmpty()){in.put("orderBlockContext",blocks);aiTrader.log("OB_RESEARCH",sym,"Confirmed price zones",blocks.toString());}
                String lookId=null;if(aiTrader.hybrid()){lookId=java.util.UUID.randomUUID().toString();in.put("lookId",lookId);rememberCompare(lookId,new CompareCtx(k,sym,snap,list,meta,passGeneration,now));}
                scalpSeen.put(k,candleId);scalper.recordCall(k,now);
                String ev=(hit?"the level "+r2(waited.trigger)+" it waited for was reached"+(snap.events().isEmpty()?"":", "):"")+String.join(", ",snap.events());
                agentEvent(sym,now,"Data quality","","PASS","Fresh index and usable option history; completed-candle snapshot built",null);
                agentEvent(sym,now,"Market regime","","INFO",String.valueOf(snap.data().get("regime"))+" | 5m="+snap.data().get("trend5m"),null);
                final var acceptedCandidate=approved;
                looks.add(new Look(k,sym,snap,list,meta,scalpPool.submit(()->{if(passGeneration!=aiTrader.brainChanges()||aiTrader.mode()==com.marketai.ai.AiTrader.Mode.OFF||(!local&&(!remoteIndexAllowed(Instant.now())||remoteCandidateProblem(k,snap,acceptedCandidate,list,meta,cfg,Instant.now())!=null)))return null;var dd=scalper.decideMainPaper(in,(stage,candidate,verdict,evidence,ms)->agentEvent(sym,now,stage,candidate,verdict,evidence,ms),today+"|"+k+"|"+candleId);scalpTook.put(k,(System.currentTimeMillis()-now.toEpochMilli())/1000.0);return dd;}),ev,minsLeft,now)); // AI calls run side by side, outside the lock
            }
            boolean oneTaken=false;
            while(!looks.isEmpty()){
                var l=nextAnswer(looks);looks.remove(l); // whichever index is answered first goes first; the local scalper compares all of them (CrossIndexRanker)
                String k=l.k(),sym=l.sym(),ev=l.events();var snap=l.snap();var list=l.list();double minsLeft=l.minutesLeft();
                com.marketai.ai.ScalpAi.Decision dec=null;
                try{dec=l.answer().get(1,java.util.concurrent.TimeUnit.MILLISECONDS);}catch(java.util.concurrent.TimeoutException e){l.answer().cancel(true);}catch(java.util.concurrent.ExecutionException ignored){}
                if(passGeneration!=aiTrader.brainChanges()||aiTrader.mode()==com.marketai.ai.AiTrader.Mode.OFF){pendingSetups.clear();continue;}
                if(dec==null){agentEvent(sym,l.at(),"Strategy candidates","","UNAVAILABLE","No decision returned",null);recordLook(k,sym,snap,"NO_ANSWER","NO_ANSWER",null,minsLeft,now,list);String err=aiTrader.lastError();aiTrader.log("SCALP",sym,"No answer",(err==null||err.isBlank()?"":err+" | ")+"events: "+ev);scalper.note(sym+": no AI answer within "+scalper.answerSeconds()+" seconds");continue;}
                if(dec.waiting()){
                    String why=!scalper.waits()?"waiting is switched off":com.marketai.strategy.PendingSetups.invalid(dec.put(),dec.trigger(),snap.spot(),snap.range1());
                    ownLookAt(l,dec,null,why==null?null:"Wanted to wait for a level, but "+why);
                    if(why!=null){recordLook(k,sym,snap,"SKIP","NO_CONFIRMATION",dec.reason(),minsLeft,now,list);aiTrader.log("SCALP",sym,"Skip","Asked to wait, but "+why+" | "+dec.reason());scalper.note(sym+" skipped: "+dec.reason());continue;}
                    var sameWait=pendingSetups.get(k);if(aiTrader.local()&&sameWait!=null&&sameWait.put==dec.put()&&Math.abs(sameWait.trigger-dec.trigger())<0.3*snap.range1())continue; // already waiting for this level
                    pendingSetups.add(k,sym,dec.put(),dec.trigger(),dec.waitMinutes(),Instant.now(),dec.reason());
                    recordLook(k,sym,snap,dec.put()?"WAIT_PUT":"WAIT_CALL",null,dec.reason(),minsLeft,now,list);
                    aiTrader.log("SCALP",sym,"Waits for "+r2(dec.trigger()),(dec.put()?"put below ":"call above ")+r2(dec.trigger())+" for up to "+dec.waitMinutes()+" min | "+dec.reason());scalper.note(sym+": waits for "+r2(dec.trigger())+" ("+(dec.put()?"put":"call")+")");continue;
                }
                if(!dec.take())ownLookAt(l,dec,null,null);
                if(!dec.take()){if(aiTrader.local()){localSkip(l,dec);continue;}recordLook(k,sym,snap,"SKIP",dec.skipCode(),dec.reason(),minsLeft,now,list);aiTrader.log("SCALP",sym,"Skip","events: "+ev+" | "+dec.reason());scalper.note(sym+" skipped: "+(dec.reason()==null?"":dec.reason().length()>90?dec.reason().substring(0,90)+"…":dec.reason()));continue;}
                if(aiTrader.local()&&oneTaken&&!several()){agentEvent(sym,l.at(),"Final validation","baseline","BLOCK","Another index ranked higher",null);ownLookAt(l,dec,com.marketai.crew.OwnTeam.ENTRY,"Another index had the better trade at the same moment");recordSetup(l,dec,"REJECTED","RANKED_LOWER");aiTrader.log("SCALP",sym,"Ranked lower","Another index had the better trade at the same moment | "+dec.reason());scalper.note(sym+": another index had the better trade");continue;}
                String bad=entryProblem(l,dec);
                if(bad==null)optionReady(dec,list); // before the price checks, which then see the price of now
                if(bad==null){ // the answer took time: the price may have moved on
                    var nowTick=ticks.fresh(k);double px=nowTick==null?Double.NaN:nowTick.ltp().doubleValue();
                    if(Instant.now().isAfter(l.at().plusSeconds(scalper.answerSeconds()+5)))bad="the answer came too late";
                    else if(Double.isNaN(px))bad="no fresh index price";
                    else if(Math.abs(px-snap.spot())>0.4*Math.abs(dec.target()-snap.spot()))bad="price moved too far while the AI was thinking";
                }
                if(bad!=null){agentEvent(sym,l.at(),"Final validation","baseline","BLOCK",bad,null);ownLookAt(l,dec,com.marketai.crew.OwnTeam.ENTRY,bad);}
                if(bad!=null){if(aiTrader.local())recordSetup(l,dec,"REJECTED",bad);else recordLook(k,sym,snap,"REJECTED",bad,dec.reason(),minsLeft,now,list);aiTrader.log("SCALP",sym,"Rejected",bad+" | "+dec.reason());scalper.note(sym+" rejected: "+bad);continue;}
                String notDone;long checking=System.nanoTime();synchronized(this){synchronized(aiTrader){notDone=passGeneration!=aiTrader.brainChanges()||aiTrader.mode()==com.marketai.ai.AiTrader.Mode.OFF?"Provider changed or trading stopped":executeScalp(k,sym,snap,dec,list,l.meta(),cfg,today,Instant.now(),ev,l);}}agentEvent(sym,l.at(),"Final validation","baseline",notDone==null?"PASS":"BLOCK",notDone==null?"Existing execution path accepted":notDone,(System.nanoTime()-checking)/1e6);
                ownLookAt(l,dec,notDone==null?null:com.marketai.crew.OwnTeam.ENTRY,notDone);
                if(notDone!=null){if(aiTrader.local())recordSetup(l,dec,"REJECTED",notDone);else recordLook(k,sym,snap,"REJECTED",notDone,dec.reason(),minsLeft,now,list);continue;}
                oneTaken=true;
                recordLook(k,sym,snap,dec.setup()==null?(dec.put()?"PUT":"CALL"):dec.put()?"REJECTION_PUT":"RECLAIM_CALL",null,dec.reason(),minsLeft,now,list);
            }
            if(passGeneration==aiTrader.brainChanges())flowTake(flowLooks,cfg,today);health.ok("Scalper",20);
        }catch(Exception e){health.fail("Scalper","-","the whole pass",e);aiTrader.log("SCALP","-","Error",String.valueOf(e.getMessage()));}
        finally{flowStats().save();if(intelligence!=null)intelligence.flush(Instant.now());} // once per pass, and only when something was counted
    }

    /** What the scalper is told about each option it may buy. */
    private List<Map<String,Object>> optionsFor(List<com.marketai.strategy.OptionPicker.Candidate> list,Map<String,com.marketai.strategy.OptionRank.Ranked> rating,Instant now){
        return com.marketai.ai.ScalpAi.optionsView(list,c->{var m=scalpExtra(c,now);var x=rating.get(c.key());if(x!=null){if(Double.isFinite(x.costShare()))m.put("costOfMovePct",Math.round(x.costShare()*100));if(x.thetaPerMinute()!=null)m.put("thetaPerMinute",r2(x.thetaPerMinute()));m.put("oneLotFitsRisk",x.fits()&&c.ask()*c.lotSize()<=paper.capital());if(paperLimits!=null&&aiTrader.local())m.put("oneLotFitsPaper",paperLimits.fits(c.ask(),x.lotRisk(),c.lotSize()));}return m;});
    }

    // ------------------------------------------------------------------ the second paper scalper: the same rules, and order flow must agree (flow/FlowScalper). It has no way to an order.
    private final com.marketai.strategy.PendingSetups flowPending=new com.marketai.strategy.PendingSetups();
    private final Map<String,String> flowSeen=new java.util.concurrent.ConcurrentHashMap<>();
    private final com.marketai.flow.FlowRetry<Look> flowRetry=new com.marketai.flow.FlowRetry<>();
    private volatile com.marketai.flow.FlowStats flowStats;
    private synchronized com.marketai.flow.FlowStats flowStats(){if(flowStats==null)flowStats=new com.marketai.flow.FlowStats(journal,flowKeepDays);return flowStats;}
    @org.springframework.beans.factory.annotation.Value("${flow.stats.keep-days:90}") private int flowKeepDays=com.marketai.flow.FlowStats.KEEP;
    private void flowCount(String what,Instant now){flowStats().total(what,now);}
    private void flowRefused(com.marketai.flow.FlowStats.Stage stage,String who,String sym,String why){flowStats().refused(stage,who,sym,why,Instant.now());}
    private void flowRefused(com.marketai.flow.FlowStats.Stage stage,String who,String sym,String why,String seen,String need){flowStats().refused(stage,who,sym,why,seen,need,Instant.now());}
    private void flowEnd(com.marketai.flow.FlowStats.End end,String who,String sym){flowStats().end(end,who,sym,Instant.now());}
    private void flowKept(com.marketai.flow.FlowStats.Retry what,String sym){flowStats().retry(what,STRICT,sym,Instant.now());}
    /** Nothing could be looked at for this index in this pass: said for all order-flow rules, and only when the free rules are the ones that run. */
    private void flowBlocked(String k,String why){agentEvent(strategy.symbolOf(k),Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MINUTES),"Data quality","","UNAVAILABLE",why,null);own(o->o.blocked(strategy.symbolOf(k),OWN_BLOCKED.getOrDefault(why,"Its prices cannot be used now"),Instant.now()));if(aiTrader.local()&&flowBoard!=null)flowRefused(com.marketai.flow.FlowStats.Stage.DATA,"All flow rules",strategy.symbolOf(k),why);}
    /** Why no order-flow rule is looking at all right now, or null while they do. */
    private volatile String flowIdle="the first look has not come yet";
    // ------------------------------------------------------------------ what the app's own agents are doing now, for the Crew page (crew/OwnTeam). Told only: nothing here decides or changes a trade.
    private final com.marketai.crew.OwnTeam own=new com.marketai.crew.OwnTeam();
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.crew.AgentIntelligence intelligence;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.broker.RiskLimits intelligenceLimits;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.commodity.CommodityDesk commodityIntelligence;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.commodity.CommodityIntelligence commodityResearch;
    private void agentEvent(String sym,Instant lookAt,String stage,String candidate,String verdict,String evidence,Double ms){
        if(intelligence==null||!aiTrader.local())return;
        try{intelligence.record(com.marketai.crew.AgentIntelligence.id(sym,lookAt),lookAt,sym,stage,candidate,verdict,evidence,ms);}catch(RuntimeException e){health.fail("Agent intelligence",sym,stage,e);}
    }
    @GetMapping("/agent-intelligence") public Map<String,Object> agentIntelligence(){
        Instant now=Instant.now();var m=new LinkedHashMap<String,Object>();m.put("activity",intelligence==null?Map.of():intelligence.activity(now));m.putAll(shadow.intelligence(now));
        m.put("riskLimits",intelligenceLimits);m.put("commodity",commodityIntelligence==null?Map.of():commodityIntelligence.intelligence(now));m.put("commodityResearch",commodityResearch==null?Map.of():commodityResearch.view());m.put("ml",localLearning==null?Map.of():localLearning.status());m.put("health",health.view(now,com.marketai.audit.Candles.isSession(now)));m.put("at",now);return m;
    }
    private void assessPortfolio(UUID id,String sym,Instant lookAt,String problem){
        if(!aiTrader.local()||paper.liveOrdersOn()||intelligenceLimits==null)return;
        long from=System.nanoTime();try{var d=shadow.portfolio(id,intelligenceLimits,Instant.now(),problem);if(d!=null)agentEvent(sym,lookAt,"Portfolio risk","",d.admitted()?"PASS":"BLOCK",d.reason()+" | planned loss="+d.plannedLoss()+" | realized="+d.realized()+" | reserved="+d.reserved()+" | prior trades="+d.trades(),(System.nanoTime()-from)/1e6);}catch(RuntimeException e){health.fail("Agent intelligence",sym,"portfolio study",e);}
    }
    /** Strict final check for the independent portfolio study only. Baseline research and live routing stay unchanged. */
    private String portfolioFinal(Look l,com.marketai.ai.ScalpAi.Decision dec,com.marketai.strategy.StrategyConfig cfg,com.marketai.strategy.OrbSetup.Signal sig,com.marketai.strategy.OptionPicker.Candidate c,com.marketai.strategy.TradePlanner.Plan plan,double tick,int minutes,int squareOff){
        if(paper.liveOrdersOn())return "Not a paper opportunity";
        try{long started=System.nanoTime();var now=Instant.now();var p=data.peek(l.k());var it=ticks.fresh(l.k());if(p==null||it==null)return "Final index picture unavailable";
            var snap=com.marketai.strategy.ScalpIndicators.build(l.sym(),p.minutes(),p.daily(),now,it.ltp().doubleValue());if(snap==null)return "Final technical picture unavailable";
            String gone=setupGone(l.now(snap,l.minutesLeft()),dec);if(gone!=null)return "Final setup: "+gone;
            var f=lastLook(l,dec,cfg,sig,c,plan,false,tick,minutes,squareOff,c.ask(),false);if(f.problem()!=null)return "Final quote: "+f.problem();
            if((System.nanoTime()-started)/1_000_000>fillLimits.maxDelayMs())return "Final checks took too long";
            var x=f.plan();if(x.quantity()!=plan.quantity()||Math.abs(x.entry()-plan.entry())>1e-8||Math.abs(x.premiumStop()-plan.premiumStop())>1e-8||Math.abs(x.premiumTarget()-plan.premiumTarget())>1e-8||Math.abs(x.underlyingEntry()-plan.underlyingEntry())>1e-8)return "Final quote changed; original research fill is not an identical executable opportunity";
            return null;
        }catch(RuntimeException e){health.fail("Agent intelligence",l.sym(),"final portfolio validation",e);return "Final validation unavailable";}
    }
    private static final String OWN_FLOW="Flow scalper",OWN_VWAP="VWAP scalper",OWN_EMA="EMA scalper",OWN_CROSS="Cross scalper",OWN_RULES="Rule tester",OWN_LEVEL="Level watcher",OWN_KEEPER="Trade keeper",OWN_LESSON="Lesson keeper",OWN_ML="ML trainer";
    private static final Map<String,String> OWN_BLOCKED=Map.of("NO_OPTION_QUOTES","No usable option prices yet","NO_OPTION_HISTORY","Collects option prices. The first look comes about 4 minutes after the start","NO_INDEX_CANDLES","The candles of the index are missing","NO_PICTURE","Too few candles for the averages yet","ODD_MARKET_DATA","The prices look wrong");
    private void own(java.util.function.Consumer<com.marketai.crew.OwnTeam> tell){try{if(own!=null)tell.accept(own);}catch(RuntimeException ignored){}}
    private void ownLookAt(Look l,com.marketai.ai.ScalpAi.Decision dec,String agent,String why){own(o->{var c=dec.take()?chosenOption(dec,l.list()):null;o.look(l.sym(),l.snap().data(),dec,agent,why,c==null?null:c.symbol(),Instant.now());});}
    /** Why the whole team rests now, or null while it works. */
    private String ownIdle(Instant now){
        var cfg=strategy.config();int mod=com.marketai.audit.Candles.minuteOfDay(now);
        if(!com.marketai.audit.Candles.isSession(now))return "The market is closed";
        if(!running)return "The agent is stopped. Start it on the Today page";
        if(!scalper.enabled())return "The scalper is switched off";
        if(aiTrader.mode()==com.marketai.ai.AiTrader.Mode.OFF)return "The trading rules are switched off";
        if(!aiTrader.local())return "Claude decides now, not your own agents";
        if(mod<cfg.scalp.startMinute())return String.format("Collects option prices. New trades start at %d:%02d",cfg.scalp.startMinute()/60,cfg.scalp.startMinute()%60);
        return mod>cfg.scalpPaperLastEntry?"The hours for new trades are over":null;
    }
    /** All own agents with what they do now. Read only. */
    @GetMapping("/own-team") public Map<String,Object> ownTeam(){
        Instant now=Instant.now();boolean open=com.marketai.audit.Candles.isSession(now);String idle=ownIdle(now);var out=new LinkedHashMap<String,Object>();
        var agents=new ArrayList<Map<String,Object>>(own.lane(idle,now));
        var scalpers=new HashMap<Object,Map<String,Object>>();for(var s:scalpersNow(now))scalpers.put(s.get("id"),s);
        var trades=shadow.openTrades();var day=com.marketai.audit.Candles.day(now);
        java.util.function.BiFunction<String,String,Map<String,Object>> side=(name,job)->{
            String strategyName=OWN_FLOW.equals(name)?com.marketai.ai.AiTrader.FLOW_SCALP:OWN_VWAP.equals(name)?com.marketai.ai.AiTrader.LAB_VWAP:OWN_EMA.equals(name)?com.marketai.ai.AiTrader.LAB_EMA:OWN_CROSS.equals(name)?com.marketai.ai.AiTrader.LAB_CROSS:com.marketai.ai.AiTrader.LAB_RULES;
            var s=scalpers.getOrDefault(OWN_FLOW.equals(name)?"FLOW":OWN_VWAP.equals(name)?com.marketai.signal.SignalDesk.VWAP:OWN_EMA.equals(name)?com.marketai.signal.SignalDesk.EMA:OWN_CROSS.equals(name)?com.marketai.signal.SignalDesk.CROSS:"",Map.of());
            var lines=new ArrayList<Map<String,Object>>();for(var t:trades)if(strategyName.equals(t.strategy))lines.add(com.marketai.crew.OwnTeam.line(t.underlyingSymbol,"OK","In a paper trade: "+t.symbol,t.created));
            int inTrade=lines.size();Instant said=s.get("at")==null?null:Instant.parse(String.valueOf(s.get("at")));
            if(OWN_FLOW.equals(name)&&s.get("last")!=null)lines.add(com.marketai.crew.OwnTeam.line("",null,String.valueOf(s.get("last")),said));
            else if(s.get("symbol")!=null)lines.add(com.marketai.crew.OwnTeam.line(String.valueOf(s.get("symbol")),s.get("notTaken")==null?"OK":"BLOCK",s.get("setup")+(Boolean.TRUE.equals(s.get("put"))?" (put): ":" (call): ")+(s.get("notTaken")==null?"taken on paper":"not taken, "+s.get("notTaken")),said));
            Instant last=own.lastRound(name,now);boolean fresh=last!=null&&java.time.Duration.between(last,now).toSeconds()<=150;
            String nothing=OWN_RULES.equals(name)?"Compares its rule sets on every finished candle":"Looked at the last candle: no signal of its own today yet";
            String text=idle!=null&&inTrade==0?idle:lines.isEmpty()?fresh?nothing:"Waits for the next finished candle":(lines.get(0).get("symbol")+": "+lines.get(0).get("text")).replaceFirst("^: ","");
            return com.marketai.crew.OwnTeam.agent(name,job,"desk",idle!=null&&inTrade==0?"RESTING":fresh||inTrade>0?"WORKING":"WAITING",text,lines,last,0,now);
        };
        agents.add(side.apply(OWN_FLOW,"The same rules, and buying or selling pressure must agree. Paper test"));
        agents.add(side.apply(OWN_VWAP,"Trades around the average price of the day. Paper test"));
        agents.add(side.apply(OWN_EMA,"Trades when the 5-minute averages cross. Paper test"));
        agents.add(side.apply(OWN_CROSS,"Trades the Golden Cross and Death Cross. Paper test"));
        agents.add(side.apply(OWN_RULES,"Tests other versions of the scalper's rules on the same candles. Paper test"));
        // the level watcher: what the two scalpers wait for, against the price of now
        var waiting=new ArrayList<Map<String,Object>>();
        for(String id:List.of("NORMAL","FLOW"))for(var w:(List<?>)scalpers.getOrDefault(id,Map.of()).getOrDefault("waiting",List.of()))if(w instanceof Map<?,?> m){
            String k=strategy.config().underlyings.stream().filter(u->strategy.symbolOf(u).equals(m.get("symbol"))).findFirst().orElse(null);var t=k==null?null:ticks.fresh(k);long left=Math.max(0,java.time.Duration.between(now,Instant.parse(String.valueOf(m.get("until")))).toMinutes());
            waiting.add(com.marketai.crew.OwnTeam.line(String.valueOf(m.get("symbol")),"WAIT",("PUT".equals(m.get("direction"))?"put below ":"call above ")+String.format(java.util.Locale.ROOT,"%,.2f",((Number)m.get("level")).doubleValue())+(t==null?"":String.format(java.util.Locale.ROOT,", now %,.2f",t.ltp().doubleValue()))+", "+left+" min left"+("FLOW".equals(id)?" (order flow)":""),null));
        }
        var levelSeen=own.lastRound(OWN_LEVEL,now);
        agents.add(com.marketai.crew.OwnTeam.agent(OWN_LEVEL,"Watches the price every 3 seconds for a level a scalper waits for","find",idle!=null?"RESTING":waiting.isEmpty()?"WAITING":"WORKING",idle!=null?idle:waiting.isEmpty()?"No scalper waits for a level now":waiting.get(0).get("symbol")+": "+waiting.get(0).get("text"),idle!=null?List.of():waiting,levelSeen,0,now));
        // the trade keeper: stops, targets and time limits of every open paper trade
        var keeper=new ArrayList<Map<String,Object>>();for(var t:trades){if(keeper.size()>=6)break;double left=t.timeStop==null||t.levelsOnly?-1:java.time.Duration.between(now,t.timeStop).toMinutes();var o=t.optionKey==null?null:ticks.fresh(t.optionKey);
            keeper.add(com.marketai.crew.OwnTeam.line(t.underlyingSymbol,"OK",t.symbol+(t.entry>0&&o!=null&&o.bid().signum()>0?String.format(java.util.Locale.ROOT,": bought at %.2f, now %.2f",t.entry,o.bid().doubleValue()):t.entry>0?String.format(java.util.Locale.ROOT,": bought at %.2f",t.entry):"")+(!t.holding()?", already sold":left>=0?", "+(long)left+" min left":", until stop or target"),t.created));}
        var hs=health.view(now,open);java.util.function.Function<String,Map<String,Object>> part=n->hs.stream().filter(x->n.equals(x.get("part"))).findFirst().orElse(Map.of());
        java.util.function.Function<Map<String,Object>,Instant> okAt=p->p.get("lastOk")==null?null:Instant.parse(String.valueOf(p.get("lastOk")));
        var pe=part.apply("Paper exits");boolean sick="FAILING".equals(pe.get("state"))||"LATE".equals(pe.get("state"))&&!trades.isEmpty();
        agents.add(com.marketai.crew.OwnTeam.agent(OWN_KEEPER,"Watches stop and target of every open paper trade, and the time limit of the lab tests","rules",sick?"PROBLEM":trades.isEmpty()?open?"WAITING":"RESTING":"WORKING",sick?"Has a problem: "+(pe.get("reason")==null?"its last round is late":pe.get("reason")):trades.isEmpty()?"No paper trade is open":"Guards "+trades.size()+" open paper trade"+(trades.size()==1?"":"s"),keeper,okAt.apply(pe),0,now));
        var filters=lessons==null?List.<com.marketai.crew.Lessons.Filter>of():lessons.allFilters();var ls=part.apply("Lessons");long blocks=filters.stream().filter(f->"BLOCK".equals(f.level())).count();boolean lessonSick="FAILING".equals(ls.get("state"));
        agents.add(com.marketai.crew.OwnTeam.agent(OWN_LESSON,"Finds groups of trades that keep losing: warning first, then a lower rank, then a block","learn",lessonSick?"PROBLEM":filters.isEmpty()?"WAITING":"WORKING",lessonSick?"Has a problem: "+ls.get("reason"):filters.isEmpty()?"No losing group found. It checks again every 5 minutes":blocks+" block"+(blocks==1?"":"s")+" and "+(filters.size()-blocks)+" warning"+(filters.size()-blocks==1?"":"s")+" in force",filters.stream().limit(4).map(f->com.marketai.crew.OwnTeam.line("","BLOCK".equals(f.level())?"BLOCK":"WAIT",f.reason(),null)).toList(),okAt.apply(ls),0,now));
        var ml=localLearning==null?Map.<String,Object>of():localLearning.status();boolean model=Boolean.TRUE.equals(ml.get("modelLoaded")),mlBad=ml.get("lastError")!=null&&!String.valueOf(ml.get("lastError")).isBlank();Instant mlAt=null;try{if(ml.get("lastRefresh")!=null)mlAt=Instant.parse(String.valueOf(ml.get("lastRefresh")));}catch(RuntimeException ignored){}
        String learn=ml.isEmpty()?"Not available":model?"A model you approved gives its opinion on every trade":"Collects trades: "+ml.get("exportedTrades")+" of "+ml.get("tradesNeeded")+", on "+ml.get("tradingDays")+" of "+ml.get("daysNeeded")+" trading days";
        agents.add(com.marketai.crew.OwnTeam.agent(OWN_ML,"Learns from finished paper trades. A model is used only after you approve it","learn",mlBad?"PROBLEM":"WAITING",mlBad?"Has a problem: "+ml.get("lastError"):learn,mlBad?List.of(com.marketai.crew.OwnTeam.line("",null,learn,null)):List.of(),mlAt,0,now));
        out.put("idle",idle);out.put("open",open);out.put("local",aiTrader.local());out.put("version",scalper.version());out.put("agents",agents);out.put("indices",own.indices(now));out.put("trips",own.trips(now));var ofToday=new ArrayList<>(shadow.closedAll());ofToday.addAll(trades);out.put("today",own.today(now,ofToday,agents));out.put("at",now.toString());
        return out;
    }
    /** An error in one rule is written down with its place and never stops another rule or index. */
    private void flowError(String who,String sym,String where,Throwable e){
        flowCount("errors",Instant.now());flowEnd(com.marketai.flow.FlowStats.End.OTHER,who,sym);flowRefused(com.marketai.flow.FlowStats.Stage.ERROR,who,sym,"PROGRAM_ERROR",where+": "+e.getClass().getSimpleName()+(e.getMessage()==null?"":", "+e.getMessage()),null);
        flowSaid(sym+": error in "+who+", "+where);org.slf4j.LoggerFactory.getLogger(AgentRunner.class).warn("Order flow: {} failed for {} in {}",where,sym,who,e);
    }
    private volatile com.marketai.flow.FlowConfigs flowConfigs;
    private synchronized com.marketai.flow.FlowConfigs flowConfigs(){if(flowConfigs==null)flowConfigs=new com.marketai.flow.FlowConfigs(journal);return flowConfigs;}
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.flow.FillLimits fillLimits=com.marketai.flow.FillLimits.DEFAULT;
    /** Everything that decides which order-flow trades come about. Another value anywhere gives another name, and results are only compared under one name. */
    private String flowConfig(){return flowConfigs().use(flowSettings(),Instant.now());}
    private String flowSettings(){
        var c=strategy.config();return "rules "+scalper.version()+"; "+Arrays.stream(com.marketai.flow.FlowRule.values()).map(x->x+" "+(x.version==null?"-":x.version)+(x.tradeSeconds>0?" "+x.tradeSeconds+" s":"")).collect(java.util.stream.Collectors.joining(", "))+"; "+com.marketai.flow.FlowResearch.VERSION+"; signs "+com.marketai.flow.FlowScalper.MIN_SIGNS+"; "+flowBoard.settings()+"; "+fillLimits+"; spread "+c.maxSpreadPct+"; stop "+c.stopBuffer+"; net win "+paperNetRR()+"; window "+com.marketai.flow.FlowRetry.WINDOW+"; hours "+c.scalp.startMinute()+"-"+c.scalpPaperLastEntry+"-"+c.scalpPaperClose+"; money "+paper.capital()+"/"+paperLimits+"; expiry day avoided "+c.avoidExpiryDay+"; expiry from "+c.scalpMinDaysToExpiry+" days, weekly only "+c.scalpWeeklyOnly;
    }
    private void flowSaid(String what){flowStats().said(what,Instant.now());}
    private static final String STRICT="4 of 5";
    private static String ruleName(String strategy){var r=com.marketai.flow.FlowRule.of(strategy);return r!=null?r.label:com.marketai.flow.FlowResearch.PAIR.equals(strategy)?"Same-setup comparison":com.marketai.flow.FlowResearch.research(strategy)?strategy.substring(com.marketai.flow.FlowResearch.PREFIX.length()):STRICT;}
    /** A kept signal once more. It keeps its first time and price; everything else is judged on the picture of now, and only then order flow is asked again. */
    private void flowAgain(List<Look> found,String k,com.marketai.strategy.ScalpIndicators.Snap snap,double minsLeft,Instant now){
        var h=flowRetry.take(k);if(h==null)return;var l=h.signal();String sym=l.sym();
        if(h.expired(now)){flowKept(com.marketai.flow.FlowStats.Retry.EXPIRED,sym);flowEnd(com.marketai.flow.FlowStats.End.NO_DATA,STRICT,sym);flowCount("unknown",now);flowRefused(com.marketai.flow.FlowStats.Stage.RETRY,STRICT,sym,"Data did not come back in time: "+h.why(),java.time.Duration.between(h.since(),now).getSeconds()+" s old","at most "+com.marketai.flow.FlowRetry.WINDOW+" s");flowSaid(sym+": left out, "+h.why());return;}
        flowKept(com.marketai.flow.FlowStats.Retry.ASKED_AGAIN,sym);
        com.marketai.ai.ScalpAi.Decision dec;try{dec=l.answer().get();}catch(Exception e){flowError(STRICT,sym,"reading a kept signal",e);return;}
        var open=shadow.openTrades();String gone=open.stream().anyMatch(x->x.holding()&&com.marketai.flow.FlowScalper.mine(x))||com.marketai.flow.FlowScalper.today(open,shadow.closedAll(),k,now)>=scalper.tradesAllowed(now)?"No room for another trade any more":null;
        var fresh=l.now(snap,minsLeft);if(gone==null)gone=setupGone(fresh,dec);
        if(gone!=null){flowKept(com.marketai.flow.FlowStats.Retry.INVALID,sym);flowEnd(com.marketai.flow.FlowStats.End.OTHER,STRICT,sym);flowCount("other",now);flowRefused(com.marketai.flow.FlowStats.Stage.RETRY,STRICT,sym,"No longer valid: "+gone);flowSaid(sym+": left out, "+gone);return;}
        int before=found.size();flowSigns(found,fresh,now);if(found.size()>before)flowKept(com.marketai.flow.FlowStats.Retry.RECOVERED,sym);
    }
    /** The whole setup again on the picture of now: distance from the signal, stop not touched since, kind of market, trend, momentum, last candle, room to the target, option and its move. Null = still valid. */
    private String setupGone(Look l,com.marketai.ai.ScalpAi.Decision dec){
        var snap=l.snap();double range=snap.range1();if(Math.abs(snap.spot()-l.origin())>0.35*range)return "the price moved away from the signal";
        var pack=data.peek(l.k());if(pack!=null&&touched(pack.minutes(),l.at(),dec.put(),dec.stop()))return "the stop was already touched";
        String gone=com.marketai.ai.LocalStrategySelector.gone(snap.data(),dec.put(),dec.setup()!=null?dec.setup():dec.family(),dec.target());
        return gone!=null?gone:entryProblem(l,dec);
    }
    /** Did a candle that ended after the signal reach the stop? */
    static boolean touched(List<com.marketai.audit.Ohlcv> minutes,Instant since,boolean put,double stop){return minutes.stream().filter(b->b.time().plusSeconds(60).isAfter(since)&&!b.time().isBefore(since.minusSeconds(5))).anyMatch(b->put?b.high()>=stop:b.low()<=stop);}
    /** The strict rule: four of five. A gap in the data keeps the signal for its window, unless the warm-up cannot be over in time; signs that do not agree are a final no. */
    private void flowSigns(List<Look> found,Look l,Instant now){
        com.marketai.ai.ScalpAi.Decision dec;try{dec=l.answer().get();}catch(Exception e){flowError(STRICT,l.sym(),"reading a signal",e);return;}
        var evidence=flowBoard.entryFlow(l.k(),Instant.now());var v=com.marketai.flow.FlowRule.STRICT.judge(evidence,dec.put());if(v.ok()){found.add(l);return;}String no=v.code();
        if(com.marketai.flow.FlowScalper.temporary(no)&&!com.marketai.flow.FlowRetry.hopeless(evidence,l.at(),now)&&flowRetry.hold(l.k(),l,no,l.at(),now)){flowKept(com.marketai.flow.FlowStats.Retry.KEPT,l.sym());flowSaid(l.sym()+": waiting for data, "+no);return;}
        flowEnd(v.missing()?com.marketai.flow.FlowStats.End.NO_DATA:com.marketai.flow.FlowStats.End.NO_SIGNS,STRICT,l.sym());flowCount(v.missing()?"unknown":"refused",now);flowRefused(v.missing()?com.marketai.flow.FlowStats.Stage.DATA:com.marketai.flow.FlowStats.Stage.SIGNS,STRICT,l.sym(),no,v.seen(),v.need());flowSaid(l.sym()+": left out, "+no);
    }
    /** One finished candle of one index: when the rules find a trade and order flow agrees, it is added to found. */
    private void flowLook(List<Look> found,String k,String sym,com.marketai.strategy.ScalpIndicators.Snap snap,List<com.marketai.strategy.OptionPicker.Candidate> list,Map<String,com.marketai.domain.OptionInstrument> meta,
                          Map<String,com.marketai.strategy.OptionRank.Ranked> rating,String candleId,java.time.LocalDate today,double minsLeft,Instant now){
        try{
            if(flowBoard==null||flowPending==null)return;
            own(o->o.round(OWN_FLOW,now));
            if(!flowOwn(found,k,sym,snap,list,meta,rating,candleId,today,minsLeft,now))flowAgain(found,k,snap,minsLeft,now);
        }catch(RuntimeException e){flowError(STRICT,sym,"the look at the candle",e);}
    }
    /** The rules look at a new finished candle for themselves. True = this candle gave a signal of its own, which replaces a kept one. */
    private boolean flowOwn(List<Look> found,String k,String sym,com.marketai.strategy.ScalpIndicators.Snap snap,List<com.marketai.strategy.OptionPicker.Candidate> list,Map<String,com.marketai.domain.OptionInstrument> meta,
                            Map<String,com.marketai.strategy.OptionRank.Ranked> rating,String candleId,java.time.LocalDate today,double minsLeft,Instant now){
        var waited=flowPending.take(k,now);boolean hit=waited!=null&&waited.status()==com.marketai.strategy.PendingSetups.Status.TRIGGERED;
        if(!hit&&candleId.equals(flowSeen.get(k)))return false;
        flowSeen.put(k,candleId);
        var open=shadow.openTrades();if(open.stream().anyMatch(x->x.holding()&&com.marketai.flow.FlowScalper.mine(x))){flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,STRICT,sym,"Already in a trade");return false;} // the indices move together: one trade at a time
        if(com.marketai.flow.FlowScalper.today(open,shadow.closedAll(),k,now)>=scalper.tradesAllowed(now)){flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,STRICT,sym,"The trades for today are used up");return false;}
        var in=new LinkedHashMap<String,Object>(snap.data());in.put("options",optionsFor(list,rating,now));in.put("minutesLeftForNewScalps",minsLeft);
        list.stream().map(c->c.expiry()).filter(Objects::nonNull).findFirst().ifPresent(e->in.put("daysToExpiry",(double)java.time.temporal.ChronoUnit.DAYS.between(today,e)));
        if(hit){var w=new LinkedHashMap<String,Object>();w.put("direction",waited.put?"PUT":"CALL");w.put("level",r2(waited.trigger));w.put("askedMinutesAgo",java.time.Duration.between(waited.at,now).toMinutes());w.put("yourReason",waited.reason);in.put("waitedFor",w);}
        var dec=scalper.decideByRules(in);if(dec==null){flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,STRICT,sym,"NO_DECISION");return false;}
        if(dec.waiting()){
            var same=flowPending.get(k);
            if(scalper.waits()&&com.marketai.strategy.PendingSetups.invalid(dec.put(),dec.trigger(),snap.spot(),snap.range1())==null&&!(same!=null&&same.put==dec.put()&&Math.abs(same.trigger-dec.trigger())<0.3*snap.range1()))flowPending.add(k,sym,dec.put(),dec.trigger(),dec.waitMinutes(),now,dec.reason());
            flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,STRICT,sym,"WAITING_FOR_A_LEVEL",r2(snap.spot())+"",r2(dec.trigger())+"");return false;
        }
        if(!dec.take()){flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,STRICT,sym,"No setup: "+(dec.skipCode()==null?"no reason given":dec.skipCode()));return false;}
        var look=new Look(k,sym,snap,list,meta,java.util.concurrent.CompletableFuture.completedFuture(dec),hit?"the level "+r2(waited.trigger)+" it waited for was reached":String.join(", ",snap.events()),minsLeft,now);
        String bad=entryProblem(look,dec);if(bad!=null){flowEnd(com.marketai.flow.FlowStats.End.OTHER,STRICT,sym);flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,STRICT,sym,"Entry check: "+bad);return false;}
        flowCount("setups",now);flowRetry.take(k);flowSigns(found,look,now);return true;
    }
    /** Follows the best of them on paper, priced on what the index and the option cost now, exactly like the first scalper. */
    private void flowTake(List<Look> found,com.marketai.strategy.StrategyConfig cfg,java.time.LocalDate today){
        while(!found.isEmpty()){
            var l=bestLocal(found);found.remove(l);
            try{
                optionReady(l.answer().get(),l.list());
                String why;synchronized(this){why=testPaper(l,l.answer().get(),cfg,today,Instant.now(),com.marketai.ai.AiTrader.FLOW_SCALP,scalper.version(),"Order-flow scalp",null);}
                if(why==null){flowEnd(com.marketai.flow.FlowStats.End.TAKEN,STRICT,l.sym());flowSaid(l.sym()+": taken on paper");flowCount("taken",Instant.now());return;}
                String gap=why.startsWith(NO_FLOW)?why.substring(NO_FLOW.length()).split(" \\| ",2)[0]:why.startsWith(LAST_LOOK)?why.substring(LAST_LOOK.length()).split(" \\| ",2)[0]:why; // the data was there a moment ago and is gone now: the same signal may ask again while it is valid
                if((com.marketai.flow.FlowScalper.temporary(gap)||NO_PRICE.equals(gap))&&flowRetry.hold(l.k(),l,gap,l.at(),Instant.now())){flowKept(com.marketai.flow.FlowStats.Retry.KEPT,l.sym());flowSaid(l.sym()+": waiting for data, "+gap);continue;}
                flowSaid(l.sym()+": not taken, "+why);tradeRefused(STRICT,l.sym(),why);
                flowCount("other",Instant.now());
            }catch(Exception e){flowError(STRICT,l.sym(),"the last checks",e);}
        }
    }
    /** Why a trade did not come about in the last step. Order flow that is missing, order flow that disagrees, the last look at price and depth, and everything else are kept apart. */
    private void tradeRefused(String who,String sym,String why){
        boolean flow=why.startsWith(NO_FLOW),last=why.startsWith(LAST_LOOK);String text=flow?why.substring(NO_FLOW.length()):last?why.substring(LAST_LOOK.length()):why;
        String[] p=text.split(" \\| ",3);boolean dark=flow&&(p.length>2?p[2].endsWith("(missing)"):com.marketai.flow.FlowScalper.temporary(p[0]))||last&&com.marketai.flow.FlowScalper.temporary(p[0]);String need=p.length>2?p[2].replace(" (missing)",""):null;
        flowEnd(dark?com.marketai.flow.FlowStats.End.NO_DATA:flow?com.marketai.flow.FlowStats.End.NO_SIGNS:com.marketai.flow.FlowStats.End.OTHER,who,sym);
        flowRefused(last?com.marketai.flow.FlowStats.Stage.FINAL:dark?com.marketai.flow.FlowStats.Stage.DATA:flow?com.marketai.flow.FlowStats.Stage.SIGNS:com.marketai.flow.FlowStats.Stage.ENTRY,who,sym,p[0],p.length>1?p[1]:null,need);
    }
    private static String no(com.marketai.flow.FlowRule.Verdict v){return NO_FLOW+v.code()+(v.seen()==null?"":" | "+v.seen()+" | "+(v.need()==null?"":v.need())+(v.missing()?" (missing)":""));}
    private final Map<String,Map<String,Object>> researchWarnings = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String,String> researchSeen=new HashMap<>();
    private final Map<String,ArrayDeque<com.marketai.flow.FlowResearch.Point>> researchPoints=new HashMap<>();
    private void flowResearchLook(String k,String sym,com.marketai.strategy.ScalpIndicators.Snap snap,List<com.marketai.strategy.OptionPicker.Candidate> list,Map<String,com.marketai.domain.OptionInstrument> meta,Map<String,com.marketai.strategy.OptionRank.Ranked> rating,String candleId,java.time.LocalDate today,com.marketai.strategy.StrategyConfig cfg,double minsLeft,Instant now){
        if(flowBoard==null)return;
        try{researchLook(k,sym,snap,list,meta,rating,candleId,today,cfg,minsLeft,now);}catch(RuntimeException e){flowError("All flow rules",sym,"the look at order flow",e);}
    }
    private void researchLook(String k,String sym,com.marketai.strategy.ScalpIndicators.Snap snap,List<com.marketai.strategy.OptionPicker.Candidate> list,Map<String,com.marketai.domain.OptionInstrument> meta,Map<String,com.marketai.strategy.OptionRank.Ranked> rating,String candleId,java.time.LocalDate today,com.marketai.strategy.StrategyConfig cfg,double minsLeft,Instant now){
        var active = shadow.openTrades();
        var activeIds = active.stream().filter(x->x.id!=null).map(x->x.id.toString()).collect(java.util.stream.Collectors.toSet());
        researchWarnings.keySet().retainAll(activeIds);
        var raw = flowBoard.evidence(k,Instant.now());var currentFlow = raw.within(flowBoard.tradeLimit()); // one moment; each rule applies its own limit for the age of trades
        if(currentFlow.problem()==null && currentFlow.flow()!=null && currentFlow.recentDelta()!=null){
            for(var open:active) if(open.id!=null && k.equals(open.underlyingKey) && com.marketai.flow.FlowResearch.research(open.strategy)){
                boolean put="PE".equals(open.direction);
                if(com.marketai.flow.FlowScalper.groups(currentFlow.flow(),!put)>=2 && currentFlow.recentDelta()*(put?1:-1)>.25)
                    researchWarnings.put(open.id.toString(),Map.of("tradeId",open.id.toString(),"strategy",open.strategy,"symbol",sym,"at",now.toString(),"warning","Opposing flow and delta"));
                else researchWarnings.remove(open.id.toString());
            }
        }
        if(candleId.equals(researchSeen.get(k))||!com.marketai.flow.FlowRetry.hopeless(currentFlow,now,now)&&flowRetry.waitForData("research "+k,currentFlow.problem(),now))return; // a short gap in the data: the same candle is looked at again on the next pass
        researchSeen.put(k,candleId);
        try {
            var e=currentFlow;if(e.problem()!=null){flowRefused(com.marketai.flow.FlowStats.Stage.DATA,"All flow rules",sym,e.problem(),e.seen(),e.need());for(var rule:com.marketai.flow.FlowRule.values())if(rule.id!=null&&(raw.problem()!=null||raw.recentDelta()==null))flowEnd(com.marketai.flow.FlowStats.End.NO_DATA,rule.label,sym);} var in=new LinkedHashMap<String,Object>(snap.data());in.put("options",optionsFor(list,rating,now));in.put("minutesLeftForNewScalps",minsLeft);
            list.stream().map(c->c.expiry()).filter(Objects::nonNull).findFirst().ifPresent(x->in.put("daysToExpiry",(double)java.time.temporal.ChronoUnit.DAYS.between(today,x)));
            var dec=scalper.decideByRules(in);
            if(dec!=null&&dec.take())try{researchTrade(k,sym,snap,list,meta,dec,cfg,today,now,minsLeft,com.marketai.flow.FlowResearch.PAIR);}catch(RuntimeException x){flowError(ruleName(com.marketai.flow.FlowResearch.PAIR),sym,"the trade",x);}
            if(e.problem()!=null&&raw.problem()==null&&raw.recentDelta()!=null)e=raw; // only the configured trade age says no: rules with a wider limit may still look, the others refuse by themselves
            final var seen=e;
            var q=researchPoints.computeIfAbsent(k,x->new ArrayDeque<>());
            if(e.problem()!=null||e.flow()==null||e.recentDelta()==null){if(e.problem()==null){flowRefused(com.marketai.flow.FlowStats.Stage.DATA,"All flow rules",sym,"DELTA_UNKNOWN","not known","trades in the last minute");for(var rule:com.marketai.flow.FlowRule.values())if(rule.id!=null)flowEnd(com.marketai.flow.FlowStats.End.NO_DATA,rule.label,sym);}return;} // the earlier looks stay: every idea checks for itself how old they may be
            for(var open:shadow.openTrades())if(k.equals(open.underlyingKey)&&com.marketai.flow.FlowResearch.research(open.strategy)){
                boolean put="PE".equals(open.direction);
                if(com.marketai.flow.FlowScalper.groups(e.flow(),!put)>=2&&e.recentDelta()*(put?1:-1)>.25)
                    flowCount("warning:research flow reversal",now);
            }
            q.addLast(new com.marketai.flow.FlowResearch.Point(now,snap.spot(),e.recentDelta(),e.flow()));while(q.size()>30||q.peekFirst().at().plusSeconds(900).isBefore(now))q.removeFirst();
            for(var rule:com.marketai.flow.FlowRule.values())if(rule.id!=null)try{ownLook(rule,k,sym,snap,list,meta,in,new ArrayList<>(q),seen,today,cfg,minsLeft,now);}catch(RuntimeException x){flowError(rule.label,sym,"the look or the trade",x);} // each rule by itself: none sees what another decided, and an error in one stops no other
            if(currentFlow.problem()!=null)return; // the pattern rules keep the configured limit
            if(q.size()<3){flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,"Pattern rules",sym,"INSUFFICIENT_HISTORY",q.size()+" looks","3 looks");return;}
            var points=new ArrayList<>(q);var row=flowBoard.row(k,now);if(row==null){flowRefused(com.marketai.flow.FlowStats.Stage.DATA,"Pattern rules",sym,"NO_ZONES","no picture of the board","one of the last minutes");return;}
            record RankedResearch(com.marketai.ai.ScalpAi.Decision decision,String name,Double expectedR) {}
            var rankedResearch=new ArrayList<RankedResearch>();
            var ideas=com.marketai.flow.FlowResearch.ideas(points,snap.range1(),row.zones());if(ideas.isEmpty())flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,"Pattern rules",sym,"NO_PATTERN");
            for(var idea:ideas){
                boolean expiry=list.stream().anyMatch(c->today.equals(c.expiry()));
                var risk=com.marketai.flow.FlowResearch.risk(idea,points.get(points.size()-1),points.get(points.size()-2),snap.range1(),row.zones(),expiry);if(risk==null){flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,idea.name(),sym,expiry?"INVALID_RISK_ON_EXPIRY_DAY":"INVALID_RISK","no usable stop","a stop within 2.8 normal candles");continue;}
                var best=com.marketai.ai.LocalOptionRanker.best(in,idea.put(),risk.family(),risk.minutes(),com.marketai.ai.LocalRules.OLD);if(best.option()==null){flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,idea.name(),sym,"NO_SUITABLE_OPTION");continue;}
                var signal=new com.marketai.ai.ScalpAi.Decision(true,risk.score(),String.valueOf(best.option().get("id")),risk.stop(),risk.target(),risk.minutes(),idea.name()+" research rule",idea.put(),null,null,false,Double.NaN,0,risk.family());
                String name=com.marketai.flow.FlowResearch.PREFIX+idea.name();
                var candidate=chosenOption(signal,list);
                Double expected=null;
                if(localLearning!=null&&candidate!=null){
                    var facts=localFactsOf(k,signal,snap,candidate,list,snap.spot());
                    facts.put("flowKnown",(double)e.flow().n());facts.put("flowGroups",(double)com.marketai.flow.FlowScalper.groups(e.flow(),signal.put()));facts.put("flowDelta1m",e.recentDelta()*(signal.put()?-1:1));
                    var instrument=meta.get(candidate.key());
                    if(instrument!=null){
                        var sig=new com.marketai.strategy.OrbSetup.Signal(true,signal.put()?com.marketai.strategy.OrbSetup.Dir.PE:com.marketai.strategy.OrbSetup.Dir.CE,signal.reason(),snap.spot(),0,0,snap.range1(),snap.spot(),signal.stop(),signal.target(),Math.abs(snap.spot()-signal.stop()),now,now.plusSeconds(120),signal.confidence());
                        var plan=com.marketai.strategy.TradePlanner.plan(sig,candidate,instrument.tickSize()==null?.05:instrument.tickSize().doubleValue(),paper.capital(),paper.riskAvailable(),cfg.stopBuffer,signal.timeStopMinutes(),cfg.squareOffMinute,now);
                        if(plan.ok()){
                            facts.put("flowNetRR",com.marketai.flow.FlowScalper.netRewardRisk(plan));
                            var prediction=localLearning.estimateFor(name,facts,sym,signal.put()?"PE":"CE",String.valueOf(snap.data().get("regime")),risk.family());
                            if(prediction!=null)expected=prediction.expectedR();
                        }
                    }
                }
                rankedResearch.add(new RankedResearch(signal,name,expected));
            }
            // Only compare model scores when every candidate has a usable prediction.
            if(rankedResearch.stream().allMatch(x->x.expectedR()!=null))rankedResearch.sort(Comparator.comparingDouble((RankedResearch x)->x.expectedR()).reversed());
            else rankedResearch.sort(Comparator.comparingDouble((RankedResearch x)->x.decision().confidence()).reversed());
            for(var r:rankedResearch){
                try{researchTrade(k,sym,snap,list,meta,r.decision(),cfg,today,now,minsLeft,r.name());}catch(RuntimeException x){flowError(ruleName(r.name()),sym,"the trade",x);}
            }
        }catch(RuntimeException ex){flowError("Pattern rules",sym,"looking for patterns",ex);}
    }
    /** One order-flow rule on its own: order flow gives the signal, not a setup of the normal scalper. Paper only. */
    private void ownLook(com.marketai.flow.FlowRule rule,String k,String sym,com.marketai.strategy.ScalpIndicators.Snap snap,List<com.marketai.strategy.OptionPicker.Candidate> list,Map<String,com.marketai.domain.OptionInstrument> meta,Map<String,Object> in,List<com.marketai.flow.FlowResearch.Point> points,com.marketai.flow.FlowBoard.EntryFlow e,java.time.LocalDate today,com.marketai.strategy.StrategyConfig cfg,double minsLeft,Instant now){
        String who=rule.label;int n=points.size();if(n<2){flowEnd(com.marketai.flow.FlowStats.End.NO_DATA,who,sym);flowRefused(com.marketai.flow.FlowStats.Stage.DATA,who,sym,"INSUFFICIENT_HISTORY",n+" looks","2 looks");return;}
        var cur=points.get(n-1);var prev=points.get(n-2);var idea=com.marketai.flow.FlowResearch.own(rule,prev,cur,e.within(rule.tradeSeconds>0?rule.tradeSeconds:flowBoard.tradeLimit()),snap.range1());
        if(idea==null){
            var flow=rule==com.marketai.flow.FlowRule.ROLLING?e.rolling():e.flow();boolean put=flow!=null&&flow.down()>flow.up();var v=rule.judge(e,put,flowBoard.tradeLimit());flowEnd(v.missing()?com.marketai.flow.FlowStats.End.NO_DATA:com.marketai.flow.FlowStats.End.NO_SIGNS,who,sym);
            if(v.ok())flowRefused(com.marketai.flow.FlowStats.Stage.SIGNS,who,sym,"INDEX_NOT_MOVING",String.format(Locale.ROOT,"%+.2f of a normal candle",(cur.price()-prev.price())*(put?-1:1)/snap.range1()),"above +0.20");else flowRefused(v.missing()?com.marketai.flow.FlowStats.Stage.DATA:com.marketai.flow.FlowStats.Stage.SIGNS,who,sym,v.code(),v.seen(),v.need());return;
        }
        var risk=com.marketai.flow.FlowResearch.risk(idea,cur,prev,snap.range1(),List.of(),list.stream().anyMatch(c->today.equals(c.expiry())));
        if(risk==null){flowEnd(com.marketai.flow.FlowStats.End.OTHER,who,sym);flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,who,sym,"EXPIRY_NEEDS_FOUR",(idea.put()?e.flow().down():e.flow().up())+" signs","4 signs on expiry day");return;}
        var best=com.marketai.ai.LocalOptionRanker.best(in,idea.put(),risk.family(),risk.minutes(),com.marketai.ai.LocalRules.OLD);if(best.option()==null){flowEnd(com.marketai.flow.FlowStats.End.OTHER,who,sym);flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,who,sym,"NO_SUITABLE_OPTION");return;}
        researchTrade(k,sym,snap,list,meta,new com.marketai.ai.ScalpAi.Decision(true,risk.score(),String.valueOf(best.option().get("id")),risk.stop(),risk.target(),risk.minutes(),"order flow alone: "+rule.label,idea.put(),null,null,false,Double.NaN,0,risk.family()),cfg,today,now,minsLeft,rule.strategy());
    }
    private void researchTrade(String k,String sym,com.marketai.strategy.ScalpIndicators.Snap snap,List<com.marketai.strategy.OptionPicker.Candidate> list,Map<String,com.marketai.domain.OptionInstrument> meta,com.marketai.ai.ScalpAi.Decision dec,com.marketai.strategy.StrategyConfig cfg,java.time.LocalDate today,Instant now,double minsLeft,String name){
        if(shadow.openTrades().stream().anyMatch(x->name.equals(x.strategy)&&k.equals(x.underlyingKey))){flowEnd(com.marketai.flow.FlowStats.End.OTHER,ruleName(name),sym);flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,ruleName(name),sym,"ALREADY_IN_A_TRADE");return;}
        if(!com.marketai.flow.FlowResearch.PAIR.equals(name)&&shadow.closedAll().stream().filter(x->name.equals(x.strategy)&&k.equals(x.underlyingKey)&&x.created!=null&&today.equals(com.marketai.audit.Candles.day(x.created))).count()>=6){flowEnd(com.marketai.flow.FlowStats.End.OTHER,ruleName(name),sym);flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,ruleName(name),sym,"DAILY_LIMIT","6 trades","fewer than 6");return;}
        var l=new Look(k,sym,snap,list,meta,java.util.concurrent.CompletableFuture.completedFuture(dec),"flow research",minsLeft,now);
        String why=entryProblem(l,dec,!com.marketai.flow.FlowResearch.PAIR.equals(name));if(why!=null){flowEnd(com.marketai.flow.FlowStats.End.OTHER,ruleName(name),sym);flowRefused(com.marketai.flow.FlowStats.Stage.SETUP,ruleName(name),sym,"Entry check: "+why);return;}
        optionReady(dec,list);
        synchronized(this){why=testPaper(l,dec,cfg,today,Instant.now(),name,com.marketai.flow.FlowResearch.version(name),name,null);}
        if(why==null){flowEnd(com.marketai.flow.FlowStats.End.TAKEN,ruleName(name),sym);flowCount("taken:"+ruleName(name),Instant.now());}else tradeRefused(ruleName(name),sym,why);
    }
    /** Records what the risk checks decided for the trade just followed. It never decides itself. */
    private void decided(String status,String reason,String intent,boolean overBudget){try{shadow.decisionLast(status,reason,paper.freeCapital(),intent,overBudget);}catch(RuntimeException ignored){}}
    private void approved(UUID trade,com.marketai.audit.AuditReport rep){String st=rep==null?"NOT_EVALUATED":rep.approved()?"APPROVED":rep.pending()?"PENDING":"REJECTED",why=rep==null?null:rep.headline();decided(st,why,paper.liveOrdersOn()?"LIVE":"PAPER",false);try{paper.risk(trade,st,why);}catch(RuntimeException ignored){}}
    /** Limits that only paper trades may use when one lot is above the real ones; null = none. */
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.strategy.PaperLimits paperLimits;
    private void paperFit(String realReason,String intent){decided("SHADOW_ONLY",paperLimits.note(realReason),intent,false);shadow.paperLimitLast();}
    /** What still stops a trade inside the paper limits: everything except the money really in the Upstox account and, late in the day, the last minute for a real entry. */
    private static List<com.marketai.audit.Check> paperBlocks(com.marketai.audit.AuditReport rep,boolean late){return rep.blockers().stream().filter(x->!"broker-funds".equals(x.name())&&!com.marketai.audit.Auditor.THIN.equals(x.name())&&!(late&&"session".equals(x.name()))).toList();}
    private static boolean thin(com.marketai.audit.AuditReport rep){return rep!=null&&rep.blockers().stream().anyMatch(x->com.marketai.audit.Auditor.THIN.equals(x.name()));}
    /** The two best calls and the two best puts of each index: their candles are kept up to date, so the safety check can judge a signal at once. */
    private void keepWarm(List<com.marketai.strategy.OptionPicker.Candidate> list){for(String key:warmKeys(list))data.get(key,false,60);}
    static List<String> warmKeys(List<com.marketai.strategy.OptionPicker.Candidate> list){
        var out=new ArrayList<String>();int ce=0,pe=0;
        for(var c:list){boolean put="PE".equals(c.type());if((put?pe:ce)>=2)continue;if(put)pe++;else ce++;out.add(c.key());}
        return out;
    }
    /** Any other option: fetch its candles now and wait up to 4 seconds. Not inside a lock. */
    private void optionReady(com.marketai.ai.ScalpAi.Decision dec,List<com.marketai.strategy.OptionPicker.Candidate> list){
        if(data==null||dec==null)return;var c=chosenOption(dec,list);if(c!=null)data.ready(c.key(),60,4000);
    }
    static final String THIN_COSTS="After charges the possible win is too small for a real order, so on paper only";
    static final String NEW_EDGE="A real order still counts the newest low or high of the day as a level in the way, so on paper only";
    static final String LOW_FUNDS="Your Upstox balance is too low for a real order, so on paper only";
    static final String LATE="Bought after the hours for real orders, so on paper only";
    /** One paper trade of a test strategy, priced on what the index and the option cost now. Only shadow.track is reached from here: no order is possible. Null = taken, otherwise why not. */
    /** problem = why the trade is off, as "reason | seen | needed", or null. slipPct = how much more the whole quantity costs than the price the trade was planned on. */
    record Fill(com.marketai.strategy.TradePlanner.Plan plan,String problem,double slipPct,int levels){static Fill no(String why){return new Fill(null,why,0,0);}}
    /** What the purchase is based on: the order flow it was confirmed with and the fill of the same moment, or the reason it is off. repeats = how often both had to be asked again because the checks took too long. */
    record Entry(com.marketai.flow.FlowBoard.EntryFlow evidence,String refusal,Fill fill,int repeats){}
    static final int TRIES=3;
    static Entry confirmed(java.util.function.Supplier<com.marketai.flow.FlowBoard.EntryFlow> look,java.util.function.Function<com.marketai.flow.FlowBoard.EntryFlow,String> refuse,java.util.function.Supplier<Fill> price,java.util.function.LongSupplier clockMs,long maxDelayMs){
        long took=0;for(int i=0;i<TRIES;i++){
            long from=clockMs.getAsLong();var e=look.get();String no=refuse.apply(e);if(no!=null)return new Entry(e,no,null,i);
            var fill=price.get();if(fill.problem()!=null)return new Entry(e,null,fill,i);took=clockMs.getAsLong()-from;if(took<=maxDelayMs)return new Entry(e,null,fill,i);
        }
        return new Entry(null,null,Fill.no("CHECKS_TOO_SLOW | "+took+" ms, "+TRIES+" times | at most "+maxDelayMs+" ms"),TRIES);
    }
    interface Costs{String of(com.marketai.strategy.TradePlanner.Plan p,double bid,double ask);}
    /** The last step before a paper purchase of the order-flow rules. The trade is priced again from nothing: what the whole quantity costs in the order book now, and every limit on that price. */
    private Fill lastLook(Look l,com.marketai.ai.ScalpAi.Decision dec,com.marketai.strategy.StrategyConfig cfg,com.marketai.strategy.OrbSetup.Signal sig,com.marketai.strategy.OptionPicker.Candidate c,com.marketai.strategy.TradePlanner.Plan planned,boolean paperSize,double tick,int minutes,int squareOff,double askBefore,boolean wholeBook){
        long since=java.time.Duration.between(l.at(),Instant.now()).getSeconds();if(since>=SIGNAL_SECONDS)return Fill.no("the signal is too old by now | "+since+" s | less than "+SIGNAL_SECONDS+" s");
        var it=ticks.fresh(l.k());if(it==null)return Fill.no("NO_INDEX_PRICE | no price of the index within 5 s | a current price");
        com.marketai.market.Moment m=null;for(int i=0;i<3;i++){m=com.marketai.market.Moment.of(ticks.fresh(c.key()),ticks.lastLadder(c.key()),Instant.now(),fillLimits.maxDepthMs(),fillLimits.maxSkewMs());if(m.problem()==null||!m.problem().startsWith("DEPTH_"))break;} // the two are stored one after the other: a mix is read again at once
        if(m.problem()!=null)return Fill.no(m.problem());final var q=m.tick();final var book=m.ladder();
        var pack=data.peek(l.k());if(pack!=null&&touched(pack.minutes(),l.at(),dec.put(),dec.stop()))return Fill.no("the stop was already touched during the last checks");
        double spot=it.ltp().doubleValue(),range=l.snap().range1();if(Math.abs(spot-l.origin())>0.35*range)return Fill.no("the index moved away during the last checks | "+String.format(Locale.ROOT,"%.2f of a normal candle",Math.abs(spot-l.origin())/range)+" | at most 0.35");
        String bad=com.marketai.ai.ScalpAi.invalid(dec,spot,range,Set.of(dec.optionId()),scalper.minConfidence(),paperNetRR());if(bad!=null)return Fill.no(bad);
        return price(planned,q.bid().doubleValue(),q.ask().doubleValue(),q.bidQty(),q.askQty(),book,wholeBook?fillLimits:null,askBefore,cfg.maxSpreadPct,paperNetRR(),tick,
            pay->{var now=Instant.now();var s2=new com.marketai.strategy.OrbSetup.Signal(true,sig.dir(),sig.status(),spot,0,0,range,spot,dec.stop(),dec.target(),Math.abs(spot-dec.stop()),now,now.plusSeconds(120),dec.confidence());
                var c2=new com.marketai.strategy.OptionPicker.Candidate(c.key(),c.symbol(),c.type(),c.expiry(),c.strike(),c.lotSize(),q.bid().doubleValue(),pay,q.delta()!=null&&q.delta().signum()!=0?q.delta().doubleValue():c.delta(),c.openInterest());
                var p=com.marketai.strategy.TradePlanner.plan(s2,c2,tick,paper.capital(),paper.riskAvailable(),cfg.stopBuffer,minutes,squareOff,now);
                if(!p.ok()&&paperSize&&paperLimits!=null){var one=paperLimits.oneLot(p,s2,c2,tick,cfg.stopBuffer,minutes,squareOff,now);if(one!=null)p=one;}return p;},
            (p,b,a)->audit.costProblem(p.entry(),p.premiumStop(),p.premiumTarget(),p.quantity(),b,a));
    }
    /** A signal of a finished candle may be this old at the purchase: the window in which it may wait for data, and the few seconds of the last checks. */
    static final int SIGNAL_SECONDS=com.marketai.flow.FlowRetry.WINDOW+30;
    /**
     * The sums of the last look, without any service: depth for the whole quantity on both sides, its average price, gap, slippage, a new plan on that price, never more than was checked before, and the costs.
     * book = null: the careful baseline, the whole quantity must stand at the best price. Otherwise it may come from the first levels of the order book, with a limit for how much worse than the best price that is, when buying and when selling again.
     */
    static Fill price(com.marketai.strategy.TradePlanner.Plan planned,double bid,double ask,long bidQty,long askQty,com.marketai.market.Ladder ladder,com.marketai.flow.FillLimits book,double askBefore,double maxGapPct,double least,double tick,java.util.function.DoubleFunction<com.marketai.strategy.TradePlanner.Plan> plan,Costs costs){
        int n=planned.quantity();if(n<=0||!(bid>0)||!(ask>=bid))return Fill.no("NO_OPTION_PRICE | no usable bid and ask | a current quote");if(ladder==null)return Fill.no("NO_DEPTH | no order book | an order book of this moment");
        if((ask-bid)/ask*100>maxGapPct)return Fill.no("the gap between bid and ask is too wide now | "+String.format(Locale.ROOT,"%.1f%%",(ask-bid)/ask*100)+" | at most "+maxGapPct+"%");
        if(book==null&&(askQty<n||bidQty<n))return Fill.no("not enough waiting at the best price for the whole quantity | "+Math.min(askQty,bidQty)+" | "+n);
        var part=book==null?ladder:ladder.top(book.levels());double buy=part.average(true,n),sell=part.average(false,n);if(Double.isNaN(buy)||Double.isNaN(sell))return Fill.no("not enough waiting in the order book for the whole quantity | "+Math.min(part.total(true),part.total(false))+" | "+n);
        buy=Math.max(buy,ask);sell=Math.min(sell,bid);
        if(book!=null){double worse=Math.max((buy-ask)/ask,(bid-sell)/bid)*100;if(worse>book.maxSlipPct()+1e-9)return Fill.no("the whole quantity would cost too much more than the best price | "+String.format(Locale.ROOT,"%.2f%%",worse)+" | at most "+book.maxSlipPct()+"%");}
        double pay=Math.round(Math.ceil(buy/tick-1e-9)*tick*100)/100.0,slip=(pay-askBefore)/askBefore*100;
        if(Math.abs(slip)>maxGapPct)return Fill.no("the option price moved during the last checks | "+String.format(Locale.ROOT,"%+.1f%%",slip)+" | at most "+maxGapPct+"%");
        var p=plan.apply(pay);if(!p.ok())return Fill.no(p.reason());
        if(p.quantity()>n)p=new com.marketai.strategy.TradePlanner.Plan(true,p.reason(),p.optionKey(),p.dir(),p.entry(),p.premiumStop(),p.premiumTarget(),n,planned.lots(),p.delta(),p.underlyingEntry(),p.underlyingStop(),p.underlyingTarget(),p.riskPoints(),p.timeStop());
        double rr=com.marketai.flow.FlowScalper.netRewardRisk(p);if(!Double.isFinite(rr)||rr<least)return Fill.no("the possible win after charges is too small now | "+String.format(Locale.ROOT,"%.2f times the loss",rr)+" | "+least);
        String cost=costs.of(p,sell,pay);return cost!=null?Fill.no(cost):new Fill(p,null,slip,part.levels(true,p.quantity()));
    }
    /** One number for every paper check: audit.paper-min-net-rr in application.yml. */
    private double paperNetRR(){return audit.paperMinNetRR();}
    /** No trade, not even on paper, without the safety check: its result would prove nothing. */
    static final String NO_CHECK="the contract details are missing, so the safety check could not run";
    private static final String NO_FLOW="entry flow: ",LAST_LOOK="last look: ",NO_PRICE="no current option price";
    private String scalpPlanProblem(com.marketai.strategy.TradePlanner.Plan plan, long bidQty, long askQty) {return scalpPlanProblem(plan,bidQty,askQty,paperNetRR());}
    static String scalpPlanProblem(com.marketai.strategy.TradePlanner.Plan plan, long bidQty, long askQty, double least) {
        if (!plan.ok() || plan.quantity() <= 0) return "invalid plan";
        if (bidQty < plan.quantity() || askQty < plan.quantity()) return "insufficient displayed depth for full quantity";
        double rr = com.marketai.flow.FlowScalper.netRewardRisk(plan);
        return !Double.isFinite(rr) || rr < least ? "possible win after charges below "+least+" times the possible loss" : null; // the safety check asks for more before a real order
    }
    /** The five paper scalpers end a trade at its stop or its target and have no time limit (since 30 Dec 2026). The lab rules, which are only compared with each other, keep theirs. True in the settings = the limits as before. */
    @org.springframework.beans.factory.annotation.Value("${strategy.scalp.paper-time-limit:false}") private boolean paperTimeLimit=false;
    /** Longer than any trading day, so the plan ends with the day. */
    public static final int NO_LIMIT_MINUTES=600;
    /** On paper the free scalper may hold a trade on each index at the same time (since 30 Dec 2026), one per index, at most three. False in the settings = one index at a time, as before. Claude and real orders keep one. */
    @org.springframework.beans.factory.annotation.Value("${strategy.scalp.paper-several-indices:true}") private boolean severalIndices=true;
    private boolean several(){return severalIndices&&aiTrader.local();}
    private int maxOpenScalps(){return several()?Math.max(3,scalper.maxOpen()):scalper.maxOpen();}
    public static boolean levelsOnly(String strategy){return com.marketai.ai.AiTrader.SCALP.equals(strategy)||com.marketai.ai.AiTrader.FLOW_SCALP.equals(strategy)||com.marketai.ai.AiTrader.LAB_VWAP.equals(strategy)||com.marketai.ai.AiTrader.LAB_EMA.equals(strategy)||com.marketai.ai.AiTrader.LAB_CROSS.equals(strategy);}
    private String testPaper(Look l,com.marketai.ai.ScalpAi.Decision dec,com.marketai.strategy.StrategyConfig cfg,java.time.LocalDate today,Instant now,String strategyName,String version,String label,String kind){
        String k=l.k(),sym=l.sym();var snap=l.snap();var c=chosenOption(dec,l.list());if(c==null)return "no suitable option";
        var it=ticks.fresh(k);var q=ticks.fresh(c.key());if(it==null||q==null||q.bid().signum()<=0||q.ask().compareTo(q.bid())<0)return NO_PRICE;
        double bid=q.bid().doubleValue(),ask=q.ask().doubleValue(),spot=it.ltp().doubleValue();
        if(Math.abs(spot-l.origin())>0.35*snap.range1())return "the price moved before the entry";
        if((ask-bid)/ask*100>cfg.maxSpreadPct)return "the gap between bid and ask is too wide";
        boolean cross=com.marketai.ai.AiTrader.LAB_CROSS.equals(strategyName); // its stop sits behind the last 5-minute high or low and it is held longer than a scalp
        String stale=cross?com.marketai.signal.CrossRule.invalid(dec.put(),dec.stop(),dec.target(),spot,snap.range1(),paperNetRR()):com.marketai.ai.ScalpAi.invalid(dec,spot,snap.range1(),Set.of(dec.optionId()),scalper.minConfidence(),paperNetRR());if(stale!=null)return stale;
        c=new com.marketai.strategy.OptionPicker.Candidate(c.key(),c.symbol(),c.type(),c.expiry(),c.strike(),c.lotSize(),bid,ask,q.delta()!=null&&q.delta().signum()!=0?q.delta().doubleValue():c.delta(),c.openInterest());
        boolean late=!cfg.realScalpHours(com.marketai.audit.Candles.minuteOfDay(Instant.now()));int squareOff=late?cfg.scalpPaperClose:cfg.squareOffMinute;
        String family=kind!=null?kind:com.marketai.flow.FlowResearch.research(strategyName)&&!com.marketai.flow.FlowResearch.PAIR.equals(strategyName)?dec.family():com.marketai.strategy.ScalpFamily.of(dec,snap);int watch=cross||com.marketai.flow.FlowResearch.research(strategyName)?dec.timeStopMinutes():com.marketai.strategy.ScalpFamily.minutes(family,dec.timeStopMinutes());
        boolean levels=!paperTimeLimit&&levelsOnly(strategyName);int minutes=levels?NO_LIMIT_MINUTES:watch;
        var facts=localFactsOf(k,dec,snap,c,l.list(),spot);
        facts.putAll(labContext(k,dec.put()));
        var sig=new com.marketai.strategy.OrbSetup.Signal(true,dec.put()?com.marketai.strategy.OrbSetup.Dir.PE:com.marketai.strategy.OrbSetup.Dir.CE,label+": "+dec.reason(),spot,0,0,snap.range1(),spot,dec.stop(),dec.target(),Math.abs(spot-dec.stop()),now,now.plusSeconds(120),dec.confidence());
        var inst=l.meta().get(c.key());double tick=inst==null||inst.tickSize()==null?0.05:inst.tickSize().doubleValue(),scale=1;boolean over=false,fitsPaper=false,paperOk=false,thinCosts=false;String pairNote="",riskStatus="NOT_EVALUATED",riskReason="the contract details were missing, so the risk checks could not run";
        if(inst==null)return NO_CHECK;
        var plan=com.marketai.strategy.TradePlanner.plan(sig,c,tick,paper.capital(),paper.riskAvailable(),cfg.stopBuffer,minutes,squareOff,now);
        if(!plan.ok()){ // one lot is above the risk limit: an experiment with one lot, scaled, and kept out of every normal result
            if(!(plan.premiumStop()>0&&plan.premiumStop()<plan.entry()))return plan.reason();
            String tooBig=plan.reason();var one=paperLimits==null?null:paperLimits.oneLot(plan,sig,c,tick,cfg.stopBuffer,minutes,squareOff,now);
            if(one!=null){plan=one;fitsPaper=true;riskReason=tooBig;}else{
            double perLot=(plan.entry()-plan.premiumStop())*c.lotSize();scale=paper.riskAvailable()/perLot;over=true;
            plan=com.marketai.strategy.TradePlanner.plan(sig,c,tick,1e9,perLot*1.001,cfg.stopBuffer,minutes,squareOff,now);if(!plan.ok())return plan.reason();
            riskStatus="SHADOW_ONLY";riskReason=tooBig;}
        }
        boolean wholeBook=com.marketai.flow.FlowRule.of(strategyName)!=null&&com.marketai.flow.FlowRule.of(strategyName).wholeBook; // its depth is counted over several levels, in the last look
        String planProblem=scalpPlanProblem(plan,wholeBook?Long.MAX_VALUE:q.bidQty(),wholeBook?Long.MAX_VALUE:q.askQty());if(planProblem!=null)return planProblem;
        if(inst!=null){
            var rep=audit.audit(inst,new com.marketai.audit.AuditService.PlanInput(plan.premiumStop(),plan.premiumTarget(),plan.quantity(),plan.underlyingStop(),plan.underlyingTarget(),com.marketai.audit.Candles.minuteOfDay(plan.timeStop()),
                com.marketai.audit.Check.warn("HISTORY","setup-backtest",label+": paper test"),false));
            // the size is known to be too big for an over-budget experiment; every other check counts for it too
            boolean big=over;var stops=fitsPaper?paperBlocks(rep,late):rep.blockers().stream().filter(x->!"broker-funds".equals(x.name())&&!com.marketai.audit.Auditor.THIN.equals(x.name())&&(!big||!"RISK".equals(x.category()))&&!(late&&"session".equals(x.name()))).toList();
            if(wholeBook)stops=stops.stream().filter(x->!"exit-depth".equals(x.name())).toList();
            if(!stops.isEmpty())return "safety check: "+stops.get(0).label()+": "+stops.get(0).reason();
            if((fitsPaper||late&&!over)&&!rep.pending())paperOk=true; // every check but the size and the money at Upstox was passed
            if(late&&!over&&!fitsPaper){riskStatus="SHADOW_ONLY";riskReason=LATE;}
            else if(!over&&!fitsPaper&&rep.approved()&&!rep.pending()){riskStatus="APPROVED";riskReason=rep.headline();}
            else if(!over&&!fitsPaper&&!rep.pending()){riskStatus="SHADOW_ONLY";thinCosts=thin(rep);riskReason=thinCosts?THIN_COSTS:LOW_FUNDS;paperOk=true;} // good enough for paper, not for a real order
        }else if(over)riskReason+="; the other checks could not run";
        if(com.marketai.ai.AiTrader.FLOW_SCALP.equals(strategyName)||com.marketai.flow.FlowResearch.research(strategyName)) {
            if(inst==null||over||!paperOk&&!"APPROVED".equals(riskStatus))return "flow requires approved, in-budget plan"; // inside the real limits, or one lot inside the limits for paper trades
            int limit=flowBoard.tradeLimit();var mine=com.marketai.flow.FlowRule.of(strategyName);boolean pair=com.marketai.flow.FlowResearch.PAIR.equals(strategyName);final var planned=plan;final boolean paperSize=fitsPaper;final var chosen=c;final double before=ask;
            // order flow first, then price and depth of one moment. When that took too long the order flow of before is no longer the order flow of the purchase, and both are asked again
            var entry=confirmed(()->flowBoard.evidence(k,Instant.now()),
                e->{if(pair)return null;if(mine!=null){var v=mine.judge(e,dec.put(),limit);return v.ok()?null:no(v);}var v=com.marketai.flow.FlowRule.STRICT.judge(e,dec.put(),limit);return v.ok()||Set.of("PULLBACK","RETEST","RANGE").contains(family)&&com.marketai.flow.FlowRule.THREE.judge(e,dec.put(),limit).ok()?null:no(v);},
                ()->lastLook(l,dec,cfg,sig,chosen,planned,paperSize,tick,minutes,squareOff,before,wholeBook),()->System.nanoTime()/1_000_000,fillLimits.maxDelayMs());
            if(entry.repeats()>0)flowCount("confirmed again after a delay",Instant.now());
            if(entry.refusal()!=null)return entry.refusal();var fill=entry.fill();if(fill.problem()!=null)return LAST_LOOK+fill.problem();
            var evidence=entry.evidence().within(limit);
            if(pair) { // Missing flow is a filter rejection, not a reason to discard the baseline.
                var note=new StringBuilder(" | order flow: ");
                for(var rule:com.marketai.flow.FlowRule.values())if(rule.taken!=null){long decisionStarted=System.nanoTime();var v=rule.judge(entry.evidence(),dec.put(),limit);agentEvent(sym,l.at(),"Order-flow confirmation (paired)",rule.label,v.ok()?"PASS":v.missing()?"UNAVAILABLE":"BLOCK",v.ok()?"Flow agrees":v.code()+" | seen="+v.seen()+" | need="+v.need(),(System.nanoTime()-decisionStarted)/1e6);facts.put(rule.taken,v.ok()?1.0:0.0);facts.put(rule.noData,v.missing()?1.0:0.0);note.append(rule.label).append(v.ok()?" yes, ":" no ("+v.code()+"), ");}
                facts.put("pairFlowOk",evidence.problem()==null?1.0:0.0);pairNote=note.substring(0,note.length()-2);
            } else if(mine!=null&&mine!=com.marketai.flow.FlowRule.STRICT){facts.put("strictToo",com.marketai.flow.FlowRule.STRICT.judge(entry.evidence(),dec.put(),limit).ok()?1.0:0.0);facts.put("oppAt",(double)l.at().getEpochSecond());} // the same moment, whichever rule took it
            plan=fill.plan();double netR=com.marketai.flow.FlowScalper.netRewardRisk(plan);facts.put("fillLevels",(double)fill.levels());
            facts.put("flowNetRR",netR);facts.put("flowKnown",evidence.flow()==null?0.0:(double)evidence.flow().n());facts.put("fillSlipPct",fill.slipPct());
            if(c.expiry()!=null)facts.put("daysToExpiry",(double)java.time.temporal.ChronoUnit.DAYS.between(today,c.expiry()));
            facts.put("flowGroups",evidence.flow()==null?0.0:(double)com.marketai.flow.FlowScalper.groups(evidence.flow(),dec.put()));
            if(evidence.flow()!=null){var x=evidence.flow();int with=dec.put()?x.down():x.up(),against=dec.put()?x.up():x.down();facts.put("flowWith",(double)with);facts.put("flowAgainst",(double)against);facts.put("flowUnavailable",(double)(com.marketai.flow.FlowScalper.SIGNS-x.n()));facts.put("flowDegraded",com.marketai.flow.FlowRule.degraded(evidence)?1.0:0.0);}
            int way=dec.put()?-1:1;if(evidence.recentDelta()!=null)facts.put("flowDelta1m",evidence.recentDelta()*way);if(evidence.delta5()!=null)facts.put("flowDelta5m",evidence.delta5()*way);if(evidence.session()!=null)facts.put("flowSession",evidence.session()*way);
            if(evidence.quality()!=null&&evidence.quality().rolling()!=null)facts.put("flowRolling",evidence.quality().rolling()*way);
        }
        if(cross){facts.putAll(signalDesk.crossFacts(k));Double agree=crossFlow(k,dec.put());if(agree!=null)facts.put("crossFlow",agree);} // written down, not a condition
        if(strategyName.startsWith(com.marketai.ai.AiTrader.LAB_PREFIX)&&(plan.premiumTarget()-plan.entry())*plan.quantity()<=com.marketai.audit.CostModel.forKey(plan.optionKey()).roundTrip(plan.entry(),plan.premiumTarget(),plan.quantity()))return "charges would eat the whole gain at the target";
        shadow.track(java.util.UUID.randomUUID(),c.symbol(),plan.optionKey(),k,sym,plan,strategyName);if(levels)shadow.levelsOnlyLast(watch);shadow.whyLast(dec.reason()+pairNote);if(com.marketai.ai.AiTrader.FLOW_SCALP.equals(strategyName)||com.marketai.flow.FlowResearch.research(strategyName))shadow.configLast(flowConfig());
        shadow.annotateLast(String.valueOf(snap.data().get("regime")),String.valueOf(snap.data().get("trend5m")),snap.data().get("priceVsVwapInRanges") instanceof Number n?n.doubleValue():null,dec.setup());
        shadow.tagLast(version,null,null,today.equals(c.expiry()));shadow.entrySetup(family,facts);var ml=localLearning==null?null:localLearning.estimateFor(strategyName,facts,sym,dec.put()?"PE":"CE",String.valueOf(snap.data().get("regime")),family);
        shadow.scoresLast(dec.confidence()*100,ml==null?null:ml.probability(),ml==null?null:ml.expectedR(),ml==null?null:ml.version());if(over)shadow.scaleLast(scale);if(fitsPaper)paperFit(riskReason,"SHADOW");else decided(riskStatus,riskReason,"SHADOW",over);if(thinCosts)shadow.paperLimitLast();if(late)shadow.paperHoursLast();
        aiTrader.log("SCALP_TEST",sym,"Paper ("+label+" test)","BUY "+(dec.put()?"PUT ":"CALL ")+c.symbol()+" | "+dec.reason()+flowText(k,!dec.put()));
        return null;
    }

    // ------------------------------------------------------------------ paper tests of new rules: VWAP scalp and EMA crossover (signal/SignalDesk)
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.signal.SignalDesk signalDesk;
    private final Map<String,String> labSeen=new java.util.concurrent.ConcurrentHashMap<>();
    /** 1 = order flow agrees with this direction by the order-flow scalper's own test, 0 = it does not, null = not known. */
    private Double crossFlow(String k,boolean put){
        if(flowBoard==null)return null;
        try{var e=flowBoard.entryFlow(k,Instant.now());return e.problem()!=null||e.flow()==null?null:com.marketai.flow.FlowScalper.entryBlocker(e,put)==null?1.0:0.0;}catch(RuntimeException x){return null;}
    }
    static final int LAB_TRADES=3; // per rule, index and day
    /** Second lock beside SignalDesk.traded: the saved paper trades themselves. */
    static boolean crossTraded(java.util.stream.Stream<com.marketai.strategy.ShadowTracker.Shadow> all,String strategy,String k,String crossId){return crossId==null||all.anyMatch(s->strategy.equals(s.strategy)&&k.equals(s.underlyingKey)&&crossId.equals(s.crossId));}
    private void labLook(String k,String sym,com.marketai.strategy.ScalpIndicators.Snap snap,List<com.marketai.strategy.OptionPicker.Candidate> list,Map<String,com.marketai.domain.OptionInstrument> meta,
                         Map<String,com.marketai.strategy.OptionRank.Ranked> rating,String candleId,java.time.LocalDate today,com.marketai.strategy.StrategyConfig cfg,double minsLeft,Instant now){
        try{
            if(signalDesk==null||labSeen==null||candleId.equals(labSeen.get(k)))return;labSeen.put(k,candleId);
            var d=new LinkedHashMap<String,Object>(snap.data());d.put("options",optionsFor(list,rating,now));
            list.stream().map(c->c.expiry()).filter(Objects::nonNull).findFirst().ifPresent(e->d.put("daysToExpiry",(double)java.time.temporal.ChronoUnit.DAYS.between(today,e)));
            var best=new HashMap<Boolean,com.marketai.ai.LocalOptionRanker.Best>();
            java.util.function.Function<Boolean,com.marketai.ai.LocalOptionRanker.Best> pick=put->best.computeIfAbsent(put,x->com.marketai.ai.LocalOptionRanker.best(d,x,com.marketai.strategy.ScalpFamily.BREAKOUT,15));
            for(var i:signalDesk.ideas(k,snap.spot(),snap.range1(),now,put->flowFacts(k,put,snap.spot(),snap.range1(),null),put->pick.apply(put).option()==null?null:pick.apply(put).option().get("premiumChangeLast1mPct") instanceof Number n?n.doubleValue():null,String.valueOf(snap.data().get("regime")))){
                if(i.refusal()!=null){signalDesk.outcome(k,i,i.refusal(),now);continue;}
                String name=com.marketai.signal.SignalDesk.VWAP.equals(i.kind())?com.marketai.ai.AiTrader.LAB_VWAP:com.marketai.signal.SignalDesk.CROSS.equals(i.kind())?com.marketai.ai.AiTrader.LAB_CROSS:com.marketai.ai.AiTrader.LAB_EMA,label=name.substring(com.marketai.ai.AiTrader.LAB_PREFIX.length());
                var o=pick.apply(i.put());String no=null,crossId=signalDesk.crossId(k,i.kind());
                if(o.option()==null)no="no option confirms it: "+o.refusal();
                else if(shadow.openTrades().stream().anyMatch(s->s.holding()&&name.equals(s.strategy)))no="this rule already has a paper trade open";
                else if(!com.marketai.signal.SignalDesk.VWAP.equals(i.kind())&&(crossId==null||signalDesk.traded(k,i.kind(),crossId)||crossTraded(java.util.stream.Stream.concat(shadow.openTrades().stream(),shadow.closedAll().stream()),name,k,crossId)))no="this cross was already traded on paper";
                else if(java.util.stream.Stream.concat(shadow.openTrades().stream(),shadow.closedAll().stream()).filter(s->name.equals(s.strategy)&&k.equals(s.underlyingKey)&&today.equals(com.marketai.audit.Candles.day(s.created))).count()>=LAB_TRADES)no="its limit of "+LAB_TRADES+" trades on this index is reached for today";
                else{
                    var dec=new com.marketai.ai.ScalpAi.Decision(true,i.score()/100.0,String.valueOf(o.option().get("id")),i.stop(),i.target(),i.minutes(),i.why()+" ("+String.join("; ",i.reasons())+"; rule score "+i.score()+" of 100, not a chance of winning)",i.put(),null,null,false,Double.NaN,0,com.marketai.strategy.ScalpFamily.BREAKOUT);
                    var look=new Look(k,sym,snap,list,meta,java.util.concurrent.CompletableFuture.completedFuture(dec),i.setup(),minsLeft,now);
                    optionReady(dec,look.list());
                    synchronized(this){no=testPaper(look,dec,cfg,today,Instant.now(),name,i.version(),label,null);if(no==null&&crossId!=null){shadow.crossLast(com.marketai.signal.CrossStats.tag(i.setup()),crossId);signalDesk.markTraded(k,i.kind(),crossId,now);}}
                }
                signalDesk.outcome(k,i,no,now);
            }
            for(String who:List.of(OWN_VWAP,OWN_EMA,OWN_CROSS))own(o->o.round(who,now));
        }catch(RuntimeException e){aiTrader.log("SCALP_TEST",sym,"Error",e.getClass().getSimpleName());}
    }

    // ------------------------------------------------------------------ sets of scalper rules on the same candles, on paper (strategy/RuleTrials)
    private final Map<String,String> rulesSeen=new java.util.concurrent.ConcurrentHashMap<>();
    static final int RULE_TRADES=12; // per set, index and day
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.phase4.RunHealth health=new com.marketai.phase4.RunHealth();
    private final com.marketai.strategy.RuleTrials.Stops ruleStops=new com.marketai.strategy.RuleTrials.Stops();
    /** Every set looks at the same finished candle. Sets that choose exactly the same trade share one purchase; another option, stop or kind is a purchase of its own. Paper only, like every test. */
    private void rulesLook(String k,String sym,com.marketai.strategy.ScalpIndicators.Snap snap,List<com.marketai.strategy.OptionPicker.Candidate> list,Map<String,com.marketai.domain.OptionInstrument> meta,Map<String,com.marketai.strategy.OptionRank.Ranked> rating,String candleId,java.time.LocalDate today,com.marketai.strategy.StrategyConfig cfg,double minsLeft,Instant now){
        try{
            if(rulesSeen==null||candleId.equals(rulesSeen.put(k,candleId)))return;
            var in=new LinkedHashMap<String,Object>(snap.data());in.put("options",optionsFor(list,rating,now));in.put("minutesLeftForNewScalps",minsLeft);
            list.stream().map(c->c.expiry()).filter(Objects::nonNull).findFirst().ifPresent(e->in.put("daysToExpiry",(double)java.time.temporal.ChronoUnit.DAYS.between(today,e)));
            String name=com.marketai.ai.AiTrader.LAB_RULES;var wishes=new ArrayList<com.marketai.strategy.RuleTrials.Wish>();
            for(var rules:com.marketai.ai.LocalRules.ALL){ // every set by itself: its own decision, its own option, its own entry check
                var dec=scalper.decideByRules(in,rules);if(dec==null||!dec.take())continue;
                var l=new Look(k,sym,snap,list,meta,java.util.concurrent.CompletableFuture.completedFuture(dec),"rule sets",minsLeft,now);String no=entryProblem(l,dec,rules.oldPremium());ruleStops.said(rules,no,now);
                if(no==null)wishes.add(new com.marketai.strategy.RuleTrials.Wish(rules,dec,com.marketai.strategy.ScalpFamily.of(dec,snap,rules.oldBreaks())));
            }
            if(!wishes.isEmpty()){
                var mine=java.util.stream.Stream.concat(shadow.openTrades().stream(),shadow.closedAll().stream()).filter(x->k.equals(x.underlyingKey)).toList();
                for(var b:com.marketai.strategy.RuleTrials.purchases(wishes,(rules,put)->com.marketai.strategy.RuleTrials.busy(mine,rules,put,today,RULE_TRADES))){
                    var l=new Look(k,sym,snap,list,meta,java.util.concurrent.CompletableFuture.completedFuture(b.dec()),"rule sets",minsLeft,now);optionReady(b.dec(),list);
                    var facts=new LinkedHashMap<String,Double>(b.facts());facts.put(com.marketai.strategy.RuleTrials.CANDLE,(double)(now.getEpochSecond()/60));
                    synchronized(this){if(testPaper(l,b.dec(),cfg,today,Instant.now(),name,com.marketai.strategy.RuleTrials.VERSION,"Rule sets",b.kind())==null){shadow.factsLast(facts);if(b.wants(com.marketai.ai.LocalRules.NOW))shadow.exitTrialsLast();}}
                }
            }
            health.ok("Rule tests",0);own(o->o.round(OWN_RULES,now));
        }catch(RuntimeException e){health.fail("Rule tests",sym,"looking at a candle",e);}
    }

    /** The entry checks that need no order: levels, kind of trade, option side, the picture and the option's own move. Null when the trade may go on. */
    private String entryProblem(Look l,com.marketai.ai.ScalpAi.Decision dec){return entryProblem(l,dec,false);}
    /** before: the entry check of local-v3, for rules that were made under it. A rule on trial is judged by its own check, never by one that came later. */
    private String entryProblem(Look l,com.marketai.ai.ScalpAi.Decision dec,boolean before){
        var snap=l.snap();var list=l.list();
        var ids=new HashSet<String>();for(int i=1;i<=list.size();i++)ids.add("c"+i);
        String bad=com.marketai.ai.ScalpAi.invalid(dec,snap.spot(),snap.range1(),ids,scalper.minConfidence());
        if(bad==null&&dec.put()&&!scalper.puts())bad="puts are switched off";
        if(bad==null&&com.marketai.ai.ScalpAi.RECLAIM.equals(dec.setup())){
            if(!scalper.reclaim())bad="reclaim calls are switched off";
            else if(!Boolean.TRUE.equals(snap.data().get("failedBreakdownBelow")))bad="reclaim needs a failed breakdown below the 20-minute low, and the data shows none";
        }
        if(bad==null&&com.marketai.ai.ScalpAi.REJECTION.equals(dec.setup())){
            if(!scalper.rejection())bad="rejection puts are switched off";
            else if(!Boolean.TRUE.equals(snap.data().get("failedBreakoutAbove")))bad="a rejection put needs a failed breakout above the 20-minute high, and the data shows none";
        }
        if(bad==null&&dec.optionId().length()>1){try{int ix=Integer.parseInt(dec.optionId().substring(1))-1;if(ix>=0&&ix<list.size()&&!(dec.put()?"PE":"CE").equalsIgnoreCase(list.get(ix).type()))bad="the chosen option is a "+list.get(ix).type()+" but the decision is "+(dec.put()?"BUY_PUT":"BUY_CALL");}catch(NumberFormatException ignored){}}
        if(bad==null){var c=chosenOption(dec,list);var move=premiumMove(c,list,Instant.now());bad=before?com.marketai.strategy.ScalpEntryValidator.checkBefore(dec,snap,move):aiTrader.local()?com.marketai.strategy.ScalpEntryValidator.check(dec,snap,move,premiumMove1(c,Instant.now())):com.marketai.strategy.ScalpEntryValidator.check(dec,snap,move);} // the same rule that chose the option
        return bad;
    }
    // ------------------------------------------------------------------ the local scalper (Java rules, paper only)
    private final com.marketai.ai.MarketAnomalyGuard anomalies=new com.marketai.ai.MarketAnomalyGuard();
    /** What stopped or worried the local scalper today, for the dashboard. */
    public Map<String,Object> localHealth(){var m=new LinkedHashMap<String,Object>();m.put("warnings",anomalies==null?List.of():anomalies.recent());m.put("orders",orderQuality==null?Map.of():orderQuality.status());m.put("comparison",com.marketai.strategy.AgentScore.compare(shadow.closedAll(),shadow.openTrades()));var ft=com.marketai.flow.FlowScalper.compare(shadow.closedAll(),shadow.openTrades(),scalper.version());ft.put("today",flowStats().today(Instant.now()));ft.put("quality",flowBoard==null?List.of():flowBoard.quality(Instant.now()));ft.put("paperNetRR",paperNetRR());ft.put("feed",flowBoard==null?Map.of():flowBoard.feed(Instant.now()));ft.put("rules",flowRules());String cid=flowBoard==null?null:com.marketai.flow.FlowConfigs.name(flowSettings());ft.put("config",cid);ft.put("configs",flowConfigs().view());ft.put("records",com.marketai.flow.FlowResearch.records(shadow.closedAll(),shadow.archived()));ft.put("idle",flowIdle);ft.put("fill",Map.of("depthMs",fillLimits.maxDepthMs(),"skewMs",fillLimits.maxSkewMs(),"delayMs",fillLimits.maxDelayMs(),"levels",fillLimits.levels(),"slipPct",fillLimits.maxSlipPct()));ft.put("exposure",flowExposure());ft.put("research",com.marketai.flow.FlowResearch.report(shadow.closedAll(),cid));ft.put("tradeWarnings",Map.copyOf(researchWarnings));if(localLearning!=null)ft.put("modelDrift",localLearning.flowDriftStatus());m.put("flowTest",ft);m.put("scalpers",scalpersNow(Instant.now()));var closedNow=shadow.closedAll();var trial=com.marketai.strategy.RuleTrials.report(closedNow);trial.put("today",ruleStops==null?List.of():ruleStops.view(Instant.now()));m.put("ruleTrial",trial);m.put("exitTrial",com.marketai.strategy.ExitTrials.report(closedNow));m.put("runHealth",health.view(Instant.now(),com.marketai.audit.Candles.isSession(Instant.now())));if(lessons!=null){m.put("lessonGroups",lessons.allFilters());m.put("lessonCompare",lessons.compared());m.put("lessonLimits",lessons.limits());}return m;}
    /** What the open paper trades have at stake, for every strategy by itself and for all together. Only money tied up and money at risk are added: results of tests that hold the same option at the same time are never added up. */
    private Map<String,Object> flowExposure(){return com.marketai.flow.FlowResearch.exposure(shadow.openTrades(),paper.capital(),paperLimits==null?null:paperLimits.capital());}
    /** Every order-flow rule with its own finished paper trades under the settings in force. */
    private List<Map<String,Object>> flowRules(){
        var closed=shadow.closedAll();var out=new ArrayList<Map<String,Object>>();String cid=flowBoard==null?null:com.marketai.flow.FlowConfigs.name(flowSettings());
        for(var rule:com.marketai.flow.FlowRule.values()){
            String v=rule.version==null?scalper.version():rule.version;var mine=closed.stream().filter(x->rule.strategy().equals(x.strategy)&&v.equals(x.version)&&Objects.equals(cid,x.configId)&&com.marketai.strategy.ShadowTracker.verified(x)&&!com.marketai.strategy.ShadowTracker.overBudget(x)&&com.marketai.strategy.ShadowTracker.netInr(x)!=null).toList();
            double net=0,r=0;int won=0;for(var x:mine){double i=com.marketai.strategy.ShadowTracker.netInr(x);net+=i;r+=com.marketai.strategy.ShadowTracker.netR(x);if(i>0)won++;}
            var m=new LinkedHashMap<String,Object>();m.put("rule",rule.label);m.put("version",v);m.put("trades",mine.size());m.put("won",won);m.put("netInr",net);m.put("meanR",mine.isEmpty()?null:r/mine.size());m.put("open",shadow.openTrades().stream().filter(x->rule.strategy().equals(x.strategy)).count());out.add(m);
        }
        return out;
    }
    /** The kept days of the order-flow counts. */
    @GetMapping("/flow-history") public Map<String,Object> flowHistory(@RequestParam(name="days",defaultValue="7") int days){return flowStats().history(days,Instant.now());}
    /** What each scalper waits for and what it last decided today, for the first screen. The normal scalper's decisions are in the skip list already. Read only. */
    private List<Map<String,Object>> scalpersNow(Instant now){
        var out=new ArrayList<Map<String,Object>>();var day=com.marketai.audit.Candles.day(now);
        java.util.function.Function<com.marketai.strategy.PendingSetups,List<Map<String,Object>>> open=p->p==null?List.of():p.view().stream().filter(w->"WAITING".equals(w.get("status"))&&Instant.parse(String.valueOf(w.get("until"))).isAfter(now)).toList();
        var normal=new LinkedHashMap<String,Object>();normal.put("id","NORMAL");normal.put("waiting",open.apply(pendingSetups));out.add(normal);
        var flow=new LinkedHashMap<String,Object>();flow.put("id","FLOW");flow.put("waiting",open.apply(flowPending));var said=flowStats().today(now);if(said.get("last")!=null){flow.put("last",said.get("last"));flow.put("at",said.get("lastAt"));}out.add(flow);
        for(String kind:List.of(com.marketai.signal.SignalDesk.VWAP,com.marketai.signal.SignalDesk.EMA,com.marketai.signal.SignalDesk.CROSS)){
            var m=new LinkedHashMap<String,Object>();m.put("id",kind);m.put("waiting",List.of());
            if(signalDesk!=null)signalDesk.outcomes().stream().filter(o->kind.equals(o.idea().kind())&&day.equals(com.marketai.audit.Candles.day(o.at()))).max(Comparator.comparing(o->o.at())).ifPresent(o->{m.put("at",o.at().toString());m.put("symbol",o.symbol());m.put("setup",o.idea().setup());m.put("put",o.idea().put());m.put("notTaken",o.notTaken());});
            out.add(m);
        }
        return out;
    }
    /** A skip with a setup is followed as if it had been traded. A skip without one is stored only every tenth minute, otherwise 900 empty looks a day push the useful ones out. */
    private void localSkip(Look l,com.marketai.ai.ScalpAi.Decision dec){
        if(Double.isFinite(dec.stop())&&Double.isFinite(dec.target()))recordSetup(l,dec,"SKIP",dec.skipCode());
        else if(com.marketai.audit.Candles.minuteOfDay(l.at())%10==0)recordLook(l.k(),l.sym(),l.snap(),"SKIP",dec.skipCode(),dec.reason(),l.minutesLeft(),l.at(),l.list());
        scalper.note(l.sym()+" skipped: "+(dec.reason()==null?"":dec.reason().length()>90?dec.reason().substring(0,90)+"…":dec.reason()));
    }
    private void recordSetup(Look l,com.marketai.ai.ScalpAi.Decision dec,String decision,String code){
        try{
            if(skipTracker==null)return;
            var k=lookOf(l.k(),l.sym(),l.snap(),decision,code,dec.reason(),l.minutesLeft(),l.at());
            var c=chosenOption(dec,l.list());
            com.marketai.strategy.SkipTracker.simulateSetup(k,dec.put(),c==null?null:c.key(),c==null?0:c.ask(),c==null?0:c.delta(),c==null?0:c.lotSize(),dec.stop(),dec.target(),dec.timeStopMinutes(),
                com.marketai.strategy.ScalpFamily.of(dec,l.snap()),scalper.version(),localFactsOf(l.k(),dec,l.snap(),c,l.list(),l.snap().spot()));
            if("LOW_ROOM".equals(code))k.room=com.marketai.ai.LocalStrategySelector.room(l.snap().data(),dec.put(),dec.family(),dec.stop()); // the numbers behind the refusal; the rule itself is unchanged
            skipTracker.record(k);
        }catch(RuntimeException ignored){}
    }
    /** The numbers a model may learn from: the shared entry facts plus the local ones (LocalLearning.EXTRA). */
    private Map<String,Double> localFactsOf(String k,com.marketai.ai.ScalpAi.Decision dec,com.marketai.strategy.ScalpIndicators.Snap snap,com.marketai.strategy.OptionPicker.Candidate c,List<com.marketai.strategy.OptionPicker.Candidate> list,double spot){
        Instant now=Instant.now();var today=com.marketai.audit.Candles.day(now);
        var m=com.marketai.strategy.ScalpFamily.facts(dec,snap,spot,premiumMove(c,list,now),scalpTook==null?null:scalpTook.get(k));
        int s=dec.put()?-1:1;var d=snap.data();
        java.util.function.BiConsumer<String,Object> put=(name,v)->{if(v instanceof Number n&&Double.isFinite(n.doubleValue()))m.put(name,n.doubleValue());};
        put.accept("vwapDistance",d.get("priceVsVwapInRanges") instanceof Number n?s*n.doubleValue():null);
        put.accept("emaSlope",d.get("ema9SlopeRanges5bars") instanceof Number n?s*n.doubleValue():null);
        put.accept("minuteOfDay",com.marketai.audit.Candles.minuteOfDay(now));put.accept("ruleScore",dec.confidence()*100);
        if(c!=null){
            put.accept("spreadPct",(c.ask()-c.bid())/c.ask()*100);put.accept("premium1m",premiumMove1(c,now));
            var q=ticks.fresh(c.key());if(q!=null&&c.lotSize()>0){put.accept("depthLots",(double)q.askQty()/c.lotSize());put.accept("volumeLots",(double)q.volume()/c.lotSize());}
            if(c.expiry()!=null)put.accept("daysToExpiry",java.time.temporal.ChronoUnit.DAYS.between(today,c.expiry()));
        }
        Double iv=indexIv(list);if(iv!=null&&ivHistory!=null)put.accept("ivPercentile",ivHistory.percentile(k,today,iv));
        m.putAll(flowFacts(k,dec.put(),spot,snap.range1(),c==null?null:c.key()));
        return m;
    }
    /** Order flow (index futures, heavy shares, buy and sell zones): written on trades and shown with suggestions. It never allows, blocks or changes a trade. */
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.flow.FlowBoard flowBoard;
    private Map<String,Double> flowFacts(String k,boolean put,double spot,Object range1,String optionKey){
        if(flowBoard==null)return Map.of();
        try{return flowBoard.scalpFacts(k,put,spot,range1 instanceof Number n?n.doubleValue():0,optionKey,Instant.now());}catch(RuntimeException e){return Map.of();}
    }
    private Map<String,Double> labContext(String k,boolean put){if(signalDesk==null)return Map.of();try{return signalDesk.context(k,put,Instant.now());}catch(RuntimeException e){return Map.of();}}
    private String flowText(String k,boolean up){
        if(flowBoard==null||k==null)return"";
        try{String t=flowBoard.sentence(k,up,Instant.now());return t.isEmpty()?"":" | "+t;}catch(RuntimeException e){return"";}
    }
    private com.marketai.ai.LocalLearning.Prediction estimate(Map<String,Double> facts,String sym,boolean put,Object regime,String family){return localLearning==null?null:localLearning.estimate(facts,sym,put?"PE":"CE",String.valueOf(regime),family);}
    /** Writes the rule score and, separately, the model's estimate on the trade just followed. */
    private void localTags(com.marketai.ai.ScalpAi.Decision dec,com.marketai.strategy.ScalpIndicators.Snap snap,Map<String,Double> facts,String sym,String family){
        shadow.lessonLast(lessonFor(sym,dec,snap).level().ordinal());
        if(!aiTrader.local())return;
        var p=estimate(facts,sym,dec.put(),snap.data().get("regime"),family);
        shadow.scoresLast(dec.confidence()*100,p==null?null:p.probability(),p==null?null:p.expectedR(),p==null?null:p.version());
        if(p!=null)aiTrader.log("LOCAL_ML",sym,com.marketai.ai.CrossIndexRanker.modelApproves(p.expectedR())?"Model agrees":"Model disagrees",String.format(java.util.Locale.ROOT,"chance %.0f%%, expected result %.2f of the risk, model %s%s",p.probability()*100,p.expectedR(),p.version(),p.expectedR()>0?"":"; followed on paper only to collect data"));
        if(aiTrader.hybrid()&&compareIdOf.get(sym)!=null)shadow.pairLast(compareIdOf.get(sym));
    }
    // Claude's answer on the same snapshot (HYBRID with the comparison on), followed on paper next to the local result
    private record CompareCtx(String k,String sym,com.marketai.strategy.ScalpIndicators.Snap snap,List<com.marketai.strategy.OptionPicker.Candidate> list,Map<String,com.marketai.domain.OptionInstrument> meta,long generation,Instant asked){}
    private final Map<String,CompareCtx> compareCtx=java.util.Collections.synchronizedMap(new LinkedHashMap<>(){protected boolean removeEldestEntry(Map.Entry<String,CompareCtx> e){return size()>30;}});
    private final Map<String,String> compareIdOf=new java.util.concurrent.ConcurrentHashMap<>();
    private void rememberCompare(String id,CompareCtx c){compareCtx.put(id,c);compareIdOf.put(c.sym(),id);scalper.onComparison(this::trackComparison);}
    private synchronized void trackComparison(String id,com.marketai.ai.ScalpAi.Decision dec){
        var x=compareCtx.remove(id);if(x==null||dec==null||x.generation()!=aiTrader.brainChanges()||!aiTrader.hybrid()||aiTrader.mode()==com.marketai.ai.AiTrader.Mode.OFF||Instant.now().isAfter(x.asked().plusSeconds(scalper.answerSeconds())))return;
        if(!dec.take()){shadow.pairSkipped(id);return;}
        var cfg=strategy.config();var c=chosenOption(dec,x.list());var it=ticks.fresh(x.k());var q=c==null?null:ticks.fresh(c.key());
        if(it==null||q==null||q.bid().signum()<=0)return;
        double spot=it.ltp().doubleValue();if(com.marketai.ai.ScalpAi.invalid(dec,spot,x.snap().range1(),Set.of(dec.optionId()),0,paperNetRR())!=null){shadow.pairSkipped(id);return;}
        c=new com.marketai.strategy.OptionPicker.Candidate(c.key(),c.symbol(),c.type(),c.expiry(),c.strike(),c.lotSize(),q.bid().doubleValue(),q.ask().doubleValue(),c.delta(),c.openInterest());
        var now=Instant.now();var inst=x.meta().get(c.key());double tick=inst==null||inst.tickSize()==null?0.05:inst.tickSize().doubleValue();
        var sig=new com.marketai.strategy.OrbSetup.Signal(true,dec.put()?com.marketai.strategy.OrbSetup.Dir.PE:com.marketai.strategy.OrbSetup.Dir.CE,"Claude comparison",spot,0,0,x.snap().range1(),spot,dec.stop(),dec.target(),Math.abs(spot-dec.stop()),now,now.plusSeconds(120),dec.confidence());
        var plan=com.marketai.strategy.TradePlanner.plan(sig,c,tick,paper.capital(),paper.riskAvailable(),cfg.stopBuffer,dec.timeStopMinutes(),cfg.squareOffMinute,now);
        if(scalpPlanProblem(plan,q.bidQty(),q.askQty())!=null)return;
        shadow.track(java.util.UUID.randomUUID(),c.symbol(),plan.optionKey(),x.k(),x.sym(),plan,com.marketai.ai.AiTrader.COMPARE);shadow.pairLast(id);
    }

    /** Liquidity for the AI scalper's option list: traded today at least the minimum quantity and both sides of the book have quantity. */
    private boolean scalpLiquid(com.marketai.strategy.OptionPicker.Candidate c){
        var t=ticks.fresh(c.key());
        return t!=null&&t.volume()>=scalper.minOptionVolume()&&t.bidQty()>0&&t.askQty()>0;
    }

    private final Map<String,Double> scalpTook=new java.util.concurrent.ConcurrentHashMap<>(); // seconds the last answer took, per index
    /** The first look that is answered, or the oldest one once its time is up. */
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.ai.LocalLearning localLearning;
    /** The best of the looks that passed the entry checks; when none did, simply the first. */
    /** What a losing group costs in the comparison of the indices, long before anything is blocked. */
    static final double PENALTY_POINTS=10,PENALTY_R=0.1;
    private com.marketai.crew.LessonRules.Verdict lessonFor(String sym,com.marketai.ai.ScalpAi.Decision d,com.marketai.strategy.ScalpIndicators.Snap snap){
        try{if(lessons!=null&&d!=null)return lessons.scalper(scalper.version(),sym,d.put()?"PE":"CE",com.marketai.strategy.ScalpFamily.of(d,snap),String.valueOf(snap.data().get("regime")),Instant.now());}catch(RuntimeException e){health.fail("Lessons",sym,"asking for a lesson",e);}
        return new com.marketai.crew.LessonRules.Verdict(com.marketai.crew.LessonRules.Level.NONE,null,null);
    }
    private Look bestLocal(List<Look> open){
        var all=new ArrayList<com.marketai.ai.CrossIndexRanker.Candidate>();
        for(var l:open){
            com.marketai.ai.ScalpAi.Decision d=null;try{d=l.answer().get();}catch(Exception ignored){}
            String no=d==null?"no answer":!d.take()?"skip":entryProblem(l,d);
            long mlStart=System.nanoTime();var p=no!=null?null:estimate(localFactsOf(l.k(),d,l.snap(),chosenOption(d,l.list()),l.list(),l.snap().spot()),l.sym(),d.put(),l.snap().data().get("regime"),com.marketai.strategy.ScalpFamily.of(d,l.snap()));
            if(no==null){long hStart=System.nanoTime();var lv=lessonFor(l.sym(),d,l.snap());agentEvent(l.sym(),l.at(),"Performance context","",lv.level()==com.marketai.crew.LessonRules.Level.BLOCK?"INFO":lv.level()==com.marketai.crew.LessonRules.Level.PENALTY?"INFO":"PASS",lv.level()+" | "+lv.reason()+" | block applies to live; penalties affect rank",(System.nanoTime()-hStart)/1e6);agentEvent(l.sym(),l.at(),"ML estimate","",p==null?"UNAVAILABLE":"INFO",p==null?"No eligible approved prediction; deterministic ranking": "Model "+p.version()+" | p="+p.probability()+" | expected R="+p.expectedR()+" | advisory ranking",(System.nanoTime()-mlStart)/1e6);}
            all.add(new com.marketai.ai.CrossIndexRanker.Candidate(l.sym(),no,(d==null?0:d.confidence()*100)-(no==null&&lessonFor(l.sym(),d,l.snap()).level()==com.marketai.crew.LessonRules.Level.PENALTY?PENALTY_POINTS:0),p==null?null:p.expectedR()-(lessonFor(l.sym(),d,l.snap()).level()==com.marketai.crew.LessonRules.Level.PENALTY?PENALTY_R:0)));
        }
        var best=com.marketai.ai.CrossIndexRanker.rank(all);
        return best.isEmpty()?open.get(0):open.stream().filter(l->l.sym().equals(best.get(0).symbol())).findFirst().orElse(open.get(0));
    }
    private Look nextAnswer(List<Look> open) throws InterruptedException{
        while(true){
            if(aiTrader.local()){
                if(open.stream().allMatch(l->l.answer().isDone()))return bestLocal(open);
                for(var l:open)if(Instant.now().isAfter(l.at().plusSeconds(scalper.answerSeconds())))return l;
                Thread.sleep(10);continue;
            }
            for(var l:open)if(l.answer().isDone())return l;
            for(var l:open)if(Instant.now().isAfter(l.at().plusSeconds(scalper.answerSeconds())))return l;
            Thread.sleep(50);
        }
    }
    private final Map<String,Long> scalpOi0=new HashMap<>(); // option key -> open interest when first seen today
    private final Map<String,ArrayDeque<double[]>> scalpPrem=new HashMap<>(); // option key -> (epoch second, mid premium) every 20 s
    private java.time.LocalDate scalpDay;
    private void sampleScalpOptions(List<com.marketai.strategy.OptionPicker.Candidate> list,Instant now,java.time.LocalDate today){
        if(!today.equals(scalpDay)){scalpDay=today;if(anomalies!=null)anomalies.newDay();scalpOi0.clear();scalpPrem.clear();scalpSeen.clear();}
        for(var c:list){
            var t=ticks.fresh(c.key());if(t==null)continue;
            scalpOi0.putIfAbsent(c.key(),t.openInterest());
            double dl=Math.abs(c.delta());if(dl<0.25||dl>0.85||!(c.bid()>0))continue;
            var q=scalpPrem.computeIfAbsent(c.key(),x->new ArrayDeque<>());
            if(q.isEmpty()||now.getEpochSecond()-(long)q.peekLast()[0]>=20){q.addLast(new double[]{now.getEpochSecond(),(c.bid()+c.ask())/2});while(q.size()>40)q.removeFirst();}
        }
    }
    /** Facts about one option for the AI: traded volume, depth, IV, open-interest change since first seen, and how the premium moved over about 5 minutes. */
    private Map<String,Object> scalpExtra(com.marketai.strategy.OptionPicker.Candidate c,Instant now){
        var m=new LinkedHashMap<String,Object>();
        var t=ticks.fresh(c.key());
        if(t!=null){
            m.put("volumeToday",t.volume());m.put("bidQty",t.bidQty());m.put("askQty",t.askQty());m.put("openInterest",t.openInterest());
            if(t.iv()!=null&&t.iv().signum()>0)m.put("iv",r2(t.iv().doubleValue()));
            Long oi0=scalpOi0.get(c.key());
            if(oi0!=null&&oi0>0)m.put("oiChangeSinceFirstSeenTodayPct",r2((t.openInterest()-oi0)*100.0/oi0));
        }
        var mv=premiumMove(c,now);
        if(mv!=null)m.put("premiumChangeLast5mPct",r2(mv));
        if(aiTrader.local()){
            var one=premiumMove1(c,now);if(one!=null)m.put("premiumChangeLast1mPct",r2(one));
            if(t!=null&&anomalies!=null&&t.ask().signum()>0)m.put("spreadJumped",anomalies.spreadJumped(c.key(),(t.ask().doubleValue()-t.bid().doubleValue())/t.ask().doubleValue()*100));
        }
        return m;
    }
    /** The same over about one minute (a sample 45 to 80 seconds old), or null. */
    private Double premiumMove1(com.marketai.strategy.OptionPicker.Candidate c,Instant now){
        var q=c==null?null:scalpPrem.get(c.key());var t=c==null?null:ticks.fresh(c.key());
        if(q==null||t==null||t.bid().signum()<=0||t.ask().compareTo(t.bid())<0)return null;
        double[] ref=null;for(var s:q){double age=now.getEpochSecond()-s[0];if(age>=45&&age<=80&&(ref==null||Math.abs(age-60)<Math.abs(now.getEpochSecond()-ref[0]-60)))ref=s;}
        return ref==null||!(ref[1]>0)?null:((t.bid().doubleValue()+t.ask().doubleValue())/2/ref[1]-1)*100;
    }
    /** Percent move of this option's mid price over about 5 minutes (a sample 4 to 7 minutes old), or null when there is no sample that age. */
    private Double premiumMove(com.marketai.strategy.OptionPicker.Candidate c,Instant now){
        var q=c==null?null:scalpPrem.get(c.key());if(q==null)return null;
        double[] ref=null;for(var s:q){double age=now.getEpochSecond()-s[0];if(age>=240&&age<=420&&(ref==null||Math.abs(age-300)<Math.abs(now.getEpochSecond()-ref[0]-300)))ref=s;}
        var t=ticks.fresh(c.key());double mid=t!=null&&t.bid().signum()>0?(t.bid().doubleValue()+t.ask().doubleValue())/2:(c.bid()+c.ask())/2;
        return ref==null||!(ref[1]>0)?null:(mid-ref[1])/ref[1]*100;
    }
    /** The same, but an option that only just came near the money borrows the move of the nearest strike of its own type that has a history. */
    private Double premiumMove(com.marketai.strategy.OptionPicker.Candidate c,List<com.marketai.strategy.OptionPicker.Candidate> list,Instant now){
        if(c==null)return null;
        var own=premiumMove(c,now);if(own!=null)return own;
        return list.stream().filter(o->o.type().equalsIgnoreCase(c.type())).sorted(Comparator.comparingDouble(o->Math.abs(o.strike()-c.strike()))).map(o->premiumMove(o,now)).filter(Objects::nonNull).findFirst().orElse(null);
    }
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.strategy.IvHistory ivHistory;
    private com.marketai.strategy.OptionRank.Greeks greeksOf(String key){var g=ticks.greeks(key);return g==null?null:new com.marketai.strategy.OptionRank.Greeks(g.theta(),g.gamma(),g.vega());}
    private Double ivOf(com.marketai.strategy.OptionPicker.Candidate c){var t=ticks.fresh(c.key());return t==null||t.iv()==null||t.iv().signum()<=0?null:t.iv().doubleValue();}
    private Double thetaOf(com.marketai.strategy.OptionPicker.Candidate c){var g=greeksOf(c.key());return g==null||g.theta()==0?null:Math.abs(g.theta())/375;}
    /** The index's volatility now: the mean of the call and the put nearest the money, or null. */
    private Double indexIv(List<com.marketai.strategy.OptionPicker.Candidate> list){
        double sum=0;int n=0;
        for(String t:List.of("CE","PE")){var iv=list.stream().filter(c->t.equalsIgnoreCase(c.type())).sorted(Comparator.comparingDouble(c->Math.abs(Math.abs(c.delta())-0.5))).map(this::ivOf).filter(Objects::nonNull).findFirst().orElse(null);if(iv!=null){sum+=iv;n++;}}
        return n==0?null:sum/n;
    }
    /** The option the AI chose, or the first of the right type when it named none. */
    private record RemoteRisk(double capital,double loss,int trades,boolean blocked){}
    private RemoteRisk remoteRisk(Instant now){
        if(intelligenceLimits==null)return new RemoteRisk(0,0,0,true);
        var day=com.marketai.audit.Candles.day(now);double net=0;int count=0;boolean unknown=false;
        var all=new LinkedHashMap<UUID,com.marketai.strategy.ShadowTracker.Shadow>();for(var s:shadow.startedOn(day))all.put(s.id,s);for(var s:shadow.closedAll())all.put(s.id,s);for(var s:shadow.openTrades())all.put(s.id,s);
        for(var s:all.values()){
            if(!com.marketai.ai.AiTrader.SCALP.equals(s.strategy)||com.marketai.strategy.ShadowTracker.overBudget(s)||s.created==null)continue;
            if(com.marketai.audit.Candles.day(s.created).equals(day))count++;
            if(s.holding()){unknown=true;continue;} // no new paid look while a correlated main position remains open
            if(s.actualExitAt==null){if(com.marketai.audit.Candles.day(s.created).equals(day))unknown=true;continue;}
            if(com.marketai.audit.Candles.day(s.actualExitAt).equals(day)){if(!s.asTradedKnown||!Double.isFinite(s.asTradedPnlInr)||s.exitStale)unknown=true;else net+=Math.min(0,s.asTradedPnlInr);}
        }
        return new RemoteRisk(Math.min(paper.freeCapital(),intelligenceLimits.capital()),Math.min(paper.riskAvailable(),intelligenceLimits.loss()+net),count,unknown||count>=intelligenceLimits.trades());
    }
    private boolean remoteIndexAllowed(Instant now){if(!running||aiTrader.local()||aiTrader.mode()!=com.marketai.ai.AiTrader.Mode.SHADOW||!paper.remotePaperAllowed()||!com.marketai.audit.Candles.isSession(now))return false;var cfg=strategy.config();int min=com.marketai.audit.Candles.minuteOfDay(now);if(min<cfg.scalp.startMinute()||min>cfg.scalp.latestEntryMinute())return false;var r=remoteRisk(now);return !r.blocked()&&r.capital()>0&&r.loss()>0;}
    private boolean remotePlanFits(com.marketai.strategy.TradePlanner.Plan p,Instant now){if(!p.ok()||!remoteIndexAllowed(now))return false;var r=remoteRisk(now);double loss=(p.entry()-p.premiumStop())*p.quantity()+com.marketai.audit.CostModel.forKey(p.optionKey()).roundTrip(p.entry(),p.premiumStop(),p.quantity());return Double.isFinite(loss)&&loss>0&&loss<=r.loss()&&p.entry()*p.quantity()<=r.capital();}
    private String remoteCandidateProblem(String k,com.marketai.strategy.ScalpIndicators.Snap snap,com.marketai.ai.ScalpAi.Decision dec,List<com.marketai.strategy.OptionPicker.Candidate> list,Map<String,com.marketai.domain.OptionInstrument> meta,com.marketai.strategy.StrategyConfig cfg,Instant now){
        if(dec==null||!dec.take())return "no technical TAKE";
        var c=chosenOption(dec,list);var it=ticks.fresh(k);var q=c==null?null:ticks.fresh(c.key());if(c==null||it==null||q==null||q.bid().signum()<=0||q.ask().compareTo(q.bid())<0||premiumMove(c,now)==null)return "fresh index/option evidence unavailable";
        if(!Objects.equals(c.type(),dec.put()?"PE":"CE"))return "option direction mismatch";
        var inst=meta.get(c.key());if(inst==null)return "contract details unavailable";
        double spot=it.ltp().doubleValue(),bid=q.bid().doubleValue(),ask=q.ask().doubleValue();if((ask-bid)/ask*100>cfg.maxSpreadPct||Math.abs(spot-snap.spot())>0.35*snap.range1())return "spread or price moved";
        var fresh=new com.marketai.strategy.OptionPicker.Candidate(c.key(),c.symbol(),c.type(),c.expiry(),c.strike(),c.lotSize(),bid,ask,c.delta(),c.openInterest());
        var sig=new com.marketai.strategy.OrbSetup.Signal(true,dec.put()?com.marketai.strategy.OrbSetup.Dir.PE:com.marketai.strategy.OrbSetup.Dir.CE,"Preflight",spot,0,0,snap.range1(),spot,dec.stop(),dec.target(),Math.abs(spot-dec.stop()),now,now.plusSeconds(120),dec.confidence());
        var r=remoteRisk(now);var plan=com.marketai.strategy.TradePlanner.plan(sig,fresh,inst.tickSize()==null?.05:inst.tickSize().doubleValue(),r.capital(),r.loss(),cfg.stopBuffer,dec.timeStopMinutes(),cfg.squareOffMinute,now);
        if(!remotePlanFits(plan,now))return "capital or net risk";
        var moment=com.marketai.market.Moment.of(q,ticks.lastLadder(c.key()),now,fillLimits.maxDepthMs(),fillLimits.maxSkewMs());if(moment.problem()!=null)return moment.problem();
        return scalpPlanProblem(plan,q.bidQty(),q.askQty());
    }
    private static com.marketai.strategy.OptionPicker.Candidate chosenOption(com.marketai.ai.ScalpAi.Decision dec,List<com.marketai.strategy.OptionPicker.Candidate> list){
        String want=dec.put()?"PE":"CE";
        try{if(dec.optionId().length()>1){int i=Integer.parseInt(dec.optionId().substring(1))-1;if(i>=0&&i<list.size()&&want.equalsIgnoreCase(list.get(i).type()))return list.get(i);}}catch(NumberFormatException ignored){}
        return list.stream().filter(c->want.equalsIgnoreCase(c.type())).findFirst().orElse(null);
    }

    /** The AI scalper's open paper or live positions: symbol, instrument key and minutes open. */
    private List<Map<String,Object>> openScalps(Instant now){
        var out=new ArrayList<Map<String,Object>>();
        for(var s:shadow.openTrades()){
            if(s.strategy==null||!s.strategy.startsWith(com.marketai.ai.AiTrader.SCALP)||!s.holding())continue; // sold already = the place is free again
            var m=new LinkedHashMap<String,Object>();m.put("symbol",s.underlyingSymbol);m.put("key",s.underlyingKey);
            m.put("minutesOpen",s.created==null?0:java.time.Duration.between(s.created,now).toMinutes());
            out.add(m);
        }
        return out;
    }

    /** The AI scalper's own last 10 closed scalps and how they ended, so it can learn. */
    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> scalpMemory(){
        var out=new ArrayList<Map<String,Object>>();
        try{
            var recent=(List<com.marketai.strategy.ShadowTracker.Shadow>)shadow.stats().get("recent");
            for(var x:recent){
                if(out.size()>=10)break;
                if(x.strategy==null||!x.strategy.startsWith(com.marketai.ai.AiTrader.SCALP)||!"CLOSED".equals(x.status)||"Not observed".equals(x.outcome)||!Objects.equals(x.version,scalper.version()))continue;
                var m=new LinkedHashMap<String,Object>();
                m.put("when",x.created==null?"":x.created.atZone(com.marketai.audit.Candles.IST).toLocalTime().withNano(0).toString());
                m.put("underlying",x.underlyingSymbol);m.put("result",x.outcome);m.put("r",r2(x.r));
                var money=com.marketai.strategy.ShadowTracker.netInr(x);if(money!=null)m.put("rupeesAfterCharges",Math.round(money));if(x.rightAfterStop)m.put("reachedTargetAfterTheStop",true);
                out.add(m);
            }
        }catch(RuntimeException ignored){}
        return out;
    }

    /** Null when the trade was ordered or is followed on paper, otherwise why nothing was bought. */
    private String executeScalp(String k,String sym,com.marketai.strategy.ScalpIndicators.Snap snap,com.marketai.ai.ScalpAi.Decision dec,List<com.marketai.strategy.OptionPicker.Candidate> list,
                              Map<String,com.marketai.domain.OptionInstrument> meta,com.marketai.strategy.StrategyConfig cfg,java.time.LocalDate today,Instant now,String ev,Look original){
        if(!aiTrader.local()&&!remoteIndexAllowed(now))return "Main paper risk, emergency or mode blocks entry";
        if(!several()&&shadow.otherIndexOpen(k)){aiTrader.log("SCALP",sym,"Waits","A trade on another index is open; the indices move together");scalper.note(sym+": waits, another index trade is open");return "another index trade is open; the indices move together";}
        int idx=0;
        if(dec.optionId().length()>1){try{idx=Integer.parseInt(dec.optionId().substring(1))-1;}catch(NumberFormatException ignored){}}
        var cand=list.get(Math.max(0,Math.min(idx,list.size()-1)));
        String wantType=dec.put()?"PE":"CE";
        if(!wantType.equalsIgnoreCase(cand.type())){ // no (or a mismatching) option id: take the first option of the right type
            var alt=list.stream().filter(c->wantType.equalsIgnoreCase(c.type())).findFirst();
            if(alt.isEmpty()){aiTrader.log("SCALP",sym,"Not sized","No "+wantType+" option in the list");return "no suitable option";}
            cand=alt.get();
        }
        String kind=dec.put()?"put":"call";
        boolean late=!cfg.realScalpHours(com.marketai.audit.Candles.minuteOfDay(Instant.now()));int squareOff=late?cfg.scalpPaperClose:cfg.squareOffMinute;
        var started=new ArrayList<>(snap.events());if(ev!=null&&ev.startsWith("the level "))started.add("a level it waited for");if(started.isEmpty())started.add("a routine look, no event");
        // Claude needed some seconds: price the trade on what the index and the option cost NOW, and check the plan again on that price
        var it=ticks.fresh(k);var oq=ticks.fresh(cand.key());
        if(it==null||oq==null||oq.bid().signum()<=0||oq.ask().compareTo(oq.bid())<0){aiTrader.log("SCALP",sym,"No fresh price","No current quote for "+cand.symbol()+" | "+dec.reason());scalper.note(sym+": no current option price");return "no current option price";}
        double nowBid=oq.bid().doubleValue(),nowAsk=oq.ask().doubleValue(),spot=it.ltp().doubleValue();
        if(aiTrader.local() && Math.abs(spot-snap.spot())>0.35*snap.range1())return "LOCAL: signal price moved before entry";
        if((nowAsk-nowBid)/nowAsk*100>cfg.maxSpreadPct){aiTrader.log("SCALP",sym,"Spread too wide","The gap between bid and ask widened while the AI was thinking | "+dec.reason());scalper.note(sym+": the spread widened");return "SPREAD: the gap between bid and ask widened";}
        String stale=com.marketai.ai.ScalpAi.invalid(dec,spot,snap.range1(),Set.of(dec.optionId()),scalper.minConfidence(),paperNetRR()); // the configured paper limit, after charges, is checked on the plan below; a real order needs min-net-rr in the safety check
        if(stale!=null){aiTrader.log("SCALP",sym,"Rejected","At the current price: "+stale+" | "+dec.reason());scalper.note(sym+" rejected at the current price: "+stale);return "at the current price: "+stale;}
        cand=new com.marketai.strategy.OptionPicker.Candidate(cand.key(),cand.symbol(),cand.type(),cand.expiry(),cand.strike(),cand.lotSize(),nowBid,nowAsk,oq.delta()!=null&&oq.delta().signum()!=0?oq.delta().doubleValue():cand.delta(),cand.openInterest());
        String family=com.marketai.strategy.ScalpFamily.of(dec,snap);int watch=com.marketai.strategy.ScalpFamily.minutes(family,dec.timeStopMinutes());boolean levels=!paperTimeLimit&&aiTrader.local();int minutes=levels?NO_LIMIT_MINUTES:watch; // the local scalper trades on paper only
        var facts=aiTrader.local()?localFactsOf(k,dec,snap,cand,list,spot):com.marketai.strategy.ScalpFamily.facts(dec,snap,spot,premiumMove(cand,list,Instant.now()),scalpTook.get(k));
        if(!aiTrader.local())facts.putAll(flowFacts(k,dec.put(),spot,snap.range1(),cand.key()));
        facts.putAll(labContext(k,dec.put())); // written down only: whether EMA and VWAP agreed. It decides nothing
        var sig=new com.marketai.strategy.OrbSetup.Signal(true,dec.put()?com.marketai.strategy.OrbSetup.Dir.PE:com.marketai.strategy.OrbSetup.Dir.CE,"AI scalp: "+dec.reason(),spot,0,0,snap.range1(),spot,dec.stop(),dec.target(),Math.abs(spot-dec.stop()),now,now.plusSeconds(120),dec.confidence());
        var inst=meta.get(cand.key());double tick=inst==null||inst.tickSize()==null?0.05:inst.tickSize().doubleValue();
        if(inst==null){aiTrader.log("SCALP",sym,"No check possible","The contract details of "+cand.symbol()+" are missing | "+dec.reason());return NO_CHECK;}
        var plan=com.marketai.strategy.TradePlanner.plan(sig,cand,tick,paper.capital(),paper.riskAvailable(),cfg.stopBuffer,minutes,squareOff,Instant.now());
        if(plan.ok()){String problem=scalpPlanProblem(plan,oq.bidQty(),oq.askQty());if(problem!=null)return problem;facts.put("netOptionRR",com.marketai.flow.FlowScalper.netRewardRisk(plan));}
        String what="BUY "+kind.toUpperCase(java.util.Locale.ROOT)+" "+cand.symbol()+String.format(java.util.Locale.ROOT,", stop %.2f, target %.2f, "+(levels?"no time limit":"out in "+minutes+" min")+", "+(aiTrader.local()?"rule score":"confidence")+" %.0f%%: ",dec.stop(),dec.target(),dec.confidence()*100)+dec.reason();
        if(!aiTrader.local()&&(!plan.ok()||!remotePlanFits(plan,Instant.now())))return "Claude main paper trade exceeds configured portfolio risk";
        if(!plan.ok()){
            var one=paperLimits==null?null:paperLimits.oneLot(plan,sig,cand,tick,cfg.stopBuffer,minutes,squareOff,Instant.now());
            if(one!=null){ // above the real limits, inside the paper limits: a normal paper trade with every other check. This branch always returns before the order code
                String problem=scalpPlanProblem(one,oq.bidQty(),oq.askQty());if(problem!=null)return problem;
                facts.put("netOptionRR",com.marketai.flow.FlowScalper.netRewardRisk(one));
                if(inst!=null){
                    var rep=audit.audit(inst,new com.marketai.audit.AuditService.PlanInput(one.premiumStop(),one.premiumTarget(),one.quantity(),one.underlyingStop(),one.underlyingTarget(),com.marketai.audit.Candles.minuteOfDay(one.timeStop()),
                        com.marketai.audit.Check.warn("HISTORY","setup-backtest","AI scalp: not history-tested; judged on its paper record"),false));
                    var stops=paperBlocks(rep,late);if(!stops.isEmpty()){String no=stops.get(0).label()+": "+stops.get(0).reason();aiTrader.log("SCALP",sym,"Audit blocked",no+" | "+what);scalper.note(sym+": audit blocked the "+kind);return "safety check: "+no;}
                }
                UUID studyId=java.util.UUID.randomUUID();shadow.track(studyId,cand.symbol(),one.optionKey(),k,sym,one,com.marketai.ai.AiTrader.SCALP);if(levels)shadow.levelsOnlyLast(watch);shadow.whyLast(dec.reason());shadow.annotateLast(String.valueOf(snap.data().get("regime")),String.valueOf(snap.data().get("trend5m")),snap.data().get("priceVsVwapInRanges") instanceof Number n?n.doubleValue():null,dec.setup());
                shadow.tagLast(scalper.version(),null,aiTrader.local()?null:dec.confidence(),today.equals(cand.expiry()));shadow.entryFacts(started,ivOf(cand),thetaOf(cand));shadow.entrySetup(family,facts);localTags(dec,snap,facts,sym,family);if(premiumMove(cand,Instant.now())==null)shadow.borrowedLast();
                paperFit(plan.reason(),"PAPER");if(late)shadow.paperHoursLast();assessPortfolio(studyId,sym,original.at(),"Above real risk limits");aiTrader.log("SCALP",sym,"Paper",what+" | one lot, inside the paper limits only: "+plan.reason());
                scalper.recordTake(k,now);scalper.note(sym+": "+kind+" taken on paper");return null;
            }
            if(plan.premiumStop()>0&&plan.premiumStop()<plan.entry()){ // only the size is the problem: follow ONE lot on paper, never trade it
                double perLot=(plan.entry()-plan.premiumStop())*cand.lotSize();
                var paperPlan=com.marketai.strategy.TradePlanner.plan(sig,cand,tick,1e9,perLot*1.001,cfg.stopBuffer,minutes,squareOff,Instant.now());
                if(paperPlan.ok()){
                    String problem=scalpPlanProblem(paperPlan,oq.bidQty(),oq.askQty());if(problem!=null)return problem;
                    UUID studyId=java.util.UUID.randomUUID();shadow.track(studyId,cand.symbol(),paperPlan.optionKey(),k,sym,paperPlan,com.marketai.ai.AiTrader.SCALP_BIG);if(levels)shadow.levelsOnlyLast(watch);shadow.whyLast(dec.reason());shadow.annotateLast(String.valueOf(snap.data().get("regime")),String.valueOf(snap.data().get("trend5m")),snap.data().get("priceVsVwapInRanges") instanceof Number n?n.doubleValue():null,dec.setup());shadow.tagLast(scalper.version(),null,aiTrader.local()?null:dec.confidence(),today.equals(cand.expiry()));shadow.entryFacts(started,ivOf(cand),thetaOf(cand));shadow.entrySetup(family,facts);localTags(dec,snap,facts,sym,family);
                    shadow.scaleLast(paper.riskAvailable()/perLot);decided("SHADOW_ONLY",plan.reason(),"SHADOW",true);if(late)shadow.paperHoursLast();assessPortfolio(studyId,sym,original.at(),"Oversized research only");
                    aiTrader.log("SCALP",sym,"Paper (too big)",plan.reason()+" | followed as one lot on paper: "+what);
                    scalper.recordTake(k,now);scalper.note(sym+": "+kind+" followed on paper (one lot is above the risk limit)");return null;
                }
            }
            aiTrader.log("SCALP",sym,"Not sized",plan.reason()+" | "+what);return "position size: "+plan.reason();
        }
        if(!aiTrader.local()){var latest=data.peek(k);if(latest==null)return "Final index candles unavailable";var current=com.marketai.strategy.ScalpIndicators.build(sym,latest.minutes(),latest.daily(),Instant.now(),spot);if(current==null||setupGone(original.now(current,original.minutesLeft()),dec)!=null)return "Final technical setup no longer valid";}
        // Real money: plain calls only (puts and both reversal setups are paper), never while the prompt is collecting paper trades, and only with an approved record for this version
        String held=late?LATE:scalper.explore()?"exploring on paper":approval==null?NO_APPROVAL:orElse(approval.blocker(approval.scalper(scalper.version(),k,family)),fillProblem());
        boolean ownMove=premiumMove(cand,Instant.now())!=null; // a nearby strike may stand in on paper, never for a real order
        if(held==null){var lesson=lessonFor(sym,dec,snap);if(lesson.level()==com.marketai.crew.LessonRules.Level.BLOCK)held=lesson.reason();} // a group that keeps losing goes on on paper only, so it can still prove itself
        if(held==null&&!ownMove)held="the chosen option has no price history of its own yet";
        boolean live=!late&&!dec.put()&&dec.setup()==null&&com.marketai.strategy.ScalpFamily.live(family)&&held==null&&paper.liveOrdersOn()&&aiTrader.ideasLive(shadow.stats())&&!pilot.holdsLive(true,today.toString())&&!Boolean.TRUE.equals(paper.dayStop().get("paused"));
        // The pre-trade audit runs in Paper too, so the paper record matches what live would have done (a blocked call is not followed)
        com.marketai.audit.AuditReport rep=null;String paperOnly=null;
        if(inst!=null){
            rep=audit.audit(inst,new com.marketai.audit.AuditService.PlanInput(plan.premiumStop(),plan.premiumTarget(),plan.quantity(),plan.underlyingStop(),plan.underlyingTarget(),
                com.marketai.audit.Candles.minuteOfDay(plan.timeStop()),com.marketai.audit.Check.warn("HISTORY","setup-backtest","AI scalp: not history-tested; the AI decides from the live indicators and is judged on its paper record"),false));
            var stops=paperBlocks(rep,late);
            if(rep.pending()||!stops.isEmpty()){String no=stops.isEmpty()?rep.headline():stops.get(0).label()+": "+stops.get(0).reason();aiTrader.log("SCALP",sym,"Audit blocked",no+" | "+what);scalper.note(sym+": audit blocked the "+kind);return "safety check: "+no;}
            if(!rep.approved()){live=false;paperOnly=thin(rep)?THIN_COSTS:LOW_FUNDS;if(held==null)held=paperOnly;} // a real order needs every check; paper goes on when only the money at Upstox or the stricter charges rule is in the way
        }
        boolean newEdge=com.marketai.strategy.ScalpEntryValidator.paperOnly(dec,snap);if(newEdge){live=false;if(paperOnly==null)paperOnly=NEW_EDGE;if(held==null)held=NEW_EDGE;}
        if(!aiTrader.local()&&!remotePlanFits(plan,Instant.now()))return "Main paper risk changed before admission";
        if(!live||paper.hasActiveTrade()||inst==null){
            String studyProblem=portfolioFinal(original,dec,cfg,sig,cand,plan,tick,minutes,squareOff);
            agentEvent(sym,original.at(),"Final validation","portfolio",studyProblem==null?"PASS":"BLOCK",studyProblem==null?"Fresh setup, book and original executable fill confirmed":studyProblem,null);
            if(!aiTrader.local()&&(studyProblem!=null||!remotePlanFits(plan,Instant.now())))return studyProblem==null?"Main paper risk changed":studyProblem;
            UUID studyId=java.util.UUID.randomUUID();shadow.track(studyId,cand.symbol(),plan.optionKey(),k,sym,plan,com.marketai.ai.AiTrader.SCALP);if(levels)shadow.levelsOnlyLast(watch);shadow.whyLast(dec.reason());shadow.annotateLast(String.valueOf(snap.data().get("regime")),String.valueOf(snap.data().get("trend5m")),snap.data().get("priceVsVwapInRanges") instanceof Number n?n.doubleValue():null,dec.setup());shadow.tagLast(scalper.version(),null,aiTrader.local()?null:dec.confidence(),today.equals(cand.expiry()));shadow.entryFacts(started,ivOf(cand),thetaOf(cand));shadow.entrySetup(family,facts);localTags(dec,snap,facts,sym,family);if(!ownMove)shadow.borrowedLast();
            if(late){decided("SHADOW_ONLY",LATE,"PAPER",false);shadow.paperHoursLast();}else if(paperOnly!=null)decided("SHADOW_ONLY",paperOnly,"PAPER",false);else decided(rep==null?"NOT_EVALUATED":"APPROVED",rep==null?"the contract details were missing, so the risk checks could not run":rep.headline(),"PAPER",false);
            if(THIN_COSTS.equals(paperOnly)||newEdge)shadow.paperLimitLast(); // a real order would have been refused, so it is no evidence for real money
            assessPortfolio(studyId,sym,original.at(),studyProblem);
            aiTrader.log("SCALP",sym,live?"Shadow (a trade is already open)":"Paper",what+(paper.liveOrdersOn()&&!live?" | on paper: "+(dec.put()?"puts are paper only":!com.marketai.strategy.ScalpFamily.live(family)?"this kind of trade is paper only ("+com.marketai.strategy.ScalpFamily.rules(family).label().toLowerCase(java.util.Locale.ROOT)+")":held!=null?held:"see Settings, Trading mode"):"")+" | events: "+ev+(rep==null?"":" | Pre-trade audit "+rep.overall()+": "+rep.headline()));
            scalper.recordTake(k,now);scalper.note(sym+": "+kind+" taken on paper");return null;
        }
        var trade=paper.candidate(new PaperController.Plan(plan.optionKey(),plan.premiumStop(),plan.premiumTarget(),plan.quantity(),"AI scalp",plan.dir().name(),k,sym,plan.underlyingEntry(),plan.underlyingStop(),plan.underlyingTarget(),plan.timeStop()));
        shadow.track(trade.id,trade.contract.tradingSymbol(),plan.optionKey(),k,sym,plan,com.marketai.ai.AiTrader.SCALP);shadow.whyLast(dec.reason());shadow.annotateLast(String.valueOf(snap.data().get("regime")),String.valueOf(snap.data().get("trend5m")),snap.data().get("priceVsVwapInRanges") instanceof Number n?n.doubleValue():null,dec.setup());shadow.tagLast(scalper.version(),null,aiTrader.local()?null:dec.confidence(),today.equals(cand.expiry()));shadow.entryFacts(started,ivOf(cand),thetaOf(cand));shadow.entrySetup(family,facts);localTags(dec,snap,facts,sym,family);
        approved(trade.id,rep);
        String reason="PLAN: "+rep.plan()+" | AI scalp ("+String.format(java.util.Locale.ROOT,"%.0f%%",dec.confidence()*100)+" confidence): "+dec.reason()+" | events: "+ev+flowText(k,!dec.put())+" | Pre-trade audit "+rep.overall()+": "+rep.headline();
        paper.annotate(trade.id,reason,"AI scalp");latestCandidate=trade.id;
        try{paper.approve(trade.id);note="AI scalper placed a call: "+trade.contract.tradingSymbol()+" x "+trade.quantity;aiTrader.log("SCALP",sym,"ORDER PLACED",reason);telegram.send("AI SCALP ORDER PLACED: "+reason);scalper.recordTake(k,now);scalper.note(sym+": call placed");}
        catch(RuntimeException e){note="AI scalp not sent: "+trade.contract.tradingSymbol()+" ("+e.getMessage()+")";aiTrader.log("SCALP",sym,"Not sent",e.getMessage());return "order not sent: "+e.getMessage();}
        return null;
    }

    /** Spread modes: record the idea (no order), follow both legs in the forward test, alert. */
    private Map<String,Object> adviseSpread(Ready r,com.marketai.strategy.SpreadPlanner.Plan sp,com.marketai.audit.AuditReport report,java.time.LocalDate today) throws Exception {
        var legs=new ArrayList<Map<String,Object>>();
        for(var l:List.of(sp.buy(),sp.sell()))legs.add(Map.of("side",l.side(),"key",l.key(),"symbol",l.symbol(),"type",l.type(),"strike",l.strike(),"price",l.price(),"quantity",sp.quantity()));
        String fmt=sp.kind()==com.marketai.strategy.SpreadPlanner.Kind.DEBIT?"net debit %.2f":"net credit %.2f";
        String reason=String.format(java.util.Locale.ROOT,"%s on %s: BUY %s at up to %.2f, SELL %s at no less than %.2f, "+fmt+", max profit INR %.0f, max loss INR %.0f, breakeven %.2f; exit both legs if %s %s %.2f or %s %.2f, or by the time stop | Setup: %s | Pre-trade audit %s: %s",
                sp.name(),r.usym(),sp.buy().symbol(),sp.buy().price(),sp.sell().symbol(),sp.sell().price(),Math.abs(sp.net()),sp.maxProfit()*sp.quantity(),sp.maxLoss()*sp.quantity(),sp.breakeven(),
                r.usym(),sp.dir()==com.marketai.strategy.OrbSetup.Dir.CE?"falls to":"rises to",sp.underlyingStop(),sp.dir()==com.marketai.strategy.OrbSetup.Dir.CE?"reaches":"falls to",sp.underlyingTarget(),r.sig().status(),report.overall(),report.headline());
        var t=paper.advice(new PaperController.Advice(sp.buy().key(),sp.name(),sp.kind().name(),legs,sp.quantity(),sp.net(),sp.maxProfit()*sp.quantity(),sp.maxLoss()*sp.quantity(),sp.breakeven(),
                sp.dir().name(),r.ukey(),r.usym(),sp.underlyingEntry(),sp.underlyingStop(),sp.underlyingTarget(),sp.timeStop(),reason));
        usedToday.put(r.ukey()+"|"+r.sig().dir(),today);
        shadow.trackSpread(t.id,r.ukey(),r.usym(),sp);
        latestCandidate=t.id;
        note="Spread idea (advice only): "+sp.name()+" on "+r.usym();
        explanation="AI analysis pending; Java rationale available.";
        paper.annotate(t.id,reason,explanation);
        var aiInput=new LinkedHashMap<String,Object>();aiInput.put("mode","SPREAD_ADVICE");aiInput.put("spread",sp.name());aiInput.put("legs",legs);aiInput.put("maxProfit",sp.maxProfit()*sp.quantity());aiInput.put("maxLoss",sp.maxLoss()*sp.quantity());aiInput.put("underlying",r.usym());aiInput.put("preTradeAudit",report.toText());
        if(!ai.submit(mapper.writeValueAsString(aiInput),res->{paper.annotate(t.id,reason,res);synchronized(this){if(t.id.equals(latestCandidate))explanation=res;}})){explanation="AI queue busy; use Java rationale.";paper.annotate(t.id,reason,explanation);}
        telegram.send("SPREAD IDEA (advice only, no order placed): "+reason);
        return status();
    }
}
