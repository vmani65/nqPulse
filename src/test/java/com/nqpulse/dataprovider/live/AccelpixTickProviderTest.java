package com.nqpulse.dataprovider.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;

class AccelpixTickProviderTest {

    private static final char RS = AccelpixTickProvider.RECORD_SEPARATOR;
    private static final String TRADE = """
            {"type":1,"target":"t","arguments":[{"id":0,"ticker":"NIFTY-1","segmentId":2,"time":1293704493,
             "price":13958.6,"qty":75,"volume":1587975,"oi":9700275,"kind":"T"}]}""";

    @Test
    void tradeInvocationMapsToTickWithExchangeTimeAndPerTradeQty() {
        List<Tick> ticks = AccelpixTickProvider.parseTicks(TRADE, 1700000000000L);

        assertEquals(1, ticks.size());
        Tick t = ticks.get(0);
        assertEquals("NIFTY-1", t.symbol());
        assertEquals(13958.6, t.ltp());
        assertEquals(75L, t.volume());
        assertEquals(9700275L, t.oi());
        assertEquals(AccelpixTickProvider.toEpochMillis(1293704493L), t.receivedAtMillis());
    }

    @Test
    void tradeClockIsSecondsSince1980Ist() {
        long expected = ZonedDateTime.of(1980, 1, 1, 0, 0, 0, 0, ZoneId.of("Asia/Kolkata"))
                .plusSeconds(1293704493L).toInstant().toEpochMilli();

        assertEquals(expected, AccelpixTickProvider.toEpochMillis(1293704493L));
        assertEquals("2020-12-29T10:21:33+05:30[Asia/Kolkata]",
                java.time.Instant.ofEpochMilli(expected).atZone(ZoneId.of("Asia/Kolkata")).toString());
    }

    @Test
    void nonTradeRecordsYieldNoTicks() {
        assertTrue(AccelpixTickProvider.parseTicks("{\"type\":6}", 0L).isEmpty());
        assertTrue(AccelpixTickProvider.parseTicks("{\"type\":3,\"invocationId\":\"1\"}", 0L).isEmpty());
        assertTrue(AccelpixTickProvider.parseTicks(
                "{\"type\":1,\"target\":\"_t\",\"arguments\":[{\"ticker\":\"NIFTY-1\",\"price\":1}]}", 0L).isEmpty());
        assertTrue(AccelpixTickProvider.parseTicks(
                "{\"type\":1,\"target\":\"b\",\"arguments\":[{\"ticker\":\"NIFTY-1\",\"bidPrice\":1}]}", 0L).isEmpty());
        assertTrue(AccelpixTickProvider.parseTicks("not json", 0L).isEmpty());
    }

    @Test
    void messageTypeIsReadOnceFromTheParsedRecord() {
        assertEquals(6, AccelpixTickProvider.messageType("{\"type\":6}"));
        assertEquals(3, AccelpixTickProvider.messageType("{\"type\":3,\"invocationId\":\"1\"}"));
        assertEquals(-1, AccelpixTickProvider.messageType("{}"));
        assertEquals(-1, AccelpixTickProvider.messageType("not json"));
        assertNull(AccelpixTickProvider.tree("not json"));
        assertEquals(1, AccelpixTickProvider.parseTicks(AccelpixTickProvider.tree(TRADE), 0L).size());
    }

    @Test
    void framesSplitOnRecordSeparatorDroppingEmpties() {
        List<String> records = AccelpixTickProvider.splitRecords("{}" + RS + "{\"type\":6}" + RS + RS + "{\"a\":1}");

        assertEquals(List.of("{}", "{\"type\":6}", "{\"a\":1}"), records);
    }

    @Test
    void handshakeReplyIsAcceptedWhenEmptyAndRejectedWithItsError() {
        assertNull(AccelpixTickProvider.handshakeError("{}"));
        assertEquals("bad token", AccelpixTickProvider.handshakeError("{\"error\":\"bad token\"}"));
    }

    @Test
    void negotiatePrefersConnectionTokenOverConnectionId() throws Exception {
        assertEquals("tok", AccelpixTickProvider.connectionToken("{\"connectionId\":\"cid\",\"connectionToken\":\"tok\"}"));
        assertEquals("cid", AccelpixTickProvider.connectionToken("{\"connectionId\":\"cid\"}"));
    }

