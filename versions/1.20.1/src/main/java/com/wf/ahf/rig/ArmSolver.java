package com.wf.ahf.rig;

import net.minecraft.util.Mth;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Two-bone arm solve to a hand target: the drawn third-person arm and the server rig run this one solve. Model space,
 * blocks ({@code +Y} down, {@code -Z} forward). Instance = scratch: one thread.
 */
public final class ArmSolver {
    private static final float REACH_EPSILON = 1e-4F;
    private static final float MAX_REACH_FRACTION = 0.97F;
    private static final Vector3fc UNIT_Y = new Vector3f(0, 1, 0);

    /** Arm cube landmarks, part px: centre x / z, shoulder top, elbow = cube centre (body joint), wrist = fist end. */
    public record Landmarks(float centerX, float centerZ, float shoulderY, float elbowY, float wristY) {
        /** Vanilla player arm cube ({@code PlayerModel.createMesh}). */
        public static Landmarks vanilla(boolean left, boolean slim) {
            float w = slim ? 3 : 4;
            return new Landmarks((left ? -1 : 1 - w) + w / 2, 0, -2, 4, 10);
        }
    }

    private final Vector3f shoulder = new Vector3f();
    private final Vector3f pu = new Vector3f();
    private final Vector3f pl = new Vector3f();
    private final Vector3f d1 = new Vector3f();
    private final Vector3f d2 = new Vector3f();
    private final Vector3f dir = new Vector3f();
    private final Vector3f perp = new Vector3f();
    private final Vector3f e = new Vector3f();
    private final Vector3f solvedHand = new Vector3f();
    private final Vector3f t = new Vector3f();
    private final Quaternionf q = new Quaternionf();
    private final Matrix3f r = new Matrix3f();
    private final Matrix3f qm = new Matrix3f();

    private static final float ELBOW_OUT = 0.6F;
    /** Soft shoulder: socket slack radius, blocks (1.5 px). */
    public static final float DETACH = 1.5F / 16F;

    /**
     * Target allowance past full reach for a wanted overshoot {@code excess} (blocks): spring toward the socket,
     * {@code < DETACH}. Placement (gun seat) bounds goals by this; {@link #solve} then lands exactly.
     */
    public static float slack(float excess) {
        return excess <= 0 ? 0 : DETACH * (1 - (float) Math.exp(-excess / DETACH));
    }

    /**
     * Elbow pole of a hanging arm: world down ({@code down}, model space) + outward (right arm at model {@code -X}),
     * turned into the solve frame by {@code toSolve}. Drawn arms + server rig share it.
     */
    public static Vector3f hangPole(Vector3fc down, boolean left, Matrix4fc toSolve, Vector3f out) {
        return toSolve.transformDirection(out.set(down).normalize().add(left ? ELBOW_OUT : -ELBOW_OUT, 0, 0));
    }

