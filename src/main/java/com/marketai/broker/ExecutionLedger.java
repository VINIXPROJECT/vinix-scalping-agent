package com.marketai.broker;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.phase4.Journal;
import com.marketai.upstox.UpstoxTokenService;
import com.marketai.market.MarketTickService;
import com.marketai.autonomy.UniverseScanner;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.reactive.function.client.WebClient;
import java.time.*;
import java.util.*;
import java.math.BigDecimal;

/** Single agent-owned position; ambiguous submissions are never retried automatically. */
@Service
public class ExecutionLedger {
 public record Order(String tag,String candidate,String instrument,String side,int quantity,String brokerId,String status,int filled,double average,String day,String kind) {}
 public record Snapshot(List<Order> orders) {}
 public record Recovery(Map<String,String> exits,Map<String,Long> submitted,Map<String,BigDecimal> tickSizes,Map<String,Long> cancels,boolean emergencyHalt,Map<String,ExitPlan> plans) {}
 /**
  * Per-trade exits. stopRatio/targetRatio are premium levels as a fraction of the fill price (the broker-side
  * stop-loss order uses stopRatio). When underlyingKey is set, the position is also closed as soon as the
  * underlying reaches its stop or target, or at timeStopMs. legacy() = the original fixed 95% / 110%.
  */
 public record ExitPlan(double stopRatio,double targetRatio,String underlyingKey,String direction,double underlyingStop,double underlyingTarget,long timeStopMs){
  public static ExitPlan legacy(){return new ExitPlan(.95,1.10,null,null,0,0,0);}
  boolean valid(){return stopRatio>0&&stopRatio<1&&targetRatio>1&&Double.isFinite(stopRatio)&&Double.isFinite(targetRatio);}
 }
 private final Map<String,ExitPlan> plans=new HashMap<>();
 /** Moves the underlying exit level in the trade's favour only (never loosens it). Used by the Executioner's trailing stop. Returns true when it moved. */
 @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.phase4.RunHealth health=new com.marketai.phase4.RunHealth(); // only told what happened
 public synchronized boolean raiseUnderlyingStop(String candidate,double newStop){
  var p=plans.get(candidate);if(p==null||p.underlyingKey()==null||!Double.isFinite(newStop))return false;
  boolean ce="CE".equals(p.direction());if(ce?newStop<=p.underlyingStop():newStop>=p.underlyingStop())return false;
  plans.put(candidate,new ExitPlan(p.stopRatio(),p.targetRatio(),p.underlyingKey(),p.direction(),newStop,p.underlyingTarget(),p.timeStopMs()));saveRecovery();return true;
 }
 private ExitPlan plan(String candidate){var p=plans.get(candidate);return p!=null&&p.valid()?p:ExitPlan.legacy();}
 private String underlyingExit(ExitPlan p){
  if(p.timeStopMs()>0&&System.currentTimeMillis()>=p.timeStopMs())return "TIME_STOP";
  if(p.underlyingKey()==null)return null;
  var u=ticks.fresh(p.underlyingKey());if(u==null)return null;double px=u.ltp().doubleValue();boolean ce="CE".equals(p.direction());
  if(ce?px<=p.underlyingStop():px>=p.underlyingStop())return "UNDERLYING_STOP";
  if(ce?px>=p.underlyingTarget():px<=p.underlyingTarget())return "UNDERLYING_TARGET";
  return null;
 }
 private final Map<String,String> exits=new HashMap<>(); private final Map<String,Long> submitted=new HashMap<>(), cancels=new HashMap<>(); private final Map<String,BigDecimal> tickSizes=new HashMap<>();
 private boolean emergencyHalt; private final RiskLimits limits; private final com.marketai.phase4.Telegram telegram; private String lastAlert=""; private Instant alertAt=Instant.EPOCH; private double brokerPnl; private boolean pnlAvailable;
 private void saveRecovery(){journal.save("execution-recovery-v7",new Recovery(exits,submitted,tickSizes,cancels,emergencyHalt,plans));}
 private void alert(String message){if(!message.equals(lastAlert)||alertAt.plusSeconds(60).isBefore(Instant.now())){lastAlert=message;alertAt=Instant.now();telegram.send("VINIX: "+message);}}
 public synchronized void emergency(){emergencyHalt=true;for(var o:orders)if(!terminal(o)||remaining(o.instrument())>0)exits.put(o.candidate(),"EMERGENCY");saveRecovery();}

