package com.wf.ahf.pose;

/**
 * Foot plant over the posed legs (every layer + stance applied), render + rig: a foot near the floor goes onto it,
 * leg re-solved hip -> knee -> ankle. Model px ({@code +y} down), leg = thigh + shin of {@link #SEGMENT}, no foot:
 * shin end = sole. Hip height stays the pose's (kneel depth is the pose's intent).
 */
public final class FootIk {

    /** Thigh / shin, px. */
    static final double SEGMENT = 6.0;
    /** Sole half width, px. */
    static final double SOLE = 2.0;
    /** Sole centre height (blocks): planted below [0], free past [1]. */
    static final double[] PLANT_HEIGHT = {0.05, 0.14};
    /** Shin off vertical (rad): planted below [0], free past [1] (kneeling shin lies on the floor). */
    static final double[] PLANT_TILT = {Math.toRadians(50.0), Math.toRadians(70.0)};
    /** Share of the leg length a planted leg may reach. */
    static final double REACH = 0.995;
    /** Blocks per model px (player model scale 0.9375). */
    static final double PX = 0.9375 / 16.0;
    /** Whole-body pivot ({@code StancePose.PIVOT_Y}), sole plane of the rest pose: entity blocks. */
    static final double PIVOT_Y = 0.7, REST_SOLE = 24.016;

    private FootIk() {
    }

    /**
     * @param legs  right, left leg channels ({@link PoseClip#CHANNELS}), in place
     * @param whole whole-player channels (blocks / rad about {@link #PIVOT_Y}; entity render frame)
     * @param floor floor height in that frame, blocks (vanilla crouch render offset)
     */
    public static void plant(double[][] legs, double[] whole, double floor) {
        // height(p) = h0 + n . p; entity = T + C + Rw (S p - C), S p = (-k x, k (REST_SOLE - y), k z)
        double[] rw = PoseMath.matrix(whole);
        double[] n = {-PX * rw[3], -PX * rw[4], PX * rw[5]};
        double h0 = whole[1] + PIVOT_Y + rw[4] * (PX * REST_SOLE - PIVOT_Y) - floor;
        for (double[] v : legs) {
            plant(v, n, h0);
        }
    }

    private static void plant(double[] v, double[] n, double h0) {
        double[] r = PoseMath.matrix(v);
        double[] hip = {v[0], v[1], v[2]};
        double[] thigh = {r[1], r[4], r[7]};
        // shin = R Rb y, Rb about (cos a, 0, -sin a)
        double a = v[PoseClip.BEND_AXIS], b = v[PoseClip.BEND];
        double[] local = {Math.sin(a) * Math.sin(b), Math.cos(b), Math.cos(a) * Math.sin(b)};
        double[] shin = mul(r, local);
        double[] knee = add(hip, thigh, SEGMENT);
        double[] ankle = add(knee, shin, SEGMENT);
        double height = h0 + dot(n, ankle);
        double tilt = Math.acos(clamp(-dot(n, shin) / PX));
        double w = smooth((PLANT_HEIGHT[1] - height) / (PLANT_HEIGHT[1] - PLANT_HEIGHT[0]))
                * smooth((PLANT_TILT[1] - tilt) / (PLANT_TILT[1] - PLANT_TILT[0]));
        if (w <= 1e-3) {
            return;
        }
        // knee: the pose's side of the hip -> ankle line
        double[] pole = sub(knee, hip);
        double dip = 0.0;
        for (int pass = 0; pass < 2; pass++) {
            // sole centre onto the floor (tilted sole: its low edge), hip -> ankle within reach
            double[] line = sub(add(ankle, n, -w * (height - dip) / (PX * PX)), hip);
            double len = norm(line);
            double max = 2.0 * SEGMENT * REACH;
            if (len > max) {
                line = scale(line, max / len);
                len = max;
            }
            double[] side = add(pole, line, -dot(pole, line) / (len * len));
            double sn = norm(side);
            if (sn < 1e-6) {
                side = add(new double[]{0, 0, -1}, line, line[2] / (len * len));
                sn = norm(side);
            }
            double rise = Math.sqrt(Math.max(SEGMENT * SEGMENT - len * len / 4.0, 0.0));
            double[] k2 = add(add(hip, line, 0.5), side, rise / sn);
            double[] t2 = scale(sub(k2, hip), 1.0 / SEGMENT);
            double[] s2 = scale(sub(add(hip, line, 1.0), k2), 1.0 / SEGMENT);
            // minimal turn thigh -> t2 keeps the leg's twist
            double[] r2 = mulM(turn(thigh, t2), r);
            double[] sl = mulT(r2, s2);
            PoseMath.euler(r2, v);
            v[PoseClip.BEND] = Math.acos(clamp(sl[1]));
            v[PoseClip.BEND_AXIS] = Math.hypot(sl[0], sl[2]) < 1e-9 ? a : Math.atan2(sl[0], sl[2]);
            double up = dot(n, s2) / PX;
            dip = SOLE * PX * Math.sqrt(Math.max(1.0 - up * up, 0.0));
        }
    }

