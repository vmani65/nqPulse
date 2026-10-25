package com.nqpulse.strategy.breakout.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.nqpulse.strategy.breakout.exec.BreakoutPositionManager.Plan;
import com.nqpulse.strategy.breakout.exec.BreakoutPositionManager.Position;

class BreakoutPositionManagerTest {

    private static Plan longRegime(double buy, double shortLvl, double atr14) {
        return new Plan(true, buy, shortLvl, atr14, true);
    }

    private static Plan shortRegime(double buy, double shortLvl, double atr14) {
        return new Plan(false, buy, shortLvl, atr14, true);
    }

    @Test
    void longRegimeEntersOnTheBuyBreakoutAtTheRealTickPrice() {
        BreakoutPositionManager m = new BreakoutPositionManager(1.0);
        m.onBarClose(longRegime(100.0, 90.0, 5.0));

        assertTrue(m.onTick(1, 99.9).isEmpty());
        assertEquals(Position.FLAT, m.position());

        assertTrue(m.onTick(2, 101.0).isEmpty());
        assertEquals(Position.LONG, m.position());
    }

    @Test
    void entryFillsAtTheGappedTickPriceNotTheLevel() {
        BreakoutPositionManager m = new BreakoutPositionManager(1.0);
        m.onBarClose(longRegime(100.0, 90.0, 5.0));

        m.onTick(1, 106.0);
        m.onBarClose(longRegime(100.0, 90.0, 5.0));
        Optional<Trade> exit = m.onTick(2, 94.0);

        assertTrue(exit.isPresent());
        assertEquals(106.0, exit.get().entryPrice(), "entry took the gapped tick price, not the 100 level");
    }

    @Test
    void longProtectiveStopExitsAtTheStopLevelOnAContinuousCross() {
        BreakoutPositionManager m = new BreakoutPositionManager(1.0);
        m.onBarClose(longRegime(100.0, 90.0, 5.0));
        m.onTick(1, 100.0);

        m.onBarClose(longRegime(100.0, 90.0, 5.0));
        assertTrue(m.onTick(2, 96.0).isEmpty(), "96 is above the 95 stop");
        Optional<Trade> exit = m.onTick(3, 94.0);

        assertTrue(exit.isPresent());
        Trade t = exit.get();
        assertTrue(t.isLong());
        assertEquals(100.0, t.entryPrice());
        assertEquals(95.0, t.exitPrice(), "continuous cross fills at the 95 stop level, not the 94 overshoot tick");
        assertEquals(Trade.ExitReason.STOP, t.reason());
        assertEquals(Position.FLAT, m.position());
    }

    @Test
    void shortRegimeEntersOnTheBreakdownAndStopsOutAbove() {
        BreakoutPositionManager m = new BreakoutPositionManager(1.0);
        m.onBarClose(shortRegime(110.0, 100.0, 5.0));
        m.onTick(1, 99.0);
        assertEquals(Position.SHORT, m.position());

        m.onBarClose(shortRegime(110.0, 100.0, 5.0));
        Optional<Trade> exit = m.onTick(2, 106.0);

        assertTrue(exit.isPresent());
        assertFalse(exit.get().isLong());
        assertEquals(99.0, exit.get().entryPrice());
        assertEquals(105.0, exit.get().exitPrice(), "short stop fills at its 105 level on a continuous cross");
        assertEquals(Position.FLAT, m.position());
    }

    @Test
    void noEntryIsArmedWhileEntriesAreBlocked() {
        BreakoutPositionManager m = new BreakoutPositionManager(1.0);
        m.onBarClose(new Plan(true, 100.0, 90.0, 5.0, false));

        assertTrue(m.onTick(1, 105.0).isEmpty());
        assertEquals(Position.FLAT, m.position());
    }

    @Test
    void longReversesToShortOnTheOppositeBreakoutAtTheLevel() {
        BreakoutPositionManager m = new BreakoutPositionManager(1.0);
        m.onBarClose(longRegime(100.0, 95.0, 10.0));
        m.onTick(1, 100.0);

        m.onBarClose(shortRegime(100.0, 95.0, 10.0));
        Optional<Trade> closed = m.onTick(2, 94.0);

        assertTrue(closed.isPresent());
        Trade t = closed.get();
        assertTrue(t.isLong());
        assertEquals(100.0, t.entryPrice());
        assertEquals(95.0, t.exitPrice(), "reverse fills at the 95 short level on a continuous cross");
        assertEquals(Trade.ExitReason.REVERSE, t.reason());
        assertEquals(Position.SHORT, m.position(), "the reverse opened a short at the same level");
    }

    @Test
    void whenBothStopAndReverseTriggerOnOneTickTheCloserLevelWins() {
        BreakoutPositionManager m = new BreakoutPositionManager(1.0);
        m.onBarClose(longRegime(100.0, 90.0, 5.0));
        m.onTick(1, 100.0);

        m.onBarClose(shortRegime(100.0, 90.0, 5.0));
        Optional<Trade> closed = m.onTick(2, 88.0);

        assertTrue(closed.isPresent());
        assertEquals(Trade.ExitReason.STOP, closed.get().reason(), "stop at 95 is reached before reverse at 90");
        assertEquals(Position.FLAT, m.position());
    }

    @Test
    void reverseIsNotArmedWhileEntriesAreBlocked() {
        BreakoutPositionManager m = new BreakoutPositionManager(1.0);
        m.onBarClose(longRegime(100.0, 95.0, 10.0));
        m.onTick(1, 100.0);

        m.onBarClose(new Plan(false, 100.0, 95.0, 10.0, false));
        assertTrue(m.onTick(2, 94.0).isEmpty(), "no reverse armed; 94 is above the 90 protective stop");
        assertEquals(Position.LONG, m.position());

        Optional<Trade> closed = m.onTick(3, 89.0);
        assertTrue(closed.isPresent());
        assertEquals(Trade.ExitReason.STOP, closed.get().reason());
    }

    @Test
    void protectiveStopTrailsWithTheCurrentAtr() {
        BreakoutPositionManager m = new BreakoutPositionManager(1.0);
        m.onBarClose(longRegime(100.0, 90.0, 5.0));
        m.onTick(1, 100.0);

        m.onBarClose(longRegime(100.0, 90.0, 10.0));
        assertTrue(m.onTick(2, 91.0).isEmpty(), "stop moved to 90 (100 - atr 10), 91 does not hit it");
        assertTrue(m.onTick(3, 89.0).isPresent());
    }
}
