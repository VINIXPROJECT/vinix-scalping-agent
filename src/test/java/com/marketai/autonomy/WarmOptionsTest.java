package com.marketai.autonomy;

import com.marketai.strategy.OptionPicker.Candidate;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WarmOptionsTest {
    static Candidate c(String key, String type) { return new Candidate(key, key, type, LocalDate.of(2027, 1, 5), 26000, 65, 119, 120, .5, 80000); }
    @Test void twoBestCallsAndTwoBestPuts() {
        assertEquals(List.of("C1", "C2", "P1", "P2"), AgentRunner.warmKeys(List.of(c("C1", "CE"), c("C2", "CE"), c("C3", "CE"), c("P1", "PE"), c("P2", "PE"), c("P3", "PE"))));
        assertTrue(AgentRunner.warmKeys(List.of()).isEmpty());
    }
}
