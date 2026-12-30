package com.marketai.luck;

import com.marketai.market.CandleAggregator;
import com.marketai.market.MarketTickService;
import com.marketai.notice.Notices;
import com.marketai.phase4.NoJournal;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class LuckDeskTest {
    /** Remembers what was saved, as the database would. */
    static final class Memory extends NoJournal {
        final Map<String, Object> kept = new HashMap<>();
        @Override public void save(String id, Object v) { kept.put(id, v); }
        @Override public <T> Optional<T> load(String id, Class<T> type) { return Optional.ofNullable(type.cast(kept.get(id))); }
        @Override public void delete(String id) { kept.remove(id); }
    }
    static LuckDesk desk(LuckConfig k, Memory j) { return new LuckDesk(k, j, new Notices(new NoJournal()), new MarketTickService(new CandleAggregator()), null, null, LuckTest.IX, true, 1); }

    @SuppressWarnings("unchecked") @Test void theScreenShowsWhatTheEngineDid() {
        var k = new LuckConfig(); k.enabled = false; var j = new Memory(); var d = desk(k, j); k.enabled = true; // no thread of its own in this test
        var m = new LuckTest.Market(); m.e = d.engine; m.e.plans(List.of(m.plan())); m.warm(); m.push(1, 200, 0.2); m.quiet(70); assertFalse(d.engine.trades.isEmpty()); d.show(m.t);
        var v = d.view(); var live = (Map<String, Object>) v.get("live"); var one = ((List<Map<String, Object>>) live.get("machines")).get(0); assertEquals("NIFTY", one.get("symbol")); assertNotNull(one.get("obi")); assertEquals(d.engine.trades.stream().filter(LuckTrade::counted).toList().size(), ((LuckStats) v.get("total")).trades()); assertFalse(((List<?>) v.get("signals")).isEmpty()); assertEquals(5, ((List<?>) v.get("proof")).size());
        d.store(); assertTrue(j.kept.keySet().stream().anyMatch(x -> x.startsWith("luck-day-")), j.kept.keySet().toString());
    }
    @Test void nothingInLuckKnowsABroker() throws Exception {
        for (var c : List.of(LuckDesk.class, LuckEngine.class, LuckController.class, LuckFlow.class)) for (var f : c.getDeclaredFields()) assertFalse(f.getType().getName().contains("broker") || f.getType().getName().contains("paper") || f.getType().getName().contains("Upstox"), c.getSimpleName() + "." + f.getName());
    }
}
