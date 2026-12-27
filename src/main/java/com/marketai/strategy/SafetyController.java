package com.marketai.strategy;

import com.marketai.paper.PaperController;
import com.marketai.phase4.Telegram;
import com.marketai.phase4.WhatsApp;
import com.marketai.security.AccessControl;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Safety and alerts: today's loss stop, rule switch-offs, and WhatsApp alerts (status, on/off, test message). */
@RestController
@RequestMapping("/api/v1/safety")
public class SafetyController {
    private final PaperController paper;
    private final RuleGuard guard;
    private final WhatsApp whatsApp;
    private final Telegram telegram;
    private final AccessControl access;
    private final LossStreakWatcher streak;
    private final AutoTrade auto;
    private final AiPilot pilot;
    private final ShadowTracker shadow;
    private final com.marketai.ai.AiTrader ai;
    private final ExpiryLive expiryLive;

    public SafetyController(PaperController paper, RuleGuard guard, WhatsApp whatsApp, Telegram telegram, AccessControl access, LossStreakWatcher streak, AutoTrade auto, AiPilot pilot, com.marketai.ai.AiTrader ai, ShadowTracker shadow, ExpiryLive expiryLive) { this.expiryLive = expiryLive; this.shadow = shadow; this.pilot = pilot; this.ai = ai; this.auto = auto; this.streak = streak; this.access = access; this.paper = paper; this.guard = guard; this.whatsApp = whatsApp; this.telegram = telegram; }

