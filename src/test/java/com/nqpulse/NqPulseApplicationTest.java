package com.nqpulse;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.TimeZone;
import org.junit.jupiter.api.Test;

class NqPulseApplicationTest {

    @Test
    void forcesIstAsTheJvmDefaultTimeZone() {
        TimeZone original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));

            new NqPulseApplication().forceIstDefaultTimeZone();

            assertEquals("Asia/Kolkata", TimeZone.getDefault().getID());
            assertEquals("Asia/Kolkata", System.getProperty("user.timezone"));
        } finally {
            TimeZone.setDefault(original);
        }
    }
}
