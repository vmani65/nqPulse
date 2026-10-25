package com.nqpulse.strategy.breakout.afl;

/**
 * A bounded sliding window of primitive doubles — the rolling history behind AmiBroker's windowed functions
 * ({@code LinearReg(VWAP, len)}, {@code PercentRank}, {@code HHV/LLV(4)}). Appending beyond the capacity drops
 * the oldest value. It replaces {@code ArrayDeque<Double>}: no boxing per bar, and a snapshot is two
 * {@code arraycopy}s instead of an iterator walk, which also makes the engine's per-tick deep copy (for the
 * intrabar preview) a flat array clone.
 *
 * <p>{@link #toArray()} and {@link #toArrayPlus(double)} return the values oldest&rarr;newest, the layout the
 * {@link AflMath} functions read ("the last {@code period} values").
 */
public final class DoubleWindow {

    private final double[] ring;
    private int head;
    private int size;

    public DoubleWindow(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be >= 1");
        }
        this.ring = new double[capacity];
    }

    /** Copy constructor: an independent duplicate of the window's contents and position. */
    public DoubleWindow(DoubleWindow other) {
        this.ring = other.ring.clone();
        this.head = other.head;
        this.size = other.size;
    }

    /** Appends the newest value, evicting the oldest once the window is full. */
    public void add(double value) {
        int capacity = ring.length;
        if (size < capacity) {
            ring[(head + size) % capacity] = value;
            size++;
        } else {
            ring[head] = value;
            head = (head + 1) % capacity;
        }
    }

    public int size() {
        return size;
    }

    public int capacity() {
        return ring.length;
    }

    /** The values oldest&rarr;newest. */
    public double[] toArray() {
        double[] out = new double[size];
        copyInto(out);
        return out;
    }

    /** The values oldest&rarr;newest followed by one extra (e.g. the still-forming bar's value). */
    public double[] toArrayPlus(double extra) {
        double[] out = new double[size + 1];
        copyInto(out);
        out[size] = extra;
        return out;
    }

    private void copyInto(double[] out) {
        int capacity = ring.length;
        int first = Math.min(size, capacity - head);
        System.arraycopy(ring, head, out, 0, first);
        if (first < size) {
            System.arraycopy(ring, 0, out, first, size - first);
        }
    }
}
