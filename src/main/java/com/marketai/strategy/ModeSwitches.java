package com.marketai.strategy;

import com.marketai.ai.AiTrader;
import com.marketai.ai.CrewBrain;
import com.marketai.broker.ExecutionLedger;
import com.marketai.paper.PaperController;
import com.marketai.phase4.Telegram;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;

/** Connects the trading-mode switch to the app's real switches. Every real-order step goes through the same checks as the individual switches do. */
@Component
public class ModeSwitches implements TradingMode.Switches {
    private final PaperController paper;
    private final ExecutionLedger execution;
    private final AutoTrade auto;
    private final AiPilot pilot;
    private final ExpiryLive expiry;
    private final AiTrader ai;
    private final ShadowTracker shadow;
    private final Telegram telegram;
    private final CrewBrain crewBrain;

    public ModeSwitches(PaperController paper, ExecutionLedger execution, AutoTrade auto, AiPilot pilot, ExpiryLive expiry, AiTrader ai, ShadowTracker shadow, Telegram telegram, CrewBrain crewBrain) {
        this.crewBrain = crewBrain; this.paper = paper; this.execution = execution; this.auto = auto; this.pilot = pilot; this.expiry = expiry; this.ai = ai; this.shadow = shadow; this.telegram = telegram;
    }

    private boolean paused() { return Boolean.TRUE.equals(paper.dayStop().get("paused")); }

    @Override public boolean liveOn() { return paper.liveOrdersOn(); }
    @Override public String setLive(boolean on, boolean eligible) {
        try { execution.setLive(on, eligible); return null; } catch (IllegalStateException e) { return e.getMessage(); }
    }
    @Override public boolean autoOn() { return auto.on(); }
    @Override public String setAuto(boolean on) { return auto.set(on, on ? AutoTrade.WORD : ""); }
    @Override public boolean pilotOn() { return pilot.on(); }
    @Override public String setPilot(boolean on) { return pilot.set(on, AiPilot.WORD, ai.configured() && ai.mode() != AiTrader.Mode.OFF); }
    @Override public boolean pilotArmed() { return pilot.liveArmed(today()); }
    @Override public String armPilot() {
        var missing = new ArrayList<String>();
        if (ai.mode() != AiTrader.Mode.LIVE) missing.add("the AI trader is not in Live mode");
        if (!aiProven()) missing.add("the AI judge is not proven yet (ai.trader.require-proof is on)");
        if (paused()) missing.add("trading is paused today (loss stop or losing streak)");
        if (!paper.liveOrdersOn()) missing.add("live orders are off");
        return pilot.armLive(AiPilot.LIVE_WORD, today(), missing);
    }
    @Override public void disarmPilot() { pilot.disarmLive(); }
    @Override public boolean expiryArmed() { return expiry.armed(today()); }
    @Override public String armExpiry() { return expiry.arm(ExpiryLive.WORD, today(), paper.liveOrdersOn(), paused()); }
    @Override public void disarmExpiry() { expiry.disarm(); }
    @Override public String aiMode() { return ai.mode().name(); }
    @Override public boolean aiConfigured() { return ai.configured(); }
    @Override public boolean aiProven() {
        try { return ai.proofMet(shadow.stats()); } catch (RuntimeException e) { return false; }
    }
    @Override public String setAiMode(String mode) {
        try { ai.setMode(AiTrader.Mode.valueOf(mode)); return null; } catch (IllegalStateException | IllegalArgumentException e) { return e.getMessage(); }
    }
    @Override public boolean crewBrainOn() { return crewBrain.mode() != CrewBrain.Mode.OFF; }
    @Override public void setCrewBrain(boolean on) { crewBrain.setMode(on ? CrewBrain.Mode.LIVE : CrewBrain.Mode.OFF); }
    @Override public void setCrewBrainShadow() { crewBrain.setMode(CrewBrain.Mode.SHADOW); }
    @Override public boolean crewBrainShadow() { return crewBrain.mode() == CrewBrain.Mode.SHADOW; }
    @Override public String today() { return LocalDate.now(ZoneId.of("Asia/Kolkata")).toString(); }
    @Override public void alert(String text) { try { telegram.send(text); } catch (RuntimeException ignored) { } }
}
