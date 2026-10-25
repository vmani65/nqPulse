package com.nqpulse.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;

class AmiTradeListReaderTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final double TOL = 1e-9;

    private static long ist(int y, int mo, int d, int h, int mi) {
        return ZonedDateTime.of(y, mo, d, h, mi, 0, 0, IST).toEpochSecond();
    }

    @Test
    void parsesAShortTradeRowWithIstTimestamps() {
        String line = "NIFTY\tShort\t24-Jan-19 09:30:00 AM\t10835\t24-Jan-19 09:45:00 AM\t10859.95"
                + "\t0.23%\t-1903.78\t-2.18%\t65\t87330.09\t-1903.78\t2\t-951.89\t-0.23%\t0.20%\t0/0";

        AmiTrade t = AmiTradeListReader.parse(line);

        assertFalse(t.isLong());
        assertEquals(10835.0, t.entryPrice(), TOL);
        assertEquals(10859.95, t.exitPrice(), TOL);
        assertEquals(ist(2019, 1, 24, 9, 30), t.entrySec());
        assertEquals(ist(2019, 1, 24, 9, 45), t.exitSec());
    }

    @Test
    void parsesAPmTradeTimeCorrectly() {
        String line = "NIFTY\tLong\t24-Jan-19 02:45:00 PM\t10900\t24-Jan-19 03:00:00 PM\t10920"
                + "\t0\t0\t0\t1\t0\t0\t1\t0\t0\t0\t0/0";

        AmiTrade t = AmiTradeListReader.parse(line);

        assertEquals(ist(2019, 1, 24, 14, 45), t.entrySec());
        assertEquals(ist(2019, 1, 24, 15, 0), t.exitSec());
    }

    @Test
    void skipsHeaderAndBlankRows() {
        assertNull(AmiTradeListReader.parse("Symbol\tTrade\tDate\tPrice\tEx. date\tEx. Price"));
        assertNull(AmiTradeListReader.parse(""));
    }
}
