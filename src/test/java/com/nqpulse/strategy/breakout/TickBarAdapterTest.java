package com.nqpulse.strategy.breakout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.dataprovider.live.Tick;

class TickBarAdapterTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final double TOL = 1e-9;

    private static long ist(int hour, int minute, int second) {
        return ZonedDateTime.of(2024, 1, 2, hour, minute, second, 0, IST).toInstant().toEpochMilli();
    }

    private static Tick tick(int hour, int minute, int second, double ltp, long vol) {
        return new Tick("NIFTY", ltp, 0, 0, 0, 0, 0, 0, vol, 0, ist(hour, minute, second));
    }

    @Test
    void buildsAOneMinuteBarFromATickBurstAndEmitsOnTheNextMinute() {
        TickBarAdapter adapter = new TickBarAdapter(1);
        assertNull(adapter.accept(tick(9, 15, 0, 100, 5)));
        assertNull(adapter.accept(tick(9, 15, 20, 102, 3)));
        assertNull(adapter.accept(tick(9, 15, 40, 99, 4)));
        assertNull(adapter.accept(tick(9, 15, 59, 101, 2)));

        Bar bar = adapter.accept(tick(9, 16, 5, 103, 1));
        assertEquals(ist(9, 15, 0), bar.windowStart());
        assertEquals(ist(9, 16, 0), bar.windowEnd());
        assertEquals(100, bar.open(), TOL);
        assertEquals(102, bar.high(), TOL);
        assertEquals(99, bar.low(), TOL);
        assertEquals(101, bar.close(), TOL);
        assertEquals(14, bar.volume());
    }

    @Test
    void buildsAFiveMinuteBarAcrossTheBucket() {
        TickBarAdapter adapter = new TickBarAdapter(5);
        adapter.accept(tick(9, 15, 10, 100, 2));
        adapter.accept(tick(9, 17, 30, 105, 2));
        adapter.accept(tick(9, 19, 50, 98, 2));

        Bar bar = adapter.accept(tick(9, 20, 10, 101, 2));
        assertEquals(ist(9, 15, 0), bar.windowStart());
        assertEquals(ist(9, 20, 0), bar.windowEnd());
        assertEquals(100, bar.open(), TOL);
        assertEquals(105, bar.high(), TOL);
        assertEquals(98, bar.low(), TOL);
        assertEquals(98, bar.close(), TOL);
        assertEquals(6, bar.volume());
    }

    @Test
    void aSingleTickFlushesToADegenerateBar() {
        TickBarAdapter adapter = new TickBarAdapter(1);
        adapter.accept(tick(9, 15, 30, 100, 7));

        Bar bar = adapter.flush();
        assertEquals(ist(9, 15, 0), bar.windowStart());
        assertEquals(100, bar.open(), TOL);
        assertEquals(100, bar.high(), TOL);
        assertEquals(100, bar.low(), TOL);
        assertEquals(100, bar.close(), TOL);
        assertEquals(7, bar.volume());
    }

    @Test
    void flushReturnsNullWhenNoTicksSeen() {
        assertNull(new TickBarAdapter(15).flush());
    }

    @Test
    void formingShowsTheBarGrowingTickByTick() {
        TickBarAdapter adapter = new TickBarAdapter(1);
        adapter.accept(tick(9, 15, 0, 100, 5));
        Bar f1 = adapter.forming();
        assertEquals(100, f1.high(), TOL);
        assertEquals(100, f1.low(), TOL);
        assertEquals(100, f1.close(), TOL);

        adapter.accept(tick(9, 15, 20, 102, 3));
        adapter.accept(tick(9, 15, 40, 99, 4));
        Bar f2 = adapter.forming();
        assertEquals(ist(9, 15, 0), f2.windowStart());
        assertEquals(100, f2.open(), TOL);
        assertEquals(102, f2.high(), TOL);
        assertEquals(99, f2.low(), TOL);
        assertEquals(99, f2.close(), TOL);
        assertEquals(12, f2.volume());
    }
}
