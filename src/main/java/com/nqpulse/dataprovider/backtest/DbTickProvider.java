package com.nqpulse.dataprovider.backtest;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Backtest source of bars (SEAM 1, backtest side). Still a concrete class on purpose:
 * only one implementation exists today, so there is no interface yet (Idea Doc, Section 5).
 *
 * <p>It opens the SQLite {@code candles} table once, ordered by time, and hands back one
 * {@link Bar} per {@link #next()} call (the strategy will pull these later). It returns
 * {@code null} when the data is exhausted — the end-of-data marker the Idea Doc's seam
 * describes for backtest. It just reads and passes; there is no strategy or signal logic here.
 */
public class DbTickProvider implements AutoCloseable {

    private final Connection connection;
    private final PreparedStatement statement;
    private final ResultSet rows;

    /** Streams all bars for the symbol from the start of the data. */
    public DbTickProvider(String dbPath, String symbol) {
        this(dbPath, symbol, 0L);
    }

    /**
     * Opens the SQLite candles table once for the given symbol from {@code fromMillis} onward (0 = the very
     * start), ordered by time. The query uses a forward-only streaming cursor, so rows are stepped one at a
     * time and never all loaded into memory; the ORDER BY and the {@code window_start >=} filter are both
     * served by the (symbol, window_start) index, so there is no large sort or scan.
     */
    public DbTickProvider(String dbPath, String symbol, long fromMillis) {
        try {
            this.connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
            this.statement = connection.prepareStatement(
                    "SELECT symbol, window_start, window_end, open, high, low, close, volume, tick_count "
                            + "FROM candles WHERE symbol = ? AND window_start >= ? ORDER BY window_start");
            this.statement.setString(1, symbol);
            this.statement.setLong(2, fromMillis);
            this.rows = statement.executeQuery();
        } catch (SQLException e) {
            throw new RuntimeException("Failed to open candles source: " + dbPath, e);
        }
    }

    /**
     * Pull the next bar in time order, or {@code null} when the data is exhausted. Columns are read by their
     * position in the SELECT (not by name), which skips a per-column label lookup on each of the 1.27M rows.
     */
    public Bar next() {
        try {
            if (!rows.next()) {
                return null;
            }
            return new Bar(
                    rows.getString(1),
                    rows.getLong(2),
                    rows.getLong(3),
                    rows.getDouble(4),
                    rows.getDouble(5),
                    rows.getDouble(6),
                    rows.getDouble(7),
                    rows.getLong(8),
                    rows.getInt(9));
        } catch (SQLException e) {
            throw new RuntimeException("Failed to read next bar", e);
        }
    }

    @Override
    public void close() {
        try { rows.close(); } catch (SQLException _) { }
        try { statement.close(); } catch (SQLException _) { }
        try { connection.close(); } catch (SQLException _) { }
    }
}
