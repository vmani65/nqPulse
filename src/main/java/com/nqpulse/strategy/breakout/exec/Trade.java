package com.nqpulse.strategy.breakout.exec;

/**
 * A completed round-trip trade from the Layer-2 tick matcher. It carries BOTH fill prices for each leg: the
 * REAL tick price the order filled at ({@code entryPrice}/{@code exitPrice}), and the order's trigger LEVEL
 * ({@code entryLevel}/{@code exitLevel}) — the breakout level for an entry, the stop or reverse level for an
 * exit. The level prices are what an idealised backtest books (AmiBroker's level fills, or a proper
 * {@code ApplyStop} that fills exactly at the stop level, with zero slippage); the difference between the two
 * is the realistic execution slippage this rewrite exists to measure. {@code entryMillis}/{@code exitMillis}
 * are the filling-tick times. {@code reason}: a protective {@code STOP} (back to flat) or a {@code REVERSE}.
 */
public record Trade(
        boolean isLong,
        long entryMillis,
        double entryPrice,
        double entryLevel,
        long exitMillis,
        double exitPrice,
        double exitLevel,
        ExitReason reason) {

    /** How a position was closed. */
    public enum ExitReason {
        STOP,
        REVERSE
    }
}
