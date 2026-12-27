package com.marketai.invest;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class InvestScanSummaryTest {
    @Test
    void summaryListsWhatWasCheckedAndNotSent() {
        var checked = new ArrayList<String[]>();
        checked.add(new String[]{"TCS", "QUALITY", "WATCH", "55", "Chart fine but results are mixed"});
        checked.add(new String[]{"PENNYCO", "PENNY", "AVOID", "20", "Loss-making and thinly traded"});
        checked.add(new String[]{"INFY", "QUALITY", "BUY", "82", "Strong uptrend"});
        var t = InvestAgent.scanSummary("2026-12-23", 2300, 1900, 40, 25, 22, checked, 2, 1, 70, "no JSON verdict in the answer");
        assertTrue(t.contains("screened 1900 of 2300"), t);
        assertTrue(t.contains("checked 3 of 22 (2 had no usable answer)"), t);
        assertTrue(t.contains("ideas sent: 1"), t);
        assertTrue(t.contains("TCS (quality) WATCH 55%: Chart fine"), t);
        assertTrue(t.contains("PENNYCO (penny) AVOID 20%"), t);
        assertFalse(t.contains("INFY (quality)"), t); // a BUY at 70%+ was sent as its own message
        assertTrue(t.contains("Last problem: no JSON verdict"), t);
    }

    @Test
    void summaryWorksWithNothingChecked() {
        var t = InvestAgent.scanSummary("2026-12-23", 10, 8, 1, 1, 2, List.of(), 0, 0, 70, "");
        assertTrue(t.contains("checked 0 of 2"), t);
        assertFalse(t.contains("Checked but not sent"), t);
    }

    @Test
    void longListIsCappedAndShort() {
        var checked = new ArrayList<String[]>();
        for (int i = 0; i < 30; i++) checked.add(new String[]{"S" + i, "QUALITY", "WATCH", "50", "x".repeat(300)});
        var t = InvestAgent.scanSummary("2026-12-23", 100, 90, 30, 0, 30, checked, 0, 0, 70, "");
        assertTrue(t.length() <= 3800);
        assertTrue(t.contains("... and 10 more"), t);
    }
}