 private final Journal journal; private final WebClient read; private final UpstoxTokenService tokens; private final MarketTickService ticks;
 private final WebClient write=WebClient.builder().baseUrl("https://api-hft.upstox.com").build();
 private final List<Order> orders=new ArrayList<>();
 private volatile boolean enabled; private volatile boolean eligibilityConfirmed; private final boolean envEnabled, envEligibility; private String liveChangedBy="environment"; private Instant liveChangedAt; private String note="Awaiting reconciliation"; private boolean reconciled; private final Map<String,Instant> cancellationRequested=new HashMap<>();
 public ExecutionLedger(Journal journal,WebClient upstoxWebClient,UpstoxTokenService tokens,MarketTickService ticks,@Value("${MARKETAI_LIVE_EXECUTION:false}") boolean enabled,@Value("${MARKETAI_ELIGIBILITY_CONFIRMED:false}") boolean eligibilityConfirmed,RiskLimits limits,com.marketai.phase4.Telegram telegram){this.limits=limits;this.telegram=telegram;this.eligibilityConfirmed=eligibilityConfirmed;this.envEnabled=enabled;this.envEligibility=eligibilityConfirmed;this.journal=journal;this.read=upstoxWebClient;this.tokens=tokens;this.ticks=ticks;this.enabled=enabled; journal.load("execution-ledger-v1",Snapshot.class).ifPresent(s->orders.addAll(s.orders()));journal.load("execution-recovery-v7",Recovery.class).ifPresent(r->{exits.putAll(r.exits());submitted.putAll(r.submitted());tickSizes.putAll(r.tickSizes());cancels.putAll(r.cancels());emergencyHalt=r.emergencyHalt();if(r.plans()!=null)plans.putAll(r.plans());});}
 private String day(){return LocalDate.now(ZoneId.of("Asia/Kolkata")).toString();}
 private void save(){journal.save("execution-ledger-v1",new Snapshot(List.copyOf(orders)));}
 private JsonNode get(String path){var r=read.get().uri(path).headers(h->h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(10));if(r==null||!"success".equals(r.path("status").asText()))throw new IllegalStateException("Broker response unavailable");return r.path("data");}
 @org.springframework.beans.factory.annotation.Autowired(required=false) private ExecutionQualityMonitor quality; private double expectedPrice;
 /** Measuring only: whatever goes wrong here is ignored, so it can never disturb an order. */
 private void measure(java.util.function.Consumer<ExecutionQualityMonitor> c){if(quality!=null)try{c.accept(quality);}catch(RuntimeException ignored){}}
 private boolean terminal(Order o){return Set.of("complete","cancelled","rejected").contains(o.status());}
 public static boolean terminalStatus(String status){return Set.of("complete","cancelled","rejected").contains(status);}
 /** Broker orders placed for one recommendation (by its id), for the dashboard's trade status. */
 /** Read only, for the notification centre. */
 public synchronized List<Order> allOrders(){return List.copyOf(orders);}
 public synchronized Map<String,Double> underlyingStops(){var m=new HashMap<String,Double>();plans.forEach((k,p)->{if(p!=null&&p.underlyingKey()!=null)m.put(k,p.underlyingStop());});return m;}
 public synchronized List<Order> ordersFor(String candidate){return orders.stream().filter(o->o.candidate().equals(candidate)).toList();}
 private int remaining(String key){return orders.stream().filter(o->o.instrument().equals(key)).mapToInt(o->o.side().equals("BUY")?o.filled():-o.filled()).sum();}
 public synchronized Set<String> protectedKeys(){var out=new HashSet<String>();for(var o:orders)if(!terminal(o)||remaining(o.instrument())!=0)out.add(o.instrument());return out;}
 /**
  * Dashboard switch for live BUY orders. Turning off is immediate and only stops NEW buys: stop-loss, target and
  * exit handling for an open position keep running. Turning on needs the eligibility confirmation and no emergency
  * halt. Not saved: every restart goes back to MARKETAI_LIVE_EXECUTION / MARKETAI_ELIGIBILITY_CONFIRMED (off by default).
  */
 public synchronized Map<String,Object> setLive(boolean on,boolean eligibility){
  if(on){require(eligibility,"Confirm that your Upstox account may place API orders from this computer");require(!emergencyHalt,"Emergency halt persisted; operator review required");enabled=true;eligibilityConfirmed=true;}
  else enabled=false;
  liveChangedBy="dashboard";liveChangedAt=Instant.now();
  try{journal.event(on?"LIVE_EXECUTION_ON":"LIVE_EXECUTION_OFF",Map.of("at",liveChangedAt.toString(),"by","dashboard"));}catch(RuntimeException ignored){}
  alert(on?"Live orders turned ON from the dashboard":"Live orders turned OFF from the dashboard");
  return status();
 }
 public synchronized Map<String,Object> status(){var m=new LinkedHashMap<String,Object>();m.put("liveSwitch",enabled);m.put("liveChangedBy",liveChangedBy);m.put("liveChangedAt",liveChangedAt==null?null:liveChangedAt.toString());m.put("liveDefaultOnRestart",envEnabled&&envEligibility);m.put("enabled",enabled&&eligibilityConfirmed&&!emergencyHalt);m.put("eligibilityConfirmed",eligibilityConfirmed);m.put("reconciled",reconciled);m.put("note",note);m.put("orders",List.copyOf(orders));m.put("protectedKeys",protectedKeys());m.put("exitIntents",Map.copyOf(exits));m.put("brokerPnl",brokerPnl);m.put("pnlAvailable",pnlAvailable);m.put("emergencyHalt",emergencyHalt);m.put("dailyTradeLimit",limits.trades());m.put("dailyBrokerAttempts",orders.stream().filter(o->o.side().equals("BUY")&&o.day().equals(day())).count());return m;}

