package com.wf.ahf.rig;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.properties.Property;
import com.wf.ahf.config.AhfConfig;
import com.wf.ahf.geometry.Obb;
import com.wf.ahf.hook.AhfHooks;
import com.wf.ahf.part.HitboxPart;
import com.wf.ahf.pose.FootIk;
import com.wf.ahf.pose.GunPoses;
import com.wf.ahf.pose.PoseClip;
import com.wf.ahf.pose.PoseLibrary;
import com.wf.ahf.stance.AhfStance;
import com.wf.ahf.stance.AhfStances;
import com.wf.ahf.stance.Posture;
import com.wf.ahf.stance.Stance;
import com.wf.ahf.stance.StancePose;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3d;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Quaterniond;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector3d;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class HumanoidRig {

    private static final double UNIT = 1.0 / 16.0;
    /** Server + client threads both compute rigs (integrated server). */
    private static final ThreadLocal<ArmSolver> SOLVER = ThreadLocal.withInitial(ArmSolver::new);
    /** Profile {@code textures} value -> slim. */
    private static final Map<String, Boolean> SLIM = new ConcurrentHashMap<>();
    private static final double MODEL_SCALE = 0.9375;
    private static final double Y_SHIFT = 1.501;

    private static final double DEG2RAD = Math.PI / 180.0;
    private static final double LIMB_FREQ = 0.6662;

    private static final double[][] BASE = base();

    private static double[][] base() {
        double[][] b = new double[HitboxPart.VALUES.length][];
        b[HitboxPart.HEAD.ordinal()] = new double[]{-4, -8, -4, 8, 8, 8, 0, 0, 0};
        b[HitboxPart.TORSO.ordinal()] = new double[]{-4, 0, -2, 8, 12, 4, 0, 0, 0};
        b[HitboxPart.LEFT_ARM.ordinal()] = new double[]{-1, -2, -2, 4, 12, 4, 5, 2, 0};
        b[HitboxPart.RIGHT_ARM.ordinal()] = new double[]{-3, -2, -2, 4, 12, 4, -5, 2, 0};
        b[HitboxPart.LEFT_LEG.ordinal()] = new double[]{-2, 0, -2, 4, 12, 4, 1.9, 12, 0};
        b[HitboxPart.RIGHT_LEG.ordinal()] = new double[]{-2, 0, -2, 4, 12, 4, -1.9, 12, 0};
        return b;
    }

    private static final double[][][] POSE_ADJUST = poseAdjust();

    private static double[][][] poseAdjust() {
        return new double[RigTuning.RigPose.VALUES.length][HitboxPart.VALUES.length][RigTuning.FIELDS];
    }

    private static final double[][][][] HAND_ADJUST = handAdjust();

    private static double[][][][] handAdjust() {
        double[][][][] a = new double[RigTuning.RigPose.VALUES.length][RigTuning.HandAction.VALUES.length]
                [HitboxPart.VALUES.length][RigTuning.FIELDS];
        return a;
    }

    private static final RigSpec DEFAULT_SPEC = new RigSpec(BASE, POSE_ADJUST, HAND_ADJUST);
    private static volatile RigSpec spec = DEFAULT_SPEC;

    public static RigSpec defaultSpec() {
        return DEFAULT_SPEC.copy();
    }

    public static void setSpec(RigSpec next) {
        spec = (next == null) ? DEFAULT_SPEC : next;
    }

    /**
     * Overrides a posed bone from an external animation system. Input and output use {@code ModelPart}
     * conventions: pivot in model units, Euler radians, PA bend {@code (axis, angle)} rad. Returns
     * {@link PoseClip#CHANNELS} values, or null to keep the vanilla pose. Bones: {@code head, torso, rightArm, leftArm,
     * rightLeg, leftLeg}.
     */
    @FunctionalInterface
    public interface AnimSampler {
        double[] sample(LivingEntity entity, String bone, double[] in);

        /**
         * PlayerAnimator {@code body} (whole-player) transform into {@code out} ({@link PoseClip#CHANNELS}: x, y, z,
         * pitch, yaw, roll, waist bend), blocks / rad, starting from zero; false => none.
         */
        default boolean body(LivingEntity entity, double[] out) {
            return false;
        }
    }

    private static volatile AnimSampler animSampler;

    public static void setAnimSampler(AnimSampler sampler) {
        animSampler = sampler;
    }

    public static double[] baseSpec(HitboxPart limb) {
        return spec.base[limb.ordinal()].clone();
    }

    public static double[] poseAdjustSpec(RigTuning.RigPose pose, HitboxPart limb) {
        return spec.poseAdjust[pose.ordinal()][limb.ordinal()].clone();
    }

    public static double[] handAdjustSpec(RigTuning.RigPose pose, RigTuning.HandAction hand, HitboxPart limb) {
        return spec.handAdjust[pose.ordinal()][hand.ordinal()][limb.ordinal()].clone();
    }

    public static RigTuning.HandAction resolveHandAction(LivingEntity victim) {
        RigTuning.HandAction main = handAction(getArmPose(victim, InteractionHand.MAIN_HAND));
        if (main != RigTuning.HandAction.NONE) {
            return main;
        }
        return handAction(getArmPose(victim, InteractionHand.OFF_HAND));
    }

    private static RigTuning.HandAction handAction(ArmPose pose) {
        return switch (pose) {
            case GUN -> RigTuning.HandAction.GUN;
            case BOW, SPEAR, CROSSBOW_CHARGE, CROSSBOW_HOLD -> RigTuning.HandAction.BOW;
            case BLOCK -> RigTuning.HandAction.BLOCK;
            default -> RigTuning.HandAction.NONE;
        };
    }

    public static RigTuning.RigPose resolvePose(LivingEntity victim) {
        if (victim.isFallFlying() || victim.isVisuallySwimming() || victim.getSwimAmount(1.0F) > 0.0F) {
            return RigTuning.RigPose.PRONE;
        }
        if (victim.isCrouching()) {
            return RigTuning.RigPose.CROUCHING;
        }
        return RigTuning.RigPose.STANDING;
    }

    private static Part part(HitboxPart limb, RigTuning.RigPose pose, RigTuning.HandAction hand) {
        int li = limb.ordinal();
        RigSpec sp = spec;
        double[] s = sp.base[li];
        double[] adj = sp.poseAdjust[pose.ordinal()][li];
        double ox = s[0] + adj[0];
        double oy = s[1] + adj[1];
        double oz = s[2] + adj[2];
        double sx = s[3] + adj[3];
        double sy = s[4] + adj[4];
        double sz = s[5] + adj[5];
        double px = s[6] + adj[6];
        double py = s[7] + adj[7];
        double pz = s[8] + adj[8];
        boolean armOverlay = limb.isArm() && hand != RigTuning.HandAction.NONE;
        if (armOverlay) {
            double[] h = sp.handAdjust[pose.ordinal()][hand.ordinal()][li];
            ox += h[0];
            oy += h[1];
            oz += h[2];
            sx += h[3];
            sy += h[4];
            sz += h[5];
            px += h[6];
            py += h[7];
            pz += h[8];
        }
        if (RigTuning.ACTIVE) {
            double[] d = RigTuning.deltas();
            int b = RigTuning.base(pose, limb);
            ox += d[b];
            oy += d[b + 1];
            oz += d[b + 2];
            sx += d[b + 3];
            sy += d[b + 4];
            sz += d[b + 5];
            px += d[b + 6];
            py += d[b + 7];
            pz += d[b + 8];
            if (armOverlay) {
                double[] hd = RigTuning.handDeltas();
                int hb = RigTuning.handBase(pose, hand, limb);
                ox += hd[hb];
                oy += hd[hb + 1];
                oz += hd[hb + 2];
                sx += hd[hb + 3];
                sy += hd[hb + 4];
                sz += hd[hb + 5];
                px += hd[hb + 6];
                py += hd[hb + 7];
                pz += hd[hb + 8];
            }
        }
        return new Part(ox, oy, oz, sx, sy, sz, px, py, pz, limb);
    }

    private HumanoidRig() {
    }

    /** Client entities: the render's animation (sampler); server entities: the pose library. */
    public static LocalRig compute(LivingEntity victim) {
        return compute(victim, victim.level().getGameTime());
    }

    /** {@link #compute(LivingEntity)} for game tick {@code tick} ({@link AhfHooks.HandTargets}). */
    public static LocalRig compute(LivingEntity victim, long tick) {
        return compute(victim, victim.level().isClientSide ? animSampler : null, tick);
    }

    /** {@link #compute(LivingEntity)} at render time {@code partialTick} (stance + lying tilt). */
    public static LocalRig compute(LivingEntity victim, float partialTick) {
        return compute(victim, victim.level().isClientSide ? animSampler : null, victim.level().getGameTime(),
                StancePose.of(victim, partialTick), partialTick, AhfConfig.limbBoxPadding(), true, null);
    }

    /** The rig as a dedicated server computes it (pose library, no client animation sampler). */
    public static LocalRig computeServer(LivingEntity victim) {
        return compute(victim, null, victim.level().getGameTime());
    }

    private static LocalRig compute(LivingEntity victim, AnimSampler sampler, long tick) {
        return compute(victim, sampler, tick, StancePose.of(victim, 1.0F), 1.0F, AhfConfig.limbBoxPadding(), true, null);
    }

    /**
     * Lowest head / torso / leg point (blocks above the feet; unpadded) of {@code victim} posed with {@code stance}
     * ({@link StancePose#body} floor contact) at render time {@code pt}. Arms out: hand targets re-solve them after (server: onto the gun; clip
     * arms reached 0.12 below the drawn ones).
     */
    public static double floor(LivingEntity victim, StancePose stance, float pt) {
        LocalRig rig = compute(victim, victim.level().isClientSide ? animSampler : null,
                victim.level().getGameTime(), stance, pt, 0.0, false, null);
        double y = Double.POSITIVE_INFINITY;
        for (LocalRig.Slot slot : LocalRig.SLOTS) {
            if (slot.limb == HitboxPart.RIGHT_ARM || slot.limb == HitboxPart.LEFT_ARM) {
                continue;
            }
            Obb o = slot.get(rig);
            y = Math.min(y, o.center().y - Math.abs(o.axisX().y) * o.half().x - Math.abs(o.axisY().y) * o.half().y
                    - Math.abs(o.axisZ().y) * o.half().z);
        }
        return y;
    }

    /**
     * Lowest {@link AhfHooks#heldOutline} point (blocks above the feet) of {@code victim} posed with {@code stance} at
     * render time {@code pt}, pre-solve arms (the held item hangs on the posed arm); none => +inf.
     */
    public static double heldLow(LivingEntity victim, StancePose stance, float pt) {
        double[] low = {Double.POSITIVE_INFINITY};
        compute(victim, victim.level().isClientSide ? animSampler : null, victim.level().getGameTime(), stance, pt, 0.0,
                false, low);
        return low[0];
    }

    /** {@code held}: non-null => [0] = lowest {@link AhfHooks#heldOutline} point. */
    private static LocalRig compute(LivingEntity victim, AnimSampler sampler, long tick, @Nullable StancePose stancePose,
                                    float pt, double pad, boolean arms, @Nullable double[] held) {
        double[][] rigPose = null;
        double rigWeight = 0.0;
        if (AhfHooks.rigPosed(victim)) {
            rigPose = new double[PoseClip.LEFT_LEG + 1][PoseClip.CHANNELS];
            rigWeight = AhfHooks.rigPose(victim, pt, Mth.lerp(pt, victim.xOld, victim.getX()),
                    Mth.lerp(pt, victim.yOld, victim.getY()), Mth.lerp(pt, victim.zOld, victim.getZ()),
                    Mth.rotLerp(pt, victim.yBodyRotO, victim.yBodyRot), rigPose);
        }
        if (rigWeight >= 1.0) {
            return rigPosed(rigPose, pad);
        }
        RigTuning.RigPose pose = resolvePose(victim);
        RigTuning.HandAction hand = resolveHandAction(victim);

        Part body = part(HitboxPart.TORSO, pose, hand);
        Part rightLeg = part(HitboxPart.RIGHT_LEG, pose, hand);
        Part leftLeg = part(HitboxPart.LEFT_LEG, pose, hand);
        Part head = part(HitboxPart.HEAD, pose, hand);
        Part rightArm = part(HitboxPart.RIGHT_ARM, pose, hand);
        Part leftArm = part(HitboxPart.LEFT_ARM, pose, hand);
        if (victim instanceof Player p && slim(p)) {
            rightArm = rightArm.slim(1.0);
            leftArm = leftArm.slim(0.0);
        }

        setupAnim(victim, pt, head, body, rightArm, leftArm, rightLeg, leftLeg);
        // PlayerAnimator body transform, PA frame: x, y, z (blocks), pitch, yaw, roll.
        double[] whole = new double[PoseClip.CHANNELS];
        // PA rightItem, leftItem
        double[][] items = new double[2][PoseClip.CHANNELS];
        if (sampler != null) {
            sampleItem(sampler, victim, "rightItem", items[0]);
            sampleItem(sampler, victim, "leftItem", items[1]);
            overrideBone(sampler, victim, "head", head);
            overrideBone(sampler, victim, "torso", body);
            overrideBone(sampler, victim, "rightArm", rightArm);
            overrideBone(sampler, victim, "leftArm", leftArm);
            overrideBone(sampler, victim, "rightLeg", rightLeg);
            overrideBone(sampler, victim, "leftLeg", leftLeg);
            sampler.body(victim, whole);
        } else {
            libraryPose(victim, new Part[]{head, body, rightArm, leftArm, rightLeg, leftLeg}, whole, items);
        }
        if (stancePose != null) {
            double[] v = new double[PoseClip.CHANNELS];
            stanceBone(stancePose, PoseClip.HEAD, head, v);
            stanceBone(stancePose, PoseClip.TORSO, body, v);
            stanceBone(stancePose, PoseClip.RIGHT_ARM, rightArm, v);
            stanceBone(stancePose, PoseClip.LEFT_ARM, leftArm, v);
            stanceBone(stancePose, PoseClip.RIGHT_LEG, rightLeg, v);
            stanceBone(stancePose, PoseClip.LEFT_LEG, leftLeg, v);
            stancePose.body(whole);
        }
        if (sampler == null) {
            lean(victim, pt, whole);
        }
        if (sampler == null && arms) {
            double[] r = rightLeg.channels(new double[PoseClip.CHANNELS]);
            double[] l = leftLeg.channels(new double[PoseClip.CHANNELS]);
            Part[] upperParts = {head, body, rightArm, leftArm};
            double[][] upper = new double[upperParts.length][];
            for (int i = 0; i < upper.length; i++) {
                upper[i] = upperParts[i].channels(new double[PoseClip.CHANNELS]);
            }
            plantFeet(victim, pt, r, l, upper, whole);
            rightLeg.set(r);
            leftLeg.set(l);
            for (int i = 0; i < upper.length; i++) {
                upperParts[i].set(upper[i]);
            }
        }
        float[] turn = new float[2];
        if (sampler == null && AhfHooks.headTurn(victim, turn)) {
            head.xRot += turn[0];
            head.zRot += turn[1];
        }
        if (sampler == null && AhfStance.headLook(victim, pt, turn)) {
            head.yRot += turn[0] * Mth.DEG_TO_RAD;
            head.xRot += turn[1] * Mth.DEG_TO_RAD;
        }
        if (sampler == null && (stancePose != null || GunPoses.select(victim, 0.0F) != null)) {
            double[][] v = new double[PoseClip.LEFT_ARM + 1][];
            Part[] upperParts = {head, body, rightArm, leftArm};
            for (int i = 0; i < v.length; i++) {
                v[i] = upperParts[i].channels(new double[PoseClip.CHANNELS]);
            }
            PoseClip.socket(v, victim instanceof Player p && slim(p));
            for (int i = 0; i < v.length; i++) {
                upperParts[i].set(v[i]);
            }
        }
        if (rigWeight > 0.0) {
            blend(head, rigPose[PoseClip.HEAD], rigWeight);
            blend(body, rigPose[PoseClip.TORSO], rigWeight);
            blend(rightArm, rigPose[PoseClip.RIGHT_ARM], rigWeight);
            blend(leftArm, rigPose[PoseClip.LEFT_ARM], rigWeight);
            blend(rightLeg, rigPose[PoseClip.RIGHT_LEG], rigWeight);
            blend(leftLeg, rigPose[PoseClip.LEFT_LEG], rigWeight);
            for (int i = 0; i < whole.length; i++) {
                whole[i] *= 1.0 - rigWeight;
            }
        }

        LocalRig rig = new LocalRig();
        // Waist bend = PA body + torso bends; upper torso, head and arms turn with it (render: BodyRenderer).
        body.bendAxis += whole[PoseClip.BEND_AXIS];
        body.bend += whole[PoseClip.BEND];
        Matrix4d torso = body.matrix();
        Matrix4d chest = bent(body, torso);
        Matrix4d upper = new Matrix4d(torso).invertAffine().mulLocal(chest);
        rig.torso = toObb(body, torso, true, pad);
        rig.chest = toObb(body, chest, false, pad);
        rig.head = toObb(head, head.matrix().mulLocal(upper), null, pad);
        limb(rightArm, upper, pad, rig, LocalRig.Slot.RIGHT_ARM, LocalRig.Slot.RIGHT_FOREARM);
        limb(leftArm, upper, pad, rig, LocalRig.Slot.LEFT_ARM, LocalRig.Slot.LEFT_FOREARM);
        float[] outline = null;
        int points = 0;
        Obb ref = rig.torso;
        if (held != null && victim instanceof Player p) {
            outline = new float[AhfHooks.HeldOutline.MAX * 3];
            points = AhfHooks.heldOutline(p, handFrame(p, head, body, rightArm, leftArm, upper, items, slim(p), whole,
                    pt), outline);
        }
        if (arms && AhfHooks.hasHandTargets() && victim instanceof Player p) {
            solveArms(p, tick, head, body, rightArm, leftArm, upper, items, pad, rig, whole, pt);
        }
        limb(rightLeg, null, pad, rig, LocalRig.Slot.RIGHT_LEG, LocalRig.Slot.RIGHT_SHIN);
        limb(leftLeg, null, pad, rig, LocalRig.Slot.LEFT_LEG, LocalRig.Slot.LEFT_SHIN);
        applyWhole(rig, whole);

        Stance s = AhfStances.active(victim);
        if (s != null) {
            s.apply(victim, rig, pt);
        } else {
            applyVanillaTilt(victim, rig, pt);
        }
        if (victim instanceof Player && victim.isCrouching()) {
            lower(rig, StancePose.CROUCH_RENDER_OFFSET * victim.getScale());
        }
        if (points > 0) {
            // whole / tilt / crouch transforms are rigid: the torso's maps the outline
            Matrix3d r = new Matrix3d(axes(rig.torso)).mul(axes(ref).transpose());
            Vector3d t = vec(rig.torso.center()).sub(r.transform(vec(ref.center())));
            for (int i = 0; i < points; i++) {
                Vec3 q = toLocalPoint(new Vec3(outline[i * 3] * 16.0, outline[i * 3 + 1] * 16.0,
                        outline[i * 3 + 2] * 16.0));
                held[0] = Math.min(held[0], r.transform(new Vector3d(q.x, q.y, q.z)).add(t).y);
            }
        }
        return rig;
    }

    /** Rig of a {@link AhfHooks.RigPose}: its bones only; the transforms below it are part of the pose. */
    private static LocalRig rigPosed(double[][] v, double pad) {
        Part head = part(HitboxPart.HEAD, RigTuning.RigPose.STANDING, RigTuning.HandAction.NONE);
        Part body = part(HitboxPart.TORSO, RigTuning.RigPose.STANDING, RigTuning.HandAction.NONE);
        Part rightArm = part(HitboxPart.RIGHT_ARM, RigTuning.RigPose.STANDING, RigTuning.HandAction.NONE);
        Part leftArm = part(HitboxPart.LEFT_ARM, RigTuning.RigPose.STANDING, RigTuning.HandAction.NONE);
        Part rightLeg = part(HitboxPart.RIGHT_LEG, RigTuning.RigPose.STANDING, RigTuning.HandAction.NONE);
        Part leftLeg = part(HitboxPart.LEFT_LEG, RigTuning.RigPose.STANDING, RigTuning.HandAction.NONE);
        head.set(v[PoseClip.HEAD]);
        body.set(v[PoseClip.TORSO]);
        rightArm.set(v[PoseClip.RIGHT_ARM]);
        leftArm.set(v[PoseClip.LEFT_ARM]);
        rightLeg.set(v[PoseClip.RIGHT_LEG]);
        leftLeg.set(v[PoseClip.LEFT_LEG]);
        LocalRig rig = new LocalRig();
        Matrix4d torso = body.matrix();
        Matrix4d chest = bent(body, torso);
        Matrix4d upper = new Matrix4d(torso).invertAffine().mulLocal(chest);
        rig.torso = toObb(body, torso, true, pad);
        rig.chest = toObb(body, chest, false, pad);
        rig.head = toObb(head, head.matrix().mulLocal(upper), null, pad);
        limb(rightArm, upper, pad, rig, LocalRig.Slot.RIGHT_ARM, LocalRig.Slot.RIGHT_FOREARM);
        limb(leftArm, upper, pad, rig, LocalRig.Slot.LEFT_ARM, LocalRig.Slot.LEFT_FOREARM);
        limb(rightLeg, null, pad, rig, LocalRig.Slot.RIGHT_LEG, LocalRig.Slot.RIGHT_SHIN);
        limb(leftLeg, null, pad, rig, LocalRig.Slot.LEFT_LEG, LocalRig.Slot.LEFT_SHIN);
        return rig;
    }

    /** {@code p} towards {@code to}, weight {@code w}: position + bend lerped, rotation slerped. */
    private static void blend(Part p, double[] to, double w) {
        Quaterniond a = new Quaterniond().rotationZYX(p.zRot, p.yRot, p.xRot);
        Quaterniond b = new Quaterniond().rotationZYX(to[5], to[4], to[3]);
        Matrix3d m = new Matrix3d().set(a.slerp(b, w));
        double[] angles = zyx(m);
        p.x += (to[0] - p.x) * w;
        p.y += (to[1] - p.y) * w;
        p.z += (to[2] - p.z) * w;
        p.xRot = angles[0];
        p.yRot = angles[1];
        p.zRot = angles[2];
        double fromX = Math.cos(p.bendAxis) * p.bend, fromZ = Math.sin(p.bendAxis) * p.bend;
        double toX = Math.cos(to[PoseClip.BEND_AXIS]) * to[PoseClip.BEND], toZ = Math.sin(to[PoseClip.BEND_AXIS]) * to[PoseClip.BEND];
        double bx = fromX + (toX - fromX) * w, bz = fromZ + (toZ - fromZ) * w;
        p.bend = Math.hypot(bx, bz);
        p.bendAxis = Math.atan2(bz, bx);
    }

    /** {@code {xRot, yRot, zRot}} of {@code m = Rz Ry Rx}. */
    public static double[] zyx(Matrix3d m) {
        double y = Math.asin(Mth.clamp(-m.m02, -1.0, 1.0));
        if (Math.abs(m.m02) < 0.999999) {
            return new double[]{Math.atan2(m.m12, m.m22), y, Math.atan2(m.m01, m.m00)};
        }
        return new double[]{Math.atan2(-m.m21, m.m11), y, 0.0};
    }

    private static Matrix3d axes(Obb o) {
        return new Matrix3d(o.axisX().x, o.axisX().y, o.axisX().z, o.axisY().x, o.axisY().y, o.axisY().z,
                o.axisZ().x, o.axisZ().y, o.axisZ().z);
    }

    private static Vector3d vec(Vec3 v) {
        return new Vector3d(v.x, v.y, v.z);
    }

    private static void sampleItem(AnimSampler sampler, LivingEntity e, String bone, double[] out) {
        double[] r = sampler.sample(e, bone, out);
        if (r != null) {
            System.arraycopy(r, 0, out, 0, out.length);
        }
    }

    /**
     * Arms with an {@link AhfHooks#handTargets} target solved to it ({@link ArmSolver}, vanilla arm landmarks) =>
     * upper / forearm boxes from the solved frames. Solve = the drawn arms': in the unbent chest frame, pole
     * {@link ArmSolver#hangPole} of the look frame's down (world down: parallel to the arm looking down => flared),
     * frames back through {@code waist}.
     */
    private static void solveArms(Player p, long tick, Part head, Part body, Part rightArm, Part leftArm,
                                  Matrix4d waist, double[][] items, double pad, LocalRig rig, double[] whole,
                                  float pt) {
        boolean slim = slim(p);
        Vector3f right = new Vector3f();
        Vector3f left = new Vector3f();
        AhfHooks.HandFrame frame = handFrame(p, head, body, rightArm, leftArm, waist, items, slim, whole, pt);
        int mask = AhfHooks.handTargets(p, frame, tick, right, left);
        if (mask == 0) {
            return;
        }
        Matrix4f bend = frame.upper(new Matrix4f());
        Vec3 hang = Vec3.directionFromRotation(p.getViewXRot(pt) + 90.0F, p.getViewYRot(pt));
        Vector3f down = frame.toModel(new Vector3f((float) hang.x, (float) hang.y, (float) hang.z));
        if ((mask & 1 << HumanoidArm.RIGHT.ordinal()) != 0) {
            solveArm(rightArm, false, slim, right, bend, down, pad, rig, LocalRig.Slot.RIGHT_ARM,
                    LocalRig.Slot.RIGHT_FOREARM);
        }
        if ((mask & 1 << HumanoidArm.LEFT.ordinal()) != 0) {
            solveArm(leftArm, true, slim, left, bend, down, pad, rig, LocalRig.Slot.LEFT_ARM,
                    LocalRig.Slot.LEFT_FOREARM);
        }
    }

    /**
     * Columns = rig-local images of the model axes under the whole-player + stance transforms {@link #compute} applies
     * after the solve (probe rig run through them: custom {@link Stance}s included).
     */
    private static Matrix3d modelAxes(LivingEntity victim, double[] whole, float pt) {
        LocalRig probe = new LocalRig();
        // toLocalPoint's linear part
        Obb unit = new Obb(Vec3.ZERO, new Vec3(-1, 0, 0), new Vec3(0, -1, 0), new Vec3(0, 0, -1), Vec3.ZERO,
                HitboxPart.TORSO);
        for (LocalRig.Slot slot : LocalRig.SLOTS) {
            slot.set(probe, unit);
        }
        applyWhole(probe, whole);
        Stance s = AhfStances.active(victim);
        if (s != null) {
            s.apply(victim, probe, pt);
        } else {
            applyVanillaTilt(victim, probe, pt);
        }
        Obb o = probe.torso;
        return new Matrix3d(o.axisX().x, o.axisX().y, o.axisX().z, o.axisY().x, o.axisY().y, o.axisY().z,
                o.axisZ().x, o.axisZ().y, o.axisZ().z);
    }

    /** Held item frames of the posed (pre-solve) arms. */
    private static AhfHooks.HandFrame handFrame(LivingEntity e, Part head, Part body, Part rightArm, Part leftArm,
                                                Matrix4d waist, double[][] items, boolean slim, double[] whole,
                                                float pt) {
        Part[] parts = {head, body, rightArm, leftArm};
        return new AhfHooks.HandFrame() {
            private Matrix3d axes;

            @Override
            public Matrix4f upper(Matrix4f out) {
                return out.set(new Matrix4d().scaling(1.0 / 16.0).mul(waist).scale(16.0));
            }

            @Override
            public float[] part(int bone, float[] out) {
                Part p = parts[bone];
                out[0] = (float) p.x;
                out[1] = (float) p.y;
                out[2] = (float) p.z;
                out[3] = (float) p.xRot;
                out[4] = (float) p.yRot;
                out[5] = (float) p.zRot;
                return out;
            }

            @Override
            public Vector3f toModel(Vector3f dir) {
                if (axes == null) {
                    axes = modelAxes(e, whole, pt);
                }
                // rig local: x = (-cos, 0, -sin) yaw, z = front (-sin, 0, cos) (HitboxDebugRenderer.frame)
                double yaw = Math.toRadians(Mth.rotLerp(pt, e.yBodyRotO, e.yBodyRot));
                double c = Math.cos(yaw), s = Math.sin(yaw);
                Vector3d local = new Vector3d(-c * dir.x - s * dir.z, dir.y, -s * dir.x + c * dir.z);
                axes.transformTranspose(local);
                return dir.set(local);
            }

            @Override
            public Matrix4f heldItem(HumanoidArm arm, Matrix4f out) {
                boolean r = arm == HumanoidArm.RIGHT;
                Part a = r ? rightArm : leftArm;
                // AHF translateToHand: waist bend, arm (slim: x +-0.5 px), elbow bend
                Matrix4d m = bent(a, new Matrix4d(waist).translate(slim ? (r ? 0.5 : -0.5) : 0.0, 0.0, 0.0)
                        .mul(a.matrix()));
                double[] it = items[r ? 0 : 1];
                return out.set(new Matrix4d().scaling(1.0 / 16.0).mul(m).scale(16.0))
                        .rotateX((float) (-Math.PI / 2.0)).rotateY((float) Math.PI)
                        .translate((r ? 1 : -1) / 16.0F, 0.125F, -0.625F)
                        .translate((float) it[0] / 16.0F, (float) it[1] / 16.0F, (float) it[2] / 16.0F)
                        .rotateZYX((float) it[5], (float) it[4], (float) it[3]);
            }

            @Override
            public boolean slim() {
                return slim;
            }
        };
    }

    private static void solveArm(Part a, boolean left, boolean slim, Vector3f target, Matrix4f bend, Vector3f down,
                                 double pad, LocalRig rig, LocalRig.Slot upper, LocalRig.Slot lower) {
        ArmSolver.Landmarks lm = ArmSolver.Landmarks.vanilla(left, slim);
        Matrix4f u = new Matrix4f();
        Matrix4f l = new Matrix4f();
        Matrix4f unbend = new Matrix4f(bend).invertAffine();
        unbend.transformPosition(target);
        SOLVER.get().solve((float) a.x, (float) a.y, (float) a.z, lm, target,
                ArmSolver.hangPole(down, left, unbend, new Vector3f()), u, l);
        u.mulLocal(bend);
        l.mulLocal(bend);
        ArmSolver.partFrames(lm, u, l, u, l);
        upper.set(rig, toObb(a, pxFrame(u), false, pad));
        lower.set(rig, toObb(a, pxFrame(l), true, pad));
    }

    /** Part px -> model blocks frame => part px -> model px. */
    private static Matrix4d pxFrame(Matrix4f blocks) {
        return new Matrix4d().scaling(16.0).mul(new Matrix4d(blocks)).scale(1.0 / 16.0);
    }

    /**
     * Skin model of {@code p}'s profile textures; none (offline, fake players) => vanilla's default skin of the UUID
     * ({@code DefaultPlayerSkin}: 18 skins, first 9 slim).
     */
    private static boolean slim(Player p) {
        Property tex = p.getGameProfile().getProperties().get("textures").stream().findFirst().orElse(null);
        if (tex == null) {
            return Math.floorMod(p.getUUID().hashCode(), 18) < 9;
        }
        return SLIM.computeIfAbsent(tex.value(), v -> {
            JsonObject skin = JsonParser.parseString(new String(Base64.getDecoder().decode(v), StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("textures").getAsJsonObject("SKIN");
            JsonObject meta = skin == null ? null : skin.getAsJsonObject("metadata");
            return meta != null && meta.has("model") && "slim".equals(meta.get("model").getAsString());
        });
    }

    private static void lower(LocalRig rig, double dy) {
        for (LocalRig.Slot slot : LocalRig.SLOTS) {
            Obb o = slot.get(rig);
            slot.set(rig, new Obb(o.center().subtract(0.0, dy, 0.0), o.axisX(), o.axisY(), o.axisZ(), o.half(),
                    o.limb()));
        }
    }

    /**
     * Server stand-in for the render's gun layers, layer order lower -> upper -> {@code empty} -> one-shot -> PRONE level, then the
     * rotation layer. Strides by synced walk position ({@link GunPoses#phased}); other loops at rest frame. Bones = PA
     * order {@code head, torso, rightArm, leftArm, rightLeg, leftLeg}.
     */
    private static void libraryPose(LivingEntity e, Part[] parts, double[] whole, double[][] items) {
        GunPoses.Selection sel = GunPoses.select(e, Math.min(GunPoses.walkSpeed(e), 1.0F));
        if (sel == null) {
            return;
        }
        double[][] v = new double[PoseClip.BONES.length][];
        for (int b = 0; b < parts.length; b++) {
            v[b] = parts[b].channels(new double[PoseClip.CHANNELS]);
        }
        v[PoseClip.BODY] = whole;
        v[PoseClip.RIGHT_ITEM] = items[0];
        v[PoseClip.LEFT_ITEM] = items[1];
        double walk = GunPoses.walkPos(e);
        layer(sel.set(), sel.lower(), v, walk);
        layer(sel.set(), sel.upper(), v, walk);
        layer(sel.set(), GunPoses.EMPTY, v, walk);
        GunPoses.applyOnce(e, v);
        if (sel.lying()) {
            double[][] sit = new double[v.length][];
            for (int b = 0; b < v.length; b++) {
                sit[b] = v[b].clone();
            }
            layer(sel.set(), sel.sit(), sit, walk);
            GunPoses.level(e, 1.0F, sel, sit, v);
        }
        Vector3fc offset = AhfHooks.itemOffset(e);
        if (offset != null) {
            for (double[] item : items) {
                item[0] += offset.x() * 16.0;
                item[1] += offset.y() * 16.0;
                item[2] += offset.z() * 16.0;
            }
        }
        double lie = GunPoses.lie(e, 1.0F);
        boolean armsFree = GunPoses.armsFree(e);
        for (int b = 0; b < parts.length; b++) {
            if (armsFree && (b == PoseClip.RIGHT_ARM || b == PoseClip.LEFT_ARM)) {
                continue;
            }
            GunPoses.adjust(e, 1.0F, lie, b, v[b], null);
            parts[b].set(v[b]);
        }
        GunPoses.adjust(e, 1.0F, lie, PoseClip.BODY, whole, v[PoseClip.TORSO]);
    }

    /**
     * {@link FootIk#plant} over the posed legs of {@code e} standing on the ground (not lying / downed / riding /
     * climbing / swimming / flying); after every layer + stance. Floor measurement ({@link #floor}) runs without it.
     */
    public static void plantFeet(LivingEntity e, float pt, double[] right, double[] left, double[][] carried,
                                  double[] whole) {
        double[] f = new double[AhfHooks.Footing.VALUES];
        double w = footing(e, pt, f);
        if (w > 0.0) {
            double floor = crouchDrop(e);
            FootIk.reach(new double[][]{right, left}, new double[][]{{f[0], f[1] + floor, f[2]}, {f[3], f[4] + floor, f[5]}},
                    w, carried, whole);
            return;
        }
        if (!e.onGround() || e.getVehicle() != null || e.isSwimming() || e.isFallFlying()
                || e.getPose() == net.minecraft.world.entity.Pose.SLEEPING || e.onClimbable()
                || GunPoses.lie(e, pt) != 0.0
                || e instanceof Player p && AhfStance.posture(p) == Posture.DOWNED) {
            return;
        }
        FootIk.plant(new double[][]{right, left}, carried, whole, crouchDrop(e));
    }

    private static double crouchDrop(LivingEntity e) {
        return e instanceof Player && e.isCrouching() ? StancePose.CROUCH_RENDER_OFFSET : 0.0;
    }

    private static double footing(LivingEntity e, float pt, double[] out) {
        if (e.getVehicle() != null || e.isSwimming() || e.isFallFlying() || e.onClimbable()
                || e.getPose() == net.minecraft.world.entity.Pose.SLEEPING || GunPoses.lie(e, pt) != 0.0) {
            return 0.0;
        }
        double w = AhfHooks.footing(e, pt, Mth.lerp(pt, e.xOld, e.getX()), Mth.lerp(pt, e.yOld, e.getY()),
                Mth.lerp(pt, e.zOld, e.getZ()), out);
        if (w > 0.0) {
            // world -> render frame, R = Ry(180 - body yaw)
            double yaw = Math.toRadians(180.0 - Mth.rotLerp(pt, e.yBodyRotO, e.yBodyRot));
            double c = Math.cos(yaw), s = Math.sin(yaw);
            for (int i : new int[]{0, 3}) {
                double x = out[i], z = out[i + 2];
                out[i] = c * x - s * z;
                out[i + 2] = s * x + c * z;
            }
            double x = out[6], z = out[7];
            out[6] = c * x - s * z;
            out[7] = s * x + c * z;
        }
        return w;
    }

    /** {@link AhfHooks.Footing} lean over the whole-player channels. */
    public static void lean(LivingEntity e, float pt, double[] whole) {
        double[] f = new double[AhfHooks.Footing.VALUES];
        double w = footing(e, pt, f);
        double angle = w * Math.hypot(f[6], f[7]);
        if (angle > 1.0e-4) {
            Matrix3d m = new Matrix3d().rotation(angle, new Vector3d(f[7], 0.0, -f[6]).normalize())
                    .rotateZ(whole[5]).rotateY(whole[4]).rotateX(whole[3]);
            System.arraycopy(zyx(m), 0, whole, 3, 3);
        }
    }

    /** One clip of {@code set} over {@code v} (bone order {@link PoseClip#BONES}); strides by {@code walk}. */
    public static void layer(ResourceLocation set, @Nullable String name, double[][] v, double walk) {
        PoseClip clip = name == null ? null : PoseLibrary.clip(set, name);
        if (clip == null) {
            return;
        }
        boolean phased = GunPoses.phased(name);
        double t = phased ? GunPoses.phaseTicks(clip, walk) : 0;
        for (int b = 0; b < v.length; b++) {
            if (b != PoseClip.BODY && !clip.animates(b)) {
                continue;
            }
            if (phased) {
                clip.applyAt(b, t, v[b]);
            } else {
                clip.applyRest(b, v[b]);
            }
        }
    }

    /**
     * PA {@code body} on rig OBBs: {@code p' = T + C + Rz Ry Rx (p - C)}, {@code C = (0, PIVOT_Y, 0)}, in PA's frame
     * (z = -rig z). Inside the vanilla tilt (PA applies it at {@code setupRotations} RETURN).
     */
    public static void applyWhole(LocalRig rig, double[] w) {
        if (w[0] == 0.0 && w[1] == 0.0 && w[2] == 0.0 && w[3] == 0.0 && w[4] == 0.0 && w[5] == 0.0) {
            return;
        }
        double cx = Math.cos(w[3]), sx = Math.sin(w[3]);
        double cy = Math.cos(w[4]), sy = Math.sin(w[4]);
        double cz = Math.cos(w[5]), sz = Math.sin(w[5]);
        for (LocalRig.Slot slot : LocalRig.SLOTS) {
            Obb o = slot.get(rig);
            Vec3 c = o.center();
            Vec3 q = whole(c.x, c.y - StancePose.PIVOT_Y, -c.z, cx, sx, cy, sy, cz, sz);
            Vec3 centre = new Vec3(w[0] + q.x, w[1] + StancePose.PIVOT_Y + q.y, -(w[2] + q.z));
            slot.set(rig, new Obb(centre, wholeAxis(o.axisX(), cx, sx, cy, sy, cz, sz),
                    wholeAxis(o.axisY(), cx, sx, cy, sy, cz, sz), wholeAxis(o.axisZ(), cx, sx, cy, sy, cz, sz),
                    o.half(), o.limb()));
        }
    }

    private static Vec3 wholeAxis(Vec3 a, double cx, double sx, double cy, double sy, double cz, double sz) {
        Vec3 q = whole(a.x, a.y, -a.z, cx, sx, cy, sy, cz, sz);
        return new Vec3(q.x, q.y, -q.z);
    }

    /** {@code Rz Ry Rx} on a PA-frame vector. */
    private static Vec3 whole(double x, double y, double z, double cx, double sx, double cy, double sy,
                              double cz, double sz) {
        double y1 = y * cx - z * sx;
        double z1 = y * sx + z * cx;
        double x2 = x * cy + z1 * sy;
        double z2 = -x * sy + z1 * cy;
        return new Vec3(x2 * cz - y1 * sz, x2 * sz + y1 * cz, z2);
    }

    private static void overrideBone(AnimSampler sampler, LivingEntity e, String bone, Part p) {
        double[] r = sampler.sample(e, bone, p.channels(new double[PoseClip.CHANNELS]));
        if (r != null) {
            p.set(r);
        }
    }

    private static void stanceBone(StancePose pose, int bone, Part p, double[] v) {
        pose.apply(bone, p.channels(v));
        p.set(v);
    }

    /**
     * Swim/elytra render tilt (stance-posed players: {@link StancePose#lie}, as {@code PlayerRendererTiltMixin}); a
     * {@link Stance} replacing it calls this to keep it counted once.
     */
    public static void applyVanillaTilt(LivingEntity e, LocalRig rig) {
        applyVanillaTilt(e, rig, 1.0F);
    }

    /** {@link #applyVanillaTilt(LivingEntity, LocalRig)} at render time {@code partialTick}. */
    public static void applyVanillaTilt(LivingEntity e, LocalRig rig, float partialTick) {
        double angle;
        double shiftY = 0.0;
        double shiftZ = 0.0;
        float swimAmount = e.getSwimAmount(partialTick);
        double lie = e.isFallFlying() ? Double.NaN : StancePose.lieOf(e, partialTick);
        if (!Double.isNaN(lie)) {
            angle = StancePose.tiltAngle(lie);
            shiftY = StancePose.tiltShiftY(lie);
            shiftZ = StancePose.tiltShiftZ(lie);
        } else if (e.isFallFlying()) {
            if (e.isAutoSpinAttack()) {
                return;
            }
            double ticks = e.getFallFlyingTicks();
            double t = Mth.clamp(ticks * ticks / 100.0, 0.0, 1.0);
            double tiltDeg = t * (-90.0 - e.getXRot());
            angle = -tiltDeg * DEG2RAD;
        } else if (swimAmount > 0.0F) {
            double f2 = e.isInWater() ? (-90.0 - e.getXRot()) : -90.0;
            double f3 = swimAmount * f2;
            angle = -f3 * DEG2RAD;
            if (e.isVisuallySwimming()) {
                double phi = f3 * DEG2RAD;
                double c = Math.cos(phi);
                double s = Math.sin(phi);
                shiftY = -c - 0.3 * s;
                shiftZ = s - 0.3 * c;
            }
        } else {
            return;
        }
        if (angle == 0.0 && shiftY == 0.0 && shiftZ == 0.0) {
            return;
        }
        double cos = Math.cos(angle);
        double sin = Math.sin(angle);
        for (LocalRig.Slot slot : LocalRig.SLOTS) {
            slot.set(rig, tilt(slot.get(rig), cos, sin, shiftY, shiftZ));
        }
    }

    private static Obb tilt(Obb o, double cos, double sin, double shiftY, double shiftZ) {
        Vec3 c = rotX(o.center(), cos, sin);
        Vec3 centre = new Vec3(c.x, c.y + shiftY, c.z + shiftZ);
        return new Obb(centre, rotX(o.axisX(), cos, sin), rotX(o.axisY(), cos, sin), rotX(o.axisZ(), cos, sin),
                o.half(), o.limb());
    }

    private static Vec3 rotX(Vec3 v, double cos, double sin) {
        return new Vec3(v.x, v.y * cos - v.z * sin, v.y * sin + v.z * cos);
    }

    private static void setupAnim(LivingEntity e, float pt, Part head, Part body, Part rightArm, Part leftArm,
                                  Part rightLeg, Part leftLeg) {
        boolean client = e.level().isClientSide;
        double limbSwing = client ? e.walkAnimation.position(pt) : GunPoses.walkPos(e);
        double limbSwingAmount = Math.min(client ? e.walkAnimation.speed(pt) : GunPoses.walkSpeed(e), 1.0);
        double ageInTicks = e.tickCount;
        double netHeadYaw = Mth.wrapDegrees(e.getYHeadRot() - e.yBodyRot);
        double headPitch = e.getXRot();
        float swimAmount = e.getSwimAmount(1.0F);
        boolean fallFly = e.getFallFlyingTicks() > 4;
        boolean visualSwim = e.isVisuallySwimming();
        boolean crouching = e.isCrouching();
        boolean riding = e.isPassenger() && e.getVehicle() != null && e.getVehicle().shouldRiderSit();

        head.yRot = netHeadYaw * DEG2RAD;
        if (fallFly) {
            head.xRot = -Math.PI / 4.0;
        } else if (swimAmount > 0.0F) {
            if (visualSwim) {
                head.xRot = rotlerpRad(swimAmount, head.xRot, -Math.PI / 4.0);
            } else {
                head.xRot = rotlerpRad(swimAmount, head.xRot, headPitch * DEG2RAD);
            }
        } else {
            head.xRot = headPitch * DEG2RAD;
        }

        body.yRot = 0.0;
        rightArm.z = 0.0;
        rightArm.x = -5.0;
        leftArm.z = 0.0;
        leftArm.x = 5.0;

        double f = 1.0;
        if (fallFly) {
            f = e.getDeltaMovement().lengthSqr();
            f /= 0.2;
            f *= f * f;
        }
        if (f < 1.0) {
            f = 1.0;
        }

        rightArm.xRot = Math.cos(limbSwing * LIMB_FREQ + Math.PI) * 2.0 * limbSwingAmount * 0.5 / f;
        leftArm.xRot = Math.cos(limbSwing * LIMB_FREQ) * 2.0 * limbSwingAmount * 0.5 / f;
        rightArm.zRot = 0.0;
        leftArm.zRot = 0.0;
        rightLeg.xRot = Math.cos(limbSwing * LIMB_FREQ) * 1.4 * limbSwingAmount / f;
        leftLeg.xRot = Math.cos(limbSwing * LIMB_FREQ + Math.PI) * 1.4 * limbSwingAmount / f;
        rightLeg.yRot = 0.005;
        leftLeg.yRot = -0.005;
        rightLeg.zRot = 0.005;
        leftLeg.zRot = -0.005;

        if (riding) {
            rightArm.xRot += -Math.PI / 5.0;
            leftArm.xRot += -Math.PI / 5.0;
            rightLeg.xRot = -1.4137167;
            rightLeg.yRot = Math.PI / 10.0;
            rightLeg.zRot = 0.07853982;
            leftLeg.xRot = -1.4137167;
            leftLeg.yRot = -Math.PI / 10.0;
            leftLeg.zRot = -0.07853982;
        }

        rightArm.yRot = 0.0;
        leftArm.yRot = 0.0;

        ArmPose mainPose = getArmPose(e, InteractionHand.MAIN_HAND);
        ArmPose offPose = getArmPose(e, InteractionHand.OFF_HAND);
        if (mainPose.twoHanded) {
            offPose = e.getOffhandItem().isEmpty() ? ArmPose.EMPTY : ArmPose.ITEM;
        }
        HumanoidArm mainArm = e.getMainArm();
        ArmPose rightArmPose = mainArm == HumanoidArm.RIGHT ? mainPose : offPose;
        ArmPose leftArmPose = mainArm == HumanoidArm.RIGHT ? offPose : mainPose;
        boolean holdingGun = mainPose == ArmPose.GUN;

        boolean flag2 = mainArm == HumanoidArm.RIGHT;
        if (e.isUsingItem()) {
            boolean flag3 = e.getUsedItemHand() == InteractionHand.MAIN_HAND;
            if (flag3 == flag2) {
                poseRightArm(e, rightArmPose, head, rightArm, leftArm, crouching);
            } else {
                poseLeftArm(e, leftArmPose, head, rightArm, leftArm, crouching);
            }
        } else {
            boolean flag4 = flag2 ? leftArmPose.twoHanded : rightArmPose.twoHanded;
            if (flag2 != flag4) {
                poseLeftArm(e, leftArmPose, head, rightArm, leftArm, crouching);
                poseRightArm(e, rightArmPose, head, rightArm, leftArm, crouching);
            } else {
                poseRightArm(e, rightArmPose, head, rightArm, leftArm, crouching);
                poseLeftArm(e, leftArmPose, head, rightArm, leftArm, crouching);
            }
        }

        setupAttackAnimation(e, head, body, rightArm, leftArm);

        if (crouching) {
            body.xRot = 0.5;
            rightArm.xRot += 0.4;
            leftArm.xRot += 0.4;
            rightLeg.z += 4.0;
            leftLeg.z += 4.0;
            rightLeg.y += 0.2;
            leftLeg.y += 0.2;
            head.y += 4.2;
            body.y += 3.2;
            leftArm.y += 3.2;
            rightArm.y += 3.2;
        } else {
            body.xRot = 0.0;
        }

        if (rightArmPose != ArmPose.SPYGLASS) {
            bobModelPart(rightArm, ageInTicks, 1.0);
        }
        if (leftArmPose != ArmPose.SPYGLASS) {
            bobModelPart(leftArm, ageInTicks, -1.0);
        }

        if (swimAmount > 0.0F) {
            swimAnim(e, head, rightArm, leftArm, rightLeg, leftLeg, limbSwing, swimAmount, holdingGun);
        }
    }

    private static void poseRightArm(LivingEntity e, ArmPose pose, Part head, Part rightArm, Part leftArm,
                                     boolean crouching) {
        switch (pose) {
            case EMPTY -> rightArm.yRot = 0.0;
            case BLOCK -> {
                rightArm.xRot = rightArm.xRot * 0.5 - 0.9424779;
                rightArm.yRot = -Math.PI / 6.0;
            }
            case ITEM -> {
                rightArm.xRot = rightArm.xRot * 0.5 - Math.PI / 10.0;
                rightArm.yRot = 0.0;
            }
            case SPEAR -> {
                rightArm.xRot = rightArm.xRot * 0.5 - Math.PI;
                rightArm.yRot = 0.0;
            }
            case BOW -> bowPose(head, rightArm, leftArm, true);
            case GUN -> gunPose(e, head, rightArm, leftArm);
            case CROSSBOW_CHARGE -> animateCrossbowCharge(rightArm, leftArm, e, true);
            case CROSSBOW_HOLD -> animateCrossbowHold(rightArm, leftArm, head, true);
            case BRUSH -> {
                rightArm.xRot = rightArm.xRot * 0.5 - Math.PI / 5.0;
                rightArm.yRot = 0.0;
            }
            case SPYGLASS -> {
                rightArm.xRot = Mth.clamp(head.xRot - 1.9198622 - (crouching ? 0.2617994 : 0.0), -2.4, 3.3);
                rightArm.yRot = head.yRot - 0.2617994;
            }
            case TOOT_HORN -> {
                rightArm.xRot = Mth.clamp(head.xRot, -1.2, 1.2) - 1.4835298;
                rightArm.yRot = head.yRot - Math.PI / 6.0;
            }
        }
    }

    private static void poseLeftArm(LivingEntity e, ArmPose pose, Part head, Part rightArm, Part leftArm,
                                    boolean crouching) {
        switch (pose) {
            case EMPTY -> leftArm.yRot = 0.0;
            case BLOCK -> {
                leftArm.xRot = leftArm.xRot * 0.5 - 0.9424779;
                leftArm.yRot = Math.PI / 6.0;
            }
            case ITEM -> {
                leftArm.xRot = leftArm.xRot * 0.5 - Math.PI / 10.0;
                leftArm.yRot = 0.0;
            }
            case SPEAR -> {
                leftArm.xRot = leftArm.xRot * 0.5 - Math.PI;
                leftArm.yRot = 0.0;
            }
            case BOW -> bowPose(head, rightArm, leftArm, false);
            case GUN -> gunPose(e, head, rightArm, leftArm);
            case CROSSBOW_CHARGE -> animateCrossbowCharge(rightArm, leftArm, e, false);
            case CROSSBOW_HOLD -> animateCrossbowHold(rightArm, leftArm, head, false);
            case BRUSH -> {
                leftArm.xRot = leftArm.xRot * 0.5 - Math.PI / 5.0;
                leftArm.yRot = 0.0;
            }
            case SPYGLASS -> {
                leftArm.xRot = Mth.clamp(head.xRot - 1.9198622 - (crouching ? 0.2617994 : 0.0), -2.4, 3.3);
                leftArm.yRot = head.yRot + 0.2617994;
            }
            case TOOT_HORN -> {
                leftArm.xRot = Mth.clamp(head.xRot, -1.2, 1.2) - 1.4835298;
                leftArm.yRot = head.yRot + Math.PI / 6.0;
            }
        }
    }

    private static void bowPose(Part head, Part rightArm, Part leftArm, boolean mainRight) {
        if (mainRight) {
            rightArm.yRot = -0.1 + head.yRot;
            leftArm.yRot = 0.1 + head.yRot + 0.4;
        } else {
            rightArm.yRot = -0.1 + head.yRot - 0.4;
            leftArm.yRot = 0.1 + head.yRot;
        }
        rightArm.xRot = -Math.PI / 2.0 + head.xRot;
        leftArm.xRot = -Math.PI / 2.0 + head.xRot;
    }

    private static void gunPose(LivingEntity e, Part head, Part rightArm, Part leftArm) {
        if (!AhfConfig.gunArmPose()) {
            bowPose(head, rightArm, leftArm, true);
            return;
        }
        GunArmPose.Pose p = GunArmPose.resolve(AhfHooks.gunAimProgress(e));
        rightArm.xRot = p.rightX() + head.xRot;
        rightArm.yRot = p.rightY() + head.yRot;
        rightArm.zRot = p.rightZ();
        leftArm.xRot = p.leftX() + head.xRot;
        leftArm.yRot = p.leftY() + head.yRot;
        leftArm.zRot = p.leftZ();
    }

    private static void animateCrossbowHold(Part p1, Part p2, Part head, boolean right) {
        Part a = right ? p1 : p2;
        Part b = right ? p2 : p1;
        a.yRot = (right ? -0.3 : 0.3) + head.yRot;
        b.yRot = (right ? 0.6 : -0.6) + head.yRot;
        a.xRot = -Math.PI / 2.0 + head.xRot + 0.1;
        b.xRot = -1.5 + head.xRot;
    }

    private static void animateCrossbowCharge(Part p1, Part p2, LivingEntity e, boolean right) {
        Part a = right ? p1 : p2;
        Part b = right ? p2 : p1;
        a.yRot = right ? -0.8 : 0.8;
        a.xRot = -0.97079635;
        b.xRot = a.xRot;
        double f = CrossbowItem.getChargeDuration(e.getUseItem(), e);
        double f1 = f <= 0.0 ? 0.0 : Mth.clamp((float) e.getTicksUsingItem(), 0.0F, (float) f);
        double f2 = f <= 0.0 ? 0.0 : f1 / f;
        b.yRot = Mth.lerp(f2, 0.4, 0.85) * (right ? 1 : -1);
        b.xRot = Mth.lerp(f2, b.xRot, -Math.PI / 2.0);
    }

    private static void setupAttackAnimation(LivingEntity e, Part head, Part body, Part rightArm, Part leftArm) {
        double attackTime = e.getAttackAnim(1.0F);
        if (attackTime <= 0.0) {
            return;
        }
        HumanoidArm arm = getAttackArm(e);
        Part modelpart = arm == HumanoidArm.RIGHT ? rightArm : leftArm;
        double f = attackTime;
        body.yRot = Math.sin(Math.sqrt(f) * (Math.PI * 2.0)) * 0.2;
        if (arm == HumanoidArm.LEFT) {
            body.yRot *= -1.0;
        }
        rightArm.z = Math.sin(body.yRot) * 5.0;
        rightArm.x = -Math.cos(body.yRot) * 5.0;
        leftArm.z = -Math.sin(body.yRot) * 5.0;
        leftArm.x = Math.cos(body.yRot) * 5.0;
        rightArm.yRot += body.yRot;
        leftArm.yRot += body.yRot;
        leftArm.xRot += body.yRot;
        f = 1.0 - attackTime;
        f *= f;
        f *= f;
        f = 1.0 - f;
        double f1 = Math.sin(f * Math.PI);
        double f2 = Math.sin(attackTime * Math.PI) * -(head.xRot - 0.7) * 0.75;
        modelpart.xRot -= f1 * 1.2 + f2;
        modelpart.yRot += body.yRot * 2.0;
        modelpart.zRot += Math.sin(attackTime * Math.PI) * -0.4;
    }

    private static void swimAnim(LivingEntity e, Part head, Part rightArm, Part leftArm, Part rightLeg,
                                 Part leftLeg, double limbSwing, float swimAmount, boolean holdingGun) {
        double f5 = limbSwing % 26.0;
        HumanoidArm attackArm = getAttackArm(e);
        double attackTime = e.getAttackAnim(1.0F);
        double f1 = attackArm == HumanoidArm.RIGHT && attackTime > 0.0F ? 0.0 : swimAmount;
        double f2 = attackArm == HumanoidArm.LEFT && attackTime > 0.0F ? 0.0 : swimAmount;
        if (!e.isUsingItem() && !holdingGun) {
            if (f5 < 14.0) {
                leftArm.xRot = rotlerpRad(f2, leftArm.xRot, 0.0);
                rightArm.xRot = Mth.lerp(f1, rightArm.xRot, 0.0);
                leftArm.yRot = rotlerpRad(f2, leftArm.yRot, Math.PI);
                rightArm.yRot = Mth.lerp(f1, rightArm.yRot, Math.PI);
                leftArm.zRot = rotlerpRad(f2, leftArm.zRot,
                        Math.PI + 1.8707964 * quadraticArmUpdate(f5) / quadraticArmUpdate(14.0));
                rightArm.zRot = Mth.lerp(f1, rightArm.zRot,
                        Math.PI - 1.8707964 * quadraticArmUpdate(f5) / quadraticArmUpdate(14.0));
            } else if (f5 < 22.0) {
                double f6 = (f5 - 14.0) / 8.0;
                leftArm.xRot = rotlerpRad(f2, leftArm.xRot, (Math.PI / 2.0) * f6);
                rightArm.xRot = Mth.lerp(f1, rightArm.xRot, (Math.PI / 2.0) * f6);
                leftArm.yRot = rotlerpRad(f2, leftArm.yRot, Math.PI);
                rightArm.yRot = Mth.lerp(f1, rightArm.yRot, Math.PI);
                leftArm.zRot = rotlerpRad(f2, leftArm.zRot, 5.012389 - 1.8707964 * f6);
                rightArm.zRot = Mth.lerp(f1, rightArm.zRot, 1.2707963 + 1.8707964 * f6);
            } else if (f5 < 26.0) {
                double f3 = (f5 - 22.0) / 4.0;
                leftArm.xRot = rotlerpRad(f2, leftArm.xRot, (Math.PI / 2.0) - (Math.PI / 2.0) * f3);
                rightArm.xRot = Mth.lerp(f1, rightArm.xRot, (Math.PI / 2.0) - (Math.PI / 2.0) * f3);
                leftArm.yRot = rotlerpRad(f2, leftArm.yRot, Math.PI);
                rightArm.yRot = Mth.lerp(f1, rightArm.yRot, Math.PI);
                leftArm.zRot = rotlerpRad(f2, leftArm.zRot, Math.PI);
                rightArm.zRot = Mth.lerp(f1, rightArm.zRot, Math.PI);
            }
        }
        leftLeg.xRot = Mth.lerp(swimAmount, leftLeg.xRot, 0.3 * Math.cos(limbSwing * 0.33333334 + Math.PI));
        rightLeg.xRot = Mth.lerp(swimAmount, rightLeg.xRot, 0.3 * Math.cos(limbSwing * 0.33333334));
    }

    private static void bobModelPart(Part part, double ageInTicks, double sign) {
        part.zRot += sign * (Math.cos(ageInTicks * 0.09) * 0.05 + 0.05);
        part.xRot += sign * Math.sin(ageInTicks * 0.067) * 0.05;
    }

    private static ArmPose getArmPose(LivingEntity e, InteractionHand hand) {
        ItemStack stack = e.getItemInHand(hand);
        if (stack.isEmpty()) {
            return ArmPose.EMPTY;
        }
        if (AhfHooks.isHeldGun(stack)) {
            return hand == InteractionHand.MAIN_HAND ? ArmPose.GUN : ArmPose.EMPTY;
        }
        if (e.getUsedItemHand() == hand && e.getUseItemRemainingTicks() > 0) {
            UseAnim anim = stack.getUseAnimation();
            switch (anim) {
                case BLOCK:
                    return ArmPose.BLOCK;
                case BOW:
                    return ArmPose.BOW;
                case SPEAR:
                    return ArmPose.SPEAR;
                case CROSSBOW:
                    if (hand == e.getUsedItemHand()) {
                        return ArmPose.CROSSBOW_CHARGE;
                    }
                    break;
                case SPYGLASS:
                    return ArmPose.SPYGLASS;
                case TOOT_HORN:
                    return ArmPose.TOOT_HORN;
                case BRUSH:
                    return ArmPose.BRUSH;
                default:
                    break;
            }
        } else if (!e.swinging && stack.getItem() instanceof CrossbowItem && CrossbowItem.isCharged(stack)) {
            return ArmPose.CROSSBOW_HOLD;
        }
        return ArmPose.ITEM;
    }

    private static HumanoidArm getAttackArm(LivingEntity e) {
        HumanoidArm main = e.getMainArm();
        return e.swingingArm == InteractionHand.MAIN_HAND ? main : main.getOpposite();
    }

    private static double rotlerpRad(double pct, double from, double to) {
        double delta = to - from;
        while (delta >= Math.PI) {
            delta -= 2.0 * Math.PI;
        }
        while (delta < -Math.PI) {
            delta += 2.0 * Math.PI;
        }
        return from + pct * delta;
    }

    private static double quadraticArmUpdate(double x) {
        return -65.0 * x + x * x;
    }

    /** Upper / lower halves of a bendable part; {@code pre} = waist bend (arms), null = none. */
    private static void limb(Part p, Matrix4d pre, double pad, LocalRig rig, LocalRig.Slot upper,
                             LocalRig.Slot lower) {
        Matrix4d m = p.matrix();
        if (pre != null) {
            m.mulLocal(pre);
        }
        upper.set(rig, toObb(p, m, false, pad));
        lower.set(rig, toObb(p, bent(p, m), true, pad));
    }

    /** {@code m T(c) R(bend) T(-c)}, c = box centre (PA / bendy-lib bend pivot), part px. */
    private static Matrix4d bent(Part p, Matrix4d m) {
        Matrix4d out = new Matrix4d(m);
        if (p.bend != 0.0) {
            double cx = p.ox + p.sx / 2.0, cy = p.oy + p.sy / 2.0, cz = p.oz + p.sz / 2.0;
            double axis = -p.bendAxis;
            out.translate(cx, cy, cz).rotate(p.bend, Math.cos(axis), 0.0, Math.sin(axis)).translate(-cx, -cy, -cz);
        }
        return out;
    }

    /** Box of {@code p} posed by {@code m} (part px -> model px); {@code half}: null = whole, false upper, true lower. */
    private static Obb toObb(Part p, Matrix4d m, Boolean half, double pad) {
        double sy = half == null ? p.sy : p.sy / 2.0;
        double oy = half == Boolean.TRUE ? p.oy + sy : p.oy;
        double cx = p.ox + p.sx / 2.0;
        double cy = oy + sy / 2.0;
        double cz = p.oz + p.sz / 2.0;
        Vec3 centre = toLocalPoint(at(m, cx, cy, cz));
        Vec3 vx = toLocalPoint(at(m, cx + p.sx / 2.0, cy, cz)).subtract(centre);
        Vec3 vy = toLocalPoint(at(m, cx, cy + sy / 2.0, cz)).subtract(centre);
        Vec3 vz = toLocalPoint(at(m, cx, cy, cz + p.sz / 2.0)).subtract(centre);
        Vec3 halfExtent = new Vec3(vx.length() + pad, vy.length() + pad, vz.length() + pad);
        return new Obb(centre, vx.normalize(), vy.normalize(), vz.normalize(), halfExtent, p.limb);
    }

    private static Vec3 at(Matrix4d m, double x, double y, double z) {
        Vector3d v = m.transformPosition(x, y, z, new Vector3d());
        return new Vec3(v.x, v.y, v.z);
    }

    private static Vec3 toLocalPoint(Vec3 model) {
        double x = -MODEL_SCALE * model.x * UNIT;
        double y = MODEL_SCALE * (Y_SHIFT - model.y * UNIT);
        double z = -MODEL_SCALE * model.z * UNIT;
        return new Vec3(x, y, z);
    }

    private enum ArmPose {
        EMPTY(false), ITEM(false), BLOCK(false), BOW(true), SPEAR(false),
        CROSSBOW_CHARGE(true), CROSSBOW_HOLD(true), SPYGLASS(false), TOOT_HORN(false),
        BRUSH(false), GUN(true);

        final boolean twoHanded;

        ArmPose(boolean twoHanded) {
            this.twoHanded = twoHanded;
        }
    }

    /** Bendable parts split at the bend pivot: {@code chest} (top, bent) / {@code torso}, upper arm / forearm, thigh / shin. */
    public static final class LocalRig {
        public static final Slot[] SLOTS = Slot.values();
        public Obb head;
        public Obb torso;
        public Obb chest;
        public Obb leftArm;
        public Obb leftForearm;
        public Obb rightArm;
        public Obb rightForearm;
        public Obb leftLeg;
        public Obb leftShin;
        public Obb rightLeg;
        public Obb rightShin;

        private Obb[] all;

        public Obb[] all() {
            Obb[] a = all;
            if (a == null) {
                a = new Obb[SLOTS.length];
                for (Slot s : SLOTS) {
                    a[s.ordinal()] = s.get(this);
                }
                all = a;
            }
            return a;
        }

        public enum Slot {
            HEAD(HitboxPart.HEAD),
            TORSO(HitboxPart.TORSO),
            CHEST(HitboxPart.TORSO),
            LEFT_ARM(HitboxPart.LEFT_ARM),
            LEFT_FOREARM(HitboxPart.LEFT_ARM),
            RIGHT_ARM(HitboxPart.RIGHT_ARM),
            RIGHT_FOREARM(HitboxPart.RIGHT_ARM),
            LEFT_LEG(HitboxPart.LEFT_LEG),
            LEFT_SHIN(HitboxPart.LEFT_LEG),
            RIGHT_LEG(HitboxPart.RIGHT_LEG),
            RIGHT_SHIN(HitboxPart.RIGHT_LEG);

            public final HitboxPart limb;

            Slot(HitboxPart limb) {
                this.limb = limb;
            }

            public Obb get(LocalRig r) {
                return switch (this) {
                    case HEAD -> r.head;
                    case TORSO -> r.torso;
                    case CHEST -> r.chest;
                    case LEFT_ARM -> r.leftArm;
                    case LEFT_FOREARM -> r.leftForearm;
                    case RIGHT_ARM -> r.rightArm;
                    case RIGHT_FOREARM -> r.rightForearm;
                    case LEFT_LEG -> r.leftLeg;
                    case LEFT_SHIN -> r.leftShin;
                    case RIGHT_LEG -> r.rightLeg;
                    case RIGHT_SHIN -> r.rightShin;
                };
            }

            public void set(LocalRig r, Obb o) {
                switch (this) {
                    case HEAD -> r.head = o;
                    case TORSO -> r.torso = o;
                    case CHEST -> r.chest = o;
                    case LEFT_ARM -> r.leftArm = o;
                    case LEFT_FOREARM -> r.leftForearm = o;
                    case RIGHT_ARM -> r.rightArm = o;
                    case RIGHT_FOREARM -> r.rightForearm = o;
                    case LEFT_LEG -> r.leftLeg = o;
                    case LEFT_SHIN -> r.leftShin = o;
                    case RIGHT_LEG -> r.rightLeg = o;
                    case RIGHT_SHIN -> r.rightShin = o;
                }
                r.all = null;
            }
        }
    }

    private static final class Part {
        final double ox, oy, oz, sx, sy, sz;
        final HitboxPart limb;
        double x, y, z;
        double xRot, yRot, zRot;
        double bendAxis, bend;

        Part(double ox, double oy, double oz, double sx, double sy, double sz,
             double px, double py, double pz, HitboxPart limb) {
            this.ox = ox;
            this.oy = oy;
            this.oz = oz;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.x = px;
            this.y = py;
            this.z = pz;
            this.limb = limb;
        }

        /** 3 px arm cube: inner face kept, {@code shift} = px the box origin moves (right arm 1). */
        Part slim(double shift) {
            return new Part(ox + shift, oy, oz, sx - 1.0, sy, sz, x, y, z, limb);
        }

        double[] channels(double[] v) {
            v[0] = x;
            v[1] = y;
            v[2] = z;
            v[3] = xRot;
            v[4] = yRot;
            v[5] = zRot;
            v[PoseClip.BEND_AXIS] = bendAxis;
            v[PoseClip.BEND] = bend;
            return v;
        }

        void set(double[] v) {
            x = v[0];
            y = v[1];
            z = v[2];
            xRot = v[3];
            yRot = v[4];
            zRot = v[5];
            bendAxis = v[PoseClip.BEND_AXIS];
            bend = v[PoseClip.BEND];
        }

        /** ModelPart transform: {@code T(x, y, z) Rz Ry Rx}, part px -> model px. */
        Matrix4d matrix() {
            return new Matrix4d().translation(x, y, z).rotateZYX(zRot, yRot, xRot);
        }
    }
}
