package com.nqpulse.dataprovider.backtest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.nqpulse.dataprovider.live.Tick;

class CsvTickProviderTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final double TOL = 1e-9;

    private static long ist(int hour, int minute, int second, int millis) {
        return ZonedDateTime.of(2024, 1, 2, hour, minute, second, millis * 1_000_000, IST)
                .toInstant().toEpochMilli();
    }

    @Test
    void parsesPriceVolumeAndIstTimestamp() {
        Tick tick = CsvTickProvider.parse("NIFTY,2024-01-02,09:15:00.000,21700.50,100", "NIFTY");
        assertEquals("NIFTY", tick.symbol());
        assertEquals(21700.50, tick.ltp(), TOL);
        assertEquals(100, tick.volume());
        assertEquals(ist(9, 15, 0, 0), tick.receivedAtMillis());
    }

    @Test
    void parsesSubSecondMillisInTheTimestamp() {
        Tick tick = CsvTickProvider.parse("NIFTY,2024-01-02,09:15:00.750,21701.00,50", "NIFTY");
        assertEquals(ist(9, 15, 0, 750), tick.receivedAtMillis());
    }

    @Test
    void skipsHeaderBlankAndOtherSymbolRows() {
        assertNull(CsvTickProvider.parse("Ticker,Date,Time,Close,Volume", "NIFTY"));
        assertNull(CsvTickProvider.parse("", "NIFTY"));
        assertNull(CsvTickProvider.parse("BANKNIFTY,2024-01-02,09:15:00.000,47000.00,10", "NIFTY"));
    }

    @Test
    void streamsMatchingRowsInOrderThenReturnsNull(@TempDir Path dir) throws IOException {
        Path csv = dir.resolve("ticks.csv");
        Files.writeString(csv, """
                Ticker,Date,Time,Close,Volume
                NIFTY,2024-01-02,09:15:00.000,21700.50,100
                NIFTY,2024-01-02,09:15:00.750,21701.00,50
                """);

        try (CsvTickProvider provider = new CsvTickProvider(csv.toString(), "NIFTY")) {
            assertEquals(21700.50, provider.next().ltp(), TOL);
            assertEquals(21701.00, provider.next().ltp(), TOL);
            assertNull(provider.next());
        }
    }
}
