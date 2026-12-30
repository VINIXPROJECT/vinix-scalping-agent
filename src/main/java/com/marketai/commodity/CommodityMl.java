package com.marketai.commodity;

import com.fasterxml.jackson.databind.*;
import com.marketai.ai.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Learning from the lab's own trades, apart from everything about index options: own folder, own facts, own models, one set per strategy, candle size and target. It writes the checked trades to files;
 * the app's normal training job (scripts/train_all.py, started by the app itself, every five minutes, in its own process) makes a candidate. A candidate does nothing until a person approves it, and an
 * approved model only writes its chance and expected result next to a paper trade (shadow). It cannot open, stop, size or close anything.
 */
@Service
public class CommodityMl {
    record Row(String id, String created, String closed, double[] x, double netR, String strategy, String family, String regime, String symbol, String configId, String version) { }
    record Slot(LocalLearning.Model model, ModelDriftMonitor.Report drift, String note) { }
    private final LabConfig c; private final Path dir; private final ObjectMapper json = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false); private final Map<String, Slot> slots = new ConcurrentHashMap<>(); private final Map<String, Integer> written = new HashMap<>(); private volatile String problem; private volatile Instant checked; private volatile java.util.function.Supplier<List<PaperTrade>> source = List::of;
    @Autowired public CommodityMl(LabConfig c) { this(c, Path.of(c.modelDir)); }
    CommodityMl(LabConfig c, Path dir) { this.c = c; this.dir = dir.toAbsolutePath().normalize(); }
    void source(java.util.function.Supplier<List<PaperTrade>> s) { source = s; }

    static double[] vector(Map<String, Double> facts) { var x = new double[LabRules.FEATURES.size()]; for (int i = 0; i < x.length; i++) { Double v = facts == null ? null : facts.get(LabRules.FEATURES.get(i)); x[i] = v == null ? Double.NaN : v; } return x; }
    /** Only trades with a real entry and a real exit, of the rules as they are now. */
    static boolean counts(PaperTrade t) { return !t.open() && "VERIFIED".equals(t.exitQuality) && Plan.VERSION.equals(t.version) && t.facts != null && t.netInr != null && t.riskInr > 0; }

    @Scheduled(scheduler = "agents", initialDelay = 25_000, fixedDelay = 300_000)
    public void tick() { try { export(source.get()); load(source.get(), Instant.now()); problem = null; } catch (Exception e) { problem = String.valueOf(e.getMessage()); } checked = Instant.now(); }

    void export(List<PaperTrade> all) throws Exception {
        Files.createDirectories(dir); write(dir.resolve("settings.json"), Map.of("schema", LabRules.SCHEMA, "minTrades", c.mlTrades, "minDays", c.mlDays, "features", LabRules.FEATURES)); var m = new TreeMap<String, List<Row>>();
        for (var t : all) if (counts(t)) { var x = vector(t.facts); var p = Plan.parse(t.configId); if (p.id().contains("+")) continue; m.computeIfAbsent(p.learning(), y -> new ArrayList<>()).add(new Row(t.id, t.openedAt.toString(), t.closedAt.toString(), x, t.netInr / t.riskInr, p.learning(), t.family, t.regime, t.commodity, t.configId, t.version)); }
        for (var e : m.entrySet()) { if (Objects.equals(written.get(e.getKey()), e.getValue().size())) continue; var f = dir.resolve(e.getKey()); Files.createDirectories(f); write(f.resolve("trades.json"), e.getValue().stream().map(r -> { var o = new LinkedHashMap<String, Object>(); o.put("id", r.id); o.put("created", r.created); o.put("closed", r.closed); var x = new ArrayList<Double>(); for (double v : r.x) x.add(Double.isFinite(v) ? v : null); o.put("x", x); o.put("netR", r.netR); o.put("strategy", r.strategy); o.put("family", r.family); o.put("regime", r.regime); o.put("symbol", r.symbol); o.put("configId", r.configId); o.put("version", r.version); o.put("schema", LabRules.SCHEMA); return o; }).toList()); written.put(e.getKey(), e.getValue().size()); }
    }
    private void write(Path f, Object o) throws Exception { var t = f.resolveSibling(f.getFileName() + ".tmp"); Files.write(t, json.writeValueAsBytes(o)); Files.move(t, f, StandardCopyOption.REPLACE_EXISTING); }

    /** Says why a model may not be used, or null. */
    String wrong(LocalLearning.Model m, String set) {
        if (m == null || !LabRules.SCHEMA.equals(m.schema())) return "It was made for other facts"; if (m.samples() < c.mlTrades) return "It learned from only " + m.samples() + " trades"; if (m.trees() == null || m.trees().isEmpty() || !(m.winR() > 0) || !(m.lossR() > 0)) return "It is incomplete";
        if (m.validation() == null || !Boolean.TRUE.equals(m.validation().get("passesScreen"))) return "It did not pass its test"; if (!set.equals(m.validation().get("strategy"))) return "It belongs to another strategy"; if (!LabRules.FEATURES.equals(m.validation().get("features"))) return "Its list of facts is different";
        for (var tree : m.trees()) for (var n : tree) if (n.feature() >= LabRules.FEATURES.size()) return "It reads a fact that does not exist"; try { var p = LocalLearning.predict(m, new double[LabRules.FEATURES.size()]); return Double.isFinite(p.probability()) && Double.isFinite(p.expectedR()) ? null : "It gives no usable answer"; } catch (RuntimeException e) { return "It cannot be used"; }
    }
    private LocalLearning.Model read(Path f) { try { return Files.isRegularFile(f) ? json.readValue(f.toFile(), LocalLearning.Model.class) : null; } catch (Exception e) { return null; } }
    private List<String> sets() { if (!Files.isDirectory(dir)) return List.of(); try (var s = Files.list(dir)) { return s.filter(Files::isDirectory).map(p -> p.getFileName().toString()).sorted().toList(); } catch (Exception e) { return List.of(); } }

    /** Loads the approved models. One that no longer fits or has got worse is switched off, and the one approved before it is tried; with none left, the rules simply go on alone. */
    void load(List<PaperTrade> all, Instant now) {
        for (var set : sets()) {
            var f = dir.resolve(set); Slot good = null; String note = null;
            for (var name : List.of("approved.json", "previous-approved.json")) { if (!Files.exists(f.resolve(name))) continue; var m = read(f.resolve(name)); var bad = wrong(m, set); if (bad != null) { note = (note == null ? "" : note + ". ") + name + ": " + bad; continue; } var d = drift(m, set, all, now); if (d.off()) { note = (note == null ? "" : note + ". ") + m.version() + " was switched off: " + String.join(", ", d.why()); continue; } good = new Slot(m, d, name.startsWith("previous") ? "Went back to the model approved before" + (note == null ? "" : ". " + note) : null); break; }
            if (good != null) slots.put(set, good); else if (note != null) slots.put(set, new Slot(null, null, note + ". The rules go on without a model")); else slots.remove(set);
        }
    }
    static ModelDriftMonitor.Report drift(LocalLearning.Model m, String set, List<PaperTrade> all, Instant now) {
        var seen = new ArrayList<ModelDriftMonitor.Seen>(); for (var t : all) if (counts(t) && m.version().equals(t.model) && t.probability != null && Plan.parse(t.configId).learning().equals(set)) seen.add(new ModelDriftMonitor.Seen(t.probability, t.netInr / t.riskInr, vector(t.facts))); Instant made = null; try { made = Instant.parse(m.created()); } catch (RuntimeException ignored) { } return ModelDriftMonitor.check(seen, m.trainWinRate(), m.featureMean(), m.featureStd(), made, now);
    }
    /** Writes the model's opinion on the trade. The trade is already decided. */
    void opinion(Plan p, PaperTrade t) { var s = slots.get(p.learning()); if (s == null || s.model == null) return; try { var x = LocalLearning.predict(s.model, vector(t.facts)); if (Double.isFinite(x.probability()) && Double.isFinite(x.expectedR())) { t.model = s.model.version(); t.probability = x.probability(); t.expectedR = x.expectedR(); } } catch (RuntimeException ignored) { } }

    /** A person's decision. The model that was in use is kept, so it can come back. */
    public synchronized void approve(String set) { var f = folder(set); var m = read(f.resolve("candidate.json")); if (m == null) throw new IllegalArgumentException("There is no new model for " + set); var bad = wrong(m, set); if (bad != null) throw new IllegalArgumentException(bad); try { if (Files.exists(f.resolve("approved.json"))) Files.copy(f.resolve("approved.json"), f.resolve("previous-approved.json"), StandardCopyOption.REPLACE_EXISTING); Files.copy(f.resolve("candidate.json"), f.resolve("approved.json"), StandardCopyOption.REPLACE_EXISTING); } catch (Exception e) { throw new IllegalStateException("The model could not be saved"); } load(source.get(), Instant.now()); }
    public synchronized void back(String set) { var f = folder(set); var m = read(f.resolve("previous-approved.json")); if (m == null) throw new IllegalArgumentException("There is no earlier model for " + set); var bad = wrong(m, set); if (bad != null) throw new IllegalArgumentException(bad); try { var t = f.resolve("swap.tmp"); Files.copy(f.resolve("previous-approved.json"), t, StandardCopyOption.REPLACE_EXISTING); Files.copy(f.resolve("approved.json"), f.resolve("rolled-back.json"), StandardCopyOption.REPLACE_EXISTING); Files.move(t, f.resolve("approved.json"), StandardCopyOption.REPLACE_EXISTING); Files.delete(f.resolve("previous-approved.json")); } catch (Exception e) { throw new IllegalStateException("The model could not be changed back"); } load(source.get(), Instant.now()); }
    private Path folder(String set) { if (!sets().contains(set)) throw new IllegalArgumentException("Unknown learning set"); return dir.resolve(set); }

    /** Rules alone against "only what the model liked", on the trades the model had an opinion on. */
    static Map<String, Object> compare(List<PaperTrade> all) { var l = all.stream().filter(t -> counts(t) && t.expectedR != null).toList(); return CommodityDesk.mapOf("rules", Metrics.of(l), "liked", Metrics.of(l.stream().filter(t -> t.expectedR > 0).toList())); }
    public Map<String, Object> status(List<PaperTrade> all) {
        JsonNode jobs = null; String updated = null; try { var f = dir.getParent().resolve("automation.json"); if (Files.isRegularFile(f)) { var n = json.readTree(f.toFile()); jobs = n.path("jobs"); updated = n.path("updated").asText(null); } } catch (Exception ignored) { }
        var count = new TreeMap<String, List<PaperTrade>>(); for (var t : all) if (counts(t) && !t.configId.contains("+")) count.computeIfAbsent(Plan.parse(t.configId).learning(), x -> new ArrayList<>()).add(t); var names = new TreeSet<>(count.keySet()); names.addAll(sets()); var rows = new ArrayList<Map<String, Object>>();
        for (var n : names) { var l = count.getOrDefault(n, List.of()); var s = slots.get(n); var j = jobs == null ? null : jobs.path("commodity/" + n); var cand = read(dir.resolve(n).resolve("candidate.json")); var fits = cand == null ? null : wrong(cand, n); rows.add(CommodityDesk.mapOf("set", n, "trades", l.size(), "unique", Opportunities.effective(l), "days", l.stream().map(t -> Tech.day(t.openedAt)).distinct().count(), "state", j == null || j.isMissingNode() ? "COLLECTING" : j.path("state").asText(), "note", j == null || j.isMissingNode() ? null : j.path("note").asText(null), "lastSuccess", j == null || j.isMissingNode() ? null : j.path("lastSuccess").asText(null), "candidate", cand == null ? null : cand.version(), "candidateProblem", fits, "canApprove", cand != null && fits == null && (s == null || s.model == null || !s.model.version().equals(cand.version())), "approved", s == null || s.model == null ? null : s.model.version(), "drift", s == null || s.drift == null ? null : s.drift.state(), "driftWhy", s == null || s.drift == null ? List.of() : s.drift.why(), "modelNote", s == null ? null : s.note, "canGoBack", Files.exists(dir.resolve(n).resolve("previous-approved.json")) && Files.exists(dir.resolve(n).resolve("approved.json")))); }
        return CommodityDesk.mapOf("needTrades", c.mlTrades, "needDays", c.mlDays, "sets", rows, "checked", checked, "trained", updated, "problem", problem, "compare", compare(all));
    }
}
