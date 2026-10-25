package com.nqpulse.dataprovider.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.dataprovider.backtest.DbTickProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MarketDataStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void createsFileSchemaAndParentDirectoriesOnFirstOpen() {
        Path db = tempDir.resolve("nested/dir/store.db");

        try (MarketDataStore store = new MarketDataStore(db.toString())) {
            assertTrue(Files.exists(db));
            assertEquals(0, store.count("NIFTY-1"));
            assertTrue(store.lastWindowStart("NIFTY-1").isEmpty());
        }
    }

    @Test
    void upsertIsIdempotentAndReplacesAnEarlierVersionOfTheSameBar() {
        Path db = tempDir.resolve("store.db");
        try (MarketDataStore store = new MarketDataStore(db.toString())) {
            store.upsert(List.of(bar(1000, 100, 105), bar(1060, 105, 110)));
            store.upsert(List.of(bar(1060, 105, 111), bar(1120, 111, 112)));

            assertEquals(3, store.count("NIFTY-1"));
            assertEquals(1000, store.firstWindowStart("NIFTY-1").getAsLong());
            assertEquals(1120, store.lastWindowStart("NIFTY-1").getAsLong());
        }

        try (DbTickProvider reader = new DbTickProvider(db.toString(), "NIFTY-1")) {
            assertEquals(100, reader.next().open());
            Bar replaced = reader.next();
            assertEquals(1060, replaced.windowStart());
            assertEquals(111, replaced.close());
            assertEquals(1120, reader.next().windowStart());
            assertNull(reader.next());
        }
    }

    @Test
    void reopeningAnExistingStoreKeepsItsData() {
        Path db = tempDir.resolve("store.db");
        try (MarketDataStore store = new MarketDataStore(db.toString())) {
            store.upsert(List.of(bar(1000, 100, 105)));
        }
        try (MarketDataStore store = new MarketDataStore(db.toString())) {
            assertEquals(1, store.count("NIFTY-1"));
            assertEquals(0, store.upsert(List.of()));
        }
    }

    private static Bar bar(long start, double open, double close) {
        return new Bar("NIFTY-1", start, start + 60, open, Math.max(open, close), Math.min(open, close), close, 10, 0);
    }
}
