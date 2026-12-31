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

    /** Leg end in the whole-player frame, blocks. */
    private static double[] sole(double[] v, double[] whole) {
        double[] a = ankle(v), r = PoseMath.matrix(whole);
        double[] p = {-FootIk.PX * a[0], FootIk.PX * (FootIk.REST_SOLE - a[1]) - FootIk.PIVOT_Y, FootIk.PX * a[2]};
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            out[i] = whole[i] + r[i * 3] * p[0] + r[i * 3 + 1] * p[1] + r[i * 3 + 2] * p[2];
        }
        out[1] += FootIk.PIVOT_Y;
        return out;
    }

    @Test
    void reachPutsBothSolesOnTheirSpotsUnderALeaningBody() {
        double[] whole = new double[PoseClip.CHANNELS];
        whole[3] = 0.2;
        whole[4] = -0.3;
        whole[5] = -0.15;
        double[] right = leg(12.0, -0.8, 1.2), left = leg(12.0, 0.5, 0.0);
        left[0] = 1.9;
        double[] torso = new double[PoseClip.CHANNELS];
        double[][] soles = {{0.15, 0.0, -0.36}, {-0.2, 0.1, 0.25}};
        FootIk.reach(new double[][]{right, left}, soles, 1.0, new double[][]{torso}, whole);
        double[][] at = {sole(right, whole), sole(left, whole)};
        for (int i = 0; i < 2; i++) {
            assertEquals(soles[i][0], at[i][0], 0.03);
            assertEquals(soles[i][2], at[i][2], 0.03);
            // Low edge of a tilted sole, not its centre.
            assertEquals(soles[i][1] + 0.05, at[i][1], 0.06);
        }
        assertEquals(right[1] - 12.0, torso[1], 1e-9);
    }

    @Test
    void reachPastTheLegDropsTheBodyNoFurtherThanTheLimit() {
        double[] right = leg(12.0, 0.0, 0.0), torso = new double[PoseClip.CHANNELS];
        FootIk.reach(new double[][]{right}, new double[][]{{0.1, 0.0, -2.0}}, 1.0, new double[][]{torso},
                new double[PoseClip.CHANNELS]);
        assertTrue(torso[1] > 0 && torso[1] <= FootIk.MAX_DROP + 1e-9, "dropped " + torso[1]);
    }

    @Test
    void noWeightLeavesThePose() {
        double[] v = leg(12.0, -0.4, 0.5);
        double[] before = ankle(v);
        FootIk.reach(new double[][]{v}, new double[][]{{0.3, 0.2, 0.3}}, 0.0, new double[0][], new double[PoseClip.CHANNELS]);
        assertArrayEquals(before, ankle(v), 1e-6);
    }
}
