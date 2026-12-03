package com.norwood.ahf.stance;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ShoulderTest {

    private static void ease(StanceState s, int ticks) {
        for (int i = 0; i < ticks; i++) {
            s.ease(StanceLogic.LEAN_RATE, StanceLogic.ADS_RATE, StanceLogic.STEP_RATE, StanceLogic.SIDE_RATE);
        }
    }

    @Test
    void leftStepSwapsOverEightTicksAndBack() {
        StanceState s = new StanceState();
        s.side = -1;
        ease(s, 4);
        assertEquals(0.5F, s.shoulder(1.0F), 1e-6);
        ease(s, 4);
        assertEquals(1.0F, s.shoulder(1.0F));
        s.side = 0;
        ease(s, 8);
        assertEquals(0.0F, s.shoulder(1.0F));
    }

    @Test
    void leanKeepsTheRightShoulder() {
        StanceState s = new StanceState();
        for (float lean : new float[]{-1.0F, 1.0F}) {
            s.leanTarget = lean;
            ease(s, 10);
            assertEquals(0.0F, s.shoulder(1.0F));
        }
    }
}
