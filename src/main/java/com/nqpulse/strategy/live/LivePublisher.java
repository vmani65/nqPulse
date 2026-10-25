package com.nqpulse.strategy.live;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.nqpulse.strategy.breakout.BarIndicators;
import com.nqpulse.strategy.live.LiveSessionCore.Update;
import com.nqpulse.web.CandleUpdate;
import com.nqpulse.web.ChartUpdate;
import com.nqpulse.web.IndicatorBar;
import com.nqpulse.web.IndicatorUpdate;
import com.nqpulse.web.LiveSnapshot;
import com.nqpulse.web.LiveStatus;

/**
 * The live chart's publisher, built on the same rule as the backtest's: the strategy thread is never gated
 * by the screen. {@link LiveSessionCore} hands every bar event to {@link #accept} (an O(1) queue add on the
 * session thread); this scheduled {@link #flush} drains the queue every {@code FLUSH_MS} and sends bounded
 * STOMP updates on the backtest's topics, so the chart component is reused unchanged. Warm-up bars are kept
 * as history but not sent (nobody is watching yet, and a browser gets them from {@link #snapshot}); live
 * closed bars go out as increments with their indicator point; forming-bar snapshots are coalesced to the
 * latest per flush. The status is pushed every flush once the session has attached its source.
 */
@Component
@ConditionalOnProperty(name = "mode", havingValue = "live")
public class LivePublisher {

    static final String CANDLES_TOPIC = "/topic/candles";
    static final String INDICATORS_TOPIC = "/topic/indicators";
    static final String STATUS_TOPIC = "/topic/live/status";
    static final int HISTORY_CAP = 3000;
    private static final long FLUSH_MS = 250;

    private final BiConsumer<String, Object> sender;
    private final ConcurrentLinkedQueue<Update> queue = new ConcurrentLinkedQueue<>();
    private final ArrayDeque<CandleUpdate> candles = new ArrayDeque<>();
    private final ArrayDeque<IndicatorBar> indicators = new ArrayDeque<>();
    private final Object historyLock = new Object();

    private volatile CandleUpdate forming;
    private volatile Supplier<LiveStatus> statusSource;

    @Autowired
    public LivePublisher(SimpMessagingTemplate messaging) {
        this(messaging::convertAndSend);
    }

    LivePublisher(BiConsumer<String, Object> sender) {
        this.sender = sender;
    }

    /** Called on the session thread for every bar event; never blocks. */
    public void accept(Update update) {
        queue.add(update);
    }

    /** The session registers how to build the status once its core exists. */
    public void attach(Supplier<LiveStatus> source) {
        this.statusSource = source;
    }

    @Scheduled(fixedDelay = FLUSH_MS, initialDelay = FLUSH_MS)
    public void flush() {
        List<CandleUpdate> closedCandles = new ArrayList<>();
        List<IndicatorBar> closedIndicators = new ArrayList<>();
        CandleUpdate latestForming = null;
        Update update;
        while ((update = queue.poll()) != null) {
            CandleUpdate candle = toCandle(update);
            if (!update.closed()) {
                latestForming = candle;
                continue;
            }
            IndicatorBar point = toIndicator(update.indicators());
            synchronized (historyLock) {
                candles.addLast(candle);
                indicators.addLast(point);
                while (candles.size() > HISTORY_CAP) {
                    candles.removeFirst();
                    indicators.removeFirst();
                }
            }
            if (!update.warm()) {
                closedCandles.add(candle);
                closedIndicators.add(point);
            }
        }
        if (!closedCandles.isEmpty()) {
            sender.accept(CANDLES_TOPIC, new ChartUpdate(false, closedCandles));
            sender.accept(INDICATORS_TOPIC, new IndicatorUpdate(false, closedIndicators));
            forming = null;
        }
        if (latestForming != null) {
            forming = latestForming;
            sender.accept(CANDLES_TOPIC, new ChartUpdate(false, List.of(latestForming)));
        }
        Supplier<LiveStatus> source = statusSource;
        if (source != null) {
            sender.accept(STATUS_TOPIC, source.get());
        }
    }

    /** History plus the forming bar (if newer than the last closed one) and the current status. */
    public LiveSnapshot snapshot() {
        List<CandleUpdate> candleList;
        List<IndicatorBar> indicatorList;
        synchronized (historyLock) {
            candleList = new ArrayList<>(candles);
            indicatorList = new ArrayList<>(indicators);
        }
        CandleUpdate current = forming;
        if (current != null && (candleList.isEmpty() || current.time() > candleList.get(candleList.size() - 1).time())) {
            candleList.add(current);
        }
        Supplier<LiveStatus> source = statusSource;
        return new LiveSnapshot(candleList, indicatorList, source == null ? null : source.get());
    }

    static CandleUpdate toCandle(Update u) {
        return new CandleUpdate(u.bar().windowStart() / 1000, u.bar().open(), u.bar().high(), u.bar().low(),
                u.bar().close(), u.signal(), u.position().name());
    }

    static IndicatorBar toIndicator(BarIndicators ind) {
        return new IndicatorBar(ind.timeSeconds(), nullIfNaN(ind.vwap()), nullIfNaN(ind.upper()), nullIfNaN(ind.lower()),
                nullIfNaN(ind.iBuy2High()), nullIfNaN(ind.iShort2Low()));
    }

    static Double nullIfNaN(double v) {
        return Double.isNaN(v) ? null : v;
    }
}
