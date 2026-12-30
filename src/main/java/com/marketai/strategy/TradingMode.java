package com.marketai.strategy;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The one trading-mode switch. It only turns the existing switches (live orders, auto-trading, AI pilot, AI trader mode, expiry-day live) on and off together:
 *  PAPER: no real orders at all. The agents keep working and every trade is followed on paper.
 *  SEMI:  real orders, but every suggestion waits for your approval (60 seconds). The AI only advises.
 *  FULL:  real orders placed by the agents themselves, end to end, inside the same risk limits, audit, daily loss stop and kill switch.
 * The AI judge places real orders as soon as FULL is on (ai.trader.require-proof=false, the default). With require-proof=true it first needs 20 profitable shadow trades
 * and until then it advises and the app says so. Real-order modes need the typed word LIVE and the account confirmation. A restart, or the Kill button, goes back to PAPER.
 */
@Service
public class TradingMode {
    public enum Mode { PAPER, SEMI, FULL, CUSTOM }
    public static final String WORD = "LIVE";

    /** The real switches behind the mode, so the logic can be tested without the rest of the app. Setters return an error text, or null when done. */
    public interface Switches {
        boolean liveOn();
        String setLive(boolean on, boolean eligible);
        boolean autoOn();
        String setAuto(boolean on);
        boolean pilotOn();
        String setPilot(boolean on);
        boolean pilotArmed();
        String armPilot();
        void disarmPilot();
        boolean expiryArmed();
        String armExpiry();
        void disarmExpiry();
        /** OFF, SHADOW or LIVE. */
        String aiMode();
        boolean aiConfigured();
        /** The AI judge's own forward test is proven (profitable over at least 20 shadow trades). */
        boolean aiProven();
        String setAiMode(String mode);
        /** The AI brain for Scout, Strategist and Hunter. It can only narrow what the rules found, and it counts only once its paper trades prove it. */
        boolean crewBrainOn();
        void setCrewBrain(boolean on);
        /** Paper mode: the brain still thinks and records what it would skip or pick, but changes nothing. */
        default void setCrewBrainShadow() { setCrewBrain(false); }
        /** True while the brain only records (Shadow). */
        default boolean crewBrainShadow() { return false; }
        String today();
        void alert(String text);
    }

    public record Result(boolean ok, String error, Mode mode, List<String> notes) {}

    private final Switches sw;
    private Mode selected = Mode.PAPER;
    private final List<String> notes = new ArrayList<>();
    private String lastDay = "";

    private final Mode startMode;
    private boolean startApplied;
    private boolean paperSetupDone; // once per start: Paper runs the AI on paper without anyone pressing the Paper button
    private String startNote = "";

    /** startMode (trading.start-mode in application.yml, PAPER): the mode the app switches itself to after it starts. Choosing a mode by hand, or Kill, cancels it. */
    @Autowired
    public TradingMode(Switches sw, @Value("${trading.start-mode:PAPER}") String startMode) {
        this.sw = sw;
        Mode m;
        try { m = Mode.valueOf(startMode == null ? "PAPER" : startMode.trim().toUpperCase(java.util.Locale.ROOT)); } catch (IllegalArgumentException e) { m = Mode.PAPER; }
        this.startMode = m == Mode.CUSTOM ? Mode.PAPER : m;
        this.startApplied = this.startMode == Mode.PAPER;
    }

    public TradingMode(Switches sw) { this(sw, "PAPER"); }

    /** Pure: the mode the switches add up to. FULL also needs the user's own choice of it, so switches turned on by hand never count as "fully automatic". */
    public static Mode derive(boolean live, boolean auto, boolean pilotArmed, boolean expiryArmed, boolean aiLive, boolean chosenFull) {
        if (!live && !auto) return Mode.PAPER;
        if (live && !auto && !pilotArmed && !expiryArmed && !aiLive) return Mode.SEMI;
        if (live && auto && chosenFull) return Mode.FULL;
        return Mode.CUSTOM;
    }

    public synchronized Mode current() {
        return derive(sw.liveOn(), sw.autoOn(), sw.pilotArmed(), sw.expiryArmed(), "LIVE".equals(sw.aiMode()), selected == Mode.FULL);
    }

