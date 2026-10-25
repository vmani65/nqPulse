package com.nqpulse.strategy.breakout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.nqpulse.dataprovider.backtest.Bar;

class BreakoutEngineParityTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static long ts(int y, int mo, int d, int h, int mi) {
        return ZonedDateTime.of(y, mo, d, h, mi, 0, 0, IST).toInstant().toEpochMilli();
    }

    private static Bar bar(long start) {
        return new Bar("NIFTY", start, start + 900_000, 100, 101, 99, 100, 1, 1);
    }

    @Test
    void parityGroupsHoursOnTheThirtyAnchorAndEmitsAClosedHourOnRollover() {
        BreakoutEngine engine = new BreakoutEngine(false, true);
        long open = ts(2024, 1, 2, 9, 15);

        assertTrue(engine.processParity(bar(open)).isEmpty(), "09:15 is buffered as its own forming hour");
        assertEquals(1, engine.processParity(bar(ts(2024, 1, 2, 9, 30))).size(),
                "09:30 opens a new hour, releasing the 09:15 singleton hour");
        assertTrue(engine.processParity(bar(ts(2024, 1, 2, 9, 45))).isEmpty());
        assertTrue(engine.processParity(bar(ts(2024, 1, 2, 10, 0))).isEmpty());
        assertTrue(engine.processParity(bar(ts(2024, 1, 2, 10, 15))).isEmpty());

        List<BarIndicators> closed = engine.processParity(bar(ts(2024, 1, 2, 10, 30)));

        assertEquals(4, closed.size(), "the [09:30,09:45,10:00,10:15] hour is released when 10:30 opens the next");
        assertEquals(ts(2024, 1, 2, 9, 30) / 1000, closed.get(0).timeSeconds());
        assertEquals(ts(2024, 1, 2, 10, 15) / 1000, closed.get(3).timeSeconds());
    }

    @Test
    void parityEmitsEveryInputBarExactlyOnceInTimeOrder() {
        BreakoutEngine engine = new BreakoutEngine(false, true);
        long open = ts(2024, 1, 2, 9, 15);
        int count = 25;

        List<Long> emittedTimes = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            engine.processParity(bar(open + i * 900_000L))
                    .forEach(b -> emittedTimes.add(b.timeSeconds()));
        }
        engine.flushParity().forEach(b -> emittedTimes.add(b.timeSeconds()));

        assertEquals(count, emittedTimes.size());
        for (int i = 0; i < count; i++) {
            assertEquals((open + i * 900_000L) / 1000, emittedTimes.get(i));
        }
    }

    @Test
    void flushDrainsTheFinalNeverClosedHour() {
        BreakoutEngine engine = new BreakoutEngine(false, true);

        engine.processParity(bar(ts(2024, 1, 2, 9, 30)));
        engine.processParity(bar(ts(2024, 1, 2, 9, 45)));

        List<BarIndicators> tail = engine.flushParity();
        assertEquals(2, tail.size());
    }

    @Test
    void modeGuardsRejectTheWrongEntryPoint() {
        BreakoutEngine live = new BreakoutEngine(false, false);
        assertThrows(IllegalStateException.class, () -> live.processParity(bar(ts(2024, 1, 2, 9, 15))));
        assertThrows(IllegalStateException.class, live::flushParity);

        BreakoutEngine parity = new BreakoutEngine(false, true);
        assertThrows(IllegalStateException.class, () -> parity.process(bar(ts(2024, 1, 2, 9, 15))));
    }
}
