package com.nqpulse.strategy.breakout;

/**
 * IST wall-clock arithmetic on epoch millis, without {@code java.time} objects. India Standard Time is a fixed
 * UTC+5:30 with no daylight saving, so shifting an epoch-millis value by a constant offset and flooring is
 * exact — the same result {@code Instant.atZone(IST)} gives, at ~2 ns and zero garbage instead of ~30 ns and
 * several allocations. The engine, the order book and the live core call these per tick or per bar, which is
 * why the conversion lives here rather than in {@code ZonedDateTime}.
 */
public final class IstTime {

    /** IST = UTC + 5:30. */
    public static final long OFFSET_MS = 19_800_000L;
    private static final long DAY_MS = 86_400_000L;
    private static final long MINUTE_MS = 60_000L;

    private IstTime() {
    }

    /** Minutes past IST midnight ({@code hour*60 + minute}) of the instant. */
    public static int minuteOfDay(long epochMs) {
        return (int) (Math.floorMod(epochMs + OFFSET_MS, DAY_MS) / MINUTE_MS);
    }

    /** The IST calendar day as days since 1970-01-01 — {@code LocalDate.toEpochDay()} of the instant's IST date. */
    public static long epochDay(long epochMs) {
        return Math.floorDiv(epochMs + OFFSET_MS, DAY_MS);
    }
}
