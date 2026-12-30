
package com.marketai.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.strategy.ShadowTracker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Value;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/**
 * Paper-only model inference.
 * Training and promotion are deliberately separate.
 */
@Service
public class LocalLearning {

    private static final Logger log =
            LoggerFactory.getLogger(LocalLearning.class);

    public record Node(
            int feature,
            double threshold,
            int yes,
            int no,
            int missing,
            double leaf
    ) {}

    /** The last five fields came with the walk-forward version of the training script; an older file simply has none. */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record Model(
            String schema,
            String version,
            double intercept,
            List<List<Node>> trees,
            double calibrationA,
            double calibrationB,
            double winR,
            double lossR,
            int samples,
            String created,
            Double trainWinRate,
            double[] featureMean,
            double[] featureStd,
            Map<String, Object> validation
    ) {
        public Model(String schema, String version, double intercept, List<List<Node>> trees, double calibrationA, double calibrationB, double winR, double lossR, int samples) {
            this(schema, version, intercept, trees, calibrationA, calibrationB, winR, lossR, samples, null, null, null, null, null);
        }
    }

    public static final String V1 = "scalp-features-v1", V2 = "scalp-features-v2";
    /** Facts recorded for later. A model may use them only with schema V2, and the training script offers that only with far more trades. */
    public static final List<String> EXTRA = List.of("spreadPct", "premium1m", "ivPercentile", "volumeLots", "depthLots", "minuteOfDay", "daysToExpiry", "vwapDistance", "emaSlope", "ruleScore");
    static final int KEEP_SKIPPED = 20000;

    // ---- the VWAP and EMA test rules learn on their own: own folder, own trades, own model. Nothing of the normal scalper's data or model is touched.
    public static final String LAB = "lab-features-v1";
    /** After the 11 basic numbers and EXTRA: order flow and the EMA and VWAP picture at the entry. The order is part of the schema. */
    public static final List<String> FLOW = List.of("flowAgree", "futDelta5m", "zoneBehind", "zoneAhead", "ctxVwap", "ctxEma");
    record Lab(String folder, String strategy, String version) {}
    static final List<Lab> LABS = List.of(new Lab("vwap", AiTrader.LAB_VWAP, com.marketai.signal.SignalDesk.VWAP_VERSION), new Lab("ema", AiTrader.LAB_EMA, com.marketai.signal.SignalDesk.EMA_VERSION), new Lab("cross", AiTrader.LAB_CROSS, com.marketai.signal.SignalDesk.CROSS_VERSION));
    private final Map<String, Model> labModels = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile List<Map<String, Object>> labStatus = List.of();

