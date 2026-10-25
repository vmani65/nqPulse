package com.nqpulse.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

class StagedOptimizeRunnerTest {

    @Test
    void gridParsesMinMaxStepInclusiveOfMax() {
        assertEquals(List.of(4.0, 7.0, 10.0), StagedOptimizeRunner.grid("4:10:3"));
        assertEquals(List.of(15.0, 27.0, 39.0, 51.0), StagedOptimizeRunner.grid("15:51:12"));
        assertEquals(List.of(0.5), StagedOptimizeRunner.grid("0.5:0.5:1"));
    }

    @Test
    void gridSurvivesFloatingPointStepAccumulation() {
        assertEquals(13, StagedOptimizeRunner.grid("0.1:1.3:0.1").size(),
                "0.1 steps must not drop the last value to FP drift");
    }
}
