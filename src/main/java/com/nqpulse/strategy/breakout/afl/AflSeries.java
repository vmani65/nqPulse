package com.nqpulse.strategy.breakout.afl;

/**
 * The stateful AFL series operators for the breakout.afl engine, gathered as small nested state machines so
 * the primitives library is two files ({@link AflMath} for stateless windowed math, this for stateful
 * per-bar operators), not a dozen. Each is fed one bar per {@code update()} and carries only its own state,
 * so the same instances drive both backtest and live (Principle 1).
 *
 * <p>Each operator mirrors an AmiBroker construct exactly; the parity-critical behaviours (ExRem ordering,
 * Cross's first-bar rule, BarsSince counting from the start, Flip's set-priority) are documented on each
 * type and pinned by {@code AflSeriesTest}.
 */
public final class AflSeries {

    private AflSeries() {
    }

    /**
     * AmiBroker {@code Ref(array, -1)} — the value one bar back; returns {@code null} on the first bar (AFL
     * null). Generic because breakout.afl refs ints ({@code Day}), doubles ({@code VWAP}) and booleans
     * ({@code iShortPos}). Built for the {@code -1} form, the only shift the strategy uses.
     */
    public static final class Ref<T> {

        private T previous;
        private boolean seen;

        public Ref() {
        }

        /** Copy constructor: duplicates the operator's state so a preview can run on a throwaway copy. */
        public Ref(Ref<T> other) {
            this.previous = other.previous;
            this.seen = other.seen;
        }

        public T update(T current) {
            T prior = seen ? previous : null;
            previous = current;
            seen = true;
            return prior;
        }
    }

    /**
     * {@link Ref} specialised for a boolean series ({@code Ref(iShortPos, -1)}): the previous bar's value, or
     * {@code false} on the first bar — AFL's null is false inside an {@code AND}, which is the only way the
     * strategy consumes it. Avoids a {@code Boolean} box per bar on the signal path.
     */
    public static final class RefBool {

        private boolean previous;
        private boolean seen;

        public RefBool() {
        }

        /** Copy constructor: duplicates the operator's state so a preview can run on a throwaway copy. */
        public RefBool(RefBool other) {
            this.previous = other.previous;
            this.seen = other.seen;
        }

        public boolean update(boolean current) {
            boolean prior = seen && previous;
            previous = current;
            seen = true;
            return prior;
        }
    }

    /**
     * AmiBroker {@code BarsSince(condition)} — bars since the condition was last true (0 on a true bar).
     * Before the condition is ever true it counts up from the start of data (0 on the first bar), so the
     * regime comparison {@code BarsSince(a) > BarsSince(b)} behaves correctly before both events have fired.
     */
    public static final class BarsSince {

        private long count = -1;

        public BarsSince() {
        }

        /** Copy constructor: duplicates the operator's state so a preview can run on a throwaway copy. */
        public BarsSince(BarsSince other) {
            this.count = other.count;
        }

        public long update(boolean cond) {
            count = cond ? 0 : count + 1;
            return count;
        }
    }

    /**
     * AmiBroker {@code Cross(a, b)} — true on the bar where {@code a} crosses above {@code b} (previous bar
     * {@code a <= b}, this bar {@code a > b}). The first bar has no previous values, so it is never a cross.
     */
    public static final class Cross {

        private double prevA = Double.NaN;
        private double prevB = Double.NaN;

        public Cross() {
        }

        /** Copy constructor: duplicates the operator's state so a preview can run on a throwaway copy. */
        public Cross(Cross other) {
            this.prevA = other.prevA;
            this.prevB = other.prevB;
        }

        public boolean update(double a, double b) {
            boolean crossed = !Double.isNaN(prevA) && !Double.isNaN(prevB) && prevA <= prevB && a > b;
            prevA = a;
            prevB = b;
            return crossed;
        }
    }

    /**
     * AmiBroker {@code Flip(set, reset)} — a latch: on at {@code set}, off at {@code reset}, holding between;
     * starts off. {@code set} wins a same-bar collision (AFL {@code IIf(set,1,IIf(reset,0,prev))}).
     */
    public static final class Flip {

        private boolean state;

        public Flip() {
        }

        /** Copy constructor: duplicates the operator's state so a preview can run on a throwaway copy. */
        public Flip(Flip other) {
            this.state = other.state;
        }

        public boolean update(boolean set, boolean reset) {
            if (set) {
                state = true;
            } else if (reset) {
                state = false;
            }
            return state;
        }
    }

    /**
     * AmiBroker {@code ExRem(a, b)} ("exclude redundant") — passes the first {@code a} through, suppresses
     * repeats until a {@code b} re-arms. AFL's exact order: result {@code = a && armed}; firing disarms;
     * then {@code b} re-arms — so a same-bar {@code a & b} fires once and re-arms for next bar. Starts armed.
     */
    public static final class ExRem {

        private boolean armed = true;

        public ExRem() {
        }

        /** Copy constructor: duplicates the operator's state so a preview can run on a throwaway copy. */
        public ExRem(ExRem other) {
            this.armed = other.armed;
        }

        public boolean update(boolean a, boolean b) {
            boolean result = a && armed;
            if (result) {
                armed = false;
            }
            if (b) {
                armed = true;
            }
            return result;
        }
    }

    /**
     * AmiBroker {@code ValueWhen(condition, x)} (most-recent occurrence) — the value of {@code x} captured on
     * the latest bar where {@code condition} was true (inclusive), held until it is true again; {@code NaN}
     * before the first occurrence (AFL null). Built for the default n=1 form, the only one breakout.afl uses.
     */
    public static final class ValueWhen {

        private double value = Double.NaN;

        public ValueWhen() {
        }

        /** Copy constructor: duplicates the operator's state so a preview can run on a throwaway copy. */
        public ValueWhen(ValueWhen other) {
            this.value = other.value;
        }

        public double update(boolean cond, double x) {
            if (cond) {
                value = x;
            }
            return value;
        }
    }
}