    static double[] labVector(Map<String, Double> facts, String symbol, String direction, String regime, String family) {
        double[] a = vector(V2, facts, symbol, direction, regime, family), x = Arrays.copyOf(a, a.length + FLOW.size());
        for (int i = 0; i < FLOW.size(); i++) x[a.length + i] = facts.getOrDefault(FLOW.get(i), Double.NaN); return x;
    }
    /** The approved model of this one test rule, or null. Its answer is written on the paper trade and compared later; it allows and blocks nothing. */
    public Prediction estimateFor(String strategy, Map<String, Double> facts, String symbol, String direction, String regime, String family) {
        if (com.marketai.flow.FlowResearch.research(strategy)) return estimateFlow(strategy,facts);
        var m = labModels.get(strategy); if (m == null || facts == null) return null;
        try { return predict(m, labVector(facts, symbol, direction, regime, family)); } catch (RuntimeException e) { return null; }
    }
    static final List<String> ORDERFLOW_FEATURES=List.of("flowKnown","flowGroups","flowDelta1m","flowNetRR","futBuyEdge","futVwapPct","futBook","futDelta5m","zoneBehind","zoneQuality","zoneAhead","daysToExpiry");
    private final Map<String,ModelDriftMonitor.Report> flowDrift = new java.util.concurrent.ConcurrentHashMap<>();
    public Map<String,ModelDriftMonitor.Report> flowDriftStatus(){return Map.copyOf(flowDrift);}
    private Prediction estimateFlow(String strategy,Map<String,Double> facts) {
        if(facts==null)return null;
        String name=strategy.substring(com.marketai.flow.FlowResearch.PREFIX.length());
        if(!Set.of("paired","ORDER_BLOCK_RETEST","CVD_DIVERGENCE","FLOW_MOMENTUM","VWAP_FLOW_RECLAIM","POC_BREAKOUT","LIQUIDITY_SWEEP","FLOW_REVERSAL","FLOW_ABSORPTION","THREE_OF_FIVE","THREE_OF_FIVE_5M","ROLLING_FOUR_OF_FIVE","FOUR_OF_FIVE_15S","FOUR_OF_FIVE_30S","FOUR_OF_FIVE_45S","FOUR_OF_FIVE_DEPTH").contains(name))return null;
        try {
            var folder=dir.resolve("orderflow").resolve(name);
            for(String file:List.of("approved.json","previous-approved.json")) {
            if(!Files.isRegularFile(folder.resolve(file)))continue;
            var m=json.readValue(folder.resolve(file).toFile(),Model.class);
            if(!"orderflow-v2".equals(m.schema())||m.samples()<500||m.validation()==null||!Boolean.TRUE.equals(m.validation().get("passesScreen"))||!strategy.equals(m.validation().get("strategy"))||!ORDERFLOW_FEATURES.equals(m.validation().get("features"))||!(m.winR()>0)||!(m.lossR()>0)||m.trees()==null||m.trees().isEmpty())return null;
            for(var tree:m.trees())for(var node:tree)if(node.feature()>=ORDERFLOW_FEATURES.size())return null;
            double[] x=ORDERFLOW_FEATURES.stream().mapToDouble(k->facts.getOrDefault(k,Double.NaN)).toArray();
            String driftKey=name+":"+m.version();
            var seen=shadow.closedAll().stream().filter(s->com.marketai.flow.FlowResearch.eligible(s)&&strategy.equals(s.strategy)&&m.version().equals(s.mlVersion)&&s.mlProbability!=null&&Double.isFinite(s.mlProbability)).sorted(Comparator.comparing(s->s.created)).map(s->new ModelDriftMonitor.Seen(s.mlProbability,ShadowTracker.netR(s),ORDERFLOW_FEATURES.stream().mapToDouble(k->s.facts.getOrDefault(k,Double.NaN)).toArray())).toList();
            var report=flowDrift.compute(driftKey,(k,old)->old!=null&&old.off()?old:ModelDriftMonitor.check(seen,m.trainWinRate(),m.featureMean(),m.featureStd(),m.created()==null?null:Instant.parse(m.created()),Instant.now()));
            if(report.off())continue;
            var p=predict(m,x);if(Double.isFinite(p.probability())&&Double.isFinite(p.expectedR()))return p;
            }
            return null;
        }catch(Exception e){return null;} // research only; never authorizes or blocks an order
    }
    /** Trades of earlier rules are never mixed into the training of today's rules, but they are not lost either: one file for each version, for study. */
    private void keepOldVersions(List<ShadowTracker.Shadow> closed) {
        var by = new TreeMap<String, List<Map<String, Object>>>();
        for (var s : closed) if (AiTrader.SCALP.equals(s.strategy) && s.version != null && !LocalAgents.VERSION.equals(s.version) && s.facts != null && ShadowTracker.trainable(s) && s.entry > s.premiumStop && s.quantity > 0) {
            var values = new ArrayList<Double>(); for (double v : features(s.facts, s.underlyingSymbol, s.direction, s.regime, s.family)) values.add(Double.isFinite(v) ? v : null);
            by.computeIfAbsent(s.version.replaceAll("[^A-Za-z0-9._-]", "_"), k -> new ArrayList<>()).add(row(s.id.toString(), s.created, s.closed, values, s.facts, ShadowTracker.netR(s), s.family, s.regime, s.underlyingSymbol, s.direction));
        }
        if (by.isEmpty()) return;
        try { var folder = dir.resolve("earlier-versions"); Files.createDirectories(folder); for (var e : by.entrySet()) write(folder.resolve("trades-" + e.getKey() + ".json"), e.getValue()); } catch (Exception e) { log.warn("[LOCAL-ML] Trades of earlier rules were not exported: {}", e.getMessage()); }
    }
    private void exportFlowResearch(List<ShadowTracker.Shadow> closed) throws java.io.IOException {
        var folder=dir.resolve("orderflow"); Files.createDirectories(folder);
        var rows=new ArrayList<Map<String,Object>>();
        var kept=new LinkedHashMap<String,Map<String,Object>>();var file=folder.resolve("trades.json");
        // trades leave the app's list after a while; what was already exported under the rules of today stays
        if(Files.exists(file))try{for(var m:json.readValue(file.toFile(),new com.fasterxml.jackson.core.type.TypeReference<List<Map<String,Object>>>(){}))if(m.get("version")!=null&&m.get("version").equals(com.marketai.flow.FlowResearch.version(String.valueOf(m.get("strategy")))))kept.put(String.valueOf(m.get("id")),m);}catch(java.io.IOException e){log.warn("[LOCAL-ML] Earlier order-flow trades could not be read: {}",e.getMessage());}
        for(var s:closed) if(s.id!=null&&!(com.marketai.flow.FlowResearch.eligible(s)&&ShadowTracker.trainable(s)))kept.remove(s.id.toString());else if(s.id!=null){
            var row=new LinkedHashMap<String,Object>();row.put("id",s.id.toString());row.put("created",s.created.toString());row.put("closed",s.closed.toString());row.put("day",com.marketai.audit.Candles.day(s.created).toString());row.put("strategy",s.strategy);row.put("version",s.version);row.put("configId",s.configId);row.put("symbol",s.underlyingSymbol);row.put("netR",ShadowTracker.netR(s));row.put("facts",s.facts);kept.put(s.id.toString(),row);
        }
        rows.addAll(kept.values());if(rows.size()>20000)rows=new ArrayList<>(rows.subList(rows.size()-20000,rows.size()));write(file,rows);
    }
    private void exportLabs(List<ShadowTracker.Shadow> closed) {
        var out = new ArrayList<Map<String, Object>>();
        for (var lab : LABS) {
            var m = new LinkedHashMap<String, Object>(); m.put("name", lab.folder()); m.put("strategy", lab.strategy()); m.put("ruleVersion", lab.version()); String note; int n = 0; long days = 0; labModels.remove(lab.strategy());
            try {
                Path folder = dir.resolve(lab.folder()); Files.createDirectories(folder); var rows = new ArrayList<Map<String, Object>>();
                for (var s : closed) {
                    if (!lab.strategy().equals(s.strategy) || !lab.version().equals(s.version) || s.facts == null || s.id == null || s.created == null || s.closed == null || !ShadowTracker.trainable(s)) continue;
                    Double net = ShadowTracker.netInr(s); double risk = (s.entry - s.premiumStop) * s.quantity; if (net == null || !(risk > 0) || !Double.isFinite(net / risk)) continue;
                    var x = new ArrayList<Double>(); for (double v : features(s.facts, s.underlyingSymbol, s.direction, s.regime, s.family)) x.add(Double.isFinite(v) ? v : null);
                    var row = row(s.id.toString(), s.created, s.closed, x, s.facts, net / risk, s.family, s.regime, s.underlyingSymbol, s.direction); var flow = new ArrayList<Double>();
                    for (String k : FLOW) { Double v = s.facts.get(k); flow.add(v == null || !Double.isFinite(v) ? null : v); } row.put("flow", flow); rows.add(row);
                }
                write(folder.resolve("trades.json"), rows); n = rows.size(); days = rows.stream().map(r -> r.get("created").toString().substring(0, 10)).distinct().count(); note = n < 200 || days < 20 ? "Collecting trades" : "Enough trades: training can start";
                Path approved = folder.resolve("approved.json");
                if (Files.exists(approved)) { var model = labModel(json.readValue(approved.toFile(), Model.class)); labModels.put(lab.strategy(), model); m.put("model", model.version()); note = "Approved model gives its opinion, paper only"; }
            } catch (Exception e) { note = "Problem: " + e.getMessage(); }
            m.put("trades", n); m.put("days", days); m.put("tradesNeeded", 200); m.put("daysNeeded", 20); m.put("note", note); out.add(m);
        }
        labStatus = List.copyOf(out);
    }
    /** Stricter than the normal model: it must be of this schema and have passed its own test. */
    static Model labModel(Model m) {
        int width = 11 + EXTRA.size() + FLOW.size();
        if (!LAB.equals(m.schema()) || m.samples() < 200 || m.trees() == null || m.trees().isEmpty() || !(m.winR() > 0) || !(m.lossR() > 0)) throw new IllegalArgumentException("approved.json is not a valid model for this rule");
        if (m.validation() == null || !Boolean.TRUE.equals(m.validation().get("passesScreen"))) throw new IllegalArgumentException("approved.json did not pass its test");
        for (var tree : m.trees()) for (var n : tree) if (n.feature() >= width) throw new IllegalArgumentException("approved.json reads a fact that does not exist");
        var p = predict(m, new double[width]); if (!Double.isFinite(p.expectedR()) || !Double.isFinite(p.probability())) throw new IllegalArgumentException("approved.json gives no usable answer"); return m;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.strategy.SkipTracker skips;

    private volatile ModelDriftMonitor.Report drift = new ModelDriftMonitor.Report(ModelDriftMonitor.State.NO_MODEL, 0, List.of());
    private volatile int skippedRows = 0;
    private volatile int tradingDays = 0;

    /** The numbers a model of this schema reads, in the fixed order of the training script. */
    public static double[] vector(String schema, Map<String, Double> facts, String symbol, String direction, String regime, String family) {
        double[] a = features(facts, symbol, direction, regime, family);
        if (!V2.equals(schema)) return a;
        double[] x = Arrays.copyOf(a, a.length + EXTRA.size());
        for (int i = 0; i < EXTRA.size(); i++) x[a.length + i] = facts.getOrDefault(EXTRA.get(i), Double.NaN);
        return x;
    }

    /** The approved model's opinion on a setup; null without a model or after drift switched it off. */
    public Prediction estimate(Map<String, Double> facts, String symbol, String direction, String regime, String family) {
        var m = model;
        return m == null || facts == null ? null : estimate(vector(m.schema(), facts, symbol, direction, regime, family));
    }

    public record Prediction(
            double probability,
            double expectedR,
            String version
    ) {}

    private final ObjectMapper json;
    private final ShadowTracker shadow;
    private final Path dir;

    private volatile Model model;

    private volatile String status =
            "No approved model; rules only";

    private volatile int exportedTrades = 0;
    private volatile int scannedTrades = 0;
    private volatile int excludedTrades = 0;

    private volatile String lastRefresh = "Never";
    private volatile String lastSuccessfulExport = "Never";
    private volatile String lastError = "";

    public LocalLearning(
            ObjectMapper json,
            ShadowTracker shadow,
            @Value("${ai.local.model-dir:data/local-ml}")
            String dir
    ) {
        this.json = json;
        this.shadow = shadow;

        this.dir = Path.of(dir)
                .toAbsolutePath()
                .normalize();

        log.info("[LOCAL-ML] Learning engine initialized");

        log.info(
                "[LOCAL-ML] Working directory: {}",
                System.getProperty("user.dir")
        );

        log.info(
                "[LOCAL-ML] Model directory: {}",
                this.dir
        );
    }

    /**
     * Feature extraction.
     *
     * Feature ordering must remain identical to
     * the Python training implementation.
     */
    public static double[] features(
            Map<String, Double> facts,
            String symbol,
            String direction,
            String regime,
            String family
    ) {

        return new double[] {

                facts.getOrDefault(
                        "rewardToRisk", Double.NaN),

                facts.getOrDefault(
                        "extension", Double.NaN),

                facts.getOrDefault(
                        "premium5m", Double.NaN),

                facts.getOrDefault(
                        "clearPath", Double.NaN),

                "PE".equals(direction) ? 1 : 0,

                "BREAKOUT".equals(family) ? 1 : 0,

                "PULLBACK".equals(family) ? 1 : 0,

                "SIDEWAYS".equals(regime) ? 1 : 0,

                "HIGH_VOLATILITY".equals(regime) ? 1 : 0,

                symbol != null &&
                        symbol.toUpperCase(Locale.ROOT)
                                .contains("BANK") ? 1 : 0,

                symbol != null &&
                        symbol.toUpperCase(Locale.ROOT)
                                .contains("SENSEX") ? 1 : 0
        };
    }

    /**
     * Numerically stable sigmoid.
     */
    static double sigmoid(double x) {

        return 1 / (
                1 + Math.exp(
                        -Math.max(-40, Math.min(40, x))
                )
        );
    }

    /**
     * Local Java model inference.
     */
    public static Prediction predict(
            Model m,
            double[] x
    ) {

        double raw = m.intercept();

        for (var tree : m.trees()) {

            int i = 0;
            boolean done = false;

            for (int j = 0; j < tree.size(); j++) {

                var n = tree.get(i);

                if (n.feature() < 0) {

                    raw += n.leaf();
                    done = true;
                    break;
                }

                double v = x[n.feature()];

                i = Double.isNaN(v)
                        ? n.missing()
                        : v < n.threshold()
                        ? n.yes()
                        : n.no();
            }

            if (!done) {

                throw new IllegalArgumentException(
                        "Invalid tree"
                );
            }
        }

        double p = sigmoid(
                m.calibrationA() * raw
                        + m.calibrationB()
        );

        double expectedR =
                p * m.winR()
                        - (1 - p) * m.lossR();

        return new Prediction(
                p,
                expectedR,
                m.version()
        );
    }

    /**
     * Estimate probability and expected return.
     * Falls back to rule-based decisions if unavailable.
     */
    public Prediction estimate(double[] x) {

        var m = model;

        if (m == null || drift.off()) {
            return null;
        }

        try {

            return predict(m, x);

        } catch (RuntimeException e) {

            log.debug(
                    "[LOCAL-ML] Prediction failed",
                    e
            );

            return null;
        }
    }

    /**
     * Learning engine status.
     * Can be exposed through the existing dashboard API.
     */
    /** The last line of the training history the Python script writes, or null. */
    public Map<?, ?> newestCandidate() {
        try {
            var f = dir.resolve("history.json"); if (!Files.exists(f)) return null;
            var l = json.readValue(f.toFile(), List.class); return l.isEmpty() ? null : (Map<?, ?>) l.get(l.size() - 1);
        } catch (Exception e) { return null; }
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AutomaticMlTraining automaticTraining;

    public Map<String, Object> status() {

        var m = model;

        Map<String, Object> result =
                new LinkedHashMap<>();

        result.put("status", status);
        if (automaticTraining != null) result.put("automation", automaticTraining.status());
        try {
            Path report = dir.resolve("automation.json");
            if (Files.isRegularFile(report)) result.put("trainingJobs", json.readValue(report.toFile(), Map.class));
        } catch (Exception e) { result.put("trainingReportError", String.valueOf(e.getMessage())); }

        result.put(
                "version",
                m == null ? "rules-only" : m.version()
        );

        result.put(
                "samples",
                m == null ? 0 : m.samples()
        );

        result.put("strategies", labStatus);
        result.put("exportedTrades", exportedTrades);
        result.put("scannedTrades", scannedTrades);
        result.put("excludedTrades", excludedTrades);

        result.put("lastRefresh", lastRefresh);

        result.put(
                "lastSuccessfulExport",
                lastSuccessfulExport
        );

        result.put("lastError", lastError);

        result.put(
                "modelDirectory",
                dir.toString()
        );

        result.put(
                "datasetExists",
                Files.exists(dir.resolve("trades.json"))
        );

        result.put(
                "approvedModelExists",
                Files.exists(dir.resolve("approved.json"))
        );

        result.put("modelLoaded", m != null);
        result.put("tradesNeeded", 200);
        result.put("daysNeeded", 20);
        result.put("tradingDays", tradingDays);
        result.put("skippedOpportunities", skippedRows);
        result.put("drift", Map.of("state", drift.state().name(), "trades", drift.trades(), "why", drift.why()));
        result.put("validation", m == null ? null : m.validation());

        return result;
    }

    /**
     * Export verified historical trades and
     * refresh the approved paper model.
     *
     * Initial delay: 15 seconds.
     * Refresh interval: 5 minutes.
     */
    @Scheduled(
            initialDelay = 15000,
            fixedDelay = 300000
    )
    public synchronized void refresh() {

        lastRefresh = Instant.now().toString();
        lastError = "";

        try {

            Files.createDirectories(dir);

            var rows =
                    new ArrayList<Map<String, Object>>();

            var closedTrades = shadow.closedAll();

            int scanned = 0;
            int excluded = 0;

            for (var s : closedTrades) {

                scanned++;

                if (!AiTrader.SCALP.equals(s.strategy)
                        || s.version == null
                        || !s.version.equals(LocalAgents.VERSION) // other rules made other trades
                        || s.facts == null
                        || !ShadowTracker.trainable(s)
                        || s.riskScale != 1.0) {

                    excluded++;
                    continue;
                }

                Double net = ShadowTracker.netInr(s);

                double risk =
                        (s.entry - s.premiumStop)
                                * s.quantity;

                if (net == null
                        || !Double.isFinite(net)
                        || !Double.isFinite(risk)
                        || !(risk > 0)) {

                    excluded++;
                    continue;
                }

                var x = features(
                        s.facts,
                        s.underlyingSymbol,
                        s.direction,
                        s.regime,
                        s.family
                );

                var values = new ArrayList<Double>();

                for (double v : x) {

                    values.add(
                            Double.isFinite(v) ? v : null
                    );
                }

                double netR = net / risk;

                if (!Double.isFinite(netR)
                        || s.id == null
                        || s.created == null
                        || s.closed == null) {

                    excluded++;
                    continue;
                }

                rows.add(row(s.id.toString(), s.created, s.closed, values, s.facts, netR, s.family, s.regime, s.underlyingSymbol, s.direction));
            }

            Path output = dir.resolve("trades.json");

            // Export even when there are zero trades.
            write(output, rows);
            tradingDays = (int) rows.stream().map(x -> x.get("created").toString().substring(0, 10)).distinct().count();
            exportSkipped(); keepOldVersions(closedTrades);
            exportLabs(closedTrades);
            exportFlowResearch(closedTrades);

            scannedTrades = scanned;
            excludedTrades = excluded;
            exportedTrades = rows.size();

            lastSuccessfulExport =
                    Instant.now().toString();

            tell(sorted(closedTrades), output);

        } catch (Exception e) {

            model = null;

            lastError =
                    e.getClass().getSimpleName()
                            + ": " + e.getMessage();

            status =
                    "Rules only; dataset export failed";

            log.error(
                    "[LOCAL-ML] Historical data export failed. "
                            + "Directory: {}",
                    dir,
                    e
            );

            return;
        }

        // Model loading is handled separately from export.
        loadApprovedModel();
        checkDrift();
    }

    private String told = "";
    /** One line, and only when something changed since the last time. */
    private void tell(String others, Path output) {
        String now = "[LOCAL-ML] " + exportedTrades + " trades of the normal scalper (" + LocalAgents.VERSION + ") are ready for learning. Not used for it: " + others + ". File: " + output;
        if (!now.equals(told)) { told = now; log.info(now); }
    }
    /** Why finished trades are not used to teach the normal scalper. */
    static String sorted(List<ShadowTracker.Shadow> closed) {
        int other = 0, old = 0, unsure = 0;
        for (var s : closed) {
            if (!AiTrader.SCALP.equals(s.strategy)) other++;
            else if (!LocalAgents.VERSION.equals(s.version)) old++;
            else if (s.facts == null || !ShadowTracker.trainable(s) || s.riskScale != 1.0) unsure++;
        }
        return other + " of other strategies, " + old + " made with earlier rules, " + unsure + " without a full price record";
    }

    /** Replaces the file in one step, so Python never reads half of it. */
    private void write(Path output, Object rows) throws java.io.IOException {
        Path tmp = output.resolveSibling(output.getFileName() + ".tmp");
        json.writeValue(tmp.toFile(), rows);
        try {
            Files.move(tmp, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, output, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Map<String, Object> row(String id, Instant created, Instant closed, List<Double> x, Map<String, Double> facts, double netR, String family, String regime, String symbol, String direction) {
        var m = new LinkedHashMap<String, Object>();
        m.put("id", id); m.put("created", created.toString()); m.put("closed", closed.toString()); m.put("x", x);
        var extra = new ArrayList<Double>();
        for (String k : EXTRA) { Double v = facts.get(k); extra.add(v == null || !Double.isFinite(v) ? null : v); }
        m.put("extra", extra); m.put("netR", netR);
        m.put("family", String.valueOf(family)); m.put("regime", String.valueOf(regime)); m.put("symbol", String.valueOf(symbol)); m.put("direction", String.valueOf(direction));
        return m;
    }

    /**
     * Left-out setups with their pretend result (bought at the ask, sold at the bid, charges paid, the setup's own stop, target and time), in a file of their own.
     * They are kept apart from real paper trades and never count towards the 200.
     */
    private void exportSkipped() {
        if (skips == null) return;
        try {
            Path file = dir.resolve("skipped.json");
            var all = new LinkedHashMap<String, Map<String, Object>>();
            if (Files.exists(file)) for (var m : json.readValue(file.toFile(), new com.fasterxml.jackson.core.type.TypeReference<List<Map<String, Object>>>() { })) all.put(String.valueOf(m.get("id")), m);
            for (var l : skips.finishedSetups()) {
                if (!LocalAgents.VERSION.equals(l.version) || l.simSeen == null) continue;
                String id = l.symbol + "|" + l.at + "|" + l.family;
                var values = new ArrayList<Double>();
                for (double v : features(l.facts, l.symbol, l.lean, l.regime, l.family)) values.add(Double.isFinite(v) ? v : null);
                var m = row(id, l.at, l.simSeen, values, l.facts, l.simNetInr / l.simRiskInr, l.family, l.regime, l.symbol, l.lean);
                m.put("hypothetical", true); m.put("code", String.valueOf(l.code));
                all.put(id, m);
            }
            var list = new ArrayList<>(all.values());
            if (list.size() > KEEP_SKIPPED) list = new ArrayList<>(list.subList(list.size() - KEEP_SKIPPED, list.size()));
            write(file, list);
            skippedRows = list.size();
        } catch (Exception e) {
            log.warn("[LOCAL-ML] Skipped setups were not exported: {}", e.getMessage());
        }
    }

    /** Compares the approved model with the paper trades it judged since it was loaded. */
    private void checkDrift() {
        var m = model;
        if (m == null) { drift = new ModelDriftMonitor.Report(ModelDriftMonitor.State.NO_MODEL, 0, List.of()); return; }
        var seen = new ArrayList<ModelDriftMonitor.Seen>();
        var closed = new ArrayList<>(shadow.closedAll());
        closed.removeIf(s -> !m.version().equals(s.mlVersion) || s.mlProbability == null || s.facts == null || s.created == null || ShadowTracker.netInr(s) == null);
        closed.sort(Comparator.comparing(s -> s.created));
        for (var s : closed) seen.add(new ModelDriftMonitor.Seen(s.mlProbability, ShadowTracker.netR(s), vector(m.schema(), s.facts, s.underlyingSymbol, s.direction, s.regime, s.family)));
        Instant created = null;
        try { if (m.created() != null) created = Instant.parse(m.created()); } catch (RuntimeException ignored) { }
        var before = drift;
        // once off it stays off for this model: without its opinion no new evidence comes in
        if (before.off() && m.version().equals(driftVersion)) return;
        drift = ModelDriftMonitor.check(seen, m.trainWinRate(), m.featureMean(), m.featureStd(), created, Instant.now());
        driftVersion = m.version();
        if (drift.off()) { status = "Model switched off, rules only: " + String.join("; ", drift.why()); log.warn("[LOCAL-ML] {}", status); }
    }
    private volatile String driftVersion = "";

    /**
     * Load only the manually approved model.
     * Never automatically promote a candidate model.
     */
    private void loadApprovedModel() {

        try {

            Path approved =
                    dir.resolve("approved.json");

            if (!Files.exists(approved)) {

                model = null;

                status =
                        "Rules only; no approved model";

                return;
            }

            var candidate = json.readValue(
                    approved.toFile(),
                    Model.class
            );

            int width = V2.equals(candidate.schema()) ? 11 + EXTRA.size() : 11;
            if (!V1.equals(candidate.schema()) && !V2.equals(candidate.schema())
                    || candidate.samples() < (V2.equals(candidate.schema()) ? 800 : 200)
                    || candidate.validation() == null
                    || !Boolean.TRUE.equals(candidate.validation().get("passesScreen"))
                    || candidate.trees() == null
                    || candidate.trees().isEmpty()
                    || !Double.isFinite(candidate.intercept())
                    || !Double.isFinite(candidate.calibrationA())
                    || !Double.isFinite(candidate.calibrationB())
                    || !Double.isFinite(candidate.winR())
                    || !Double.isFinite(candidate.lossR())
                    || candidate.winR() <= 0
                    || candidate.lossR() <= 0) {

                throw new IllegalArgumentException(
                        "Invalid model metadata"
                );
            }

            var check = predict(
                    candidate,
                    new double[width]
            );

            if (!Double.isFinite(check.expectedR())
                    || !Double.isFinite(check.probability())) {

                throw new IllegalArgumentException(
                        "Invalid model prediction"
                );
            }

            for (var tree : candidate.trees()) for (var n : tree) if (n.feature() >= width) throw new IllegalArgumentException("Model reads a fact that does not exist");
            model = candidate;

            status = drift.off() && candidate.version().equals(driftVersion) ? "Model switched off, rules only: " + String.join("; ", drift.why()) : "Approved paper model loaded";

            log.info(
                    "[LOCAL-ML] Approved model loaded: {}",
                    candidate.version()
            );

            log.info(
                    "[LOCAL-ML] Model training samples: {}",
                    candidate.samples()
            );

        } catch (Exception e) {

            model = null;

            lastError =
                    e.getClass().getSimpleName()
                            + ": " + e.getMessage();

            status =
                    "Rules only; approved model loading failed";

            log.error(
                    "[LOCAL-ML] Approved model loading failed",
                    e
            );
        }
    }
}
