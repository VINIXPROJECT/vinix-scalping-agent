package com.marketai.paper;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ApprovalRecheckTest {
    @Test void callMustStayBetweenStopAndTarget() {
        assertTrue(PaperController.stillBetween(false, 100, 99, 102));
        assertFalse(PaperController.stillBetween(false, 98.9, 99, 102));
        assertFalse(PaperController.stillBetween(false, 102, 99, 102));
    }

    @Test void putMustStayBetweenTargetAndStop() {
        assertTrue(PaperController.stillBetween(true, 100, 101, 98));
        assertFalse(PaperController.stillBetween(true, 101.5, 101, 98));
        assertFalse(PaperController.stillBetween(true, 97.5, 101, 98));
    }
}
