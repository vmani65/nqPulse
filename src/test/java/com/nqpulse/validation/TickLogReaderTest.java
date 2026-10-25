package com.nqpulse.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TickLogReaderTest {

    private static final String HEADER =
            "rowtype,seq,wall_datenum,wall_timenum,perfms,barcount"
            + ",bar,datetime,date,timenum"
            + ",open,high,low,close,volume"
            + ",bars_so_far_today,startbar,today_volume,average,vwap,newday,yvwap,newmonth"
            + ",istate,iPRBATR,iHBarIdx,iHATR,iHLR,iHDateNum,iHTimeNum,iHOpen,iHHigh,iHLow,iHClose,iHVol"
            + ",len,lvwap,atrIntraday,ATR14"
            + ",_h4_exp,_l4_exp,h_hour,l_hour,diff_hour,mid_hour,pct_hour,flag"
            + ",upper,lower"
            + ",iBuy,iShort,iBuyPos,iShortPos,iBuy2,iShort2,iBuy2High,iShort2Low"
            + ",avoid_opening_vol"
            + ",Buy_s1,Short_s1,Sell_s1,Cover_s1"
            + ",StopLong,StopShort,BuyRef_forStop,ShortRef_forStop"
            + ",Sell_s2,Cover_s2,Buy_s3,Sell_s3,Short_s3,Cover_s3"
            + ",BuyPrice,ShortPrice,SellPrice,CoverPrice"
            + ",Buy_final,Sell_final,Short_final,Cover_final"
            + ",PosLong,PosShort,flipShortToLong,flipLongToShort";

    /** A data row whose named columns all carry recognisable values; only the fields the reader keeps matter. */
    private static String row(String rowtype, long seq, long barCount, String datetime) {
        StringBuilder sb = new StringBuilder();
        sb.append(rowtype).append(',').append(seq).append(",1260702,120000,42,").append(barCount)
                .append(",100,").append(datetime).append(",1240516,93000");
        int remaining = HEADER.split(",", -1).length - 10;
        for (int i = 0; i < remaining; i++) {
            sb.append(',').append(i == 4 ? "-10000000000" : String.valueOf(i + 1));
        }
        return sb.toString();
    }

    @Test
    void readsSnapshotsAndAppliesSessionNoiseFilters(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("tick.log");
        Files.write(file, List.of(
                HEADER,
                row("T", 1, 50, "16-May-24 09:30:00 AM"),
                row("T", 2, 32000, "16-May-24 09:30:00 AM"),
                HEADER,
                row("F", 3, 32000, "16-May-24 09:30:00 AM"),
                row("T", 4, 32000, "16-May-24 09:32:07 AM")));

        List<TickLogReader.TickRow> rows = TickLogReader.read(file, 2000);

        assertEquals(2, rows.size(), "low-barcount and off-grid rows are dropped; repeated header skipped");
        long expected = ZonedDateTime.of(2024, 5, 16, 9, 30, 0, 0, ZoneId.of("Asia/Kolkata")).toEpochSecond();
        assertFalse(rows.get(0).isFinal());
        assertEquals(2, rows.get(0).seq());
        assertEquals(expected, rows.get(0).timeSec());
        assertTrue(rows.get(1).isFinal());
        assertEquals(1.0, rows.get(0).cols().get("open"), "open is the first filler column after the prefix");
        assertTrue(rows.get(0).cols().containsKey("iPRBATR"));
    }

    @Test
    void nullSentinelBecomesNaN(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("tick.log");
        Files.write(file, List.of(HEADER, row("T", 1, 32000, "16-May-24 09:30:00 AM")));

        TickLogReader.TickRow r = TickLogReader.read(file, 2000).get(0);

        assertTrue(r.cols().values().stream().anyMatch(v -> Double.isNaN(v)),
                "the -1e10 sentinel column must surface as NaN");
    }
}
