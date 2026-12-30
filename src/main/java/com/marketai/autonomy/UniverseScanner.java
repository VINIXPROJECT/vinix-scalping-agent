package com.marketai.autonomy;

import com.marketai.controller.NseOptionsController;
import com.marketai.controller.NseOptionsController.Contract;
import com.marketai.domain.OptionInstrument;
import com.marketai.paper.PaperController;
import com.marketai.paper.LotSizing;
import com.marketai.upstox.*;
import com.marketai.market.MarketTickService;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;
import java.math.BigDecimal;

/** Bounded rotating universe; simulation and authenticated research never share prices. */
@Service
public class UniverseScanner {
 private final NseOptionsController nse;
 private final UpstoxMarketDataService market;
 private final UpstoxTokenService tokens;
 private final MarketTickService ticks;
 private final UpstoxWebSocketClient researchFeed;
 private final Map<String,Contract> liveWatch=new HashMap<>();
 private final Map<String,Double> liveAsk=new HashMap<>();
 private int liveCursor;
 
 private final Map<String,List<Double>> spots=new HashMap<>();
 private final Map<String,List<Double>> liveHistory=new HashMap<>();
 private final Map<String,Instant> seen=new HashMap<>();
 private Map<String,List<Contract>> groups=new TreeMap<>();
 private int cursor, scanned, rotation;
 @org.springframework.beans.factory.annotation.Value("${autonomy.max-expiry-days:30}") private int maxExpiryDays=30;
 /** Underlyings whose option chains are always watched (the strategy's indices), ahead of the rotating movers. */
 @org.springframework.beans.factory.annotation.Value("${strategy.underlyings:NSE_INDEX|Nifty 50,NSE_INDEX|Nifty Bank,BSE_INDEX|SENSEX}") private String priorityList="";
 @org.springframework.beans.factory.annotation.Value("${strategy.avoid-expiry-day:true}") private boolean avoidExpiryDay=true;
 @org.springframework.beans.factory.annotation.Value("${strategy.min-days-to-expiry:2}") private int minDaysToExpiry=2;
 /** The same for the indices, which are scalped: 1 = the option of this week up to the day before it expires. */
 @org.springframework.beans.factory.annotation.Value("${strategy.scalp.min-days-to-expiry:1}") private int indexMinDays=1;
 @org.springframework.beans.factory.annotation.Value("${strategy.expiry-day.paper:true}") private boolean expiryDayPaper=true;
 /** Extra always-streamed underlyings (the strategy finder's approved stocks), after the indices. */
 private volatile java.util.function.Supplier<List<String>> extraPriority=List::of;
 public void setExtraPriority(java.util.function.Supplier<List<String>> s){extraPriority=s==null?List::of:s;}
 private List<String> priority(){var out=new ArrayList<String>();for(String k:priorityList.split(","))if(!k.isBlank())out.add(k.trim());return out;}
 /** 0 = adaptive rotation (see rotationSeconds); a positive number is a fixed number of seconds. */
 @org.springframework.beans.factory.annotation.Value("${autonomy.rotation-seconds:0}") private int fixedRotationSeconds;
 /** Option keys that must stay subscribed besides open positions: the contracts of suggestions still waiting for approval. */
 private volatile java.util.function.Supplier<Collection<String>> retained=List::of;
 public void setRetained(java.util.function.Supplier<Collection<String>> s){retained=s==null?List::of:s;}
 private Set<String> watchedUnderlyings=Set.of();
 private volatile long lastEverySeconds=180;
 /** Seconds between contract rotations from how fast the fastest underlying moved over about the last minute (in %): 20 when fast, 30, 60 normally, 120 when quiet. */
 static long rotationSeconds(double maxMovePct){return maxMovePct>=0.30?20:maxMovePct>=0.15?30:maxMovePct>=0.05?60:120;}
 /** Percent move over the last n samples (0 when there are fewer). */
 static double changeOver(List<Double> h,int n){if(h==null||h.size()<n||n<2)return 0;double a=h.get(h.size()-n);return a>0?(h.get(h.size()-1)/a-1)*100:0;}
 private Instant loaded=Instant.EPOCH, lastRequest=Instant.EPOCH;
 private List<Map<String,Object>> liveRanks=List.of();
 private final com.marketai.broker.ExecutionLedger execution;
 private String liveNote="Not authenticated";
 private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
 public UniverseScanner(NseOptionsController nse,UpstoxMarketDataService market,UpstoxTokenService tokens,MarketTickService ticks,org.springframework.web.reactive.function.client.WebClient upstoxWebClient,com.marketai.config.UpstoxProperties properties,com.marketai.broker.ExecutionLedger execution){this.execution=execution;this.researchFeed=new UpstoxWebSocketClient(upstoxWebClient,properties,ticks,tokens);this.nse=nse;this.market=market;this.tokens=tokens;this.ticks=ticks;}
 private void refresh(){if(!groups.isEmpty()&&loaded.plusSeconds(3600).isAfter(Instant.now()))return;var next=new TreeMap<String,List<Contract>>();for(var c:nse.catalog())if(!LocalDate.parse(c.expiry()).isBefore(LocalDate.now(IST)) && !LocalDate.parse(c.expiry()).isAfter(LocalDate.now(IST).plusDays(Math.max(0,maxExpiryDays))))next.computeIfAbsent(c.underlying(),k->new ArrayList<>()).add(c);groups=next;spots.keySet().retainAll(groups.keySet());cursor=0;scanned=0;loaded=Instant.now();}
 /** The expiry for regular trades (see ExpiryChoice): not today and, with avoid-expiry-day on, at least strategy.min-days-to-expiry days away. */
 private List<Contract> nearestExpiry(List<Contract> all,int minDays){var today=LocalDate.now(IST);String e=com.marketai.strategy.ExpiryChoice.choose(all.stream().map(Contract::expiry).distinct().toList(),today,avoidExpiryDay,minDays);if(e==null)return List.of();return all.stream().filter(c->c.expiry().equals(e)).toList();}
 /** An index's own expiry day: its calls that expire today (the cheap ones are a few strikes out of the money), so the expiry-day mode has quotes to look at. */
 private List<Contract> todaysCalls(List<Contract> all,double spot){var today=LocalDate.now(IST).toString();return all.stream().filter(c->c.expiry().equals(today)&&"CE".equalsIgnoreCase(c.type())&&c.strike()>=spot*0.995).sorted(Comparator.comparingDouble(Contract::strike)).limit(16).toList();}
 private static void append(List<Double> h,double v){h.add(v);if(h.size()>200)h.remove(0);}
 private List<OptionInstrument> selected=List.of();
 private Set<String> subscribed=Set.of();
 private Instant rotated=Instant.EPOCH, attempted=Instant.EPOCH; private int failedConnects;
 /** Seconds to wait before the next connection try: 15, 30, 60, then 120 at most. Reset when the feed is up. */
 static long backoffSeconds(int failed){return Math.min(120L,15L<<Math.min(3,Math.max(0,failed)));}
 public static boolean session(){var n=ZonedDateTime.now(IST);return n.getDayOfWeek().getValue()<=5&&!n.toLocalTime().isBefore(LocalTime.of(9,15))&&n.toLocalTime().isBefore(LocalTime.of(15,30));}
 public synchronized String authentication(){return tokens.cachedValidation();}
 public synchronized void prepareFeed(){
  String auth=authentication();
  if(!"VALID".equals(auth)){stopLive("Authentication: "+auth);return;}

  if(researchFeed.isConnected()){failedConnects=0;stood=true;}else if(stood){stood=false;attempted=Instant.EPOCH;} // it was fine until now: open it again at once, and only then wait longer and longer
  if(session()&&researchFeed.isConnected())watchFeed(Instant.now());
  if((!researchFeed.isConnected() || !subscribed.containsAll(execution.protectedKeys())) && attempted.plusSeconds(backoffSeconds(failedConnects)).isBefore(Instant.now())){
   refresh(); if(groups.isEmpty()){liveNote="No eligible catalog instruments";return;}
   subscribe(groups.keySet(),selected);
  }
 }
 /** Seconds without a single index price after which the line counts as broken although it says it is connected. Single futures: see FutureHealth. */
 static final int SILENT=60;
 /** Nothing comes any more, for no index: open the line again. Pure. */
 static boolean silent(Collection<String> indices,java.util.function.Function<String,Instant> last,Instant since,long wait,Instant now){return !indices.isEmpty()&&indices.stream().allMatch(k->{var t=last.apply(k);return !(t==null||t.isBefore(since)?since:t).plusSeconds(wait).isAfter(now);});}
 /** One minute, and twice as long after every new connection that stayed silent too (at most 16 minutes): on a market holiday the line is not opened again all day. */
 static long silentSeconds(int inVain){return (long)SILENT<<Math.min(4,Math.max(0,inVain));}
 private Instant lineSince=Instant.EPOCH; private int feedRepairs, inVain; private boolean stood;
 private Instant lastTick(String key){var t=ticks.latest(key);return t==null?null:t.receivedTime();}
 private void watchFeed(Instant now){
  if(priority().stream().map(this::lastTick).anyMatch(t->t!=null&&t.isAfter(lineSince)))inVain=0;
  if(silent(priority(),this::lastTick,lineSince,silentSeconds(inVain),now)){feedRepairs++;inVain++;liveNote="Connected but silent for a minute; connecting again";researchFeed.disconnect();attempted=Instant.EPOCH;return;}
 }
 /** One contract again, without touching the others. False when it could not be sent; the next try comes later. */
 public synchronized boolean askAgain(String key){
  if(key==null||!researchFeed.isConnected())return false;feedRepairs++;
  try{if(subscribed.contains(key))researchFeed.updateSubscriptions(List.of(),List.of(key));researchFeed.updateSubscriptions(List.of(key),List.of());var all=new HashSet<>(subscribed);all.add(key);subscribed=Set.copyOf(all);return true;}catch(RuntimeException e){liveNote="A silent index future could not be asked for again: "+e.getMessage();return false;}
 }
 public synchronized int feedRepairs(){return feedRepairs;}
 /** Does this index have options that expire every week? True while the list of contracts is not loaded yet: nothing is left out on a guess. */
 public synchronized boolean weekly(String key){var all=groups.get(key);return all==null||all.isEmpty()||com.marketai.strategy.ExpiryChoice.weekly(all.stream().map(Contract::expiry).toList(),LocalDate.now(IST));}
 public synchronized boolean ready(){return connected() && "VALID".equals(authentication());}
 public synchronized List<OptionInstrument> rotate(){
  refresh(); if(!"VALID".equals(authentication())){stopLive("Login required");return List.of();}
  if(!session())return selected;
  if(researchFeed.isConnected())failedConnects=0;
  if(!researchFeed.isConnected()&&attempted.plusSeconds(backoffSeconds(failedConnects)).isBefore(Instant.now())){subscribe(groups.keySet(),selected);return selected;}
  if(!researchFeed.isConnected())return selected;
  for(String key:groups.keySet()){var t=ticks.fresh(key);if(t==null||t.exchangeTime().equals(seen.get(key)))continue;seen.put(key,t.exchangeTime());append(spots.computeIfAbsent(key,k->new ArrayList<>()),t.ltp().doubleValue());scanned++;}
  double fastest=0,outsideFastest=0;
  for(var e:spots.entrySet()){if(!groups.containsKey(e.getKey())||ticks.fresh(e.getKey())==null)continue;double m=Math.abs(changeOver(e.getValue(),12));fastest=Math.max(fastest,m);if(!watchedUnderlyings.contains(e.getKey()))outsideFastest=Math.max(outsideFastest,m);}
  long every=fixedRotationSeconds>0?fixedRotationSeconds:rotationSeconds(fastest);lastEverySeconds=every;
  boolean strongOutside=fixedRotationSeconds<=0&&outsideFastest>=0.30; // a strong move in an underlying whose options are not subscribed: look now
  if(rotated.plusSeconds(strongOutside?Math.min(every,20):every).isAfter(Instant.now()))return selected;
  var ranked=spots.entrySet().stream().filter(e->groups.containsKey(e.getKey())&&ticks.fresh(e.getKey())!=null&&e.getValue().size()>=3).sorted(Comparator.<Map.Entry<String,List<Double>>>comparingDouble(e->Math.abs(change(e.getValue()))).reversed()).toList();
  var order=new ArrayList<String>();
  for(String p:priority())if(groups.containsKey(p)&&ticks.fresh(p)!=null)order.add(p);
  int indices=order.size();
  List<String> extra;try{extra=extraPriority.get();}catch(RuntimeException e){extra=List.of();}
  for(String p:extra)if(order.size()<25&&groups.containsKey(p)&&ticks.fresh(p)!=null&&!order.contains(p))order.add(p);
  var movers=ranked.stream().map(Map.Entry::getKey).filter(k->!order.contains(k)).toList();
  if(order.isEmpty()&&movers.isEmpty())return selected;
  int fixed=order.size();int slots=Math.max(0,10-fixed);int offset=movers.isEmpty()||strongOutside?0:Math.floorMod(rotation,movers.size()); // after a strong move the fastest movers come first
  for(int i=0;i<Math.min(slots,movers.size());i++)order.add(movers.get((offset+i)%movers.size()));
  var out=new ArrayList<OptionInstrument>();
  for(int idx=0;idx<order.size();idx++){String key=order.get(idx);double spot=ticks.fresh(key).ltp().doubleValue();var chain=nearestExpiry(groups.get(key),key.contains("_INDEX|")?indexMinDays:minDaysToExpiry);int strikes=idx<indices?36:10; // indices: CE and PE for the ~18 strikes nearest the price (about 9 each side), enough for credit-spread hedges
   for(var c:chain.stream().sorted(Comparator.comparingDouble(x->Math.abs(x.strike()-spot))).limit(strikes).toList())out.add(new OptionInstrument(c.key(),c.symbol(),c.symbol()+" "+c.strike()+" "+c.type()+" "+c.expiry(),BigDecimal.valueOf(c.strike()),LocalDate.parse(c.expiry()),c.type(),c.lotSize(),spot,"UPSTOX_LIVE",c.tickSize()));
   if(idx<indices&&expiryDayPaper)for(var c:todaysCalls(groups.get(key),spot)){if(chain.contains(c))continue;out.add(new OptionInstrument(c.key(),c.symbol(),c.symbol()+" "+c.strike()+" "+c.type()+" "+c.expiry(),BigDecimal.valueOf(c.strike()),LocalDate.parse(c.expiry()),c.type(),c.lotSize(),spot,"UPSTOX_LIVE",c.tickSize()));}}
  rotation+=10;selected=List.copyOf(out);watchedUnderlyings=Set.copyOf(order);rotated=Instant.now();subscribe(groups.keySet(),selected);return selected;
 }
 /** The near future of each index the strategy follows: the only place where an index has volume (order flow). Three extra streams on the same connection. */
 private List<String> indexFutures(){try{var f=nse.futures();return priority().stream().map(f::get).filter(Objects::nonNull).toList();}catch(RuntimeException e){return List.of();}}
 private void subscribe(Collection<String> keys,List<OptionInstrument> options){attempted=Instant.now();if(!researchFeed.isConnected())failedConnects++;var all=new LinkedHashSet<>(keys);options.forEach(c->all.add(c.instrumentKey()));all.addAll(execution.protectedKeys());all.addAll(indexFutures());try{all.addAll(retained.get());}catch(RuntimeException ignored){}if(researchFeed.isConnected()){var add=new ArrayList<>(all);add.removeAll(subscribed);var remove=new ArrayList<>(subscribed);remove.removeAll(all);try{researchFeed.updateSubscriptions(add,remove);ticks.clear(remove);ticks.clear(add);subscribed=Set.copyOf(all);liveNote="Upstox feed: "+all.size()+" requested subscriptions";return;}catch(Exception e){liveNote="Subscription update failed; reconnecting";}}researchFeed.disconnect();ticks.clear(all);subscribed=Set.copyOf(all);lineSince=Instant.now();researchFeed.connectAndSubscribe(new ArrayList<>(all));liveNote="Upstox feed: "+all.size()+" subscriptions";}
 public synchronized boolean connected(){return researchFeed.isConnected();}
 private static double change(List<Double> h){return h.get(h.size()-1)/h.get(Math.max(0,h.size()-3))-1;}
 public synchronized Map<String,Object> status(){long since=rotated.equals(Instant.EPOCH)?0:java.time.Duration.between(rotated,Instant.now()).getSeconds();return Map.ofEntries(Map.entry("underlyings",groups.size()),Map.entry("samples",scanned),Map.entry("warmedUnderlyings",spots.values().stream().filter(h->h.size()>=3).count()),Map.entry("liveNote",liveNote),Map.entry("liveRanks",liveRanks),Map.entry("connected",connected()),Map.entry("regularSession",session()),Map.entry("freshQuotes",session() && connected()?subscribed.stream().filter(k->ticks.fresh(k)!=null).count():0),Map.entry("rotationEverySeconds",lastEverySeconds),Map.entry("nextRotationInSeconds",Math.max(0,lastEverySeconds-since)),Map.entry("optionsWatched",selected.size()),Map.entry("feedRepairs",feedRepairs));}
 public synchronized void liveResearch(){}
 public synchronized void sampleLive(){}
 public boolean hasBrokerExposure(){return execution.busy();}
 public synchronized void stopLive(String note){researchFeed.disconnect();ticks.clear(subscribed);selected=List.of();spots.clear();seen.clear();rotated=Instant.EPOCH;attempted=Instant.EPOCH;liveNote=note;}
}
