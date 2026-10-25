package com.nqpulse.dataprovider.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.nqpulse.dataprovider.backtest.Bar;

import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AccelpixHistoryClientTest {

    private static final char RS = AccelpixTickProvider.RECORD_SEPARATOR;
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String BARS = """
            [{"td":"2020-08-28T09:15:00","op":11630,"hp":11643.45,"lp":11630,"cp":11639.8,"vol":4575,"oi":440475},
             {"td":"2020-08-28T09:16:00","op":11639.8,"hp":11650,"lp":11635,"cp":11648.2,"vol":3000,"oi":440500}]""";
    private static final String TICKS = """
            [{"tkr":"","tm":1477234802,"pr":22540.0,"qt":65,"oi":13390455},
             {"tkr":"","tm":1477234803,"pr":22541.5,"qt":50,"oi":13390500}]""";
    private static final String TRADE = """
            {"type":1,"target":"t","arguments":[{"ticker":"NIFTY-1","time":1293704493,"price":13958.6,"qty":75,"oi":1}]}""";

    @Test
    void zoneLessHubTimeIsIstWallClockAndOffsetTimeIsTakenAsWritten() {
        long ist = ZonedDateTime.of(2020, 8, 28, 9, 15, 0, 0, IST).toInstant().toEpochMilli();
        assertEquals(ist, AccelpixHistoryClient.parseHubTime("2020-08-28T09:15:00"));
        assertEquals(1605538801000L, AccelpixHistoryClient.parseHubTime("2020-11-16T15:00:01.000Z"));
        assertEquals(ist, AccelpixHistoryClient.parseHubTime("2020-08-28T09:15:00+05:30"));
    }

    @Test
    void intradayRowsMapToBarsWithResolutionWideWindows() throws Exception {
        List<Bar> bars = AccelpixHistoryClient.toBars(JSON.readTree(BARS), "NIFTY-1", 1);

        assertEquals(2, bars.size());
        Bar first = bars.get(0);
        assertEquals("NIFTY-1", first.symbol());
        assertEquals(ZonedDateTime.of(2020, 8, 28, 9, 15, 0, 0, IST).toInstant().toEpochMilli(), first.windowStart());
        assertEquals(first.windowStart() + 60_000, first.windowEnd());
        assertEquals(11630, first.open());
        assertEquals(11643.45, first.high());
        assertEquals(11630, first.low());
        assertEquals(11639.8, first.close());
        assertEquals(4575L, first.volume());
        assertEquals(0, first.tickCount());
    }

    @Test
    void tickRowsMapToTicksOnTheStreamClockWithTradeQtyAsVolume() throws Exception {
        List<Tick> ticks = AccelpixHistoryClient.toTicks(JSON.readTree(TICKS), "NIFTY-1");

        assertEquals(2, ticks.size());
        assertEquals("NIFTY-1", ticks.get(0).symbol());
        assertEquals(22540.0, ticks.get(0).ltp());
        assertEquals(65L, ticks.get(0).volume());
        assertEquals(13390455L, ticks.get(0).oi());
        assertEquals(AccelpixTickProvider.toEpochMillis(1477234802L), ticks.get(0).receivedAtMillis());
        assertEquals("2026-10-23T15:00:02", java.time.Instant.ofEpochMilli(ticks.get(0).receivedAtMillis())
                .atZone(IST).toLocalDateTime().toString());
        assertEquals(22541.5, ticks.get(1).ltp());
    }

    @Test
    void placeholderRowOutsideTheRequestedDaysIsDropped() throws Exception {
        String rows = """
                [{"td":"2026-08-25T09:15:00","op":1,"hp":1,"lp":1,"cp":1,"vol":1,"oi":0},
                 {"td":"2026-08-31T15:29:00","op":2,"hp":2,"lp":2,"cp":2,"vol":1,"oi":0},
                 {"td":"2026-10-23T00:00:00","op":3,"hp":3,"lp":3,"cp":3,"vol":0,"oi":0}]""";
        List<Bar> all = AccelpixHistoryClient.toBars(JSON.readTree(rows), "NIFTY-1", 1);

        List<Bar> kept = AccelpixHistoryClient.withinDays(all, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31));

        assertEquals(2, kept.size());
        assertEquals(2, kept.get(1).close());
        assertEquals(1, AccelpixHistoryClient.withinDays(all, LocalDate.of(2026, 8, 31), LocalDate.of(2026, 8, 31)).size());
    }

    @Test
    void stringWrappedCompletionResultsAreUnwrappedAndMissingOnesAreEmpty() throws Exception {
        JsonNode wrapped = JSON.readTree("{\"type\":3,\"invocationId\":\"1\",\"result\":\"[{\\\"pr\\\":1}]\"}");
        assertEquals(1, AccelpixTickProvider.resultOf(wrapped).get(0).get("pr").asInt());
        assertEquals(0, AccelpixTickProvider.resultOf(JSON.readTree("{\"type\":3,\"invocationId\":\"1\"}")).size());
    }

    @Test
    void cutoffIsFormattedAsIstWallClock() {
        long t = ZonedDateTime.of(2026, 10, 23, 9, 15, 0, 0, IST).toInstant().toEpochMilli();
        assertEquals("20261023 09:15:00", AccelpixHistoryClient.cutoff(t));
    }

    /**
     * History rides the live stream: one connection handles the subscription, a pushed trade, an IEod and a
     * TicksHistory invocation (matched by invocationId while trades keep flowing) and a rejected call.
     */
    @Test
    void historyInvocationsRideTheLiveStreamConnection() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            FakeHub hub = new FakeHub();
            server.enqueue(negotiateReply("tok1"));
            server.enqueue(new MockResponse().withWebSocketUpgrade(hub));
            server.start();

            try (AccelpixTickProvider stream = new AccelpixTickProvider(props(server))) {
                assertTrue(stream.awaitConnected(5_000), "stream should connect to the fake hub");
                AccelpixHistoryClient client = new AccelpixHistoryClient(stream, "NIFTY-1");

                List<Bar> bars = client.intradayBars(LocalDate.of(2020, 8, 28), LocalDate.of(2020, 8, 28), 1);
                assertEquals(2, bars.size());
                assertEquals(11648.2, bars.get(1).close());

                List<Tick> ticks = client.backTicks(LocalDateTime.of(2020, 11, 16, 15, 0, 0));
                assertEquals(2, ticks.size());

                IOException error = assertThrows(IOException.class, () -> client.invoke("Eod", "NIFTY-1", "20200101", "20200102"));
                assertTrue(error.getMessage().contains("not entitled"));

                assertEquals(13958.6, stream.poll(2_000).ltp(), "the pushed trade interleaved with history still arrives");
                assertEquals(1, server.getRequestCount() - 1, "exactly one socket was opened");
                String ieod = hub.requests.stream().filter(r -> r.contains("\"target\":\"IEod\"")).findFirst().orElseThrow();
                assertTrue(ieod.contains("\"arguments\":[\"NIFTY-1\",\"20200828\",\"20200828\",\"1\"]"));
                String ticksHistory = hub.requests.stream().filter(r -> r.contains("\"target\":\"TicksHistory\"")).findFirst().orElseThrow();
                assertTrue(ticksHistory.contains("\"arguments\":[\"NIFTY-1\",\"20201116 15:00:00\"]"));
            }
        }
    }

    @Test
    void invocationFailsFastWhenTheStreamIsNotConnected() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            try (AccelpixTickProvider stream = new AccelpixTickProvider(props(server))) {
                AccelpixHistoryClient client = new AccelpixHistoryClient(stream, "NIFTY-1");

                IOException error = assertThrows(IOException.class,
                        () -> client.intradayBars(LocalDate.of(2020, 8, 28), LocalDate.of(2020, 8, 28), 1));
                assertTrue(error.getMessage().contains("not connected"));
            }
        }
    }

    private static LiveProperties props(MockWebServer server) {
        String base = server.url("/").toString();
        return new LiveProperties(base.substring(0, base.length() - 1), "k+y", List.of("NIFTY-1"), 2000, 15, false, 1.0);
    }

    private static MockResponse negotiateReply(String token) {
        return new MockResponse().setBody(
                "{\"connectionId\":\"cid\",\"connectionToken\":\"" + token + "\",\"negotiateVersion\":1,\"availableTransports\":[]}");
    }

    /**
     * Fake hub on one socket: acknowledges the handshake; completes the Ticks subscription and pushes one
     * trade; answers IEod with bars, TicksHistory with ticks, anything else with an error — each completion
     * echoing the request's invocationId, with a ping in the same frame to exercise record splitting.
     */
    private static final class FakeHub extends WebSocketListener {

        final List<String> requests = new CopyOnWriteArrayList<>();
        private boolean handshaken;

        @Override
        public void onMessage(WebSocket ws, String text) {
            if (!handshaken) {
                handshaken = true;
                ws.send("{}" + RS);
                return;
            }
            for (String record : AccelpixTickProvider.splitRecords(text)) {
                requests.add(record);
                JsonNode node;
                try {
                    node = JSON.readTree(record);
                } catch (JacksonException e) {
                    continue;
                }
                if (node.path("type").asInt(-1) != 1) {
                    continue;
                }
                String id = node.path("invocationId").asString("");
                String target = node.path("target").asString("");
                String completion = switch (target) {
                    case "Ticks" -> "{\"type\":3,\"invocationId\":\"" + id + "\"}" + RS + TRADE;
                    case "IEod" -> "{\"type\":3,\"invocationId\":\"" + id + "\",\"result\":" + BARS + "}";
                    case "TicksHistory" -> "{\"type\":3,\"invocationId\":\"" + id + "\",\"result\":" + TICKS + "}";
                    default -> "{\"type\":3,\"invocationId\":\"" + id + "\",\"error\":\"not entitled\"}";
                };
                ws.send("{\"type\":6}" + RS + completion + RS);
            }
        }

        @Override
        public void onClosing(WebSocket ws, int code, String reason) {
            ws.close(1000, null);
        }

        @Override
        public void onFailure(WebSocket ws, Throwable t, Response response) {
        }
    }
}
