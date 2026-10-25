package com.nqpulse.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SignalListenerTest {

    @Test
    void formatsSignalWithIstTimeSymbolTypeAndPrice() {
        assertEquals("SIGNAL  1970-01-01 05:30:00 IST  NIFTY BUY @ 100.00",
                SignalListener.format(new Signal(0L, "NIFTY", "BUY", 100.0)));
    }
}
