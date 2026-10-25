package com.nqpulse.execution;

/**
 * A trading signal emitted by a strategy (the SEAM 2 payload). {@code type} is a label such as "BUY"
 * or "SELL", {@code timeMillis} is the originating bar/tick time in epoch millis, and {@code price} is
 * the price the signal fired at.
 */
public record Signal(long timeMillis, String symbol, String type, double price) {
}
