package com.wf.ahf.pose;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FootIkTest {

    private static double[] leg(double y, double pitch, double bend) {
        double[] v = new double[PoseClip.CHANNELS];
        v[0] = -1.9;
        v[1] = y;
        v[2] = 0.1;
        v[3] = pitch;
        v[PoseClip.BEND] = bend;
        return v;
    }

    /** Sole centre, model px. */
    private static double[] ankle(double[] v) {
        double[] r = PoseMath.matrix(v);
        double a = v[PoseClip.BEND_AXIS], b = v[PoseClip.BEND];
        double[] s = {Math.sin(a) * Math.sin(b), Math.cos(b), Math.cos(a) * Math.sin(b)};
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            out[i] = v[i] + FootIk.SEGMENT * (r[i * 3 + 1] + r[i * 3] * s[0] + r[i * 3 + 1] * s[1] + r[i * 3 + 2] * s[2]);
        }
        return out;
    }

    /** Sole's low edge, blocks above the floor; whole-body transform identity. */
    private static double height(double[] v) {
        double[] r = PoseMath.matrix(v);
        double a = v[PoseClip.BEND_AXIS], b = v[PoseClip.BEND];
        double down = r[3] * Math.sin(a) * Math.sin(b) + r[4] * Math.cos(b) + r[5] * Math.cos(a) * Math.sin(b);
        return FootIk.PX * (FootIk.REST_SOLE - ankle(v)[1] - FootIk.SOLE * Math.sqrt(Math.max(1.0 - down * down, 0.0)));
    }

    @Test
    void hoveringFootComesDownUnderItsOwnSpot() {
        double[] v = leg(12.0, -0.3, 0.6);
        double[] before = ankle(v);
        FootIk.plant(new double[][]{v}, new double[0][], new double[PoseClip.CHANNELS], 0.0);
        double[] after = ankle(v);
        assertEquals(0.0, height(v), 0.02);
        assertEquals(before[0], after[0], 0.05);
        assertEquals(before[2], after[2], 0.05);
        assertEquals(12.0, v[1]);
    }

    @Test
    void sunkFootComesUp() {
        double[] v = leg(13.5, 0.0, 0.0);
        assertTrue(height(v) < -0.05);
        FootIk.plant(new double[][]{v}, new double[0][], new double[PoseClip.CHANNELS], 0.0);
        assertEquals(0.0, height(v), 0.02);
    }

    @Test
    void liftedFootAndLyingShinStayThePose() {
        double[] swing = leg(12.0, -1.0, 1.4);
        double[] kneel = leg(18.0, 0.0, Math.PI / 2);
        double[] s0 = swing.clone(), k0 = kneel.clone();
        FootIk.plant(new double[][]{swing, kneel}, new double[0][], new double[PoseClip.CHANNELS], 0.0);
        assertArrayEquals(s0, swing);
        assertArrayEquals(k0, kneel);
    }

    @Test
    void sideStepDropsTheBodyNotTheStraightLeg() {
        double[] under = leg(12.0, 0.0, 0.2);
        double[] out = leg(12.0, 0.0, 0.2);
        out[0] = 1.9;
        out[5] = 0.7;
        double[] torso = new double[PoseClip.CHANNELS];
        assertTrue(height(out) > 0.05);
        FootIk.plant(new double[][]{under, out}, new double[][]{torso}, new double[PoseClip.CHANNELS], 0.0);
        assertEquals(0.0, height(under), 0.02);
        assertEquals(0.0, height(out), FootIk.PX * (FootIk.HOVER + FootIk.RAMP));
        assertTrue(torso[1] > 0.5);
        assertEquals(12.0 + torso[1], out[1], 1e-9);
        assertTrue(out[PoseClip.BEND] < 0.25);
        assertTrue(under[PoseClip.BEND] > 0.5);
    }

    @Test
    void crouchFloorIsTheRenderOffset() {
        double[] v = leg(12.0, 0.0, 0.0);
        FootIk.plant(new double[][]{v}, new double[0][], new double[PoseClip.CHANNELS], 0.125);
        assertEquals(0.125, height(v), 0.02);
    }
}
