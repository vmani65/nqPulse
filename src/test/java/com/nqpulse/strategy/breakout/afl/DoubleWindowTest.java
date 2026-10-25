package com.nqpulse.strategy.breakout.afl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayDeque;
import java.util.Deque;

import org.junit.jupiter.api.Test;

class DoubleWindowTest {

    @Test
    void fillsThenSlidesKeepingTheNewestValuesInOrder() {
        DoubleWindow w = new DoubleWindow(3);
        assertArrayEquals(new double[0], w.toArray());
        w.add(1);
        w.add(2);
        assertArrayEquals(new double[] {1, 2}, w.toArray());
        w.add(3);
        assertArrayEquals(new double[] {1, 2, 3}, w.toArray());
        w.add(4);
        assertArrayEquals(new double[] {2, 3, 4}, w.toArray());
        w.add(5);
        w.add(6);
        w.add(7);
        assertArrayEquals(new double[] {5, 6, 7}, w.toArray());
        assertEquals(3, w.size());
        assertEquals(3, w.capacity());
    }

    @Test
    void toArrayPlusAppendsTheExtraAfterTheWindow() {
        DoubleWindow w = new DoubleWindow(4);
        assertArrayEquals(new double[] {9}, w.toArrayPlus(9));
        w.add(1);
        w.add(2);
        assertArrayEquals(new double[] {1, 2, 9}, w.toArrayPlus(9));
        for (int i = 3; i <= 6; i++) {
            w.add(i);
        }
        assertArrayEquals(new double[] {3, 4, 5, 6, 9}, w.toArrayPlus(9));
    }

    @Test
    void behavesExactlyLikeABoundedArrayDequeOverALongWrappingSequence() {
        DoubleWindow w = new DoubleWindow(200);
        Deque<Double> reference = new ArrayDeque<>();
        for (int i = 0; i < 5_000; i++) {
            double v = Math.sin(i) * 1000;
            w.add(v);
            reference.addLast(v);
            if (reference.size() > 200) {
                reference.removeFirst();
            }
            if (i % 37 == 0) {
                assertArrayEquals(reference.stream().mapToDouble(Double::doubleValue).toArray(), w.toArray());
            }
        }
    }

    @Test
    void copyIsIndependentOfTheOriginal() {
        DoubleWindow w = new DoubleWindow(2);
        w.add(1);
        w.add(2);
        DoubleWindow copy = new DoubleWindow(w);
        copy.add(3);
        assertArrayEquals(new double[] {1, 2}, w.toArray());
        assertArrayEquals(new double[] {2, 3}, copy.toArray());
    }

    @Test
    void rejectsZeroCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new DoubleWindow(0));
    }
}
