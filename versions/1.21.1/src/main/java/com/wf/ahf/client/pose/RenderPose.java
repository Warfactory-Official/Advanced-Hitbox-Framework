package com.wf.ahf.client.pose;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.wf.ahf.client.body.BodyRenderer;
import com.wf.ahf.hook.AhfHooks;
import com.wf.ahf.pose.FootIk;
import com.wf.ahf.pose.GunPoses;
import com.wf.ahf.pose.PoseClip;
import com.wf.ahf.rig.HumanoidRig;
import com.wf.ahf.stance.AhfStance;
import com.wf.ahf.stance.StancePose;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3fc;

import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

/**
 * Drawn pose of stance + {@link GunPoses} sets over the vanilla pose, same arithmetic as {@link HumanoidRig}'s
 * server stand-in (layers lower -> upper -> empty -> one-shot -> PRONE level -> rotation, then stance); lower / upper / sit crossfade
 * {@link PoseClip#FADE_TICKS} when their clip changes. Render thread. Order per draw:
 * {@link #whole} (setupRotations) -> {@link #parts} (setupAnim) -> {@link #item}.
 */
public final class RenderPose {

    private static final int CH = PoseClip.CHANNELS;

    private static LivingEntity entity;
    private static float partialTick;
    private static int tick = Integer.MIN_VALUE;
    private static @Nullable StancePose stance;
    private static @Nullable GunPoses.Selection sel;
    private static boolean wholeDone;
    /** Whole-player + item channels of the frame ({@link PoseClip#BONES} order). */
    private static final double[][] WHOLE = new double[PoseClip.BONES.length][CH];
    private static final double[][] V = new double[PoseClip.BONES.length][CH];
    private static final double[] FOOTING = new double[AhfHooks.Footing.VALUES];
    /** Parts riding {@link FootIk}'s body drop besides the legs. */
    private static final double[][] CARRIED = {V[PoseClip.HEAD], V[PoseClip.TORSO], V[PoseClip.RIGHT_ARM],
            V[PoseClip.LEFT_ARM]};
    private static final double[][] ARMS = new double[2][CH];
    private static final float[] TURN = new float[2];
    /** First-person hands: vanilla pose. */
    public static boolean firstPerson;

    private RenderPose() {
    }

    /** Crossfade of one clip layer ({@link #LOWER}, {@link #UPPER}): current clip, the one left behind, fade clock. */
    private static final class Fade {
        ResourceLocation set, fromSet;
        String name, from;
        double start = Double.NEGATIVE_INFINITY;
    }

    private static final int LOWER = 0, UPPER = 1, SIT = 2;
    private static final Map<LivingEntity, Fade[]> FADES = new WeakHashMap<>();
    private static Fade[] fades;
    private static double now;

    private static boolean frame(LivingEntity e, float pt) {
        if (e != entity || pt != partialTick || e.tickCount != tick) {
            entity = e;
            partialTick = pt;
            tick = e.tickCount;
            now = e.tickCount + pt;
            stance = StancePose.of(e, pt);
            sel = GunPoses.select(e, Math.min(e.walkAnimation.speed(pt), 1.0F));
            fades = FADES.computeIfAbsent(e, k -> new Fade[]{new Fade(), new Fade(), new Fade()});
            track(fades[LOWER], sel == null ? null : sel.set(), sel == null ? null : sel.lower());
            track(fades[UPPER], sel == null ? null : sel.set(), sel == null ? null : sel.upper());
            track(fades[SIT], sel == null ? null : sel.set(), sel == null ? null : sel.sit());
            wholeDone = false;
        }
        return stance != null || sel != null || fading(fades[LOWER]) || fading(fades[UPPER]) || stepping(e, pt);
    }

    private static void track(Fade l, ResourceLocation set, String name) {
        if (!Objects.equals(l.set, set) || !Objects.equals(l.name, name)) {
            l.fromSet = l.set;
            l.from = l.name;
            l.set = set;
            l.name = name;
            l.start = now;
        }
    }

    private static boolean stepping(LivingEntity e, float pt) {
        return AhfHooks.footing(e, pt, 0, 0, 0, FOOTING) > 0.0;
    }

    private static boolean fading(Fade l) {
        return now - l.start < PoseClip.FADE_TICKS;
    }

    private static final double[][] FROM = new double[PoseClip.BONES.length][CH];
    private static final double[][] TO = new double[PoseClip.BONES.length][CH];
    private static final double[][] SAT = new double[PoseClip.BONES.length][CH];

    /** {@code l}'s clip over {@code v}, faded in from the clip it replaced (or from the incoming pose). */
    private static void layer(Fade l, double[][] v, double walk) {
        if (!fading(l)) {
            HumanoidRig.layer(l.set, l.name, v, walk);
            return;
        }
        for (int b = 0; b < v.length; b++) {
            System.arraycopy(v[b], 0, FROM[b], 0, CH);
            System.arraycopy(v[b], 0, TO[b], 0, CH);
        }
        HumanoidRig.layer(l.fromSet, l.from, FROM, walk);
        HumanoidRig.layer(l.set, l.name, TO, walk);
        double w = PoseClip.fadeIn(now - l.start, PoseClip.FADE_TICKS);
        for (int b = 0; b < v.length; b++) {
            mix(FROM[b], TO[b], w);
            System.arraycopy(TO[b], 0, v[b], 0, CH);
        }
    }

