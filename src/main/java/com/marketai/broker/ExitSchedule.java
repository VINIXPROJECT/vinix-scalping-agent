package com.marketai.broker;
import java.time.LocalTime;
final class ExitSchedule {
    private ExitSchedule() {}
    static boolean cutoff(LocalTime time) { return !time.isBefore(LocalTime.of(15, 20)); }
}