    public synchronized Result set(Mode target, String confirm, boolean eligible) {
        notes.clear();
        if (target == Mode.CUSTOM) return new Result(false, "Choose Paper, Semi-automatic or Fully automatic.", current(), List.of());
        if (target == Mode.PAPER) {
            toPaper();
        } else {
            if (!WORD.equals(confirm == null ? "" : confirm.trim())) return new Result(false, "Type " + WORD + " to allow real orders.", current(), List.of());
            if (!eligible) return new Result(false, "Confirm that your Upstox account may place API orders from this computer.", current(), List.of());
            if (target == Mode.SEMI) { String e = toSemi(eligible); if (e != null) return new Result(false, e, current(), List.copyOf(notes)); }
            else { String e = toFull(eligible); if (e != null) return new Result(false, e, current(), List.copyOf(notes)); }
        }
        selected = target;
        paperSetupDone = true;
        startApplied = true; // a mode chosen by hand (or applied at start) ends the start-mode logic for good
        startNote = "";
        lastDay = sw.today();
        sw.alert("TRADING MODE: " + label(target) + ". " + String.join(" ", notes));
        return new Result(true, null, current(), List.copyOf(notes));
    }

    private void toPaper() {
        sw.setLive(false, false);
        sw.setAuto(false);
        sw.disarmPilot();
        sw.disarmExpiry();
        sw.setCrewBrainShadow();
        if ("LIVE".equals(sw.aiMode())) sw.setAiMode("SHADOW");
        if (sw.aiConfigured() && !"OFF".equals(sw.aiMode())) {
            if (!sw.pilotOn()) { String e = sw.setPilot(true); if (e != null) notes.add("AI pilot not started: " + e); }
            notes.add("No real orders. The AI runs the day on paper: it judges every suggestion, picks the strategy each morning and follows its own ideas. The Hunter's pick is looked at first. What Scout and Strategist want to skip is still traded on paper until 20 finished trades show that skipping saves money.");
        } else {
            notes.add("No real orders. The AI trader is off (no API key), so only the rule-based paper trades run.");
        }
    }

    /** Makes everything that could trade without you safe first, then turns live orders on. */
    private String toSemi(boolean eligible) {
        sw.setAuto(false);
        sw.disarmPilot();
        sw.disarmExpiry();
        if ("LIVE".equals(sw.aiMode())) sw.setAiMode("SHADOW");
        String e = sw.setLive(true, eligible);
        if (e != null) return "Live orders could not be turned on: " + e;
        sw.setCrewBrain(true);
        notes.add("Real orders are on. Every suggestion waits for your approval (60 seconds). The AI judge only advises. The AI for Scout, Strategist and Hunter is on: it can only skip or reorder.");
        return null;
    }

    private String toFull(boolean eligible) {
        String e = sw.setLive(true, eligible);
        if (e != null) return "Live orders could not be turned on: " + e;
        String a = sw.setAuto(true);
        if (a != null) notes.add("Auto-approval of the tested rule is not on: " + a);
        else notes.add("A tested rule with an approved paper record is ordered by the agent itself. A rule still collecting its record waits for your approval.");
        selected = Mode.FULL;
        sw.setCrewBrain(true);
        notes.add("The AI for Scout, Strategist and Hunter is on: it can only skip or reorder.");
        armDayScoped();
        return null;
    }

    /** The parts that are armed one day at a time, and the AI judge once it has proven itself. Called when the mode is chosen and again every minute while FULL. */
    private void armDayScoped() {
        if (sw.aiConfigured() && !"OFF".equals(sw.aiMode())) {
            if (!sw.pilotOn()) { String e = sw.setPilot(true); if (e != null) notes.add("AI pilot not started: " + e); }
            if (sw.aiProven()) {
                if (!"LIVE".equals(sw.aiMode())) { String e = sw.setAiMode("LIVE"); if (e != null) notes.add("AI trader not set to Live: " + e); }
                if ("LIVE".equals(sw.aiMode()) && !sw.pilotArmed()) {
                    String e = sw.armPilot();
                    notes.add(e == null ? "The AI judge decides and places real orders for today." : "AI pilot not armed for today: " + e);
                }
            } else if (!notes.stream().anyMatch(n -> n.startsWith("The AI judge is not proven"))) {
                notes.add("The AI judge is not proven yet (ai.trader.require-proof is on: it needs 20 profitable shadow trades), so it only advises. It starts placing real orders by itself once it is proven.");
            }
        } else {
            notes.add("The AI trader is off (no API key), so no AI decisions: only the tested rule and expiry-day calls can trade.");
        }
        if (!sw.expiryArmed()) {
            String e = sw.armExpiry();
            if (e == null) notes.add("Expiry-day cheap calls are armed for today (at most 2 trades, one lot, stops after the first loss).");
            else notes.add("Expiry-day cheap calls not armed today: " + e);
        }
    }

