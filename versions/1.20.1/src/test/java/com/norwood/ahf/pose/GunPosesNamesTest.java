package com.norwood.ahf.pose;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GunPosesNamesTest {
    @Test
    void mirrorFallsBackToTheRightShoulderClip() {
        assertEquals("walk_upper", GunPoses.fallback("walk_upper" + GunPoses.MIRROR));
        assertEquals("crouch_aim_fire_upper", GunPoses.fallback("crouch_aim_fire_upper" + GunPoses.MIRROR));
    }

    @Test
    void directedCrawlFallsBackToLieMove() {
        for (String d : new String[]{"_back", "_left", "_right"}) {
            assertEquals("lie_move", GunPoses.fallback("lie_move" + d));
            assertTrue(GunPoses.phased("lie_move" + d));
        }
    }
}
