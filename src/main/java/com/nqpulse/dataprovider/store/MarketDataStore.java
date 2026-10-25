package com.nqpulse.dataprovider.store;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.OptionalLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.nqpulse.dataprovider.backtest.Bar;

/**
 * The app-owned local market-data store: one SQLite file at a configured path holding the instrument's history
 * (TradingView-style cache). Live mode warms the engine from it at startup, backfills whatever is newer than
 * its last bar from AccelPix, and appends each live day, so a prod deployment only configures the path.
 *
 * <p>The {@code candles} table is the same shape as the historical 1-min DB, so {@code DbTickProvider}
 * streams from this file unchanged. On top of that shape a unique key on {@code (symbol, window_start)}
 * makes every write an upsert: re-running a backfill over an already-stored range is idempotent, and a
 * forming bar fetched mid-minute is simply overwritten by its final version later. The schema is created on
 * first open (parent directories too). Tick storage for the future tick-level history is an additive table,
 * not built yet.
 */
public final class MarketDataStore implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(MarketDataStore.class);

    private static final String SCHEMA = """
            CREATE TABLE IF NOT EXISTS candles (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                symbol TEXT NOT NULL,
                window_start INTEGER NOT NULL,
                window_end INTEGER NOT NULL,
                open REAL, high REAL, low REAL, close REAL,
                volume INTEGER, tick_count INTEGER
            )""";
    private static final String UNIQUE_INDEX =
            "CREATE UNIQUE INDEX IF NOT EXISTS candles_symbol_time ON candles(symbol, window_start)";
    private static final String UPSERT = """
            INSERT INTO candles(symbol, window_start, window_end, open, high, low, close, volume, tick_count)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(symbol, window_start) DO UPDATE SET
                window_end = excluded.window_end, open = excluded.open, high = excluded.high,
                low = excluded.low, close = excluded.close, volume = excluded.volume,
                tick_count = excluded.tick_count""";

    private final Path path;
    private final Connection connection;

    /** Opens (creating if absent) the store file and ensures the schema and unique key exist. */
    public MarketDataStore(String dbPath) {
        this.path = Path.of(dbPath);
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            this.connection = DriverManager.getConnection("jdbc:sqlite:" + path);
            try (Statement s = connection.createStatement()) {
                s.execute("PRAGMA journal_mode=WAL");
                s.execute(SCHEMA);
                s.execute(UNIQUE_INDEX);
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to open market-data store: " + dbPath, e);
        }
    }

    public Path path() {
        return path;
    }

    /** Inserts or replaces the bars in one transaction; returns how many rows were written. */
    public int upsert(List<Bar> bars) {
        if (bars.isEmpty()) {
            return 0;
        }
        try {
            connection.setAutoCommit(false);
            try (PreparedStatement ps = connection.prepareStatement(UPSERT)) {
                for (Bar bar : bars) {
                    ps.setString(1, bar.symbol());
                    ps.setLong(2, bar.windowStart());
                    ps.setLong(3, bar.windowEnd());
                    ps.setDouble(4, bar.open());
                    ps.setDouble(5, bar.high());
                    ps.setDouble(6, bar.low());
                    ps.setDouble(7, bar.close());
                    ps.setLong(8, bar.volume());
                    ps.setInt(9, bar.tickCount());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            connection.commit();
            connection.setAutoCommit(true);
            log.debug("store {}: upserted {} bars", path.getFileName(), bars.size());
            return bars.size();
        } catch (SQLException e) {
            rollbackQuietly();
            throw new RuntimeException("Failed to write bars to " + path, e);
        }
    }

    /** The newest stored bar's window start for the symbol, or empty if the store holds none. */
    public OptionalLong lastWindowStart(String symbol) {
        return scalar("SELECT MAX(window_start) FROM candles WHERE symbol = ?", symbol);
    }

    /** The oldest stored bar's window start for the symbol, or empty if the store holds none. */
    public OptionalLong firstWindowStart(String symbol) {
        return scalar("SELECT MIN(window_start) FROM candles WHERE symbol = ?", symbol);
    }

    /** Number of stored bars for the symbol. */
    public long count(String symbol) {
        return scalar("SELECT COUNT(*) FROM candles WHERE symbol = ?", symbol).orElse(0);
    }

    private OptionalLong scalar(String sql, String symbol) {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, symbol);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    long value = rs.getLong(1);
                    return rs.wasNull() ? OptionalLong.empty() : OptionalLong.of(value);
                }
                return OptionalLong.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to query " + path, e);
        }
    }

    private void rollbackQuietly() {
        try {
            connection.rollback();
            connection.setAutoCommit(true);
        } catch (SQLException ignored) {
        }
    }

    @Override
    public void close() {
        try {
            connection.close();
        } catch (SQLException ignored) {
        }
    }
}
