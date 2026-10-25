package com.nqpulse.strategy.backtest.swingmaster;

public enum SignalType {
    LONG_ENTRY,   // new buy (was flat or just covered)
    LONG_EXIT,    // sell — exiting a long (regime flipped short)
    SHORT_ENTRY,  // new short (was flat or just sold)
    SHORT_EXIT,   // cover — exiting a short (regime flipped long)
    STOP_LONG,    // stop-loss hit on a long position
    STOP_SHORT    // stop-loss hit on a short position
}