    /** Row-major rotation taking unit {@code from} onto unit {@code to} about their normal. */
    private static double[] turn(double[] from, double[] to) {
        double[] x = {from[1] * to[2] - from[2] * to[1], from[2] * to[0] - from[0] * to[2],
                from[0] * to[1] - from[1] * to[0]};
        double c = dot(from, to), s = norm(x);
        if (s < 1e-9) {
            return new double[]{1, 0, 0, 0, 1, 0, 0, 0, 1};
        }
        x = scale(x, 1.0 / s);
        double t = 1.0 - c;
        return new double[]{
                c + x[0] * x[0] * t, x[0] * x[1] * t - x[2] * s, x[0] * x[2] * t + x[1] * s,
                x[1] * x[0] * t + x[2] * s, c + x[1] * x[1] * t, x[1] * x[2] * t - x[0] * s,
                x[2] * x[0] * t - x[1] * s, x[2] * x[1] * t + x[0] * s, c + x[2] * x[2] * t};
    }

    private static double[] mul(double[] m, double[] p) {
        return new double[]{m[0] * p[0] + m[1] * p[1] + m[2] * p[2], m[3] * p[0] + m[4] * p[1] + m[5] * p[2],
                m[6] * p[0] + m[7] * p[1] + m[8] * p[2]};
    }

    /** {@code m^T p}. */
    private static double[] mulT(double[] m, double[] p) {
        return new double[]{m[0] * p[0] + m[3] * p[1] + m[6] * p[2], m[1] * p[0] + m[4] * p[1] + m[7] * p[2],
                m[2] * p[0] + m[5] * p[1] + m[8] * p[2]};
    }

    private static double[] mulM(double[] a, double[] b) {
        double[] o = new double[9];
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                o[i * 3 + j] = a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j];
            }
        }
        return o;
    }

    private static double[] add(double[] p, double[] d, double k) {
        return new double[]{p[0] + d[0] * k, p[1] + d[1] * k, p[2] + d[2] * k};
    }

    private static double[] sub(double[] p, double[] q) {
        return new double[]{p[0] - q[0], p[1] - q[1], p[2] - q[2]};
    }

    private static double[] scale(double[] p, double k) {
        return new double[]{p[0] * k, p[1] * k, p[2] * k};
    }

    private static double dot(double[] p, double[] q) {
        return p[0] * q[0] + p[1] * q[1] + p[2] * q[2];
    }

    private static double norm(double[] p) {
        return Math.sqrt(dot(p, p));
    }

    private static double clamp(double x) {
        return Math.max(-1.0, Math.min(1.0, x));
    }

    private static double smooth(double t) {
        t = Math.max(0.0, Math.min(1.0, t));
        return t * t * (3.0 - 2.0 * t);
    }
}