    @GetMapping
    public Map<String, Object> status() {
        var m = new LinkedHashMap<String, Object>();
        m.put("dayStop", paper.dayStop());
        m.put("lossStreak", streak.status());
        m.put("autoTrade", auto.status(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).toString()));
        var ap = new LinkedHashMap<String, Object>(pilot.status(paper.liveOrdersOn(), today()));
        ap.put("liveChecks", liveChecks());
        m.put("aiPilot", ap);
        m.put("expiryLive", expiryLive.status(today(), paper.liveOrdersOn()));
        m.put("rules", guard.status());
        m.put("ruleLimits", guard.limits());
        m.put("whatsapp", whatsApp.status());
        m.put("telegram", telegram.status());
        m.put("access", Map.of("pinSet", access.enabled(), "problem", access.problem(), "sessionHours", access.sessionSeconds() / 3600));
        return m;
    }

    private static String today() { return java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).toString(); }

    /** Every gate real orders need, with what is met and what is not. Arming live trading needs all of them. */
    private List<Map<String, Object>> liveChecks() {
        var out = new ArrayList<Map<String, Object>>();
        boolean liveOn = paper.liveOrdersOn();
        out.add(check("Live orders switch is on (header chip)", liveOn, liveOn ? "on" : "off: turn it on yourself"));
        boolean aiLive = ai.mode() == com.marketai.ai.AiTrader.Mode.LIVE;
        out.add(check("AI trader is in Live mode", aiLive, aiLive ? "Live" : "it is " + ai.mode() + ": switch it to Live in the AI trader panel (needs the word LIVE)"));
        String detail = "not measured";
        boolean gate = false;
        try {
            var rd = ai.readiness(shadow.stats()).get(0);
            gate = ai.proofMet(shadow.stats());
            detail = rd.closed() + " closed judged trades" + (rd.closed() > 0 ? String.format(java.util.Locale.ROOT, ", %.2fR per trade, INR %.0f after charges", rd.avgR(), rd.totalPnlInr()) : "") + ". " + rd.why();
        } catch (RuntimeException ignored) { }
        out.add(check(ai.requireProof() ? "AI judge has a proven shadow record (profitable over at least 20 trades)" : "AI judge record (not required: you chose to go live without the 20-trade proof)", gate, (ai.requireProof() ? "" : "For information only. ") + detail));
        boolean paused = Boolean.TRUE.equals(paper.dayStop().get("paused"));
        out.add(check("Not paused today (loss stop or losing streak)", !paused, paused ? String.valueOf(paper.dayStop().get("reason")) : "clear"));
        return out;
    }

    private static Map<String, Object> check(String label, boolean ok, String detail) {
        var m = new LinkedHashMap<String, Object>();
        m.put("label", label); m.put("ok", ok); m.put("detail", detail);
        return m;
    }

    /** Arms live trading for today. Needs confirm=LIVE, the pilot on and every live gate met. A restart disarms it. */
    @PostMapping("/ai-pilot/arm-live")
    public Map<String, Object> armLive(@RequestParam(name = "confirm", defaultValue = "") String confirm) {
        var missing = new ArrayList<String>();
        for (var c : liveChecks()) if (!Boolean.TRUE.equals(c.get("ok"))) missing.add(c.get("label") + " (" + c.get("detail") + ")");
        String err = pilot.armLive(confirm, today(), missing);
        if (err != null) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, err);
        try { telegram.send("AI PILOT: LIVE ARMED for today. Real orders may be placed by the AI judge within your risk limit (INR " + Math.round(paper.riskAvailable()) + " risk per trade) and the daily loss stop. It disarms at the end of the day or at a restart."); } catch (RuntimeException ignored) { }
        return status();
    }

    /** Disarms live trading now (suggestions then wait for your approval). */
    @PostMapping("/ai-pilot/disarm-live")
    public Map<String, Object> disarmLive() {
        pilot.disarmLive();
        return status();
    }

    /** Arms real orders for the expiry-day cheap calls, for today only. Needs confirm=LIVE and live orders on. A restart disarms it. */
    @PostMapping("/expiry-live/arm")
    public Map<String, Object> armExpiryLive(@RequestParam(name = "confirm", defaultValue = "") String confirm) {
        String err = expiryLive.arm(confirm, today(), paper.liveOrdersOn(), Boolean.TRUE.equals(paper.dayStop().get("paused")));
        if (err != null) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, err);
        try { telegram.send("EXPIRY-DAY LIVE ARMED for today: real orders for calls up to the premium cap, one lot, at most " + ExpiryLive.MAX_TRADES + " trades, stopping after the first loss. Pre-trade audit, risk limit and the daily loss stop still apply. It disarms at the end of the day or at a restart."); } catch (RuntimeException ignored) { }
        return status();
    }

    @PostMapping("/expiry-live/disarm")
    public Map<String, Object> disarmExpiryLive() {
        expiryLive.disarm();
        return status();
    }

    /** Auto-trading on or off. On needs confirm=AUTO. Off is immediate. */
    @PostMapping("/auto-trade")
    public Map<String, Object> autoTrade(@RequestParam(name = "on") boolean on, @RequestParam(name = "confirm", defaultValue = "") String confirm) {
        String err = auto.set(on, confirm);
        if (err != null) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, err);
        return status();
    }

    /** AI pilot on or off (paper only). On needs confirm=PILOT and a working AI trader. Off is immediate. */
    @PostMapping("/ai-pilot")
    public Map<String, Object> aiPilot(@RequestParam(name = "on") boolean on, @RequestParam(name = "confirm", defaultValue = "") String confirm) {
        String err = pilot.set(on, confirm, ai.configured() && ai.mode() != com.marketai.ai.AiTrader.Mode.OFF);
        if (err != null) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, err);
        return status();
    }

    /** Sends one real Telegram test message now and says exactly what happened. */
    @PostMapping("/telegram/test")
    public Map<String, Object> testTelegram() {
        var r = telegram.test();
        var m = new LinkedHashMap<String, Object>(telegram.status());
        m.put("ok", r.ok());
        m.put("message", r.message());
        return m;
    }

    /** Turn WhatsApp alerts on or off (kept after restart). */
    @PostMapping("/whatsapp")
    public Map<String, Object> toggle(@RequestParam(name = "on") boolean on) { whatsApp.setOn(on); return whatsApp.status(); }

    /** Sends one real test message now and says exactly what happened. */
    @PostMapping("/whatsapp/test")
    public Map<String, Object> test() {
        var r = whatsApp.test();
        var m = new LinkedHashMap<String, Object>(whatsApp.status());
        m.put("ok", r.ok());
        m.put("message", r.message());
        return m;
    }
}