    /** {@code to = from + (to - from) * t}: positions + bend linear, ZYX rotation slerped. */
    private static void mix(double[] from, double[] to, double t) {
        for (int ch : new int[]{0, 1, 2, PoseClip.BEND_AXIS, PoseClip.BEND}) {
            to[ch] = from[ch] + (to[ch] - from[ch]) * t;
        }
        Matrix3d m = new Matrix3d().set(new Quaterniond().rotationZYX(from[5], from[4], from[3])
                .slerp(new Quaterniond().rotationZYX(to[5], to[4], to[3]), t));
        to[3] = Math.atan2(m.m12, m.m22);
        to[4] = Math.asin(Math.clamp(-m.m02, -1.0, 1.0));
        to[5] = Math.atan2(m.m01, m.m00);
    }

    private static void layers(double[][] v, boolean bones) {
        LivingEntity e = entity;
        if (sel != null || fading(fades[LOWER]) || fading(fades[UPPER])) {
            double walk = e.walkAnimation.position(partialTick);
            layer(fades[LOWER], v, walk);
            layer(fades[UPPER], v, walk);
        }
        if (sel != null) {
            double walk = e.walkAnimation.position(partialTick);
            HumanoidRig.layer(sel.set(), GunPoses.EMPTY, v, walk);
            GunPoses.applyOnce(e, v, partialTick);
            if (sel.lying()) {
                for (int b = 0; b < v.length; b++) {
                    System.arraycopy(v[b], 0, SAT[b], 0, CH);
                }
                layer(fades[SIT], SAT, walk);
                GunPoses.level(e, partialTick, sel, SAT, v);
            }
            Vector3fc offset = AhfHooks.itemOffset(e);
            if (offset != null) {
                for (int item = PoseClip.RIGHT_ITEM; item <= PoseClip.LEFT_ITEM; item++) {
                    v[item][0] += offset.x() * 16.0;
                    v[item][1] += offset.y() * 16.0;
                    v[item][2] += offset.z() * 16.0;
                }
            }
            double lie = GunPoses.lie(e, partialTick);
            if (bones) {
                for (int b = 0; b < PoseClip.BODY; b++) {
                    GunPoses.adjust(e, partialTick, lie, b, v[b], null);
                }
            }
            GunPoses.adjust(e, partialTick, lie, PoseClip.BODY, v[PoseClip.BODY], bones ? v[PoseClip.TORSO] : null);
        }
        if (stance != null) {
            if (bones) {
                for (int b = 0; b < PoseClip.BODY; b++) {
                    stance.apply(b, v[b]);
                }
            }
            stance.body(v[PoseClip.BODY]);
        }
        HumanoidRig.lean(e, partialTick, v[PoseClip.BODY]);
    }

    private static void ensureWhole() {
        if (!wholeDone) {
            wholeDone = true;
            for (double[] b : WHOLE) {
                Arrays.fill(b, 0.0);
            }
            layers(WHOLE, false);
        }
    }

    /** {@code setupRotations} RETURN: whole-player transform about the hip. */
    public static void whole(LivingEntity e, float pt, PoseStack pose) {
        if (firstPerson || !frame(e, pt)) {
            return;
        }
        ensureWhole();
        double[] w = WHOLE[PoseClip.BODY];
        pose.translate(w[0], w[1] + StancePose.PIVOT_Y, w[2]);
        pose.mulPose(Axis.ZP.rotation((float) w[5]));
        pose.mulPose(Axis.YP.rotation((float) w[4]));
        pose.mulPose(Axis.XP.rotation((float) w[3]));
        pose.translate(0.0, -StancePose.PIVOT_Y, 0.0);
    }

