package com.nqpulse.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

class TradeComparisonTest {

    @Test
    void countsMatchesLevelAgreementMissesAndExtras() {
        List<AmiTrade> reference = List.of(
                new AmiTrade(true, 1000, 100.0, 2000, 101.0),
                new AmiTrade(false, 3000, 200.0, 4000, 199.0));
        List<AmiTrade> ours = List.of(
                new AmiTrade(true, 1000, 100.5, 2000, Double.NaN),
                new AmiTrade(true, 9000, 300.0, 9100, Double.NaN));

        TradeComparison.Report r = TradeComparison.compare(reference, ours, 0L, 1.0);

        assertEquals(2, r.referenceCount());
        assertEquals(2, r.ourCount());
        assertEquals(1, r.matchedEntries());
        assertEquals(1, r.levelMatches());
        assertEquals(1, r.exitMatches());
        assertEquals(1, r.missed());
        assertEquals(1, r.extra());
    }

    @Test
    void aLevelOutsideTheToleranceStillMatchesTheEntryButNotTheLevel() {
        List<AmiTrade> reference = List.of(new AmiTrade(true, 1000, 100.0, 2000, 101.0));
        List<AmiTrade> ours = List.of(new AmiTrade(true, 1000, 105.0, 2500, Double.NaN));

        TradeComparison.Report r = TradeComparison.compare(reference, ours, 0L, 1.0);

        assertEquals(1, r.matchedEntries());
        assertEquals(0, r.levelMatches());
        assertEquals(0, r.exitMatches());
    }
}
