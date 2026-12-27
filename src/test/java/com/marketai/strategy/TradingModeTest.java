package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TradingModeTest {
    static class Fake implements TradingMode.Switches {
        boolean live, auto, pilot, pilotArmed, expiry, configured = true, proven; String ai = "SHADOW"; String liveError; String day = "2026-12-24"; int alerts;
        public boolean liveOn() { return live; }
        public String setLive(boolean on, boolean e) { if (on && liveError != null) return liveError; live = on; return null; }
        public boolean autoOn() { return auto; }
        public String setAuto(boolean on) { auto = on; return null; }
        public boolean pilotOn() { return pilot; }
        public String setPilot(boolean on) { pilot = on; return null; }
        public boolean pilotArmed() { return pilotArmed; }
        public String armPilot() { pilotArmed = true; return null; }
        public void disarmPilot() { pilotArmed = false; }
        public boolean expiryArmed() { return expiry; }
        public String armExpiry() { expiry = true; return null; }
        public void disarmExpiry() { expiry = false; }
        public String aiMode() { return ai; }
        public boolean aiConfigured() { return configured; }
        public boolean aiProven() { return proven; }
        public String setAiMode(String m) { ai = m; return null; }
        boolean brain;
        public boolean crewBrainOn() { return brain; }
        boolean shadow;
        public void setCrewBrain(boolean on) { brain = on; shadow = false; }
        public void setCrewBrainShadow() { brain = false; shadow = true; }
        public boolean crewBrainShadow() { return shadow; }
        public String today() { return day; }
        public void alert(String t) { alerts++; }
    }

    @Test void deriveCases() {
        assertEquals(TradingMode.Mode.PAPER, TradingMode.derive(false, false, false, false, false, false));
        assertEquals(TradingMode.Mode.SEMI, TradingMode.derive(true, false, false, false, false, false));
        assertEquals(TradingMode.Mode.CUSTOM, TradingMode.derive(true, true, false, false, false, false));
        assertEquals(TradingMode.Mode.FULL, TradingMode.derive(true, true, true, true, true, true));
        assertEquals(TradingMode.Mode.CUSTOM, TradingMode.derive(false, true, false, false, false, false));
    }

    @Test void realModesNeedTypedWordAndEligibility() {
        var f = new Fake(); var m = new TradingMode(f);
        assertFalse(m.set(TradingMode.Mode.SEMI, "", true).ok());
        assertFalse(m.set(TradingMode.Mode.FULL, "LIVE", false).ok());
        assertFalse(f.live);
        assertEquals(TradingMode.Mode.PAPER, m.current());
    }

    @Test void semiTurnsEverythingElseOff() {
        var f = new Fake(); f.auto = true; f.pilotArmed = true; f.expiry = true; f.ai = "LIVE";
        var m = new TradingMode(f);
        assertTrue(m.set(TradingMode.Mode.SEMI, "LIVE", true).ok());
        assertTrue(f.live); assertFalse(f.auto); assertFalse(f.pilotArmed); assertFalse(f.expiry); assertEquals("SHADOW", f.ai);
        assertEquals(TradingMode.Mode.SEMI, m.current());
    }

    @Test void semiFailsCleanlyWhenLiveRefused() {
        var f = new Fake(); f.liveError = "account not reconciled";
        var m = new TradingMode(f);
        var r = m.set(TradingMode.Mode.SEMI, "LIVE", true);
        assertFalse(r.ok()); assertFalse(f.live);
        assertTrue(r.error().contains("not reconciled"));
    }

    @Test void fullBeforeProofKeepsAiAdvisory() {
        var f = new Fake(); var m = new TradingMode(f);
        var r = m.set(TradingMode.Mode.FULL, "LIVE", true);
        assertTrue(r.ok());
        assertTrue(f.live); assertTrue(f.auto); assertTrue(f.expiry); assertTrue(f.pilot);
        assertFalse(f.pilotArmed); assertEquals("SHADOW", f.ai);
        assertTrue(r.notes().stream().anyMatch(n -> n.contains("not proven")));
    }

    @Test void fullWithProofLetsAiTradeAndLaterProofIsPickedUp() {
        var f = new Fake(); var m = new TradingMode(f);
        m.set(TradingMode.Mode.FULL, "LIVE", true);
        assertEquals("SHADOW", f.ai);
        f.proven = true;
        m.maintain();
        assertEquals("LIVE", f.ai); assertTrue(f.pilotArmed);
        assertEquals(TradingMode.Mode.FULL, m.current());
    }

    @Test void fullRearmsOnANewDay() {
        var f = new Fake(); f.proven = true; var m = new TradingMode(f);
        m.set(TradingMode.Mode.FULL, "LIVE", true);
        f.pilotArmed = false; f.expiry = false; f.day = "2026-12-25";
        m.maintain();
        assertTrue(f.pilotArmed); assertTrue(f.expiry);
    }

    @Test void noAiKeyMeansNoAiPartsButRuleTradingStillWorks() {
        var f = new Fake(); f.configured = false; f.ai = "OFF"; var m = new TradingMode(f);
        assertTrue(m.set(TradingMode.Mode.FULL, "LIVE", true).ok());
        assertFalse(f.pilot); assertFalse(f.pilotArmed); assertTrue(f.auto); assertTrue(f.live);
    }

    @Test void paperTurnsEverythingOffImmediately() {
        var f = new Fake(); var m = new TradingMode(f); f.proven = true;
        m.set(TradingMode.Mode.FULL, "LIVE", true); m.maintain();
        assertTrue(m.set(TradingMode.Mode.PAPER, "", false).ok());
        assertFalse(f.live); assertFalse(f.auto); assertFalse(f.pilotArmed); assertFalse(f.expiry); assertEquals("SHADOW", f.ai); assertTrue(f.pilot);
        assertEquals(TradingMode.Mode.PAPER, m.current());
    }

    @Test void killSwitchDropsFullBackToPaperAndMaintainDoesNotRearm() {
        var f = new Fake(); f.proven = true; var m = new TradingMode(f);
        m.set(TradingMode.Mode.FULL, "LIVE", true);
        f.live = false; f.auto = false; f.pilotArmed = false; f.expiry = false; f.ai = "SHADOW"; f.day = "2026-12-25"; // what Kill does
        m.maintain();
        assertEquals(TradingMode.Mode.PAPER, m.current());
        assertFalse(f.live); assertFalse(f.pilotArmed); assertFalse(f.expiry);
    }

    @Test void crewAiIsOffInPaperAndOnInSemiAndFull() {
        var f = new Fake(); var m = new TradingMode(f);
        assertFalse(f.brain);
        m.set(TradingMode.Mode.SEMI, "LIVE", true); assertTrue(f.brain);
        m.set(TradingMode.Mode.PAPER, "", false); assertFalse(f.brain);
        m.set(TradingMode.Mode.FULL, "LIVE", true); assertTrue(f.brain);
        m.set(TradingMode.Mode.PAPER, "", false); assertFalse(f.brain);
    }

    @Test void paperRunsTheCrewAiInRecordOnlyMode() {
        var f = new Fake(); var m = new TradingMode(f);
        m.set(TradingMode.Mode.PAPER, "", false);
        assertTrue(f.shadow); assertFalse(f.brain);
        m.set(TradingMode.Mode.SEMI, "LIVE", true);
        assertTrue(f.brain); assertFalse(f.shadow);
        m.set(TradingMode.Mode.PAPER, "", false);
        assertTrue(f.shadow); assertFalse(f.brain);
        m.set(TradingMode.Mode.FULL, "LIVE", true);
        f.live = false; f.auto = false; m.maintain();
        assertTrue(f.shadow); assertFalse(f.brain);
    }

    @Test void startingInPaperTurnsTheAiPilotOnByItself() {
        var f = new Fake(); f.configured = true; f.ai = "SHADOW"; var m = new TradingMode(f);
        assertFalse(f.pilot);
        m.maintain();
        assertTrue(f.pilot); assertTrue(f.shadow); assertFalse(f.live); assertEquals(TradingMode.Mode.PAPER, m.current());
    }

    @Test void startingInPaperWithoutAKeyLeavesThePilotOff() {
        var f = new Fake(); f.configured = false; var m = new TradingMode(f);
        m.maintain();
        assertFalse(f.pilot); assertTrue(f.shadow);
    }

    @Test void aPilotSwitchedOffByHandStaysOffAfterTheFirstCheck() {
        var f = new Fake(); f.configured = true; f.ai = "SHADOW"; var m = new TradingMode(f);
        m.maintain(); f.pilot = false; m.maintain();
        assertFalse(f.pilot);
    }

    @Test void failedSemiLeavesCrewAiOff() {
        var f = new Fake(); f.liveError = "no"; var m = new TradingMode(f);
        assertFalse(m.set(TradingMode.Mode.SEMI, "LIVE", true).ok());
        assertFalse(f.brain);
    }

    @Test void killFromSemiOrFullTurnsCrewAiOff() {
        var f = new Fake(); var m = new TradingMode(f);
        m.set(TradingMode.Mode.SEMI, "LIVE", true); assertTrue(f.brain);
        f.live = false; m.maintain();
        assertFalse(f.brain); assertEquals(TradingMode.Mode.PAPER, m.current());
        m.set(TradingMode.Mode.FULL, "LIVE", true); assertTrue(f.brain);
        f.live = false; f.auto = false; m.maintain();
        assertFalse(f.brain);
    }

    @Test void startModeSemiIsAppliedByMaintain() {
        var f = new Fake(); var m = new TradingMode(f, "semi");
        assertEquals(TradingMode.Mode.PAPER, m.current());
        m.maintain();
        assertEquals(TradingMode.Mode.SEMI, m.current()); assertTrue(f.live); assertTrue(f.brain);
    }

    @Test void startModeFullIsAppliedAndRetriesUntilLiveIsAllowed() {
        var f = new Fake(); f.liveError = "Log in to Upstox first"; var m = new TradingMode(f, "FULL");
        m.maintain();
        assertEquals(TradingMode.Mode.PAPER, m.current()); assertFalse(f.live);
        assertTrue(String.valueOf(m.status().get("startNote")).contains("Log in to Upstox first"));
        f.liveError = null; m.maintain();
        assertEquals(TradingMode.Mode.FULL, m.current()); assertTrue(f.auto);
        assertNull(m.status().get("startNote"));
    }

    @Test void startModePaperOrNonsenseDoesNothing() {
        for (String s : new String[]{"PAPER", "nonsense", "", "CUSTOM"}) {
            var f = new Fake(); var m = new TradingMode(f, s);
            m.maintain();
            assertFalse(f.live, s); assertEquals(TradingMode.Mode.PAPER, m.current());
        }
    }

    @Test void choosingPaperByHandCancelsTheStartMode() {
        var f = new Fake(); var m = new TradingMode(f, "SEMI");
        m.set(TradingMode.Mode.PAPER, "", false);
        m.maintain();
        assertFalse(f.live); assertEquals(TradingMode.Mode.PAPER, m.current());
    }

    @Test void killAfterAStartModeStaysPaper() {
        var f = new Fake(); var m = new TradingMode(f, "SEMI");
        m.maintain(); assertTrue(f.live);
        f.live = false; m.maintain(); m.maintain();
        assertFalse(f.live); assertEquals(TradingMode.Mode.PAPER, m.current()); assertFalse(f.brain);
    }

    @Test void handSwitchesShowAsCustomNotFull() {
        var f = new Fake(); f.live = true; f.auto = true; var m = new TradingMode(f);
        assertEquals(TradingMode.Mode.CUSTOM, m.current());
    }
}
