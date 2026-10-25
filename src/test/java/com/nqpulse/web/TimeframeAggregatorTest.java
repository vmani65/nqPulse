package com.nqpulse.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class TimeframeAggregatorTest {

    @Test
    void rollsFiveOneMinBarsIntoOneFiveMinCandleAndStartsANewBucket() {
        long bucket0 = TimeframeAggregator.floorToBucket(1_300_000_000L, 300);
        List<CandleUpdate> oneMin = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            oneMin.add(new CandleUpdate(bucket0 + i * 60L, 100 + i, 110 + i, 90 + i, 105 + i, i == 2 ? "BUY" : null));
        }
        oneMin.add(new CandleUpdate(bucket0 + 300, 200, 210, 190, 205, null));

        List<CandleUpdate> out = TimeframeAggregator.aggregate(oneMin, 5);

        assertEquals(2, out.size());
        CandleUpdate first = out.get(0);
        assertEquals(bucket0, first.time());
        assertEquals(100.0, first.open());
        assertEquals(114.0, first.high());
        assertEquals(90.0, first.low());
        assertEquals(109.0, first.close());
        assertEquals("BUY", first.signal());
        assertEquals(bucket0 + 300, out.get(1).time());
    }
}
