package com.nqpulse.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Map;

import org.junit.jupiter.api.Test;

class AmiBarLogReaderTest {

    private static final String HEADER =
            "bar,datetime,date,timenum,open,high,low,close,volume,bars_so_far_today,startbar,today_volume,"
            + "average,vwap,newday,yvwap,newmonth,istate,iPRBATR,iHBarIdx,iHATR,iHLR,iHDateNum,iHTimeNum,"
            + "iHOpen,iHHigh,iHLow,iHClose,iHVol,len,lvwap,atrIntraday,ATR14,_h4_exp,_l4_exp,h_hour,l_hour,"
            + "diff_hour,mid_hour,pct_hour,flag,upper,lower,iBuy,iShort,iBuyPos,iShortPos,iBuy2,iShort2,"
            + "iBuy2High,iShort2Low,avoid_opening_vol,Buy_s1,Short_s1,Sell_s1,Cover_s1,StopLong,StopShort,"
            + "BuyRef_forStop,ShortRef_forStop,Sell_s2,Cover_s2,Buy_s3,Sell_s3,Short_s3,Cover_s3,BuyPrice,"
            + "ShortPrice,SellPrice,CoverPrice,Buy_final,Sell_final,Short_final,Cover_final,PosLong,PosShort,"
            + "flipShortToLong,flipLongToShort";

    @Test
    void mapsTheNullSentinelToNaN() {
        assertTrue(Double.isNaN(AmiBarLogReader.value("-10000000000")));
        assertTrue(Double.isNaN(AmiBarLogReader.value("-10000000000.000000")));
        assertEquals(-1.0, AmiBarLogReader.value("-1"));
        assertEquals(10892.299805, AmiBarLogReader.value("10892.299805"), 1e-9);
    }

    @Test
    void headerIndexLocatesNeededColumnsByName() {
        Map<String, Integer> index = AmiBarLogReader.headerIndex(HEADER);
        assertEquals(1, index.get("datetime"));
        assertEquals(4, index.get("open"));
        assertEquals(13, index.get("vwap"));
        assertEquals(17, index.get("istate"));
        assertEquals(70, index.get("Buy_final"));
    }

    @Test
    void parsesDatetimeAsIstAndPullsNeededColumns() {
        Map<String, Integer> index = AmiBarLogReader.headerIndex(HEADER);
        String row =
                "0,01-Jan-19 09:15:00 AM,1190101,91500,10909.9502,10929.9004,10864.0000,10883.0000,731325,"
                + "-10000000000,0,1.0000,10892.299805,0.000000,-10000000000,-10000000000.000000,-10000000000,"
                + "-1,-10000000000.000000,25874,-10000000000.000000,-10000000000.000000,1190101,91500,"
                + "10909.9502,10929.9004,10864.0000,10883.0000,731325,110,-10000000000.000000,"
                + "-10000000000.000000,-10000000000.000000,4.0000,4.0000,4.0000,4.0000,0.000000,4.000000,"
                + "0.00000000,1,-10000000000.0000,-10000000000.0000,-10000000000,-10000000000,-10000000000,"
                + "-10000000000,0,0,-10000000000.0000,-10000000000.0000,1,0,0,0,0,-10000000000,-10000000000,"
                + "-10000000000.0000,-10000000000.0000,0,0,0,0,0,0,-10000000000.0000,-10000000000.0000,"
                + "-10000000000.0000,-10000000000.0000,0,0,0,0,0,0,0,0";

        AmiBarLogReader.Row parsed = AmiBarLogReader.parse(row, index);

        long expectedSec = ZonedDateTime.of(2019, 1, 1, 9, 15, 0, 0, ZoneId.of("Asia/Kolkata")).toEpochSecond();
        assertEquals(expectedSec, parsed.timeSec());
        assertEquals(10909.9502, parsed.cols().get("open"), 1e-9);
        assertEquals(731325.0, parsed.cols().get("volume"), 1e-9);
        assertEquals(-1.0, parsed.cols().get("istate"), 1e-9);
        assertEquals(110.0, parsed.cols().get("len"), 1e-9);
        assertTrue(Double.isNaN(parsed.cols().get("lvwap")));
        assertTrue(Double.isNaN(parsed.cols().get("yvwap")));
        assertEquals(0.0, parsed.cols().get("pct_hour"), 1e-9);
    }
}
