package com.nqpulse.strategy.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.strategy.breakout.BarIndicators;
import com.nqpulse.strategy.breakout.exec.BreakoutPositionManager.Position;
import com.nqpulse.strategy.live.LiveSessionCore.Update;
import com.nqpulse.web.ChartUpdate;
import com.nqpulse.web.IndicatorUpdate;
import com.nqpulse.web.LiveSnapshot;
import com.nqpulse.web.LiveStatus;

import org.junit.jupiter.api.Test;

class LivePublisherTest {

    private record Sent(String topic, Object payload) {
    }

    private final List<Sent> sent = new ArrayList<>();
    private final LivePublisher publisher = new LivePublisher((topic, payload) -> sent.add(new Sent(topic, payload)));

    @Test
    void warmBarsAreKeptAsHistoryButNotSentAndLiveBarsGoOutAsIncrements() {
        publisher.accept(closed(0, 100, true, Position.FLAT, null));
        publisher.accept(closed(900_000, 101, true, Position.LONG, null));
        publisher.flush();
        assertTrue(sent.isEmpty(), "nothing is pushed for warm-up history");

        publisher.accept(closed(1_800_000, 102, false, Position.LONG, "BUY"));
        publisher.flush();

        assertEquals(2, sent.size());
        ChartUpdate chart = (ChartUpdate) sent.get(0).payload();
        assertEquals(LivePublisher.CANDLES_TOPIC, sent.get(0).topic());
        assertEquals(false, chart.reset());
        assertEquals(1, chart.candles().size());
        assertEquals(1800, chart.candles().get(0).time(), "epoch seconds");
        assertEquals("BUY", chart.candles().get(0).signal());
        assertEquals("LONG", chart.candles().get(0).position());
        IndicatorUpdate ind = (IndicatorUpdate) sent.get(1).payload();
        assertEquals(LivePublisher.INDICATORS_TOPIC, sent.get(1).topic());
        assertEquals(102 + 10, ind.bars().get(0).buyLevel());
        assertEquals(102 - 10, ind.bars().get(0).shortLevel());
        assertNull(ind.bars().get(0).vwap(), "NaN becomes null");

        LiveSnapshot snapshot = publisher.snapshot();
        assertEquals(3, snapshot.candles().size(), "warm and live bars are both history");
        assertEquals(3, snapshot.indicators().size());
        assertNull(snapshot.status(), "no status source attached");
    }

    @Test
    void formingSnapshotsCoalesceToTheLatestAndAppearInTheSnapshotUntilTheBarCloses() {
        publisher.accept(closed(0, 100, false, Position.FLAT, null));
        publisher.flush();
        sent.clear();

        publisher.accept(forming(900_000, 101));
        publisher.accept(forming(900_000, 103));
        publisher.flush();

        assertEquals(1, sent.size(), "one forming update per flush");
        ChartUpdate chart = (ChartUpdate) sent.get(0).payload();
        assertEquals(103, chart.candles().get(0).close());
        assertEquals(2, publisher.snapshot().candles().size(), "closed bar + forming bar");

        publisher.accept(closed(900_000, 104, false, Position.SHORT, null));
        publisher.flush();
        assertEquals(2, publisher.snapshot().candles().size(), "the forming bar was replaced by its closed version");
        assertEquals(104, publisher.snapshot().candles().get(1).close());
    }

    @Test
    void statusIsPushedEveryFlushOnceAttachedAndHistoryIsBounded() {
        LiveStatus status = new LiveStatus("LIVE", true, "FLAT", 0, 22000.0, 1, 10, 2, 3, 0, false, 1.0, 2.0, 0, 0, 15);
        publisher.attach(() -> status);
        publisher.flush();
        assertEquals(1, sent.size());
        assertEquals(LivePublisher.STATUS_TOPIC, sent.get(0).topic());
        assertEquals(status, publisher.snapshot().status());

        for (int i = 0; i < LivePublisher.HISTORY_CAP + 50; i++) {
            publisher.accept(closed(900_000L * i, 100, true, Position.FLAT, null));
        }
        publisher.flush();
        assertEquals(LivePublisher.HISTORY_CAP, publisher.snapshot().candles().size());
        assertEquals(LivePublisher.HISTORY_CAP, publisher.snapshot().indicators().size());
    }

    private static Update closed(long startMillis, double close, boolean warm, Position position, String signal) {
        Bar bar = new Bar("NIFTY-1", startMillis, startMillis + 900_000, close - 1, close + 1, close - 2, close, 10, 0);
        return new Update(bar, indicators(startMillis / 1000, close), true, warm, position, signal);
    }

    private static Update forming(long startMillis, double close) {
        Bar bar = new Bar("NIFTY-1", startMillis, startMillis + 900_000, close - 1, close + 1, close - 2, close, 10, 0);
        return new Update(bar, null, false, false, Position.FLAT, null);
    }

    /** A BarIndicators with only the fields the publisher reads set; VWAP left NaN to prove NaN maps to null. */
    private static BarIndicators indicators(long timeSeconds, double close) {
        return new BarIndicators(timeSeconds, close, close, close, close, 0, false, false, 0, 0,
                Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, 0, Double.NaN, 0, Double.NaN,
                Double.NaN, Double.NaN, Double.NaN, close + 20, close - 20,
                false, false, false, false, false, close + 10, close - 10, false, false, false, false, false, false);
    }
}
