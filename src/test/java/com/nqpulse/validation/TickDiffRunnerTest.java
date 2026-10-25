package com.nqpulse.validation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;

class TickDiffRunnerTest {

    private static long ist(int h, int m) {
        return ZonedDateTime.of(2024, 5, 16, h, m, 0, 0, ZoneId.of("Asia/Kolkata")).toEpochSecond();
    }

    /**
     * The :30-anchored hourly buckets make each hour the slots {HH:30, HH:45, (HH+1):00, (HH+1):15}, so the
     * hour-final slots are :15 bars — including the day's opening 09:15 singleton hour.
     */
    @Test
    void hourFinalSlotIsTheQuarterPastBar() {
        assertTrue(TickDiffRunner.hourFinalSlot(ist(9, 15)), "09:15 is its singleton hour's only (and last) bar");
        assertFalse(TickDiffRunner.hourFinalSlot(ist(9, 30)));
        assertFalse(TickDiffRunner.hourFinalSlot(ist(9, 45)));
        assertFalse(TickDiffRunner.hourFinalSlot(ist(10, 0)));
        assertTrue(TickDiffRunner.hourFinalSlot(ist(10, 15)));
        assertTrue(TickDiffRunner.hourFinalSlot(ist(15, 15)));
    }
}