 public synchronized boolean busy(){return !protectedKeys().isEmpty();}
 private void require(boolean ok,String message){if(!ok)throw new IllegalStateException(message);}
 private void reconcile(){reconciled=false;var book=get("/v2/order/retrieve-all");require(book.isArray(),"Invalid order book");for(int i=0;i<orders.size();i++){var o=orders.get(i);if(terminal(o))continue;JsonNode found=null;for(var row:book){if((!o.brokerId().isBlank()&&o.brokerId().equals(row.path("order_id").asText()))||o.tag().equals(row.path("tag").asText())){require(found==null,"Duplicate broker match");found=row;}}if(found==null)throw new IllegalStateException("Unresolved order intent: "+o.tag());int filled=found.path("filled_quantity").asInt(-1);double avg=found.path("average_price").asDouble();require(ExecutionChecks.validFill(o.filled(),o.quantity(),filled,avg,found.path("status").asText()),"Invalid broker fill");require(o.side().equals(found.path("transaction_type").asText())&&o.instrument().equals(found.path("instrument_token").asText()),"Order identity mismatch");orders.set(i,new Order(o.tag(),o.candidate(),o.instrument(),o.side(),o.quantity(),found.path("order_id").asText(),found.path("status").asText().toLowerCase(Locale.ROOT),filled,avg,o.day(),o.kind()));save();}reconciled=true;}
 private void submit(String candidate,String key,String side,int qty,BigDecimal price,String kind,BigDecimal trigger){String tag="mai"+UUID.randomUUID().toString().replace("-","").substring(0,16);var o=new Order(tag,candidate,key,side,qty,"","SUBMITTING",0,0,day(),kind);submitted.put(tag,System.currentTimeMillis());saveRecovery();orders.add(o);save();reconciled=false;double expected=expectedPrice>0?expectedPrice:"SL".equals(kind)?trigger.doubleValue():price.doubleValue();expectedPrice=0;measure(q->q.sent(tag,side,key,kind,qty,expected,price.doubleValue(),System.currentTimeMillis()));try{var payload=Map.ofEntries(Map.entry("slice",false),Map.entry("instrument_token",key),Map.entry("quantity",qty),Map.entry("price",price),Map.entry("transaction_type",side),Map.entry("product","I"),Map.entry("validity","DAY"),Map.entry("order_type",kind),Map.entry("disclosed_quantity",0),Map.entry("trigger_price",trigger),Map.entry("is_amo",false),Map.entry("tag",tag));var r=write.post().uri("/v3/order/place").headers(h->h.setBearerAuth(tokens.requireToken())).bodyValue(payload).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(10));require(r!=null&&"success".equals(r.path("status").asText()),"Order response not confirmed");var ids=r.path("data").path("order_ids");require(ids.isArray()&&ids.size()==1,"Expected one broker order ID");String id=ids.get(0).asText();require(!id.isBlank(),"Missing broker ID");orders.set(orders.size()-1,new Order(tag,candidate,key,side,qty,id,"SUBMITTED",0,0,day(),kind));save();note="Submitted; awaiting broker fill";measure(q->q.answered(tag,true,System.currentTimeMillis()));}catch(Exception e){measure(q->q.answered(tag,false,System.currentTimeMillis()));note="Uncertain submission; reconcile in broker terminal. No automatic retry.";throw new IllegalStateException(note);}}
 public synchronized void buy(String candidate,String key,int qty,int lot,double original,BigDecimal tickSize){buy(candidate,key,qty,lot,original,tickSize,ExitPlan.legacy());}
 /** Options (NSE_FO, by lot) or intraday shares (NSE_EQ, lot 1). For shares the exchange ask is already on its tick; tickSize (possibly coarser) only rounds the stop order. */
 public synchronized void buy(String candidate,String key,int qty,int lot,double original,BigDecimal tickSize,ExitPlan exitPlan){require(exitPlan!=null&&exitPlan.valid(),"Invalid exit plan");require(!emergencyHalt,"Emergency halt persisted; operator review required");require(enabled&&eligibilityConfirmed,"Live execution or eligibility confirmation disabled");require(!ExitSchedule.cutoff(LocalTime.now(ZoneId.of("Asia/Kolkata"))),"Intraday entry cutoff reached");require("VALID".equals(tokens.cachedValidation())&&UniverseScanner.session(),"Authentication or session unavailable");reconcile();require(!busy()&&orders.stream().noneMatch(o->o.candidate().equals(candidate)),"Existing exposure or duplicate candidate");boolean shares=key.matches("NSE_EQ\\|[A-Z0-9]+");require((key.matches("NSE_FO\\|[0-9]+")||shares)&&lot>0&&qty>0&&qty%lot==0,"Invalid lot quantity");var positions=get("/v2/portfolio/short-term-positions");require(positions.isArray(),"Invalid positions");double accountPnl=0;for(var p:positions){require(p.path("quantity").isIntegralNumber()&&p.path("quantity").asInt()==0,"Existing broker exposure; manual review required");require(p.path("pnl").isNumber(),"Broker P&L unavailable");accountPnl+=p.path("pnl").asDouble();}require(Double.isFinite(accountPnl)&&accountPnl> -limits.loss(),"Broker daily loss limit");var book=get("/v2/order/retrieve-all");require(book.isArray(),"Invalid order book");for(var row:book)require(Set.of("complete","cancelled","rejected").contains(row.path("status").asText().toLowerCase(Locale.ROOT)),"Outstanding broker order");require(orders.stream().filter(o->o.side().equals("BUY")&&o.day().equals(day())).count()<limits.trades(),"Daily order limit");double pnl=orders.stream().filter(o->o.day().equals(day())).mapToDouble(o->o.average()*o.filled()*(o.side().equals("SELL")?1:-1)).sum();require(pnl> -limits.loss(),"Daily loss limit");var funds=get("/v2/user/get-funds-and-margin");double available=funds.path("equity").path("available_margin").asDouble(-1);var t=ticks.fresh(key);require(t!=null&&t.ask().signum()>0&&t.bid().signum()>0&&t.askQty()>=qty,"Fresh executable quote unavailable");double price=t.ask().doubleValue();require(t.ask().compareTo(t.bid())>=0&&t.ask().subtract(t.bid()).doubleValue()/price<=.02,"Spread exceeds 2%");var refusal=limits.why(price,original,qty,available,Math.min(pnl,accountPnl),exitPlan.stopRatio());require(refusal==null,refusal);require(tickSize!=null&&tickSize.signum()>0&&(shares||t.ask().remainder(tickSize).signum()==0),"Missing or invalid instrument tick size");tickSizes.put(candidate,tickSize);plans.put(candidate,exitPlan);saveRecovery();expectedPrice=original;submit(candidate,key,"BUY",qty,t.ask(),"LIMIT",BigDecimal.ZERO);}
 private void cancel(Order o){
  require(!o.brokerId().isBlank(),"Unresolved cancellation identity");
  if(cancels.getOrDefault(o.brokerId(),0L)+30000>System.currentTimeMillis())return;
  cancels.put(o.brokerId(),System.currentTimeMillis());saveRecovery();
  write.delete().uri(b->b.path("/v2/order/cancel").queryParam("order_id",o.brokerId()).build()).headers(h->h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(10));
 }
 private final Map<String,String> notified=new HashMap<>(); private boolean notifiedInit;
 /** Telegram messages for broker order changes: fills, partial fills, protective stop placed, sells with the result, rejections. Read-only: it never touches orders or exits, and a failure here is ignored. Orders that already existed at start-up are not announced again. */
 private void notifyChanges(){
  try{
   for(var o:orders){
    String now=o.status()+"|"+o.filled(),old=notified.put(o.tag(),now);
    if(!notifiedInit||now.equals(old))continue;
    double buyAvg=0;for(var b:orders)if(b.candidate().equals(o.candidate())&&"BUY".equals(b.side())&&b.filled()>0)buyAvg=b.average();
    String what=describe(o,buyAvg);
    if(what!=null)telegram.send("VINIX: "+what);
   }
   notifiedInit=true;
  }catch(RuntimeException ignored){}
 }
 /** The message for one order change, or null when there is nothing to say. buyAvg is the average price of the matching buy (0 when unknown). */
 static String describe(Order o,double buyAvg){
  String st=o.status()==null?"":o.status().toLowerCase(Locale.ROOT);
  if("rejected".equals(st))return String.format(Locale.ROOT,"BROKER REJECTED the %s order for %s (quantity %d). Check Upstox.",o.side(),o.instrument(),o.quantity());
  if("BUY".equals(o.side())){
   if(o.filled()<=0)return null;
   return o.filled()>=o.quantity()?String.format(Locale.ROOT,"BUY FILLED: %d of %s at an average of %.2f.",o.filled(),o.instrument(),o.average())
     :String.format(Locale.ROOT,"BUY PARTLY FILLED: %d of %d of %s at an average of %.2f.",o.filled(),o.quantity(),o.instrument(),o.average());
  }
  if(!"SELL".equals(o.side()))return null;
  if("SL".equals(o.kind())&&"open".equals(st)&&o.filled()<=0)return String.format(Locale.ROOT,"PROTECTIVE STOP ORDER PLACED at the broker for %d of %s.",o.quantity(),o.instrument());
  if(o.filled()<=0)return null;
  String how="SL".equals(o.kind())?"stop":"exit";
  String res=buyAvg>0?String.format(Locale.ROOT," Bought at %.2f, sold at %.2f: about INR %+.0f before brokerage and taxes.",buyAvg,o.average(),(o.average()-buyAvg)*o.filled()):"";
  return o.filled()>=o.quantity()?String.format(Locale.ROOT,"SELL FILLED (%s): %d of %s.%s",how,o.filled(),o.instrument(),res)
    :String.format(Locale.ROOT,"SELL PARTLY FILLED (%s): %d of %d of %s.%s",how,o.filled(),o.quantity(),o.instrument(),res);
 }
 @Scheduled(scheduler="protection",fixedDelay=5000) public synchronized void monitor(){try{
  require("VALID".equals(tokens.cachedValidation()),"Authentication required");reconcile();note="REST reconciled";notifyChanges();measure(q->q.update(List.copyOf(orders),System.currentTimeMillis()));
  var positions=get("/v2/portfolio/short-term-positions");require(positions.isArray(),"Invalid positions");
  pnlAvailable=true;brokerPnl=0;for(var pos:positions){if(!pos.path("pnl").isNumber())pnlAvailable=false;else brokerPnl+=pos.path("pnl").asDouble();}
  var book=get("/v2/order/retrieve-all");require(book.isArray(),"Invalid order book");
  for(var pos:positions)if(pos.path("quantity").asInt()!=0)require(protectedKeys().contains(pos.path("instrument_token").asText()),"Unowned broker exposure; manual review");
  for(String key:protectedKeys()){
   int qty=remaining(key);require(qty>=0,"Negative ledger exposure");
   var active=orders.stream().filter(o->o.instrument().equals(key)&&!terminal(o)).toList();
   int brokerQty=0;for(var pos:positions)if(key.equals(pos.path("instrument_token").asText())&&"I".equals(pos.path("product").asText()))brokerQty+=pos.path("quantity").asInt(-1);
   require(brokerQty==qty,"Position ownership mismatch; manual review");
   for(var row:book)if(key.equals(row.path("instrument_token").asText())&&!Set.of("complete","cancelled","rejected").contains(row.path("status").asText().toLowerCase(Locale.ROOT)))require(active.stream().anyMatch(o->o.brokerId().equals(row.path("order_id").asText())),"Unowned outstanding order");
   if(!UniverseScanner.session()){if(qty!=0||!active.isEmpty())alert("Exposure or outstanding order outside session; check broker immediately");continue;}
   var buys=orders.stream().filter(o->o.instrument().equals(key)&&o.side().equals("BUY")&&o.filled()>0).toList();
   var pending=active.stream().filter(o->o.side().equals("BUY")).toList();
   for(var o:pending)if(o.filled()>0||exits.containsKey(o.candidate())||System.currentTimeMillis()-submitted.getOrDefault(o.tag(),0L)>=30000||ExitSchedule.cutoff(LocalTime.now(ZoneId.of("Asia/Kolkata")))){try{cancel(o);}catch(Exception e){alert("BUY cancellation uncertain; monitoring confirmed fills");}}
   var sells=active.stream().filter(o->o.side().equals("SELL")).toList();
   if(qty==0){for(var o:sells)cancel(o);continue;}
   var buy=buys.get(buys.size()-1);if(!buy.day().equals(day())){alert("Prior-day exposure requires broker review");if(!emergencyHalt)continue;}
   var t=ticks.fresh(key);boolean fresh=t!=null&&t.bid().signum()>0;var plan=plan(buy.candidate());
   if(ExitSchedule.cutoff(LocalTime.now(ZoneId.of("Asia/Kolkata")))||(fresh&&t.bid().doubleValue()>=buy.average()*plan.targetRatio())){exits.putIfAbsent(buy.candidate(),"TARGET_OR_EOD");saveRecovery();}
   var ue=underlyingExit(plan);if(ue!=null&&!exits.containsKey(buy.candidate())){exits.put(buy.candidate(),ue);saveRecovery();}
   int covered=sells.stream().mapToInt(o->o.quantity()-o.filled()).sum();require(covered<=qty,"Excess outstanding SELL quantity");
   for(var sell:sells)if(("SL".equals(sell.kind())&&"open".equals(sell.status())&&fresh&&t.bid().doubleValue()<buy.average()*plan.stopRatio())||(!"SL".equals(sell.kind())&&System.currentTimeMillis()-submitted.getOrDefault(sell.tag(),0L)>30000)){exits.putIfAbsent(buy.candidate(),"REPRICE");saveRecovery();}
   if(exits.containsKey(buy.candidate())){
    if(!fresh){alert("Exit waiting for fresh bid; retaining existing SELL orders");continue;}
    for(var sell:sells)if("SL".equals(sell.kind())||System.currentTimeMillis()-submitted.getOrDefault(sell.tag(),0L)>30000)cancel(sell);
    if(!sells.isEmpty()||!pending.isEmpty())continue;
   }
   long failures=orders.stream().filter(o->o.candidate().equals(buy.candidate())&&o.side().equals("SELL")&&"rejected".equals(o.status())).count();
   if(failures>=3){alert("Exit rejection limit reached; immediate broker review required");continue;}
   int uncovered=qty-covered;if(uncovered==0)continue;
   if(exits.containsKey(buy.candidate())||(fresh&&t.bid().doubleValue()<=buy.average()*plan.stopRatio())){
    exits.putIfAbsent(buy.candidate(),"STOP");saveRecovery();if(!sells.isEmpty()||!pending.isEmpty())continue;
    if(fresh)submit(buy.candidate(),key,"SELL",qty,t.bid(),"LIMIT",BigDecimal.ZERO);else alert("Exit waiting for fresh bid");
   }else{var tick=tickSizes.get(buy.candidate());require(tick!=null&&tick.signum()>0,"Missing persisted tick size; manual protection required");var trigger=BigDecimal.valueOf(buy.average()).multiply(BigDecimal.valueOf(plan.stopRatio())).divide(tick,0,java.math.RoundingMode.CEILING).multiply(tick);var limit=trigger.subtract(tick);require(limit.signum()>0,"Stop price too low");submit(buy.candidate(),key,"SELL",uncovered,limit,"SL",trigger);}
  }
   health.ok("Broker exits",busy()?5:0);
 }catch(Exception e){if(busy())health.fail("Broker exits","-","checking real positions",e);reconciled=false;pnlAvailable=false;note=e.getMessage()==null?"Reconciliation failed":e.getMessage();if(busy())alert(note);}}
}
