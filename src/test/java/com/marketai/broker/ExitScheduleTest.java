package com.marketai.broker;
import org.junit.jupiter.api.Test;
import java.time.LocalTime;
import static org.junit.jupiter.api.Assertions.*;
class ExitScheduleTest {
 @Test void cutoffBoundary() { assertFalse(ExitSchedule.cutoff(LocalTime.of(15,19,59))); assertTrue(ExitSchedule.cutoff(LocalTime.of(15,20))); }
 @Test void rejectsInvalidFill() { assertFalse(ExecutionChecks.validFill(10,20,9,100,"open")); assertTrue(ExecutionChecks.validFill(10,20,10,100,"cancelled")); }
}