    @Test
    void invocationEncodesSignalRRecordWithSymbolListArgument() {
        String record = AccelpixTickProvider.invocation("7", "Ticks", List.of("NIFTY-1", "BANKNIFTY-1"));

        assertEquals("{\"type\":1,\"invocationId\":\"7\",\"target\":\"Ticks\",\"arguments\":[[\"NIFTY-1\",\"BANKNIFTY-1\"]]}" + RS,
                record);
    }

    @Test
    void negotiatesHandshakesSubscribesAndEnqueuesPushedTrades() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            FakeHub hub = new FakeHub(false);
            server.enqueue(negotiateReply("tok123"));
            server.enqueue(new MockResponse().withWebSocketUpgrade(hub));
            server.start();

            try (AccelpixTickProvider provider = new AccelpixTickProvider(props(server))) {
                Tick tick = awaitNext(provider);

                assertEquals("NIFTY-1", tick.symbol());
                assertEquals(13958.6, tick.ltp());
                assertEquals(75L, tick.volume());
                assertTrue(provider.lastServerMessageMillis() > 0);
                assertTrue(provider.lastTickMillis() > 0);

                RecordedRequest negotiate = server.takeRequest();
                assertEquals("POST", negotiate.getMethod());
                assertEquals("/api/fda/apidata/stream/negotiate?negotiateVersion=1&api_token=k%2By", negotiate.getPath());
                RecordedRequest upgrade = server.takeRequest();
                assertEquals("/api/fda/apidata/stream?api_token=k%2By&id=tok123", upgrade.getPath());
                assertEquals(AccelpixTickProvider.HANDSHAKE, hub.firstMessage.get());
                assertTrue(hub.subscribe.get().contains("\"target\":\"Ticks\""));
                assertTrue(hub.subscribe.get().contains("[[\"NIFTY-1\"]]"));
            }
        }
    }

    @Test
    void reconnectsAndResubscribesAfterTheServerDropsTheSocket() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            FakeHub dropping = new FakeHub(true);
            FakeHub steady = new FakeHub(false);
            server.enqueue(negotiateReply("first"));
            server.enqueue(new MockResponse().withWebSocketUpgrade(dropping));
            server.enqueue(negotiateReply("second"));
            server.enqueue(new MockResponse().withWebSocketUpgrade(steady));
            server.start();

            try (AccelpixTickProvider provider = new AccelpixTickProvider(props(server))) {
                Tick tick = awaitNext(provider);

                assertEquals(13958.6, tick.ltp());
                assertEquals(4, server.getRequestCount());
                server.takeRequest();
                server.takeRequest();
                server.takeRequest();
                assertEquals("/api/fda/apidata/stream?api_token=k%2By&id=second", server.takeRequest().getPath());
                assertTrue(steady.subscribe.get().contains("\"target\":\"Ticks\""));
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

    private static Tick awaitNext(AccelpixTickProvider provider) throws Exception {
        return CompletableFuture.supplyAsync(provider::next).get(10, TimeUnit.SECONDS);
    }

    /**
     * Server side of a minimal SignalR hub: acknowledges the handshake, then on the {@code Ticks} subscription
     * replies with the completion, one pushed trade and a ping in a single frame (exercising record splitting).
     * In {@code dropAfterHandshake} mode it closes the socket right after the handshake instead.
     */
    private static final class FakeHub extends WebSocketListener {

        final AtomicReference<String> firstMessage = new AtomicReference<>();
        final AtomicReference<String> subscribe = new AtomicReference<>();
        private final boolean dropAfterHandshake;

        FakeHub(boolean dropAfterHandshake) {
            this.dropAfterHandshake = dropAfterHandshake;
        }

        @Override
        public void onMessage(WebSocket ws, String text) {
            if (firstMessage.compareAndSet(null, text)) {
                ws.send("{}" + RS);
                if (dropAfterHandshake) {
                    ws.close(1000, "dropped");
                }
                return;
            }
            if (text.contains("\"target\":\"Ticks\"")) {
                subscribe.set(text);
                ws.send("{\"type\":3,\"invocationId\":\"1\"}" + RS + TRADE + RS + "{\"type\":6}" + RS);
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