    /** While FULL: arms again each new day, starts the AI judge once it is proven, and drops back to PAPER if live orders were switched off (Kill, Emergency exit). */
    @Scheduled(initialDelay = 90_000, fixedDelay = 60_000)
    public synchronized void maintain() {
        try {
            if (!startApplied && selected == Mode.PAPER) { // start mode: retried every minute until Upstox login etc. allow it
                Result r = set(startMode, WORD, true);
                if (r.ok()) sw.alert("Started in " + label(startMode) + " (trading.start-mode).");
                else startNote = "Waiting to start in " + label(startMode) + ": " + r.error();
                return;
            }
            if (!paperSetupDone && selected == Mode.PAPER) { // started in Paper: the AI pilot (day plan and end-of-day report) and the crew AI record run on paper
                paperSetupDone = true;
                sw.setCrewBrainShadow();
                if (sw.aiConfigured() && !"OFF".equals(sw.aiMode()) && !sw.pilotOn()) {
                    String e = sw.setPilot(true);
                    sw.alert(e == null ? "Started in Paper: the AI pilot runs the day on paper and sends the end-of-day report." : "Started in Paper. The AI pilot could not start: " + e);
                }
            }
            if (selected != Mode.PAPER && !sw.liveOn()) { selected = Mode.PAPER; sw.setCrewBrainShadow(); return; } // Kill or Emergency exit: back to Paper, crew AI only records
            if (selected != Mode.FULL) return;
            if (!sw.autoOn()) return; // switched off by hand: it now reads as Custom and is left alone
            String day = sw.today();
            boolean newDay = !day.equals(lastDay);
            boolean needsAi = sw.aiConfigured() && !"OFF".equals(sw.aiMode()) && sw.aiProven() && (!"LIVE".equals(sw.aiMode()) || !sw.pilotArmed());
            boolean needsExpiry = !sw.expiryArmed() && newDay;
            if (!newDay && !needsAi) return;
            notes.clear();
            armDayScoped();
            if (newDay) { lastDay = day; sw.alert("FULLY AUTOMATIC mode, new day: " + String.join(" ", notes)); }
            else if (needsAi) sw.alert("FULLY AUTOMATIC mode: " + String.join(" ", notes));
        } catch (RuntimeException ignored) { }
    }

    public static String label(Mode m) {
        return switch (m) { case PAPER -> "Paper (no real orders)"; case SEMI -> "Semi-automatic (you approve)"; case FULL -> "Fully automatic (real orders by the agents)"; default -> "Custom (switches set by hand)"; };
    }

    public synchronized Map<String, Object> status() {
        var m = new LinkedHashMap<String, Object>();
        Mode cur = current();
        m.put("mode", cur.name());
        m.put("label", label(cur));
        m.put("notes", List.copyOf(notes));
        if (!startApplied && !startNote.isEmpty()) m.put("startNote", startNote);
        var items = new ArrayList<Map<String, Object>>();
        items.add(item("Real orders", sw.liveOn() ? "ON" : "off", sw.liveOn() ? "Orders go to Upstox." : "Nothing is sent to the broker."));
        items.add(item("Approval", sw.liveOn() ? (sw.autoOn() ? "agent approves the tested rule" : "you approve") : "not needed", sw.autoOn() ? "A tested rule's suggestion is approved by the agent itself." : "Each suggestion waits for you for 60 seconds."));
        String ai = sw.aiMode();
        items.add(item("AI judge", "LIVE".equals(ai) ? (sw.pilotArmed() ? "places real orders today" : "live, waiting to be armed") : "OFF".equals(ai) ? "off" : "advises on paper", sw.aiProven() ? "Cleared to trade." : "Not proven yet: needs 20 profitable shadow trades."));
        items.add(item("AI for Scout, Strategist, Hunter", sw.crewBrainShadow() ? "on, paper only" : sw.crewBrainOn() ? "on" : "off", sw.crewBrainShadow() ? "Paper mode: the Hunter's pick goes first; a skip is followed only after it has clearly saved money. Results: Strategy, AI helpers." : sw.crewBrainOn() ? "Can only skip or reorder. Results: Strategy, AI helpers." : "Off."));
        items.add(item("Expiry-day cheap calls", sw.expiryArmed() ? "armed today" : "not armed", "Calls up to INR 20, one lot, at most 2 trades a day."));
        m.put("items", items);
        m.put("canChoose", List.of("PAPER", "SEMI", "FULL"));
        return m;
    }

    private static Map<String, Object> item(String name, String state, String detail) {
        var o = new LinkedHashMap<String, Object>();
        o.put("name", name); o.put("state", state); o.put("detail", detail);
        return o;
    }
}
