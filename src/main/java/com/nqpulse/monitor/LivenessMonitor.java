package com.nqpulse.monitor;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.nqpulse.dataprovider.live.AccelpixTickProvider;
import com.nqpulse.strategy.live.LiveSession;

/**
 * Live-only liveness watcher. Every {@code CHECK_INTERVAL_MS} it reads three heartbeat timestamps —
 * the provider's last server message (the push stream's transport heartbeat: AccelPix keep-alives arrive
 * every ~15s even when nothing trades) and last tick, and the strategy's last processed tick — and decides
 * whether each piece is moving. It is a passive observer: it only reads volatile longs, so it can never
 * stall the feed (the "no heavy overloading" requirement).
 *
 * <p>Healthy/expected states are logged at INFO (throttled); a stall is logged at WARN. The WARN path in
 * {@link #report} is the single seam where a future notifier (separate project) will hook in to alert and
 * let the owner restart the app.
 */
@Component
@ConditionalOnProperty(name = "mode", havingValue = "live")
public class LivenessMonitor {

    private static final Logger log = LoggerFactory.getLogger(LivenessMonitor.class);

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalTime MARKET_OPEN = LocalTime.of(9, 15);
    private static final LocalTime MARKET_CLOSE = LocalTime.of(15, 40);

    private static final long CHECK_INTERVAL_MS = 10_000;
    private static final long CONNECTION_STALE_MS = 45_000;
    private static final long TICK_STALE_MS = 10_000;
    private static final long PROCESSED_STALE_MS = 10_000;
    private static final long HEALTHY_LOG_THROTTLE_MS = 60_000;

    enum Status {
        STARTING, MARKET_CLOSED, HEALTHY, CONNECTION_DEAD, FEED_STALLED, STRATEGY_HUNG
    }

    private final LiveSession strategy;
    private long lastHealthyLogMillis;

    public LivenessMonitor(LiveSession strategy) {
        this.strategy = strategy;
    }

    @Scheduled(fixedDelay = CHECK_INTERVAL_MS, initialDelay = CHECK_INTERVAL_MS)
    void check() {
        long now = System.currentTimeMillis();
        AccelpixTickProvider source = strategy.provider();
        long lastServerMessage = source == null ? 0 : source.lastServerMessageMillis();
        long lastTick = source == null ? 0 : source.lastTickMillis();
        long lastProcessed = strategy.lastProcessedMillis();
        Status status = evaluate(now, lastServerMessage, lastTick, lastProcessed, withinMarketHours(now));
        report(status, now, lastServerMessage, lastTick, lastProcessed);
    }

    /**
     * Pure staleness decision, ordered most-fundamental first: a dead connection (no server message for
     * three keep-alive periods) is reported regardless of market hours; missing ticks and an unconsumed
     * feed are only stalls during market hours (off-hours AccelPix legitimately pushes nothing). A zero
     * timestamp means "never happened yet" — a stream that never connected stays STARTING here, while the
     * provider's own reconnect loop WARNs on each failed attempt. Side-effect free so it can be unit-tested.
     */
    static Status evaluate(long now, long lastServerMessage, long lastTick, long lastProcessed, boolean marketHours) {
        if (lastServerMessage == 0) {
            return Status.STARTING;
        }
        if (now - lastServerMessage > CONNECTION_STALE_MS) {
            return Status.CONNECTION_DEAD;
        }
        if (!marketHours) {
            return Status.MARKET_CLOSED;
        }
        if (lastTick == 0 || now - lastTick > TICK_STALE_MS) {
            return Status.FEED_STALLED;
        }
        if (lastProcessed == 0 || now - lastProcessed > PROCESSED_STALE_MS) {
            return Status.STRATEGY_HUNG;
        }
        return Status.HEALTHY;
    }

    /**
     * Logs the outcome. Stalls always WARN (and are where the future notifier plugs in); healthy and
     * expected-idle states log at INFO but are throttled so a healthy feed does not spam the log.
     */
    private void report(Status status, long now, long lastServerMessage, long lastTick, long lastProcessed) {
        switch (status) {
            case CONNECTION_DEAD -> log.warn("LIVENESS STALL [connection]: nothing from AccelPix for {}s - stream down, reconnecting?",
                    secs(now - lastServerMessage));
            case FEED_STALLED -> log.warn("LIVENESS STALL [feed]: no ticks for {}s during market hours - AccelPix feed stalled?",
                    lastTick == 0 ? "?" : secs(now - lastTick));
            case STRATEGY_HUNG -> log.warn("LIVENESS STALL [strategy]: ticks arriving but none processed for {}s - strategy hung?",
                    lastProcessed == 0 ? "?" : secs(now - lastProcessed));
            default -> logHealthy(status, now, lastServerMessage, lastTick, lastProcessed);
        }
    }

    private void logHealthy(Status status, long now, long lastServerMessage, long lastTick, long lastProcessed) {
        if (now - lastHealthyLogMillis < HEALTHY_LOG_THROTTLE_MS) {
            return;
        }
        lastHealthyLogMillis = now;
        log.info("LIVENESS {} - server msg {}, tick {}, processed {}",
                status, ago(now, lastServerMessage), ago(now, lastTick), ago(now, lastProcessed));
    }

    private boolean withinMarketHours(long nowMillis) {
        ZonedDateTime ist = Instant.ofEpochMilli(nowMillis).atZone(IST);
        DayOfWeek day = ist.getDayOfWeek();
        if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) {
            return false;
        }
        LocalTime time = ist.toLocalTime();
        return !time.isBefore(MARKET_OPEN) && !time.isAfter(MARKET_CLOSE);
    }

    private static String ago(long now, long last) {
        return last == 0 ? "never" : secs(now - last) + "s ago";
    }

    private static String secs(long millis) {
        return String.format("%.1f", millis / 1000.0);
    }
}
