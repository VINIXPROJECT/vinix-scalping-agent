package com.marketai.commodity;

import com.marketai.audit.Ohlcv;
import com.marketai.notice.Notices;
import com.marketai.phase4.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;
import java.util.concurrent.Executors;

/**
 * Runs the commodity module: prices, signals, paper trades, the log and the alerts. It has its own threads, its own settings and its own saved state,
 * and shares nothing with the stock agents except the Upstox login, the notification list and Telegram.
 * There is no way from here to a real order: the only broker it accepts is one that says it is not real money.
 */
@Service
public class CommodityDesk {
    /** A signal that did not become a trade. One cross is one line, however many candles it was looked at. */
    public static final class Refusal { public String id, key, commodity, name, contract, reason, inventory; public int side, looks; public Instant first, at, crossAt; public double price, stop, target; public List<Check> checks = List.of(); public boolean tradedLater; }
    public static final class State { public List<PaperTrade> trades = new ArrayList<>(); public List<PaperTrade> providerResearch = new ArrayList<>(); public Map<String,Map<String,Object>> providerDecisions = new LinkedHashMap<>(); public List<Refusal> refusals = new ArrayList<>(); public Map<String, InventoryWatch.Seen> inventory = new HashMap<>(); public Map<String, Instant> told = new HashMap<>(); public boolean on = true; public long next = 1; }

    /** What is known about one commodity right now. */
    static final class Live {
        CommodityData.Contract contract; List<Ohlcv> bars = List.of(), context5=List.of(); Series series; int last = -1; Instant looked; CommodityBroker.Quote quote; Buildup buildup;
        EmaFibStrategy.Decision buy, sell; RegimeGate.Result regimeBuy, regimeSell; List<Check> gates = List.of(); String note = "Waiting for prices"; Double previous; int tries; Instant triedFor; Ohlcv check; Depth.Unit unit; Double marginBuy, marginSell; Instant marginAt = Instant.EPOCH, depthSeenAt;
    }
    private static final String KEY = "commodity-desk-v1"; private static final int KEEP_REFUSALS = 400;

    private final CommodityConfig k; private final CommodityData data; private final InventoryWatch inventory; private final CommodityBroker broker; private final Notices notices; private final Telegram telegram; private final Journal journal; private final Clock clock;
    private volatile CommodityClaude claude = CommodityClaude.off();
    private CommodityProviderState provider; private CommodityRemote remote; private LabConfig labConfig;
    private CommodityFeed feed; private CommodityMl ml; private EmergencyStop stop;
    @Autowired(required=false) void providers(CommodityProviderState provider, LabConfig lab, CommodityFeed feed, CommodityMl ml, EmergencyStop stop) {
        this.provider=provider;this.labConfig=lab;this.feed=feed;this.ml=ml;this.stop=stop;this.remote=new CommodityRemote(provider,clock);
        // No missing price history is called verified after a restart for separate experiments.
        for(var t:state.providerResearch)if(t.open()){t.estimatedExit=true;TradeManager.close(t,t.last>0?t.last:t.entry,clock.instant(),"Research recovery: price path unavailable",k,CommoditySpec.of(t.commodity));dirty=true;}
    }
    @jakarta.annotation.PreDestroy void closeProviders(){if(remote!=null)remote.shutdown();}
    public synchronized Map<String,Object> setProvider(String value){if(provider==null)throw new IllegalStateException("Provider not initialized");var before=provider.selection();provider.set(value);if(!before.equals(provider.selection()))remote.invalidate();return providerView();}
    public synchronized Map<String,Object> providerView(){return provider==null?mapOf("brain","OWN","claudeReady",false,"mode",state.on?"PAPER":"OFF"):mapOf("brain",provider.selection().mode(),"claudeReady",provider.view().get("claudeReady"),"generation",provider.selection().generation(),"mode",state.on?"PAPER":"OFF","model",provider.view().get("model"),"usage",provider.view().get("usage"),"apiError",provider.view().get("apiError"),"problem",provider.view().get("problem"));}
    private boolean emergency(){try{return stop!=null&&stop.active();}catch(RuntimeException e){return true;}} // cannot read it: treat as stopped
    void decider(CommodityClaude c) { claude = c; }
    private final Map<String, Live> live = new LinkedHashMap<>(); private final State state; private volatile boolean dirty; private boolean loadFailed, storageBlocked;
    private volatile MarketHours.Day hours; private volatile Instant hoursTried = Instant.EPOCH, contractsTried = Instant.EPOCH, quotesAt = Instant.EPOCH; private volatile LocalDate contractsFor; private volatile String problem; private volatile String loginProblem; private boolean caughtUp; private volatile Instant savedAt = Instant.EPOCH;

    @Autowired
    public CommodityDesk(CommodityConfig k, CommodityData data, InventoryWatch inventory, CommodityBroker broker, Notices notices, Telegram telegram, Journal journal) { this(k, data, inventory, broker, notices, telegram, journal, Clock.systemUTC()); }
    CommodityDesk(CommodityConfig k, CommodityData data, InventoryWatch inventory, CommodityBroker broker, Notices notices, Telegram telegram, Journal journal, Clock clock) {
        if (broker.realMoney()) throw new IllegalStateException("The commodity module is paper only in this phase");
        this.k = k; this.data = data; this.inventory = inventory; this.broker = broker; this.notices = notices; this.telegram = telegram; this.journal = journal; this.clock = clock;
        State s = null; try { s = journal.load(KEY, State.class).orElse(null); } catch (RuntimeException e) { loadFailed = true; problem = "Saved commodity trades could not be read; new entries blocked until recovery and restart"; }
        state = s == null ? new State() : s; inventory.restore(state.inventory); for (var x : CommoditySpec.ALL) live.put(x.id(), new Live());
    }

    /* ---------- the timed jobs ---------- */

    /** Live prices and open trades: every 2 seconds with a trade open, otherwise every 5. */
    @Scheduled(scheduler = "commodity", initialDelay = 45_000, fixedDelay = 1_000)
    public void prices() {
        var now = clock.instant(); boolean hasOpen; synchronized(this){hasOpen=state.trades.stream().anyMatch(PaperTrade::open)||state.providerResearch.stream().anyMatch(PaperTrade::open);}
        if ((!k.enabled&&!hasOpen) || !ready(now)) { save(); return; }
        boolean open; var keys = new LinkedHashSet<String>();
        synchronized (this) { open = state.trades.stream().anyMatch(PaperTrade::open)||state.providerResearch.stream().anyMatch(PaperTrade::open); for (var l : live.values()) if (l.contract != null) keys.add(l.contract.key()); for (var t : state.trades) if (t.open()) keys.add(t.contractKey); for(var t:state.providerResearch)if(t.open())keys.add(t.contractKey); }
        var h = hours; boolean trading = h != null && h.trading(now);
        if (!trading && !open || Duration.between(quotesAt, now).toMillis() < (open ? 1_900 : 4_900) || keys.isEmpty()) { save(); return; }
        quotesAt = now; Map<String, CommodityBroker.Quote> q;
        try { q = data.quotes(keys, now); problem = null; } catch (RuntimeException e) { problem = "Live prices could not be read. Open trades keep their stop and are checked as soon as prices are back."; return; }
        onQuotes(q, clock.instant()); save();
    }
    /** New finished candles, signals and entries. */
    @Scheduled(scheduler = "commodity", initialDelay = 50_000, fixedDelay = 4_000)
    public void candles() {
        var now = clock.instant(); if (!k.enabled || !ready(now)) return;
        if (!caughtUp) catchUp(now);
        answers(now);
        for (var s : CommoditySpec.ALL) try { refresh(s, now); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; } catch (RuntimeException e) { synchronized (this) { live.get(s.id()).note = "Candles could not be read; no new trades until they are back"; } observe(s,clock.instant(),"candle-error:"+now.getEpochSecond()/60,"Data quality","UNAVAILABLE",e.getClass().getSimpleName(),null); }
    }
    @Scheduled(scheduler = "commodity", initialDelay = 40_000, fixedDelay = 20_000)
    public void reports() {
        if (!k.enabled) return; var now = clock.instant();
        for (var type : List.of("gas", "oil")) { inventory.check(type, now); tellInventory(type, clock.instant()); }
        synchronized (this) { var m = inventory.saved(); if (m.size() != state.inventory.size() || m.entrySet().stream().anyMatch(e -> { var o = state.inventory.get(e.getKey()); return o == null || !Objects.equals(o.release, e.getValue().release); })) { state.inventory = new HashMap<>(m); dirty = true; } }
    }

