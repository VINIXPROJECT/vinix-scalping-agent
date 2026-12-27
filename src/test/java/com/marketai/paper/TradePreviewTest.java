package com.marketai.paper;

import com.marketai.audit.CostModel;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TradePreviewTest {
    @Test void netIsGrossLessChargesAtTargetAndStop() {
        var m = PaperController.preview(CostModel.defaults(), 100, 80, 130, 75);
        double cT = (double) m.get("chargesIfTarget"), cS = (double) m.get("chargesIfStop");
        assertTrue(cT > 0 && cS > 0);
        assertEquals(Math.round(((130 - 100) * 75 - cT) * 100) / 100.0, (double) m.get("netIfTarget"), 0.02);
        assertEquals(Math.round(((80 - 100) * 75 - cS) * 100) / 100.0, (double) m.get("netIfStop"), 0.02);
        assertTrue((double) m.get("netIfStop") < -1500, "a stop-out is a loss bigger than the gross");
    }
}