    /**
     * {@code setupAnim} RETURN: the layers over {@code m}'s parts.
     *
     * @param bends in: the model's bends ({@link BodyRenderer#sourceBends}); out: posed bends
     * @return false => untouched
     */
    public static boolean parts(PlayerModel<?> m, LivingEntity e, float pt, float[] bends) {
        if (firstPerson || !frame(e, pt)) {
            return false;
        }
        for (double[] b : V) {
            Arrays.fill(b, 0.0);
        }
        read(m.head, V[PoseClip.HEAD]);
        read(m.body, V[PoseClip.TORSO]);
        read(m.rightArm, V[PoseClip.RIGHT_ARM]);
        read(m.leftArm, V[PoseClip.LEFT_ARM]);
        read(m.rightLeg, V[PoseClip.RIGHT_LEG]);
        read(m.leftLeg, V[PoseClip.LEFT_LEG]);
        bend(bends, BodyRenderer.WAIST, V[PoseClip.TORSO]);
        bend(bends, BodyRenderer.RIGHT_ARM, V[PoseClip.RIGHT_ARM]);
        bend(bends, BodyRenderer.LEFT_ARM, V[PoseClip.LEFT_ARM]);
        bend(bends, BodyRenderer.RIGHT_LEG, V[PoseClip.RIGHT_LEG]);
        bend(bends, BodyRenderer.LEFT_LEG, V[PoseClip.LEFT_LEG]);
        boolean armsFree = sel != null && GunPoses.armsFree(e);
        if (armsFree) {
            System.arraycopy(V[PoseClip.RIGHT_ARM], 0, ARMS[0], 0, CH);
            System.arraycopy(V[PoseClip.LEFT_ARM], 0, ARMS[1], 0, CH);
        }
        layers(V, true);
        if (armsFree) {
            System.arraycopy(ARMS[0], 0, V[PoseClip.RIGHT_ARM], 0, CH);
            System.arraycopy(ARMS[1], 0, V[PoseClip.LEFT_ARM], 0, CH);
        }
        if (AhfHooks.headTurn(e, TURN)) {
            V[PoseClip.HEAD][3] += TURN[0];
            V[PoseClip.HEAD][5] += TURN[1];
        }
        if (AhfStance.headLook(e, pt, TURN)) {
            V[PoseClip.HEAD][4] += TURN[0] * Mth.DEG_TO_RAD;
            V[PoseClip.HEAD][3] += TURN[1] * Mth.DEG_TO_RAD;
        }
        HumanoidRig.plantFeet(e, pt, V[PoseClip.RIGHT_LEG], V[PoseClip.LEFT_LEG], CARRIED, V[PoseClip.BODY]);
        PoseClip.socket(V, ((BodyRenderer.SlimArms) m).ahf$slim());
        write(m.head, V[PoseClip.HEAD]);
        write(m.body, V[PoseClip.TORSO]);
        write(m.rightArm, V[PoseClip.RIGHT_ARM]);
        write(m.leftArm, V[PoseClip.LEFT_ARM]);
        write(m.rightLeg, V[PoseClip.RIGHT_LEG]);
        write(m.leftLeg, V[PoseClip.LEFT_LEG]);
        double[] torso = V[PoseClip.TORSO], whole = V[PoseClip.BODY];
        torso[PoseClip.BEND_AXIS] += whole[PoseClip.BEND_AXIS];
        torso[PoseClip.BEND] += whole[PoseClip.BEND];
        unbend(bends, BodyRenderer.WAIST, torso);
        unbend(bends, BodyRenderer.RIGHT_ARM, V[PoseClip.RIGHT_ARM]);
        unbend(bends, BodyRenderer.LEFT_ARM, V[PoseClip.LEFT_ARM]);
        unbend(bends, BodyRenderer.RIGHT_LEG, V[PoseClip.RIGHT_LEG]);
        unbend(bends, BodyRenderer.LEFT_LEG, V[PoseClip.LEFT_LEG]);
        m.hat.copyFrom(m.head);
        m.jacket.copyFrom(m.body);
        m.leftSleeve.copyFrom(m.leftArm);
        m.rightSleeve.copyFrom(m.rightArm);
        m.leftPants.copyFrom(m.leftLeg);
        m.rightPants.copyFrom(m.rightLeg);
        return true;
    }

    private static void read(ModelPart p, double[] v) {
        v[0] = p.x;
        v[1] = p.y;
        v[2] = p.z;
        v[3] = p.xRot;
        v[4] = p.yRot;
        v[5] = p.zRot;
    }

    private static void write(ModelPart p, double[] v) {
        p.x = (float) v[0];
        p.y = (float) v[1];
        p.z = (float) v[2];
        p.xRot = (float) v[3];
        p.yRot = (float) v[4];
        p.zRot = (float) v[5];
    }

    private static void bend(float[] bends, int slot, double[] v) {
        v[PoseClip.BEND_AXIS] = bends[slot * 2];
        v[PoseClip.BEND] = bends[slot * 2 + 1];
    }

    private static void unbend(float[] bends, int slot, double[] v) {
        bends[slot * 2] = (float) v[PoseClip.BEND_AXIS];
        bends[slot * 2 + 1] = (float) v[PoseClip.BEND];
    }

    /** {@code ItemInHandLayer} before the item draws: item channels of the frame ({@code right_item} / {@code left_item}). */
    public static void item(LivingEntity e, HumanoidArm arm, PoseStack pose) {
        if (firstPerson || e != entity || !wholeDone) {
            return;
        }
        double[] it = WHOLE[arm == HumanoidArm.LEFT ? PoseClip.LEFT_ITEM : PoseClip.RIGHT_ITEM];
        pose.translate(it[0] / 16.0, it[1] / 16.0, it[2] / 16.0);
        pose.mulPose(Axis.ZP.rotation((float) it[5]));
        pose.mulPose(Axis.YP.rotation((float) it[4]));
        pose.mulPose(Axis.XP.rotation((float) it[3]));
    }
}
