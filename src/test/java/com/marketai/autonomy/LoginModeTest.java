package com.marketai.autonomy;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LoginModeTest {
    @Test void everyLoginStartsWithScalp() {
        for (String m : new String[]{"auto", "index-calls", "orb", "momentum", "debit-spread"}) assertEquals("scalp", AgentRunner.modeAfterLogin(m, false));
        assertNull(AgentRunner.modeAfterLogin("scalp", false), "nothing to change");
        assertNull(AgentRunner.modeAfterLogin("auto", true), "the AI pilot already chose for today");
    }
    @Test void onlyARealLogoutCounts() {
        assertTrue(AgentRunner.loggedOut("TOKEN_MISSING")); assertTrue(AgentRunner.loggedOut("INVALID_OR_EXPIRED"));
        assertFalse(AgentRunner.loggedOut("VALID")); assertFalse(AgentRunner.loggedOut("VALIDATION_UNAVAILABLE"));
    }
}
