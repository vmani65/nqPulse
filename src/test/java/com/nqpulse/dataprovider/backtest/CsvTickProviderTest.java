package com.nqpulse.dataprovider.backtest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.nqpulse.dataprovider.live.Tick;

class CsvTickProviderTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final double TOL = 1e-9;
    private static final DateTimeFormatter TIME = new DateTimeFormatterBuilder()
            .appendPattern("HH:mm:ss")
            .optionalStart().appendFraction(ChronoField.MILLI_OF_SECOND, 1, 3, true).optionalEnd()
            .toFormatter();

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
    void fractionDigitsAreAFractionOfASecondAndMayBeAbsent() {
        assertEquals(ist(9, 15, 0, 700), CsvTickProvider.parse("NIFTY,2024-01-02,09:15:00.7,1,1", "NIFTY").receivedAtMillis());
        assertEquals(ist(9, 15, 0, 750), CsvTickProvider.parse("NIFTY,2024-01-02,09:15:00.75,1,1", "NIFTY").receivedAtMillis());
        assertEquals(ist(15, 29, 59, 0), CsvTickProvider.parse("NIFTY,2024-01-02,15:29:59,1,1", "NIFTY").receivedAtMillis());
    }

    @Test
    void toleratesSpacesAroundFieldsAndExtraTrailingColumns() {
        Tick tick = CsvTickProvider.parse("NIFTY, 2024-01-02 , 09:15:00.000 , 21700.50 , 100 ,extra", "NIFTY");
        assertEquals(21700.50, tick.ltp(), TOL);
        assertEquals(100, tick.volume());
        assertEquals(ist(9, 15, 0, 0), tick.receivedAtMillis());
    }

    @Test
    void skipsHeaderBlankOtherSymbolAndShortRows() {
        assertNull(CsvTickProvider.parse("Ticker,Date,Time,Close,Volume", "NIFTY"));
        assertNull(CsvTickProvider.parse("", "NIFTY"));
        assertNull(CsvTickProvider.parse("BANKNIFTY,2024-01-02,09:15:00.000,47000.00,10", "NIFTY"));
        assertNull(CsvTickProvider.parse("NIFTYBEES,2024-01-02,09:15:00.000,47000.00,10", "NIFTY"));
        assertNull(CsvTickProvider.parse("NIFTY,2024-01-02,09:15:00.000,21700.50", "NIFTY"));
    }

    @Test
    void malformedTimeOrVolumeThrowsLikeTheOldJavaTimePath() {
        assertThrows(NumberFormatException.class, () -> CsvTickProvider.parse("NIFTY,2024-01-02,9:15:00,1,1", "NIFTY"));
        assertThrows(NumberFormatException.class, () -> CsvTickProvider.parse("NIFTY,2024-01-02,09:15:00.1234,1,1", "NIFTY"));
        assertThrows(NumberFormatException.class, () -> CsvTickProvider.parse("NIFTY,2024-01-02,09:15:00,1,x", "NIFTY"));
    }

    @Test
    void handParserMatchesJavaTimeAcrossDaysAndTheDayCacheRollsOver() {
        CsvTickProvider.DayCache cache = new CsvTickProvider.DayCache();
        String[] rows = {
                "NIFTY,2011-01-03,09:15:00.000,6177.45,125",
                "NIFTY,2011-01-03,15:29:59.999,6157.30,50",
                "NIFTY,2011-01-04,09:15:00.5,6160.00,75",
                "NIFTY,2024-12-31,13:07:41.250,23644.80,25",
                "NIFTY,2024-12-31,13:07:41.251,23644.90,25",
        };
        for (String row : rows) {
            String[] f = row.split(",");
            long expected = LocalDate.parse(f[1]).atTime(LocalTime.parse(f[2], TIME)).atZone(IST).toInstant().toEpochMilli();
            Tick tick = CsvTickProvider.parse(row, "NIFTY", cache);
            assertEquals(expected, tick.receivedAtMillis(), row);
            assertEquals(Double.parseDouble(f[3]), tick.ltp(), row);
            assertEquals(Long.parseLong(f[4]), tick.volume(), row);
        }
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