    /**
     * Arm part pivot {@code (x, y, z)} px -> joint frames {@code upper} (origin part pivot; target past full reach =>
     * shoulder slides toward it <= {@link #DETACH}), {@code lower} (origin elbow) reaching {@code target}; elbow on
     * {@code pole}'s side of the shoulder -> hand line. Frames built from the solved triangle alone: hinge axis = part
     * x = triangle normal, forearm flexes toward part {@code -z}. Incoming arm rotation carried no further: twist inherited from a clip turned the forearm
     * through the upper arm when the clip pole crossed the line (support hand flipping while walking).
     */
    public void solve(float x, float y, float z, Landmarks lm, Vector3fc target, Vector3fc pole, Matrix4f upper,
                      Matrix4f lower) {
        shoulder.set(x / 16F, y / 16F, z / 16F);
        d1.set(lm.centerX() / 16F, lm.elbowY() / 16F, lm.centerZ() / 16F);
        float l1 = d1.length(), l2 = (lm.wristY() - lm.elbowY()) / 16F;
        target.sub(shoulder, dir);
        float d = dir.length();
        if (d < 1e-6F) {
            dir.set(0, 1, 0);
        } else {
            dir.div(d);
        }
        float minimumReach = Math.abs(l1 - l2) + REACH_EPSILON, reach = (l1 + l2) * MAX_REACH_FRACTION;
        if (d > reach) {
            float s = Math.min(d - reach, DETACH);
            shoulder.fma(s, dir);
            d -= s;
        }
        d = Math.max(minimumReach, Math.min(d, reach));
        perp.set(pole).fma(-pole.dot(dir), dir);
        if (perp.lengthSquared() < 1e-12F) {
            perp.set(dir.y, -dir.x, 0);
        }
        perp.normalize();
        float a = (l1 * l1 - l2 * l2 + d * d) / (2 * d);
        float h = (float) Math.sqrt(Math.max(l1 * l1 - a * a, 0));
        e.set(shoulder).fma(a, dir).fma(h, perp);
        solvedHand.set(shoulder).fma(d, dir);
        dir.cross(perp, pu).normalize();
        e.sub(shoulder, t).normalize();
        pu.cross(t, pl);
        // pivot -> elbow is off the part y by the cube centre x
        r.set(pu, t, pl).rotate(q.rotationTo(d1.normalize(), UNIT_Y));
        upper.identity().set3x3(r).setTranslation(shoulder);
        solvedHand.sub(e, t).normalize();
        pu.cross(t, pl);
        lower.identity().set3x3(r.set(pu, t, pl)).setTranslation(e);
    }

    /** Joint frames of {@link #solve} -> arm part space (part px -> model blocks). */
    public static void partFrames(Landmarks lm, Matrix4fc upper, Matrix4fc lower, Matrix4f upperPart,
                                  Matrix4f lowerPart) {
        upperPart.set(upper);
        lowerPart.set(lower).translate(-lm.centerX() / 16F, -lm.elbowY() / 16F, -lm.centerZ() / 16F);
    }

    /**
     * {@code upper}, {@code lower}: joint globals, rewritten; rest hand fixes segment lengths. Returns the reached wrist
     * (scratch).
     */
    public Vector3f twoBone(Matrix4f upper, Matrix4f lower, Vector3fc rest, Vector3fc target, Vector3fc root,
                            Vector3fc poleDir) {
        upper.getTranslation(pu);
        lower.getTranslation(pl);
        pl.sub(pu, d1);
        rest.sub(pl, d2);
        float l1 = d1.length(), l2 = d2.length();
        target.sub(root, dir);
        float d = dir.length();
        if (l1 < 1e-6F || l2 < 1e-6F || d < 1e-6F) {
            return solvedHand.set(target);
        }
        dir.div(d);
        float minimumReach = Math.abs(l1 - l2) + REACH_EPSILON;
        float maximumReach = Math.max(minimumReach, (l1 + l2) * MAX_REACH_FRACTION);
        d = Mth.clamp(d, minimumReach, maximumReach);
        solvedHand.set(root).fma(d, dir);
        float a = (l1 * l1 - l2 * l2 + d * d) / (2 * d);
        float h = (float) Math.sqrt(Math.max(l1 * l1 - a * a, 0));
        perp.set(poleDir).fma(-poleDir.dot(dir), dir);
        if (perp.lengthSquared() < 1e-12F) {
            perp.set(dir.y, -dir.x, 0);
        }
        perp.normalize();
        e.set(root).fma(a, dir).fma(h, perp);

        upper.get3x3(r);
        q.rotationTo(d1.div(l1), t.set(e).sub(root).normalize());
        r.mulLocal(qm.set(q));
        upper.set3x3(r).setTranslation(root);

        // Forearm inherits the upper bone's swing (twist continuous across the elbow), then bends minimally.
        lower.get3x3(r);
        r.mulLocal(qm);
        q.transform(d2.div(l2));
        q.rotationTo(d2, t.set(solvedHand).sub(e).normalize());
        r.mulLocal(qm.set(q));
        lower.set3x3(r).setTranslation(e);
        return solvedHand;
    }
}
