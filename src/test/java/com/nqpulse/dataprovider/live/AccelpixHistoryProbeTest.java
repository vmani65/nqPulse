package com.nqpulse.dataprovider.live;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.nqpulse.dataprovider.backtest.Bar;

/**
 * Entitlement probe against the REAL AccelPix hub; skipped unless {@code NQPULSE_LIVE_APIKEY} is set. It answers
 * the questions the docs do not: whether this subscription may call intraday history and back ticks, how far
 * back 1-min history reaches, what clock the tick timestamps are on, and that history rides the live stream
 * without bouncing it. Findings go in the log.
 */
@EnabledIfEnvironmentVariable(named = "NQPULSE_LIVE_APIKEY", matches = ".+")
class AccelpixHistoryProbeTest {

    private static final Logger log = LoggerFactory.getLogger(AccelpixHistoryProbeTest.class);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static LiveProperties props() {
        return new LiveProperties("https://apidata.accelpix.in", System.getenv("NQPULSE_LIVE_APIKEY"),
                List.of("NIFTY-1"), 10_000, 15, false, 1.0);
    }

    private interface Probe {
        void run(AccelpixHistoryClient client, AccelpixTickProvider stream) throws Exception;
    }

    private static void onLiveStream(Probe probe) throws Exception {
        try (AccelpixTickProvider stream = new AccelpixTickProvider(props())) {
            assertTrue(stream.awaitConnected(15_000), "stream did not connect");
            probe.run(new AccelpixHistoryClient(stream, "NIFTY-1"), stream);
            assertTrue(stream.isConnected(), "history calls must not bounce the live stream");
        }
    }

    @Test
    void recentOneMinuteBarsAreAvailable() throws Exception {
        onLiveStream((client, stream) -> {
            LocalDate today = LocalDate.now(IST);
            List<Bar> bars = client.intradayBars(today.minusDays(7), today, 1);
            log.info("PROBE 1-min bars last 7 days: {} bars, first {}, last {}", bars.size(), ist(bars, 0), ist(bars, bars.size() - 1));
            assertFalse(bars.isEmpty(), "no 1-min bars returned for the last 7 days");
        });
    }

    @Test
    void oneYearOfOneMinuteBarsInOneCallAndDepthBoundary() throws Exception {
        onLiveStream((client, stream) -> {
            LocalDate today = LocalDate.now(IST);
            long started = System.currentTimeMillis();
            List<Bar> bars = client.intradayBars(today.minusDays(365), today, 1);
            log.info("PROBE 1-min bars 365 days in ONE call: {} bars in {} ms, first {}, last {}",
                    bars.size(), System.currentTimeMillis() - started, ist(bars, 0), ist(bars, bars.size() - 1));
            List<Bar> old = client.intradayBars(today.minusDays(120), today.minusDays(90), 1);
            log.info("PROBE 1-min bars 120..90 days back: {} bars (0 = beyond the vendor's retention)", old.size());
        });
    }

    @Test
    void sessionTailBars() throws Exception {
        onLiveStream((client, stream) -> {
            LocalDate day = LocalDate.now(IST).minusDays(1);
            while (day.getDayOfWeek().getValue() > 5) {
                day = day.minusDays(1);
            }
            List<Bar> bars = client.intradayBars(day, day, 1);
            for (int i = Math.max(0, bars.size() - 3); i < bars.size(); i++) {
                Bar b = bars.get(i);
                log.info("PROBE {} tail bar {} o {} h {} l {} c {} vol {}", day, ist(b.windowStart()), b.open(), b.high(), b.low(), b.close(), b.volume());
            }
            log.info("PROBE {} bar count {} (375 = 09:15-15:29, 386 = extended to 15:40)", day, bars.size());
        });
    }

    @Test
    void backTicksClockAndDepth() throws Exception {
        onLiveStream((client, stream) -> {
            LocalDate day = LocalDate.now(IST);
            while (day.getDayOfWeek().getValue() > 5) {
                day = day.minusDays(1);
            }
            for (int hour : new int[] {15, 14, 12}) {
                List<Tick> ticks = client.backTicks(LocalDateTime.of(day, LocalTime.of(hour, 0)));
                log.info("PROBE back ticks from {} {}:00 IST: {} ticks, first {}, last {}", day, hour, ticks.size(),
                        ticks.isEmpty() ? "-" : ist(ticks.get(0).receivedAtMillis()),
                        ticks.isEmpty() ? "-" : ist(ticks.get(ticks.size() - 1).receivedAtMillis()));
            }
        });
    }

    private static String ist(List<Bar> bars, int i) {
        return bars.isEmpty() ? "-" : ist(bars.get(i).windowStart());
    }

    private static String ist(long millis) {
        return Instant.ofEpochMilli(millis).atZone(IST).toLocalDateTime().toString();
    }
}