    /** Login, today's exchange hours and today's contracts. */
    private boolean ready(Instant now) {
        var no = data.loginProblem(); if (no != null) { problem = loginProblem = no; return false; } if (loginProblem != null) { if (loginProblem.equals(problem)) problem = null; loginProblem = null; }
        var today = now.atZone(MarketHours.IST).toLocalDate(); var h = hours;
        if ((h == null || !h.date().equals(today) || !h.confirmed()) && Duration.between(hoursTried, now).toSeconds() >= 120) {
            hoursTried = now; try { hours = data.hours(today); } catch (RuntimeException e) { if (h == null || !h.date().equals(today)) hours = MarketHours.usual(today); }
        }
        if (!today.equals(contractsFor) && Duration.between(contractsTried, now).toSeconds() >= 60) {
            contractsTried = now;
            try {
                var c = data.contracts(today, k.rollDays);
                synchronized (this) { for (var s : CommoditySpec.ALL) { var l = live.get(s.id()); var x = c.get(s.id()); if (x == null) { l.contract = null; l.note = "No " + s.name() + " future in the broker's list"; } else if (l.contract == null || !l.contract.key().equals(x.key())) { var n = new Live(); n.contract = x; live.put(s.id(), n); } } }
                contractsFor = today;
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); } catch (Exception e) { problem = "The list of MCX contracts could not be loaded; trying again"; }
        }
        return contractsFor != null;
    }

    /* ---------- open trades ---------- */

    synchronized void onQuotes(Map<String, CommodityBroker.Quote> q, Instant now) {
        for (var l : live.values()) if (l.contract != null && q.containsKey(l.contract.key())) {see(l, q.get(l.contract.key()));if(remote!=null)remote.mark(l.contract.key(),l.quote,now);}
        for(var t:state.providerResearch)if(t.open()){
            var spec=CommoditySpec.of(t.commodity);var x=q.get(t.contractKey);var end=squareOff(t,now);
            if(x!=null&&x.fresh(now,CommodityBroker.TRADED_WITHIN)&&Double.isFinite(x.spreadPct())&&x.tradedAt().isAfter(t.openedAt)){
                double px=t.side>0?x.bid():x.ask();t.portfolioMarkAt=x.seenAt();TradeManager.price(t,px,now,k,spec);
                if(t.open()&&(end!=null&&!now.isBefore(end)||Duration.between(t.openedAt,now).toMinutes()>=k.maxHoldingMinutes))TradeManager.close(t,TradeManager.slip(t,px,k,spec),now,"Research time/session limit",k,spec);dirty=true;
            }else if(end!=null&&!now.isBefore(end.plusSeconds(600))){t.estimatedExit=true;TradeManager.close(t,TradeManager.slip(t,t.last,k,spec),now,"Research session end (estimated)",k,spec);dirty=true;}
        }
        for (var t : List.copyOf(state.trades)) {
            if (!t.open()) continue; var s = CommoditySpec.of(t.commodity); var x = q.get(t.contractKey); var end = squareOff(t, now);
            if (end != null && !now.isBefore(end)) { if (x != null && x.fresh(now, CommodityBroker.TRADED_WITHIN) && Double.isFinite(x.spreadPct())) { t.last = x.last(); double p = t.side > 0 ? x.bid() > 0 ? x.bid() : x.last() : x.ask() > 0 ? x.ask() : x.last(); tell(t, TradeManager.close(t, TradeManager.slip(t, p, k, s), now, "End of the trading day", k, s), now); } else if (Duration.between(end, now).toMinutes() >= 10) { t.estimatedExit = true; tell(t, TradeManager.close(t, TradeManager.slip(t, t.last, k, s), end, "End of the trading day (last known price)", k, s), now); } continue; }
            /* a price nobody traded recently is not proof that a stop or target was hit */
            if (x != null && x.fresh(now, CommodityBroker.TRADED_WITHIN) && Double.isFinite(x.spreadPct()) && x.tradedAt().isAfter(t.openedAt)) { double executable = t.side > 0 ? x.bid() : x.ask(); t.portfolioMarkAt = x.seenAt(); for (var e : TradeManager.price(t, executable, now, k, s)) tell(t, e, now); if (t.open() && Duration.between(t.openedAt, now).toMinutes() >= k.maxHoldingMinutes) tell(t, TradeManager.close(t, TradeManager.slip(t, executable, k, s), now, "Time limit", k, s), now); }
            if (t.open() && Duration.between(savedAt, now).toSeconds() >= 30) dirty = true;
        }
    }
    /** When this trade must be closed: some minutes before the exchange closes on the day it was opened. */
    private Instant squareOff(PaperTrade t, Instant now) {
        var d = t.openedAt.atZone(MarketHours.IST).toLocalDate(); var h = hours; if (h != null && h.date().equals(d) && h.close() != null) return h.close().minusSeconds(60L * k.squareOffBeforeClose);
        var u = MarketHours.usual(d); return u.close() == null ? now : u.close().minusSeconds(60L * k.squareOffBeforeClose);
    }
    /** After a restart: play the candles that were missed, so a stop that was hit while the app was off is not forgotten. */
    void catchUp(Instant now) {
        List<PaperTrade> l; synchronized (this) { l = state.trades.stream().filter(PaperTrade::open).toList(); }
        for (var t : l) try {
            var day = t.openedAt.atZone(MarketHours.IST).toLocalDate(); boolean today = day.equals(now.atZone(MarketHours.IST).toLocalDate());
            var bars = today ? data.today(t.contractKey, t.frame) : data.candles(t.contractKey, t.frame, day, day, false); synchronized (this) { replay(t, bars, now); }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; } catch (RuntimeException e) { return; }
        caughtUp = true;
    }
    void replay(PaperTrade t, List<Ohlcv> bars, Instant now) {
        var s = CommoditySpec.of(t.commodity); var end = squareOff(t, now); var from = t.checkedTo == null ? t.openedAt : t.checkedTo; Ohlcv before = null;
        for (var b : bars) {
            var stop = b.time().plusSeconds(60L * t.frame); if (b.time().isBefore(from) || stop.isAfter(now)) continue; if (end != null && !b.time().isBefore(end)) break; before = b;
            var events = TradeManager.candle(t, b.open(), b.high(), b.low(), b.close(), stop, k, s); if (!t.open()) t.estimatedExit = true; for (var e : events) tell(t, e, stop); if (!t.open()) return; // still open: its exit will be a real price
        }
        if (end != null && !now.isBefore(end)) { t.estimatedExit = true; tell(t, TradeManager.close(t, TradeManager.slip(t, before == null ? t.last > 0 ? t.last : t.entry : before.close(), k, s), end, "End of the trading day (the app was off, closed afterwards)", k, s), now); }
    }

    /* ---------- signals ---------- */

    private void refresh(CommoditySpec s, Instant now) throws InterruptedException {
        Live l; String key; boolean first; Instant want = Instant.ofEpochSecond(now.getEpochSecond() / (60L * k.frame) * (60L * k.frame)).minusSeconds(60L * k.frame); var h = hours;
        synchronized (this) {
            l = live.get(s.id()); if (l.contract == null) return; key = l.contract.key(); first = l.series == null;
            if (!first) {
                if (h == null || h.open() == null || now.isBefore(h.open().plusSeconds(60L * k.frame)) || now.isAfter(h.close().plusSeconds(120L * k.frame))) return;
                if (!l.series.at[l.last].isBefore(want) || now.getEpochSecond() % (60L * k.frame) < SETTLE) return;
            }
            /* a candle nobody traded in never comes; after 12 tries wait for the next one */
            if (want.equals(l.triedFor)) { if (l.tries >= 12) return; l.tries++; } else { l.triedFor = want; l.tries = 1; }
        }
        var day = now.atZone(MarketHours.IST).toLocalDate(); var bars = first ? data.candles(key, k.frame, day.minusDays(20), day.minusDays(1), true) : data.today(key, k.frame);
        if(k.frame!=5&&provider!=null&&CommodityDecisionProvider.of(provider.selection().mode()).remote()){
            try{var extra=l.context5.isEmpty()?data.candles(key,5,day.minusDays(20),day.minusDays(1),true):data.today(key,5);synchronized(this){if(live.get(s.id())!=l)return;var merge=new TreeMap<Instant,Ohlcv>();for(var b:l.context5)merge.put(b.time(),b);for(var b:CommodityMarketContext.completed(extra,5,clock.instant()))merge.put(b.time(),b);while(merge.size()>4000)merge.pollFirstEntry();l.context5=List.copyOf(merge.values());}}
            catch(RuntimeException e){synchronized(this){l.context5=List.of();}}
        }
        synchronized (this) { if (live.get(s.id()) != l || !first && !settled(l, bars, clock.instant())) return; }
        // Margin requests are outside the desk lock. Fetch the final quote after them; never reuse a screen quote on failure.
        Double buy = l.marginBuy, sell = l.marginSell; Instant marginAt = l.marginAt;
        if (marginAt.isBefore(now.minusSeconds(900))) {
            try { buy = data.margin(l.contract, 1); } catch (RuntimeException e) { buy = null; }
            try { sell = data.margin(l.contract, -1); } catch (RuntimeException e) { sell = null; }
            marginAt = clock.instant();
        }
        CommodityBroker.Quote finalQuote = null;
        try { finalQuote = data.quotes(List.of(key), clock.instant()).get(key); } catch (RuntimeException e) { /* Missing final quote means refusal. */ }
        synchronized (this) { if (live.get(s.id()) != l) return; l.marginBuy = buy; l.marginSell = sell; l.marginAt = marginAt; see(l, finalQuote); take(s, l, bars, clock.instant()); }
    }
    /**
     * Upstox still corrects a candle for some seconds after it has closed (seen on 29 Dec 2026: close and volume changed). So the first look comes
     * SETTLE seconds after the close, and a candle counts only when two looks in a row show the same; after 10 looks it is taken as it is.
     */
    static final int SETTLE = 12;
    boolean settled(Live l, List<Ohlcv> bars, Instant now) {
        Ohlcv newest = null; for (var b : bars) if (!b.time().plusSeconds(60L * k.frame).isAfter(now) && (newest == null || b.time().isAfter(newest.time()))) newest = b;
        if (newest == null) return false; if (newest.equals(l.check) || l.tries >= 10) return true; l.check = newest; return false;
    }
    /** Adds the finished candles and, when there is a new one, looks for a signal. */
    private static void see(Live l, CommodityBroker.Quote quote) { l.quote = quote; if (l.contract == null || quote == null) return; if (l.unit == null) l.unit = new Depth.Unit(l.contract.lotSize()); if (!Objects.equals(l.depthSeenAt,quote.seenAt())) { l.unit.see(quote.depth()); l.depthSeenAt=quote.seenAt(); } }
    synchronized void take(CommoditySpec s, Live l, List<Ohlcv> bars, Instant now) {
        var m = new TreeMap<Instant, Ohlcv>(); for (var b : l.bars) m.put(b.time(), b); for (var b : bars) if (!b.time().plusSeconds(60L * k.frame).isAfter(now)) m.put(b.time(), b);
        if (m.isEmpty()) { l.note = "No candles for this contract yet"; return; } var newest = m.lastKey();
        boolean fresh = l.looked == null || newest.isAfter(l.looked); if (!fresh && l.series != null) return;
        while (m.size() > 3000) m.pollFirstEntry(); l.bars = new ArrayList<>(m.values()); l.series = new Series(l.bars, k.ema); l.last = l.series.n - 1; l.looked = newest;
        var today = now.atZone(MarketHours.IST).toLocalDate(); l.previous = null; for (var b : l.bars) if (b.time().atZone(MarketHours.IST).toLocalDate().isBefore(today)) l.previous = b.close();
        look(s, l, now);
    }
    synchronized void look(CommoditySpec s, Live l, Instant now) {
        int i = l.last; l.buy = CrossStrategy.look(k.strategy, l.series, i, 1, k, s); l.sell = CrossStrategy.look(k.strategy, l.series, i, -1, k, s); l.buildup = Buildup.read(l.series, i, k);
        // The Market type agent on the same finished candles; with ema-cross-regime it can refuse the entry, with the older rules it is only written down.
        var tech = new Tech(l.bars, k.frame, 30, k.ema); l.regimeBuy = RegimeGate.check(tech, i, 1, k.regimePolicy(), k.adx(s.id()), null); l.regimeSell = RegimeGate.check(tech, i, -1, k.regimePolicy(), k.adx(s.id()), null);
        if (CrossStrategy.regime(k.strategy)) { l.buy = RegimeGate.apply(l.buy, l.regimeBuy); l.sell = RegimeGate.apply(l.sell, l.regimeSell); }
        long late = Duration.between(l.series.at[i].plusSeconds(60L * k.frame), now).toSeconds(); boolean current = late >= 0 && late <= 60L * k.frame && hours != null && hours.trading(now);
        l.gates = gates(s, l, now); l.note = current ? "Watching" : hours != null && hours.trading(now) ? "The last candle is " + late / 60 + " minutes old, so no new trade is taken from it" : "The market is closed";
        if (!current) { observe(s, now, "data:"+l.looked, "Data quality", "UNAVAILABLE", l.note, null); return; }
        observe(s, now, "data:"+l.looked, "Data quality", "PASS", "Finished candle at "+l.looked, null); tellMarket(s, l, now);
        boolean enforced = CrossStrategy.regime(k.strategy); var rb = l.regimeBuy; // every evaluation of the agent is kept, also when no strategy signal came
        observe(s, now, "regime:"+l.looked, "Market regime", rb.regime()==Regime.UNKNOWN?"UNAVAILABLE":enforced?"ENFORCED":"INFO", "Buy "+(l.regimeBuy.pass()?"allowed":"refused")+", sell "+(l.regimeSell.pass()?"allowed":"refused")+". "+rb.facts(), null);
        var selection=provider==null?null:provider.selection();
        if(selection!=null&&!provider.current(selection))return;
        var route=selection==null?null:CommodityDecisionProvider.of(selection.mode());
        if(route!=null&&route.remote()&&state.on&&!emergency()) remoteLook(s,l,now,selection);
        if(route==null||route.localMain()) for (var d : List.of(l.buy, l.sell)) if (d.state() == EmaFibStrategy.State.READY || d.state() == EmaFibStrategy.State.REFUSED) act(s, l, d, now);
    }

    /** Everything around the signal that can stop a trade: the mode, the hours, the inventory report, the US open. */
    List<Check> gates(CommoditySpec s, Live l, Instant now) {
        var c = new ArrayList<Check>(); var h = hours;
        c.add(LabDesk.size(s,l.contract));
        c.add(Check.of("Recovery", caughtUp, "Restart recovery must finish"));
        c.add(Check.of("Portfolio storage", !loadFailed && !storageBlocked, "Journal must be readable and writable; new entries fail closed"));
        if (!k.knownStrategy()) c.add(Check.of("Strategy setting", false, "\"" + k.strategy + "\" is not a known strategy, so nothing is traded (ema-cross-both, ema-cross-both-close, ema-cross or ema-fib)"));
        c.add(Check.of("Emergency stop", !emergency(), "Shared broker emergency halt"));
        c.add(Check.of("Paper mode", state.on && k.paper() && !broker.realMoney(), !k.paper() ? "The mode is not \"paper\", so nothing is traded" : state.on ? "On" : "You switched new trades off"));
        if (h == null || h.open() == null || !h.trading(now)) c.add(Check.of("Trading hours", false, h == null ? "Hours not known yet" : h.open() == null ? h.note() : "MCX is closed now"));
        else {
            var from = h.open().plusSeconds(60L * k.skipOpenMinutes); var to = h.close().minusSeconds(60L * k.lastEntryBeforeClose); boolean ok = !now.isBefore(from) && now.isBefore(to);
            c.add(Check.of("Trading hours", ok, ok ? "Open. New trades until " + InventoryWatch.clock(to) : "New trades only from " + InventoryWatch.clock(from) + " to " + InventoryWatch.clock(to)));
        }
        if (s.inventory().isEmpty()) c.add(Check.of("Inventory report", true, "No weekly report for " + s.name())); else { var v = inventory.state(s.inventory(), now); c.add(Check.of("Inventory report", v.clear(), v.text())); }
        c.add(l.series == null ? Check.unknown("US market open", "No candles yet") : MarketHours.filter(l.series, l.last, now, k)); return c;
    }

    private synchronized void act(CommoditySpec s, Live l, EmaFibStrategy.Decision d, Instant now) {
        if(provider!=null&&(!provider.current(provider.selection())||provider.selection().mode()==CommodityProviderState.Mode.CLAUDE))return;
        l.gates=gates(s,l,now);
        long started = System.nanoTime();
        var key = s.id() + "|" + d.side() + "|" + d.crossAt(); if (state.trades.stream().anyMatch(t -> key.equals(t.signalKey)||l.contract!=null&&Objects.equals(t.contractKey,l.contract.key())&&t.side==d.side()&&Objects.equals(t.signalOrigin,d.crossAt()))) return;   // one cross, one trade
        var all = new ArrayList<>(d.checks()); all.addAll(l.gates); double entry = d.price(), target = d.target(); CommodityBroker.Fill fill = null;
        if (d.ready() && l.gates.stream().allMatch(Check::passed)) {
            see(l,l.quote);
            fill = CommodityPortfolio.fill(s, k, d.side(), l.quote, l.unit, now);
            if (fill.price() == null) all.add(Check.of("Order", false, fill.problem()));
            else {
                entry = fill.price(); target = EmaFibStrategy.target(entry, d.stop(), d.side(), k, s); double ran = d.side() * (entry - d.price());
                all.add(Check.of("Order", ran <= 0.5 * d.atr(), ran <= 0.5 * d.atr() ? "Filled on paper at " + entry : "Price had already moved on to " + entry));
            }
        }
        all.addAll(CrossStrategy.fillChecks(k.strategy, d, entry, target, k)); all.addAll(Risk.trade(s, k, d.side(), entry, d.stop(), target)); all.addAll(Risk.day(s, k, state.trades, now, Risk.loss(s, k, d.side(), entry, d.stop())));
        double risk = Risk.loss(s, k, d.side(), entry, d.stop());
        Double actualMargin = l.marginAt.isBefore(now.minusSeconds(900)) ? null : d.side()>0 ? l.marginBuy : l.marginSell;
        var admission = CommodityPortfolio.check(k, state.trades, s, l.contract==null?null:l.contract.key(), d.side(), d.crossAt(), entry, d.stop(), d.atr(), risk, actualMargin, now);
        all.addAll(admission.checks());
        var bad = all.stream().filter(c -> !c.passed()).toList();
        var gate = d.side() > 0 ? l.regimeBuy : l.regimeSell; var regime = gate == null ? Regime.UNKNOWN : gate.regime(); boolean enforced = CrossStrategy.regime(k.strategy);
        observe(s,now,key,"Market regime",regime==Regime.UNKNOWN?"UNAVAILABLE":enforced?(gate.pass()?"PASS":"BLOCK"):"INFO",(gate==null?"Not worked out":gate.facts().toString())+(enforced?"; enforced entry filter":"; observational for this baseline"),null);
        observe(s, now, key, "Strategy candidates", d.ready()?"PASS":"BLOCK", d.text(), null);
        observe(s, now, key, "Portfolio risk", admission.checks().stream().allMatch(Check::passed)?"PASS":"BLOCK", admission.checks().stream().filter(c->!c.passed()).map(c->c.name()+": "+c.text()).reduce((a,b)->a+"; "+b).orElse("All portfolio checks passed"), null);
        observe(s, now, key, "Final validation", bad.isEmpty()&&fill!=null&&fill.price()!=null?"PASS":"BLOCK", bad.stream().map(c->c.name()+": "+c.text()).reduce((a,b)->a+"; "+b).orElse("Final checks complete"), (System.nanoTime()-started)/1e6);
        if (fill == null || fill.price() == null || !bad.isEmpty()) { refuse(s, l, d, key, entry, target, all, bad, now); return; }
        if (provider==null&&claude.on()) { // Legacy test/research hook; production routes through independent provider. Claude decides: a yes is needed on top of every rule; it cannot change entry, stop, target or size
            var v = claude.get(key);
            if (v == null) { claude.ask(key, s.name(), d, question(s, l, d, entry, target, all, now), now); observe(s, now, key, "Claude decision", "PENDING", "Asked Claude; the trade waits for the answer", null); return; }
            if (v.state == CommodityClaude.State.WAITING) return;
            var c = Check.of("Claude decision", v.state == CommodityClaude.State.TAKE, (v.state == CommodityClaude.State.TAKE ? "Take" : v.state == CommodityClaude.State.SKIP ? "Skip" : "No answer") + (v.confidence == null ? "" : String.format(Locale.ROOT, " (%.0f%% sure)", v.confidence * 100)) + ": " + v.reason);
            all.add(c); observe(s, now, key, "Claude decision", c.passed() ? "PASS" : "BLOCK", c.text(), null);
            if (!c.passed()) { refuse(s, l, d, key, entry, target, all, List.of(c), now); return; }
        }

        Instant admissionAt = clock.instant();
        if (emergency() || !state.on || admissionAt.isBefore(now) || Duration.between(l.quote.seenAt(),admissionAt).getSeconds() >= k.portfolioQuoteSeconds || hours==null || !hours.trading(admissionAt)) {
            all.add(Check.of("Final admission freshness",false,"Quote or market window expired during checks")); observe(s,now,key,"Final validation","BLOCK","Quote or market window expired during checks",null); refuse(s,l,d,key,entry,target,all,List.of(all.get(all.size()-1)),admissionAt); return;
        }
        var t = new PaperTrade(); t.id = String.format("C%05d", state.next++); t.commodity = s.id(); t.name = s.name(); t.contractKey = l.contract.key(); t.contract = l.contract.symbol(); t.strategy = CrossStrategy.name(k.strategy); t.version = CrossStrategy.version(k.strategy); t.signalKey = key; t.side = d.side(); t.frame = k.frame; t.quantity = "1 lot (" + s.lot() + ")"; t.perPoint = s.perPoint();
        t.signalAt = d.at().plusSeconds(60L * k.frame); t.openedAt = admissionAt; t.checkedTo = admissionAt; t.signalPrice = d.price(); t.entry = entry; t.initialStop = t.stop = d.stop(); t.target = target; t.risk = d.side() * (entry - d.stop()); t.riskInr = Risk.loss(s, k, d.side(), entry, d.stop()); t.plannedCosts = Risk.directionalCosts(s, k, d.side(), entry, target); t.last = t.best = entry;
        t.portfolioVersion = CommodityPortfolio.VERSION; t.marginInr = admission.margin(); t.marginSource = admission.marginSource(); t.portfolioMarkAt = l.quote.seenAt(); t.last = d.side()>0?l.quote.bid():l.quote.ask(); t.signalOrigin = d.crossAt(); t.atr = d.atr();
        t.regime = regime.name(); if (gate != null) { t.facts = new LinkedHashMap<>(); for (var e : gate.facts().entrySet()) if (e.getValue() instanceof Number x) t.facts.put(e.getKey(), x.doubleValue()); }
        t.family = CrossStrategy.cross(k.strategy)?"ema50-cross":"ema-fib"; t.decidedBy = provider==null&&claude.on() ? "CLAUDE" : "OWN"; t.providerGeneration=provider==null?null:provider.selection().generation(); t.opportunityId=l.contract.key()+"|"+l.looked; t.providerModel=provider==null&&claude.on()?"Legacy Claude approval":"Local Java";
        t.checks = List.copyOf(all); t.fibonacci = d.fib() == null ? Map.of() : d.fib().levels(); t.inventory = all.stream().filter(c -> c.name().equals("Inventory report")).findFirst().map(Check::text).orElse(""); t.buildup = l.buildup == null ? "" : l.buildup.kind();
        t.why = all.stream().filter(c -> List.of("50 EMA cross", "Confirmation", "Retest", "Candle", "Fibonacci", "Momentum", "Volume").contains(c.name())).map(c -> c.name() + ": " + c.text()).reduce((a, b) -> a + ". " + b).orElse("");
        state.trades.add(t); dirty = true;
        // The synchronized admission and durable save reserve the lot before another signal is considered.
        // Do not truncate financial history; earlier versions may already have discarded old trades.
        try { journal.save(KEY, state); storageBlocked = false; savedAt = now; }
        catch (RuntimeException e) { state.trades.remove(t); storageBlocked = true; problem = "Portfolio admission could not be persisted; new entries blocked"; observe(s,now,key,"Final validation","BLOCK",problem,null); all.add(Check.of("Portfolio storage", false, problem)); refuse(s,l,d,key,entry,target,all,List.of(all.get(all.size()-1)),now); return; }
        state.refusals.stream().filter(r -> key.equals(r.key)).forEach(r -> r.tradedLater = true);
        tell("Commodity trade", "INFO", d.word() + " " + s.name() + " on paper at " + entry, "Stop " + t.stop + ", target " + t.target + ". Risk " + Risk.inr(t.riskInr) + " for one lot, 1 to " + (long) k.targetR + ".", s.name(), t.id + "-open", now, true);
    }
    /** What Claude sees: the setup, the checks, the market type and the last 20 finished candles. */
    private Map<String, Object> question(CommoditySpec s, Live l, EmaFibStrategy.Decision d, double entry, double target, List<Check> all, Instant now) {
        var z = l.series; int i = l.last; var bars = new ArrayList<Map<String, Object>>(); for (int j = Math.max(0, i - 19); j <= i; j++) bars.add(mapOf("at", z.at[j], "o", z.o[j], "h", z.h[j], "l", z.l[j], "c", z.c[j], "v", z.v[j], "ema50", num(z.ema[j])));
        var gate = d.side() > 0 ? l.regimeBuy : l.regimeSell;
        return mapOf("commodity", s.name(), "contract", l.contract == null ? null : l.contract.symbol(), "side", d.side() > 0 ? "BUY" : "SELL", "candleMinutes", k.frame, "entry", entry, "stop", d.stop(), "target", target, "atr", num(d.atr()),
                "lossAtStopInr", Math.round(Risk.loss(s, k, d.side(), entry, d.stop())), "strategy", CrossStrategy.name(k.strategy), "why", d.text(), "marketType", gate == null ? null : gate.facts(), "buildup", l.buildup == null ? null : l.buildup.kind(),
                "checks", all.stream().map(c -> c.name() + ": " + c.text()).toList(), "losingTradesToday", CommodityPortfolio.lossesToday(state.trades, s.id(), now), "candles", bars);
    }
    /** New provider requests are dispatched once per completed main-desk candle, even without a crossover. */
    private List<CommodityMarketContext.Candidate> remoteCandidates(CommoditySpec spec,Live l,Instant now){
        var bars=CommodityMarketContext.completed(l.bars,k.frame,now);if(bars.isEmpty()||l.contract==null)return List.of();
        var t=new Tech(bars,k.frame,labConfig.openingMinutes);int i=t.n-1;
        var h=CommodityMarketContext.aggregate(bars,k.frame,60,now);var up=h.isEmpty()?null:new Tech(h,60,labConfig.openingMinutes);
        FlowView flow=feed==null?null:feed.view(l.contract.key(),bars,t.s.atr[i],CommodityMarketContext.n(t.vwap[i]));
        int dte=(int)java.time.temporal.ChronoUnit.DAYS.between(now.atZone(MarketHours.IST).toLocalDate(),l.contract.expiry());
        String event=spec.inventory().isEmpty()?"NONE":inventory.state(spec.inventory(),now).clear()?"NONE":"DURING";
        return CommodityMarketContext.candidates(spec,t,up,i,k,labConfig,flow,dte,event);
    }
    private static List<Ohlcv> tail(List<Ohlcv> b){return List.copyOf(b.subList(Math.max(0,b.size()-20),b.size()));}
    private void remoteLook(CommoditySpec s,Live l,Instant now,CommodityProviderState.Selection selection){
        if(remote==null||storageBlocked||!k.enabled||!state.on||emergency()||!provider.current(selection)||selection.mode()!=CommodityProviderState.Mode.CLAUDE||hours==null||!hours.trading(now)||l.contract==null||l.quote==null||!l.quote.fresh(now,CommodityBroker.TRADED_WITHIN)||l.gates.stream().anyMatch(c->!c.passed()))return;
        if(state.trades.stream().anyMatch(t->t.open()&&s.id().equals(t.commodity)))return;
        var options=new ArrayList<CommodityMarketContext.Candidate>();
        for(var c:remoteCandidates(s,l,now)){
            var fill=CommodityPortfolio.fill(s,k,c.plan().side(),l.quote,l.unit,now);if(fill.price()==null)continue;
            double entry=fill.price(),target=LabRules.target(c.plan(),entry,c.stop(),s);
            if(LabRules.after(c.plan(),c.setup(),c.scene(),entry,c.stop(),target,k,labConfig).stream().anyMatch(x->!x.passed())||Risk.trade(s,k,c.plan().side(),entry,c.stop(),target,Math.max(k.targetR,c.plan().targetR()),Math.max(k.minNetR,c.plan().minNetR())).stream().anyMatch(x->!x.passed()))continue;
            int side=c.plan().side(); double risk=Risk.loss(s,k,side,entry,c.stop());
            if(state.trades.stream().anyMatch(x->Objects.equals(x.contractKey,l.contract.key())&&x.side==side&&Objects.equals(x.signalOrigin,c.setup().origin())))continue;
            if(Risk.day(s,k,state.trades,now,risk).stream().anyMatch(x->!x.passed()))continue;
            Double margin=l.marginAt.isBefore(now.minusSeconds(900))?null:side>0?l.marginBuy:l.marginSell;
            var admission=CommodityPortfolio.check(k,state.trades,s,l.contract.key(),side,c.setup().origin(),entry,c.stop(),c.scene().t().s.atr[c.scene().i()],risk,margin,now);
            if(admission.checks().stream().anyMatch(x->!x.passed()))continue;
            options.add(new CommodityMarketContext.Candidate(c.plan(),c.setup(),c.scene(),entry,c.stop(),target,c.checks()));
        }
        if(options.isEmpty()){observe(s,now,"remote-preflight:"+l.looked,"Claude decision","BLOCK","No executable approved candidate after portfolio checks; no paid request",null);return;}
        var bars=CommodityMarketContext.completed(l.bars,k.frame,now);var t=new Tech(bars,k.frame,labConfig.openingMinutes);int i=t.n-1;if(i<0||Duration.between(bars.get(bars.size()-1).time().plusSeconds(k.frame*60L),now).getSeconds()>120)return;
        var market=new LinkedHashMap<String,Object>();market.put("indicators",CommodityMarketContext.indicators(t,i));market.put("orderBlockContext",com.marketai.strategy.OrderBlockContext.detect(bars,now,l.quote.last(),t.s.atr[i],k.frame));market.put("regime",Regime.read(t,i,k.adx(s.id())));market.put("buildup",l.buildup);market.put("flow",feed==null?null:feed.view(l.contract.key(),bars,t.s.atr[i],CommodityMarketContext.n(t.vwap[i])));
        for(int frame:new int[]{5,15,30,60}){var base=frame==5&&k.frame!=5?l.context5:bars;var b=CommodityMarketContext.aggregate(base,frame==5&&k.frame!=5?5:k.frame,frame,now);if(!b.isEmpty()&&Duration.between(b.get(b.size()-1).time().plusSeconds(frame*60L),now).getSeconds()>frame*60L)b=List.of();market.put("candles"+frame,b.isEmpty()?null:tail(b));if(!b.isEmpty()){var tt=new Tech(b,frame,labConfig.openingMinutes);market.put("indicators"+frame,CommodityMarketContext.indicators(tt,tt.n-1));}}
        market.put("quote",l.quote);market.put("changePct",l.previous==null||l.previous<=0?null:(l.quote.last()/l.previous-1)*100);market.put("gates",l.gates);market.put("remainingSessionMinutes",hours==null||hours.close()==null?null:Duration.between(now,hours.close()).toMinutes());market.put("portfolio",portfolio(now));
        var recent=state.trades.stream().filter(x->s.id().equals(x.commodity)&&CommodityPortfolio.known(x)&&x.closedAt!=null&&!x.closedAt.isAfter(now)).sorted(Comparator.comparing((PaperTrade x)->x.closedAt).reversed()).limit(30).toList();
        market.put("recentVerified",recent.stream().limit(8).map(x->mapOf("strategy",x.strategy,"provider",x.decidedBy,"regime",x.regime,"side",x.side,"netR",x.netR,"netInr",x.netInr,"exit",x.exitReason)).toList());
        var history=new LinkedHashMap<String,List<PaperTrade>>();for(var x:recent)history.computeIfAbsent(x.strategy+"|"+x.regime+"|"+x.decidedBy,z->new ArrayList<>()).add(x);market.put("historicalPerformance",history.entrySet().stream().map(e->mapOf("group",e.getKey(),"count",e.getValue().size(),"net",e.getValue().stream().mapToDouble(x->x.netInr).sum())).toList());
        market.put("ownSetup",mapOf("buy",signal(l.buy),"sell",signal(l.sell)));market.put("openTrades",state.trades.stream().filter(x->x.open()&&s.id().equals(x.commodity)).map(x->mapOf("id",x.id,"side",x.side,"entry",x.entry,"stop",x.stop,"target",x.target,"last",x.last)).toList());
        var views=new ArrayList<Map<String,Object>>();for(var c:options){var v=new LinkedHashMap<>(c.view());if(ml!=null){var tmp=LabRules.trade(c.plan(),c.setup(),c.scene(),c.entry(),c.stop(),c.target(),now,k,labConfig,0,null);ml.opinion(c.plan(),tmp);v.put("mlProbability",tmp.probability);v.put("mlExpectedR",tmp.expectedR);v.put("mlModel",tmp.model);}views.add(v);}
        var ctx=new CommodityMarketContext(l.contract.key()+"|"+l.looked,now,s.id(),l.contract,market,views);
        String requestKey=selection.generation()+"|"+ctx.opportunity();if(state.providerDecisions.containsKey(requestKey))return;
        // Reserve the evaluation durably before the paid request; restart cannot repeat the same generation/candle.
        state.providerDecisions.put(requestKey,mapOf("opportunity",ctx.opportunity(),"commodity",s.id(),"generation",selection.generation(),"asked",now,"status","RESERVED","reason","Request reserved; outcome unavailable until recorded"));
        while(state.providerDecisions.size()>2000)state.providerDecisions.remove(state.providerDecisions.keySet().iterator().next());dirty=true;save();if(storageBlocked)return;
        remote.send(selection,ctx,options,()->remoteStillAllowed(s,selection,ctx,options));observe(s,now,ctx.opportunity(),"Claude decision","PENDING","Independent strategy candidates: "+options.size(),null);
    }
    private synchronized boolean remoteStillAllowed(CommoditySpec s,CommodityProviderState.Selection selection,CommodityMarketContext ctx,List<CommodityMarketContext.Candidate> options){
        Instant now=clock.instant();var l=live.get(s.id());if(storageBlocked||!k.enabled||!state.on||emergency()||!provider.current(selection)||selection.mode()!=CommodityProviderState.Mode.CLAUDE||hours==null||!hours.trading(now)||l==null||l.contract==null||!ctx.opportunity().equals(l.contract.key()+"|"+l.looked)||l.quote==null||state.trades.stream().anyMatch(t->t.open()&&s.id().equals(t.commodity)))return false;
        if(gates(s,l,now).stream().anyMatch(x->!x.passed()))return false;
        var current=remoteCandidates(s,l,now);
        for(var c:options){if(current.stream().noneMatch(x->x.plan().id().equals(c.plan().id())&&Objects.equals(x.setup().origin(),c.setup().origin())&&Math.abs(x.stop()-c.stop())<1e-8))continue;int side=c.plan().side();var f=CommodityPortfolio.fill(s,k,side,l.quote,l.unit,now);if(f.price()==null)continue;double entry=f.price(),risk=Risk.loss(s,k,side,entry,c.stop());
            if(Risk.trade(s,k,side,entry,c.stop(),c.target(),Math.max(k.targetR,c.plan().targetR()),Math.max(k.minNetR,c.plan().minNetR())).stream().anyMatch(x->!x.passed())||Risk.day(s,k,state.trades,now,risk).stream().anyMatch(x->!x.passed()))continue;
            Double margin=l.marginAt.isBefore(now.minusSeconds(900))?null:side>0?l.marginBuy:l.marginSell;
            if(CommodityPortfolio.check(k,state.trades,s,l.contract.key(),side,c.setup().origin(),entry,c.stop(),c.scene().t().s.atr[c.scene().i()],risk,margin,now).checks().stream().allMatch(Check::passed))return true;
        }return false;
    }
    /** Obtain a new executable quote outside the desk lock; final checks and durable reservation inside. */
    void answers(Instant now) {
        if(remote==null){for(var v:claude.due(now)){var s=CommoditySpec.ALL.stream().filter(x->x.name().equals(v.commodity)).findFirst().orElse(null);if(s==null)continue;synchronized(this){var l=live.get(s.id());if(l==null||l.series==null||l.quote==null||!claude.on())continue;act(s,l,v.decision,now);}}return;}
        for(var r:remote.due(now)){
            CommodityBroker.Quote q=null;if(!r.invalid&&r.answer!=null&&!r.answer.decision().equals("SKIP"))try{q=data.quotes(List.of(r.context.contract().key()),clock.instant()).get(r.context.contract().key());}catch(RuntimeException ignored){}
            synchronized(this){String result=admitRemote(r,q,clock.instant());r.reason=result; if(!result.startsWith("Accepted"))r.status="REJECTED";state.providerDecisions.put(r.selection.generation()+"|"+r.context.opportunity(),r.view());while(state.providerDecisions.size()>2000)state.providerDecisions.remove(state.providerDecisions.keySet().iterator().next());dirty=true;save();}
        }
    }
    private String admitRemote(CommodityRemote.Request r,CommodityBroker.Quote quote,Instant now){
        if(r.invalid||storageBlocked||r.selection.mode()!=CommodityProviderState.Mode.CLAUDE||!provider.current(r.selection)||!state.on||!k.enabled||emergency())return "Provider changed, trading stopped or setup invalidated";
        var answer=r.answer;if(answer==null||answer.decision().equals("SKIP"))return r.reason;
        if(!now.isBefore(r.deadline)||!now.isBefore(answer.expires()))return "Approval expired before final execution";
        var spec=CommoditySpec.of(r.context.commodity());var l=live.get(spec.id());if(l==null||l.contract==null||!l.contract.key().equals(r.context.contract().key())||l.series==null)return "Contract changed";
        if(!r.context.opportunity().equals(l.contract.key()+"|"+l.looked))return "Completed candle changed";
        see(l,quote);l.gates=gates(spec,l,now);if(l.gates.stream().anyMatch(c->!c.passed()))return "Current gate refused: "+l.gates.stream().filter(c->!c.passed()).map(Check::text).toList();
        var original=r.candidates.stream().filter(c->c.plan().id().equals(answer.strategy())).findFirst().orElse(null);var c=remoteCandidates(spec,l,now).stream().filter(x->x.plan().id().equals(answer.strategy())).findFirst().orElse(null);
        if(c==null||original==null||r.invalidCandidates.contains(answer.strategy())||!c.setup().origin().equals(original.setup().origin())||Math.abs(c.stop()-original.stop())>1e-8)return "Original technical setup no longer valid";
        int side=c.plan().side();var fill=CommodityPortfolio.fill(spec,k,side,quote,l.unit,now);if(fill.price()==null)return fill.problem();double entry=fill.price();
        if(side*(quote.last()-c.stop())<=0||side*((side>0?quote.bid():quote.ask())-c.stop())<=0||entry<answer.entryLow()||entry>answer.entryHigh()||side*(entry-c.stop())<=0||side*(original.target()-entry)<=0)return "Executable price outside approved zone or levels";
        var all=new ArrayList<Check>(c.checks());all.addAll(l.gates);all.addAll(LabRules.after(c.plan(),c.setup(),c.scene(),entry,c.stop(),original.target(),k,labConfig));all.addAll(Risk.trade(spec,k,side,entry,c.stop(),original.target(),Math.max(k.targetR,c.plan().targetR()),Math.max(k.minNetR,c.plan().minNetR())));
        boolean research=false;var account=state.trades;String key=l.contract.key()+"|"+side+"|"+c.setup().origin();
        if(account.stream().anyMatch(t->key.equals(t.signalKey)||Objects.equals(t.contractKey,l.contract.key())&&t.side==side&&Objects.equals(t.signalOrigin,c.setup().origin())||t.open()&&spec.id().equals(t.commodity)))return "Duplicate setup or existing commodity position";
        double risk=Risk.loss(spec,k,side,entry,c.stop());all.addAll(Risk.day(spec,k,account,now,risk));Double margin=l.marginAt.isBefore(now.minusSeconds(900))?null:side>0?l.marginBuy:l.marginSell;
        var admission=CommodityPortfolio.check(k,account,spec,l.contract.key(),side,c.setup().origin(),entry,c.stop(),c.scene().t().s.atr[c.scene().i()],risk,margin,now);all.addAll(admission.checks());if(all.stream().anyMatch(x->!x.passed()))return "Final checks refused: "+all.stream().filter(x->!x.passed()).map(x->x.name()+": "+x.text()).toList();
        Instant at=clock.instant();if(!at.isBefore(r.deadline)||!at.isBefore(answer.expires())||hours==null||!hours.trading(at)||!provider.current(r.selection)||Duration.between(quote.seenAt(),at).getSeconds()>=k.portfolioQuoteSeconds)return "Final admission expired";
        var t=LabRules.trade(c.plan(),c.setup(),c.scene(),entry,c.stop(),original.target(),at,k,labConfig,admission.margin(),new LabRules.Quote4(quote.spreadPct(),Double.NaN));
        t.id=String.format(research?"CR%05d":"C%05d",state.next++);t.version=CommodityRemote.VERSION+"/"+Plan.VERSION;t.contractKey=l.contract.key();t.contract=l.contract.symbol();t.expiry=l.contract.expiry();t.signalKey=key;t.decidedBy="CLAUDE";t.providerGeneration=r.selection.generation();t.providerModel=provider.model();t.opportunityId=r.context.opportunity();t.checks=List.copyOf(all);t.portfolioVersion=CommodityPortfolio.VERSION;t.marginSource=admission.marginSource();t.portfolioMarkAt=quote.seenAt();t.last=side>0?quote.bid():quote.ask();t.why=answer.reason();t.breakEvenAt=null;t.trail=null;t.exitRule=null;t.holdMinutes=null; // main desk and research use identical existing deterministic exits
        account.add(t);try{journal.save(KEY,state);savedAt=at;dirty=true;}catch(RuntimeException e){account.remove(t);storageBlocked=true;return "Storage failure: no trade recorded";}
        observe(spec,at,t.opportunityId,"Claude decision","PASS",answer.strategy()+" | "+answer.reason(),(double)Duration.between(r.context.asOf(),at).toMillis());return "Accepted "+(research?"independent paper research ":"main paper trade ")+t.id+" at "+entry+", stop "+t.stop+", target "+t.target;
    }
    private void refuse(CommoditySpec s, Live l, EmaFibStrategy.Decision d, String key, double entry, double target, List<Check> all, List<Check> bad, Instant now) {
        var r = state.refusals.stream().filter(x -> key.equals(x.key)).findFirst().orElse(null);
        if (r == null) { r = new Refusal(); r.id = String.format("R%05d", state.next++); r.key = key; r.commodity = s.id(); r.name = s.name(); r.side = d.side(); r.crossAt = d.crossAt(); r.first = now; state.refusals.add(r); while (state.refusals.size() > KEEP_REFUSALS) state.refusals.remove(0); }
        r.at = now; r.looks++; r.contract = l.contract==null?null:l.contract.symbol(); r.price = entry; r.stop = d.stop(); r.target = target; r.checks = List.copyOf(all); r.reason = bad.stream().map(c -> c.name() + ": " + c.text()).reduce((a, b) -> a + ". " + b).orElse("No price to fill at");
        r.inventory = all.stream().filter(c -> c.name().equals("Inventory report")).findFirst().map(Check::text).orElse(""); dirty = true;
    }

    /* ---------- alerts ---------- */

    private void tellMarket(CommoditySpec s, Live l, Instant now) {
        var b = l.buildup; int i = l.last; double price = l.series.c[i];
        if (b.clear() && b.side() != 0 && due("buildup|" + s.id() + "|" + b.side(), k.buildupAlertMinutes, now)) {
            var m = b.side() > 0 ? l.series : l.series.mirror(); double stop = EmaFibStrategy.suggestStop(m, i, b.side(), k, s, Fibonacci.read(m, i, k.fibBars, b.side())), target = EmaFibStrategy.target(price, stop, b.side(), k, s);
            tell("Commodity buildup", b.side() > 0 ? "GOOD" : "BAD", s.name() + ": " + b.kind() + " at " + price, String.format(Locale.ROOT, "Open interest %+.1f%%, volume %.1f times the usual, %s. If you follow it: entry %s, stop %s, target %s, 1 to %.0f. Information only, not a trade.", b.oiPct(), b.volumeRatio(), InventoryWatch.clock(now), price, stop, target, k.targetR), s.name(), "bu-" + s.id() + "-" + l.series.at[i], now, true);
        }
        if (MarketHours.sudden(l.series, i, k) && due("sudden|" + s.id(), 30, now)) tell("Commodity move", "WAIT", s.name() + ": sudden move to " + price, String.format(Locale.ROOT, "This candle is %.1f times the normal size.", l.series.range(i) / l.series.atr[i - 1]), s.name(), "sm-" + s.id() + "-" + l.series.at[i], now, false);
        if (MarketHours.global(now.atZone(MarketHours.IST).toLocalDate(), k).in(now)) { int up = breakout(l.series, i, k); if (up != 0 && due("break|" + s.id() + "|" + up, 60, now)) tell("Commodity move", "INFO", s.name() + ": possible breakout " + (up > 0 ? "up" : "down") + " at " + price, "Beyond the " + (up > 0 ? "highest" : "lowest") + " price of the last 20 candles with strong volume, near the US open.", s.name(), "bo-" + s.id() + "-" + l.series.at[i], now, false); }
    }
    static int breakout(Series s, int i, CommodityConfig k) {
        if (i < 21 || !(s.volumeRatio(i) >= k.breakoutVolume)) return 0; double hi = -1e18, lo = 1e18; for (int j = i - 20; j < i; j++) { hi = Math.max(hi, s.h[j]); lo = Math.min(lo, s.l[j]); } return s.c[i] > hi ? 1 : s.c[i] < lo ? -1 : 0;
    }
    private synchronized void tellInventory(String type, Instant now) {
        var h = hours; if (h == null || !h.trading(now)) return; var v = inventory.state(type, now); if (v.clear()) return;
        var names = CommoditySpec.ALL.stream().filter(s -> s.inventory().equals(type)).map(CommoditySpec::name).reduce((a, b) -> a + ", " + b).orElse(""); var about = v.state().equals("SOON") ? v.next() : v.last(); var key = "inv-" + type + "-" + about + "-" + (v.state().equals("WAITING") ? "w" : "b");
        if (state.told.putIfAbsent(key, now) != null) return; dirty = true; tell("Commodity inventory", "WAIT", names + ": new trades are paused", v.text() + " Open trades keep their stop and target.", names, key, now, true);
    }
    private boolean due(String key, int minutes, Instant now) { var t = state.told.get(key); if (t != null && Duration.between(t, now).toMinutes() < minutes) return false; state.told.put(key, now); dirty = true; return true; }
    @Autowired(required=false) private com.marketai.crew.AgentIntelligence agentIntelligence;
    private void observe(CommoditySpec s, Instant now, String key, String stage, String verdict, String evidence, Double ms) {
        if(agentIntelligence!=null) try { agentIntelligence.record("commodity:"+s.id()+":"+key, now, s.name(), stage, CrossStrategy.version(k.strategy), verdict, evidence, ms); } catch(RuntimeException e) { org.slf4j.LoggerFactory.getLogger(getClass()).warn("Commodity observation failed", e); }
    }
    private void tell(PaperTrade t, TradeManager.Event e, Instant now) {
        if(agentIntelligence!=null&&"CLOSED".equals(e.kind()))try{long started=System.nanoTime();var r=com.marketai.crew.PostTradeAnalysis.commodity(t,state.trades);var at=t.closedAt==null?now:t.closedAt;String id="commodity-trade:"+t.id;
            agentIntelligence.record(id,at,t.name,"Exit management",t.strategy,t.estimatedExit?"UNAVAILABLE":"INFO",Objects.toString(t.exitReason,"unknown"),null);
            agentIntelligence.record(id,at,t.name,"Post-trade analysis",t.strategy,"INFO",r.findings().stream().map(x->x.category()+": "+x.confidence()).collect(java.util.stream.Collectors.joining(", ")),(System.nanoTime()-started)/1e6);
        }catch(RuntimeException x){org.slf4j.LoggerFactory.getLogger(getClass()).warn("Commodity post-trade review failed",x);}
        dirty = true; boolean closed = e.kind().equals("CLOSED"); if (closed) save(); tell("Commodity trade", !closed ? "INFO" : t.netInr > 0 ? "GOOD" : "BAD", t.name + (closed ? ": paper trade closed" : ": stop moved"), e.text(), t.name, t.id + "-" + e.kind() + "-" + (closed ? "x" : t.stop), now, true);
    }
    private void tell(String type, String tone, String title, String text, String symbol, String key, Instant now, boolean phone) {
        try { if (notices.add(type, tone, title, text, symbol, "cm-" + key, now) && phone && k.telegram && telegram != null) telegram.send("Commodity (paper): " + title + ". " + text); } catch (RuntimeException e) { /* an alert that fails must not hold up a trade */ }
    }
    private void save() {
        if (!dirty || loadFailed) return; synchronized (this) { dirty = false; savedAt = clock.instant(); var old = clock.instant().minus(Duration.ofDays(8)); state.told.values().removeIf(t -> t.isBefore(old)); try { journal.save(KEY, state); storageBlocked = false; } catch (RuntimeException e) { dirty = true; storageBlocked = true; problem = "The commodity trades could not be saved; trying again"; } }
    }

    /* ---------- for the screen ---------- */

    public synchronized void on(boolean on) { if(remote!=null&&state.on!=on)remote.invalidate(); state.on = on; dirty = true; save(); for (var s : CommoditySpec.ALL) { var l = live.get(s.id()); l.gates = gates(s, l, clock.instant()); } }
    public InventoryWatch.State confirmReport(String type) { if (!type.equals("gas") && !type.equals("oil")) throw new IllegalArgumentException("Unknown report"); var v = inventory.confirmedByYou(type, clock.instant()); synchronized (this) { state.inventory = new HashMap<>(inventory.saved()); dirty = true; } return v; }

    /** Closed main-desk trades only; laboratory alternatives have separate results. */
    public synchronized Map<String,Object> intelligence(Instant now) {
        var day=now.atZone(MarketHours.IST).toLocalDate();var rows=state.trades.stream().filter(t->!t.open()&&t.closedAt!=null&&t.closedAt.atZone(MarketHours.IST).toLocalDate().equals(day)).map(t->com.marketai.crew.PostTradeAnalysis.commodity(t,state.trades)).toList();
        return Map.of("daily",com.marketai.crew.PostTradeAnalysis.daily(rows),"reviews",rows,"portfolio",portfolio(now));
    }
    public synchronized Map<String,Object> portfolio(Instant now) {
        var p = CommodityPortfolio.snapshot(k,state.trades,now); var cooldowns = new ArrayList<Map<String,Object>>();
        for(var s:CommoditySpec.ALL) for(int side:new int[]{1,-1}) {
            var closed=state.trades.stream().filter(t->!t.open()&&t.closedAt!=null&&!t.closedAt.isAfter(now)&&s.id().equals(t.commodity)&&side==t.side).sorted(Comparator.comparing((PaperTrade t)->t.closedAt).reversed()).toList();
            int n=0; Instant last=null; for(var t:closed){if(!CommodityPortfolio.known(t)||t.netInr>=0)break;if(last==null)last=t.closedAt;n++;}
            if(n>0) { Instant until=last.plusSeconds(60L*k.portfolioCooldownMinutes); cooldowns.add(mapOf("commodity",s.name(),"side",side>0?"BUY":"SELL","streak",n,"until",until,"active",n>=k.portfolioConsecutiveLosses&&now.isBefore(until))); }
        }
        var losses=new ArrayList<Map<String,Object>>(); for(var s:CommoditySpec.ALL){int n=CommodityPortfolio.lossesToday(state.trades,s.id(),now); losses.add(mapOf("commodity",s.name(),"losses",n,"limit",k.dailyLossesEach,"blocked",n>=k.dailyLossesEach));}
        return mapOf("lossesToday",losses,"version",CommodityPortfolio.VERSION,"capital",k.portfolioCapital,"dailyLimit",k.dailyLoss,"openRiskLimit",k.portfolioOpenRisk,"drawdownLimit",k.portfolioMaxDrawdown,"maxTrades",k.maxTradesPerDay,"maxPositions",k.portfolioMaxPositions,"snapshot",p,"cooldowns",cooldowns,"storageBlocked",loadFailed||storageBlocked,"historyNote","Main desk only. Equity/drawdown use retained history; earlier versions may have pruned old records. Missing margin reserves full notional. Research stays separate.");
    }
    private Map<String,Object> providerReport(Instant now){
        var day=now.atZone(MarketHours.IST).toLocalDate();var groups=new LinkedHashMap<String,List<PaperTrade>>();groups.put("OWN",state.trades.stream().filter(t->"OWN".equals(t.decidedBy)).toList());groups.put("CLAUDE",state.trades.stream().filter(t->"CLAUDE".equals(t.decidedBy)).toList());groups.put("HYBRID_CLAUDE_RESEARCH",List.copyOf(state.providerResearch));
        var rows=new ArrayList<Map<String,Object>>();for(var e:groups.entrySet()){var verified=e.getValue().stream().filter(t->CommodityPortfolio.known(t)&&t.closedAt!=null&&t.closedAt.atZone(MarketHours.IST).toLocalDate().equals(day)).sorted(Comparator.comparing(t->t.closedAt)).toList();double net=0,peak=0,dd=0,pos=0,neg=0,rs=0;int wins=0,rn=0;for(var t:verified){net+=t.netInr;peak=Math.max(peak,net);dd=Math.max(dd,peak-net);if(t.netInr>0){wins++;pos+=t.netInr;}else neg-=t.netInr;if(t.netR!=null&&Double.isFinite(t.netR)){rs+=t.netR;rn++;}}
            rows.add(mapOf("provider",e.getKey(),"verified",verified.size(),"open",e.getValue().stream().filter(PaperTrade::open).count(),"net",net,"winRate",verified.isEmpty()?null:100.0*wins/verified.size(),"expectancy",rn==0?null:rs/rn,"profitFactor",neg>0?pos/neg:null,"drawdown",dd));}
        var pairs=new ArrayList<Map<String,Object>>();var own=new LinkedHashMap<String,PaperTrade>();for(var t:groups.get("OWN"))if(t.opportunityId!=null)own.putIfAbsent(t.opportunityId,t);var cl=new LinkedHashMap<String,PaperTrade>();for(var t:state.providerResearch)if(t.opportunityId!=null)cl.putIfAbsent(t.opportunityId,t);
        var ids=new LinkedHashSet<>(own.keySet());ids.addAll(cl.keySet());for(String id:ids){var a=own.get(id);var b=cl.get(id);if(a==null&&b==null)continue;var at=a==null?b.openedAt:a.openedAt;if(at==null||!at.atZone(MarketHours.IST).toLocalDate().equals(day))continue;boolean ak=a!=null&&CommodityPortfolio.known(a),bk=b!=null&&CommodityPortfolio.known(b);pairs.add(mapOf("opportunity",id,"own",a==null?null:a.id,"claude",b==null?null:b.id,"ownNet",ak?a.netInr:null,"claudeNet",bk?b.netInr:null,"bothVerified",ak&&bk,"difference",ak&&bk?b.netInr-a.netInr:null));}
        return mapOf("daily",rows,"pairs",pairs,"researchTrades",state.providerResearch.stream().sorted(Comparator.comparing((PaperTrade t)->t.openedAt).reversed()).limit(50).map(this::row).toList(),"decisions",state.providerDecisions.values().stream().skip(Math.max(0,state.providerDecisions.size()-30)).toList(),"note","Independent paper research is excluded from main P&L. Outcomes are not causal paired comparisons unless matched.");
    }
    public synchronized Map<String, Object> view() {
        var now = clock.instant(); var today = now.atZone(MarketHours.IST).toLocalDate(); var m = new LinkedHashMap<String, Object>(); var h = hours; var w = MarketHours.global(today, k);
        m.put("decider", provider==null?(claude.on()?"CLAUDE":"OWN"):provider.selection().mode().name()); m.put("provider",providerView()); m.put("claude",remote==null?claude.view():remote.view()); m.put("providerResearch",providerReport(now)); m.put("now", now); m.put("enabled", k.enabled); m.put("on", state.on); m.put("paper", k.paper()); m.put("problem", problem); m.put("frame", k.frame); m.put("version", CrossStrategy.version(k.strategy));
        m.put("open", h != null && h.trading(now)); m.put("opens", h == null ? null : h.open()); m.put("closes", h == null ? null : h.close()); m.put("hoursNote", h == null ? "Not known yet" : h.note()); m.put("hoursConfirmed", h != null && h.confirmed());
        m.put("global", mapOf("from", w.from(), "to", w.to(), "in", w.in(now), "text", w.text()));
        m.put("inventory", List.of(inventory.state("gas", now), inventory.state("oil", now)));
        double net = 0; int n = 0; for (var t : state.trades) { if (!t.open() && t.closedAt!=null && t.closedAt.atZone(MarketHours.IST).toLocalDate().equals(today) && t.netInr!=null && Double.isFinite(t.netInr)) net += t.netInr; if (t.openedAt!=null && t.openedAt.atZone(MarketHours.IST).toLocalDate().equals(today)) n++; }
        m.put("portfolio", portfolio(now));
        m.put("day", mapOf("net", net, "limit", k.dailyLoss, "left", CommodityPortfolio.snapshot(k,state.trades,now).dailyLeft(), "trades", n, "maxTrades", k.maxTradesPerDay));
        m.put("rules", mapOf("riskEach", k.maxRisk, "targetR", k.targetR, "toEntryAt", k.breakEvenR, "trailFrom", k.trailFromR, "goal", k.hitRateGoal, "strategy", CrossStrategy.name(k.strategy), "cross", CrossStrategy.cross(k.strategy), "buyOnly", CrossStrategy.buyOnly(k.strategy)));
        var cards = new ArrayList<Map<String, Object>>();
        for (var s : CommoditySpec.ALL) {
            var l = live.get(s.id()); var q = l.quote; var c = new LinkedHashMap<String, Object>(); Double price = q != null ? (Double) q.last() : l.series == null ? null : (Double) l.series.c[l.last];
            c.put("id", s.id()); c.put("name", s.name()); c.put("lot", s.lot()); c.put("quoted", s.quoted()); c.put("perPoint", s.perPoint()); c.put("contract", l.contract == null ? null : l.contract.symbol()); c.put("expiry", l.contract == null ? null : l.contract.expiry()); c.put("sizeWarning", l.contract == null ? null : l.contract.warning());
            c.put("price", price); c.put("priceAt", q == null ? null : q.tradedAt()); c.put("bid", q == null ? null : q.bid()); c.put("ask", q == null ? null : q.ask()); c.put("volume", q == null ? null : q.volume()); c.put("oi", q == null ? null : q.oi()); c.put("changePct", price == null || l.previous == null ? null : (price / l.previous - 1) * 100);
            c.put("ema", l.series == null ? null : num(l.series.ema[l.last])); c.put("note", l.note); c.put("candleAt", l.looked); c.put("buildup", l.buildup == null ? null : mapOf("kind", l.buildup.kind(), "side", l.buildup.side(), "clear", l.buildup.clear(), "oiPct", l.buildup.oiPct(), "volume", num(l.buildup.volumeRatio()), "text", l.buildup.text()));
            c.put("buy", signal(l.buy)); c.put("sell", signal(l.sell)); c.put("gates", l.gates); c.put("riskLimit", k.riskLimit(s.id())); c.put("trade", state.trades.stream().filter(t -> t.open() && t.commodity.equals(s.id())).findFirst().map(this::row).orElse(null)); cards.add(c);
        }
        m.put("cards", cards);
        var trades = new ArrayList<>(state.trades); Collections.reverse(trades); m.put("trades", trades.stream().limit(200).map(this::row).toList()); var no = new ArrayList<>(state.refusals); no.sort(Comparator.comparing((Refusal r) -> r.at).reversed()); m.put("refusals", no.stream().limit(100).toList());
        var stats = new ArrayList<CommodityStats>(); stats.add(CommodityStats.of("All", state.trades, k.hitRateGoal)); for (var s : CommoditySpec.ALL) stats.add(CommodityStats.of(s.name(), state.trades.stream().filter(t -> t.commodity.equals(s.id())).toList(), k.hitRateGoal));
        stats.add(CommodityStats.of("Buys", state.trades.stream().filter(t -> t.side > 0).toList(), k.hitRateGoal)); stats.add(CommodityStats.of("Sells", state.trades.stream().filter(t -> t.side < 0).toList(), k.hitRateGoal)); m.put("stats", stats); return m;
    }
    private Map<String, Object> row(PaperTrade t) {
        var m = new LinkedHashMap<String, Object>(); m.put("t", t); if (t.open()) { double cost = Risk.directionalCosts(CommoditySpec.of(t.commodity), k, t.side, t.entry, t.last); m.put("liveNet", t.gross(t.last) - cost); m.put("liveR", t.side * (t.last - t.entry) / t.risk); } return m;
    }
    private static Map<String, Object> signal(EmaFibStrategy.Decision d) { return d == null ? null : mapOf("state", d.state(), "text", d.text(), "crossAt", d.crossAt(), "price", d.price(), "stop", d.stop(), "target", d.target(), "checks", d.checks()); }
    private static Double num(double v) { return Double.isFinite(v) ? v : null; }
    static Map<String, Object> mapOf(Object... a) { var m = new LinkedHashMap<String, Object>(); for (int i = 0; i < a.length; i += 2) m.put((String) a[i], a[i + 1]); return m; }

    /** Candles, the 50 EMA, the levels in use and the trades of this commodity, for the chart. */
    public synchronized Map<String, Object> chart(String id) {
        var s = CommoditySpec.of(id); var l = live.get(id); var m = new LinkedHashMap<String, Object>(); m.put("id", id); m.put("name", s.name()); m.put("frame", k.frame); var c = new ArrayList<Object[]>(); m.put("candles", c); if (l.series == null) return m;
        var z = l.series; for (int i = Math.max(0, z.n - 180); i < z.n; i++) c.add(new Object[]{z.at[i].getEpochSecond(), z.o[i], z.h[i], z.l[i], z.c[i], z.v[i], num(z.ema[i]), z.oi[i]});
        int side = z.c[l.last] >= z.ema[l.last] ? 1 : -1; var f = Fibonacci.read(side > 0 ? z : z.mirror(), l.last, k.fibBars, side);
        if (f != null) m.put("fib", mapOf("side", side, "from", f.from(), "to", f.to(), "depth", f.depth(), "fromAt", z.at[f.fromBar()].getEpochSecond(), "toAt", z.at[f.toBar()].getEpochSecond(), "levels", f.levels()));
        m.put("trades", state.trades.stream().filter(t -> t.commodity.equals(id) && t.openedAt.isAfter(z.at[Math.max(0, z.n - 180)])).map(t -> mapOf("side", t.side, "at", t.openedAt.getEpochSecond(), "entry", t.entry, "stop", t.stop, "target", t.target, "exit", t.exit, "exitAt", t.closedAt == null ? null : t.closedAt.getEpochSecond(), "open", t.open())).toList()); return m;
    }
    /** For the strategy lab: the contract in use and today's hours, so both look at the same market. */
    synchronized CommodityData.Contract contract(String id) { return live.get(id).contract; }
    MarketHours.Day hours() { return hours; }
    /* for tests */
    Live live(String id) { return live.get(id); } State state() { return state; } void hours(MarketHours.Day d) { hours = d; }
}
