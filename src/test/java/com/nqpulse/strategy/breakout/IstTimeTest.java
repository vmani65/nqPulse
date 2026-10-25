package com.nqpulse.strategy.breakout;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;

class IstTimeTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Test
    void minuteOfDayAndEpochDayMatchJavaTimeAcrossYearsAndMidnight() {
        long start = ZonedDateTime.of(2011, 1, 3, 0, 0, 0, 0, IST).toInstant().toEpochMilli();
        long end = ZonedDateTime.of(2026, 12, 31, 23, 59, 0, 0, IST).toInstant().toEpochMilli();
        long step = 7 * 60 * 60 * 1000L + 13 * 60 * 1000L + 999L;
        for (long t = start; t <= end; t += step) {
            ZonedDateTime z = Instant.ofEpochMilli(t).atZone(IST);
            assertEquals(z.getHour() * 60 + z.getMinute(), IstTime.minuteOfDay(t), "minute at " + z);
            assertEquals(z.toLocalDate().toEpochDay(), IstTime.epochDay(t), "day at " + z);
        }
    }

    @Test
    void midnightBoundaryBelongsToTheNewIstDay() {
        long midnight = ZonedDateTime.of(2024, 1, 2, 0, 0, 0, 0, IST).toInstant().toEpochMilli();
        assertEquals(0, IstTime.minuteOfDay(midnight));
        assertEquals(23 * 60 + 59, IstTime.minuteOfDay(midnight - 1));
        assertEquals(IstTime.epochDay(midnight) - 1, IstTime.epochDay(midnight - 1));
    }

    @Test
    void worksBeforeTheUnixEpoch() {
        long t = ZonedDateTime.of(1969, 12, 31, 9, 15, 0, 0, IST).toInstant().toEpochMilli();
        assertEquals(9 * 60 + 15, IstTime.minuteOfDay(t));
        assertEquals(-1, IstTime.epochDay(t));
    }
}
