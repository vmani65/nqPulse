package com.nqpulse.dataprovider.backtest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DbTickProviderTest {

    @TempDir
    Path tempDir;

    /**
     * The two NIFTY rows are seeded out of time order (window_start 1060 before 1000) so that a pass
     * proves the provider sorts by window_start rather than returning insertion order.
     */
    @Test
    void pullsMatchingBarsInTimeOrderThenReturnsNull() throws Exception {
        String dbPath = seedDatabase();

        try (DbTickProvider provider = new DbTickProvider(dbPath, "NIFTY")) {
            Bar first = provider.next();
            assertEquals(1000L, first.windowStart());
            assertEquals(100.0, first.open());
            assertEquals(105.0, first.high());
            assertEquals(99.0, first.low());
            assertEquals(104.0, first.close());
            assertEquals(500L, first.volume());

            Bar second = provider.next();
            assertEquals(1060L, second.windowStart());

            assertNull(provider.next());
        }
    }

    @Test
    void filtersOutOtherSymbols() throws Exception {
        String dbPath = seedDatabase();

        try (DbTickProvider provider = new DbTickProvider(dbPath, "BANKNIFTY")) {
            Bar only = provider.next();
            assertEquals("BANKNIFTY", only.symbol());
            assertEquals(2000L, only.windowStart());
            assertNull(provider.next());
        }
    }

    /**
     * Builds a throwaway SQLite file with a candles table holding two NIFTY bars (out of time order)
     * and one BANKNIFTY bar, and returns its path. The real nifty.db is never touched.
     */
    private String seedDatabase() throws Exception {
        Path dbFile = tempDir.resolve("test-nifty.db");
        String url = "jdbc:sqlite:" + dbFile;
        try (Connection c = DriverManager.getConnection(url); Statement s = c.createStatement()) {
            s.execute("""
                    CREATE TABLE candles (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        symbol TEXT NOT NULL,
                        window_start INTEGER NOT NULL,
                        window_end INTEGER NOT NULL,
                        open REAL, high REAL, low REAL, close REAL,
                        volume INTEGER, tick_count INTEGER
                    )""");
            s.execute("""
                    INSERT INTO candles(symbol,window_start,window_end,open,high,low,close,volume,tick_count) VALUES
                        ('NIFTY',1060,1120,104.0,106.0,103.0,105.0,600,0),
                        ('NIFTY',1000,1060,100.0,105.0,99.0,104.0,500,0),
                        ('BANKNIFTY',2000,2060,200.0,205.0,199.0,204.0,700,0)""");
        }
        return dbFile.toString();
    }
}
