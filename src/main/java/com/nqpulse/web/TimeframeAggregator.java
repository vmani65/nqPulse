package com.nqpulse.web;

import java.util.ArrayList;
import java.util.List;

/**
 * Rolls 1-minute candles up into higher timeframes for the chart. Buckets are anchored to the NSE
 * market open (09:15 IST = 03:45 UTC) so 5m/15m bars line up with the trading session. Times are epoch
 * seconds (what the chart uses). Static and pure, so it can be unit-tested directly.
 */
public final class TimeframeAggregator {

    private static final long DAY_S = 86_400;
    private static final long MARKET_OPEN_S = (3 * 60 + 45) * 60;

    private TimeframeAggregator() {
    }

    /** Start (epoch seconds) of the timeframe bucket that {@code timeSec} falls into. */
    public static long floorToBucket(long timeSec, long bucketSec) {
        long fromMidnight = ((timeSec % DAY_S) + DAY_S) % DAY_S;
        long offsetFromOpen = (((fromMidnight - MARKET_OPEN_S) % DAY_S) + DAY_S) % DAY_S;
        long flooredOffset = offsetFromOpen - (offsetFromOpen % bucketSec);
        return timeSec - offsetFromOpen + flooredOffset;
    }

    /**
     * Aggregates 1-min candles (ascending by time) into {@code tfMinutes} candles: open = first, high =
     * max, low = min, close = last, and the last signal seen in each bucket.
     */
    public static List<CandleUpdate> aggregate(List<CandleUpdate> oneMin, int tfMinutes) {
        long bucketSec = tfMinutes * 60L;
        List<CandleUpdate> out = new ArrayList<>();
        boolean have = false;
        long bucket = 0;
        double open = 0, high = 0, low = 0, close = 0;
        String signal = null;
        for (CandleUpdate c : oneMin) {
            long b = floorToBucket(c.time(), bucketSec);
            if (!have || b != bucket) {
                if (have) {
                    out.add(new CandleUpdate(bucket, open, high, low, close, signal));
                }
                have = true;
                bucket = b;
                open = c.open();
                high = c.high();
                low = c.low();
                close = c.close();
                signal = c.signal();
            } else {
                high = Math.max(high, c.high());
                low = Math.min(low, c.low());
                close = c.close();
                if (c.signal() != null) {
                    signal = c.signal();
                }
            }
        }
        if (have) {
            out.add(new CandleUpdate(bucket, open, high, low, close, signal));
        }
        return out;
    }
}
