package com.wf.ahf.client.pose;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.wf.ahf.client.body.BodyRenderer;
import com.wf.ahf.hook.AhfHooks;
import com.wf.ahf.pose.FootIk;
import com.wf.ahf.pose.GunPoses;
import com.wf.ahf.pose.PoseClip;
import com.wf.ahf.rig.HumanoidRig;
import com.wf.ahf.stance.StancePose;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3fc;

import java.util.Arrays;
import java.util.Objects;

/**
 * Drawn pose of stance + {@link GunPoses} sets over the vanilla pose, same arithmetic as {@link HumanoidRig}'s
 * server stand-in (layers lower -> upper -> empty -> one-shot -> PRONE level -> rotation, then stance); lower / upper / sit crossfade
 * {@link PoseClip#FADE_TICKS} when their clip changes. Render thread. Submit pipeline: per avatar {@link #whole} +
 * {@link #item} at submit, {@link #parts} at every {@code setupAnim} (submit + draw) => frames cached per entity.
 */
public final class RenderPose {

    private static final int CH = PoseClip.CHANNELS;
    private static final Int2ObjectOpenHashMap<Frame> FRAMES = new Int2ObjectOpenHashMap<>();
    private static final double[][] V = new double[PoseClip.BONES.length][CH];
    /** Parts riding {@link FootIk}'s body drop besides the legs. */
    private static final double[][] CARRIED = {V[PoseClip.HEAD], V[PoseClip.TORSO], V[PoseClip.RIGHT_ARM],
            V[PoseClip.LEFT_ARM]};
    private static final double[][] ARMS = new double[2][CH];
    private static final float[] TURN = new float[2];

    private RenderPose() {
    }

    /** Crossfade of one clip layer ({@link #LOWER}, {@link #UPPER}): current clip, the one left behind, fade clock. */
    private static final class Fade {
        Identifier set, fromSet;
        String name, from;
        double start = Double.NEGATIVE_INFINITY;

        void track(@Nullable Identifier set, @Nullable String name, double now) {
            if (!Objects.equals(this.set, set) || !Objects.equals(this.name, name)) {
                fromSet = this.set;
                from = this.name;
                this.set = set;
                this.name = name;
                start = now;
            }
        }

        boolean fading(double now) {
            return now - start < PoseClip.FADE_TICKS;
        }
    }

    private static final int LOWER = 0, UPPER = 1, SIT = 2;
    private static final Int2ObjectOpenHashMap<Fade[]> FADES = new Int2ObjectOpenHashMap<>();
    private static final double[][] FROM = new double[PoseClip.BONES.length][CH];
    private static final double[][] TO = new double[PoseClip.BONES.length][CH];
    private static final double[][] SAT = new double[PoseClip.BONES.length][CH];

    private static final class Frame {
        final LivingEntity entity;
        final float partialTick;
        final int tick;
        final double now;
        final @Nullable StancePose stance;
        final @Nullable GunPoses.Selection sel;
        final Fade[] fades;
        /** Whole-player + item channels ({@link PoseClip#BONES} order). */
        final double[][] whole = new double[PoseClip.BONES.length][CH];
        boolean wholeDone;

        Frame(LivingEntity e, float pt) {
            entity = e;
            partialTick = pt;
            tick = e.tickCount;
            now = e.tickCount + pt;
            stance = StancePose.of(e, pt);
            sel = GunPoses.select(e, Math.min(e.walkAnimation.speed(pt), 1.0F));
            Fade[] f = FADES.get(e.getId());
            if (f == null) {
                if (FADES.size() > 256) {
                    FADES.clear();
                }
                f = new Fade[]{new Fade(), new Fade(), new Fade()};
                FADES.put(e.getId(), f);
            }
            fades = f;
            fades[LOWER].track(sel == null ? null : sel.set(), sel == null ? null : sel.lower(), now);
            fades[UPPER].track(sel == null ? null : sel.set(), sel == null ? null : sel.upper(), now);
            fades[SIT].track(sel == null ? null : sel.set(), sel == null ? null : sel.sit(), now);
        }

        boolean active() {
            return stance != null || sel != null || fades[LOWER].fading(now) || fades[UPPER].fading(now);
        }

        /** {@code l}'s clip over {@code v}, faded in from the clip it replaced (or from the incoming pose). */
        private void layer(Fade l, double[][] v, double walk) {
            if (!l.fading(now)) {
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

        void layers(double[][] v, boolean bones) {
            double walk = entity.walkAnimation.position(partialTick);
            if (sel != null || fades[LOWER].fading(now) || fades[UPPER].fading(now)) {
                layer(fades[LOWER], v, walk);
                layer(fades[UPPER], v, walk);
            }
            if (sel != null) {
                HumanoidRig.layer(sel.set(), GunPoses.EMPTY, v, walk);
                GunPoses.applyOnce(entity, v, partialTick);
                if (sel.lying()) {
                    for (int b = 0; b < v.length; b++) {
                        System.arraycopy(v[b], 0, SAT[b], 0, CH);
                    }
                    layer(fades[SIT], SAT, walk);
                    GunPoses.level(entity, partialTick, sel, SAT, v);
                }
                Vector3fc offset = AhfHooks.itemOffset(entity);
                if (offset != null) {
                    for (int item = PoseClip.RIGHT_ITEM; item <= PoseClip.LEFT_ITEM; item++) {
                        v[item][0] += offset.x() * 16.0;
                        v[item][1] += offset.y() * 16.0;
                        v[item][2] += offset.z() * 16.0;
                    }
                }
                double lie = GunPoses.lie(entity, partialTick);
                if (bones) {
                    for (int b = 0; b < PoseClip.BODY; b++) {
                        GunPoses.adjust(entity, partialTick, lie, b, v[b], null);
                    }
                }
                GunPoses.adjust(entity, partialTick, lie, PoseClip.BODY, v[PoseClip.BODY],
                        bones ? v[PoseClip.TORSO] : null);
            }
            if (stance != null) {
                if (bones) {
                    for (int b = 0; b < PoseClip.BODY; b++) {
                        stance.apply(b, v[b]);
                    }
                }
                stance.body(v[PoseClip.BODY]);
            }
        }

        void ensureWhole() {
            if (!wholeDone) {
                wholeDone = true;
                layers(whole, false);
            }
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

    /** The drawn avatar; null => not in the client level (menu previews). */
    public static @Nullable LivingEntity entity(Object state) {
        if (state instanceof AvatarRenderState s && Minecraft.getInstance().level != null
                && Minecraft.getInstance().level.getEntity(s.id) instanceof LivingEntity e) {
            return e;
        }
        return null;
    }

    private static @Nullable Frame frame(LivingEntity e, float pt) {
        Frame f = FRAMES.get(e.getId());
        if (f == null || f.entity != e || f.partialTick != pt || f.tick != e.tickCount) {
            if (FRAMES.size() > 256) {
                FRAMES.clear();
            }
            f = new Frame(e, pt);
            FRAMES.put(e.getId(), f);
        }
        return f.active() ? f : null;
    }

    /** {@code setupRotations} RETURN: whole-player transform about the hip. */
    public static void whole(LivingEntity e, float pt, PoseStack pose) {
        Frame f = frame(e, pt);
        if (f == null) {
            return;
        }
        f.ensureWhole();
        double[] w = f.whole[PoseClip.BODY];
        pose.translate(w[0], w[1] + StancePose.PIVOT_Y, w[2]);
        pose.mulPose(Axis.ZP.rotation((float) w[5]));
        pose.mulPose(Axis.YP.rotation((float) w[4]));
        pose.mulPose(Axis.XP.rotation((float) w[3]));
        pose.translate(0.0, -StancePose.PIVOT_Y, 0.0);
    }

    /**
     * {@code HumanoidModel.setupAnim} RETURN: the layers over {@code m}'s parts.
     *
     * @param bends out: posed bends ({@link BodyRenderer} slots), in = zero
     * @return false => untouched
     */
    public static boolean parts(HumanoidModel<?> m, LivingEntity e, float pt, float[] bends) {
        Frame f = frame(e, pt);
        if (f == null) {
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
        boolean armsFree = f.sel != null && GunPoses.armsFree(e);
        if (armsFree) {
            System.arraycopy(V[PoseClip.RIGHT_ARM], 0, ARMS[0], 0, CH);
            System.arraycopy(V[PoseClip.LEFT_ARM], 0, ARMS[1], 0, CH);
        }
        f.layers(V, true);
        if (armsFree) {
            System.arraycopy(ARMS[0], 0, V[PoseClip.RIGHT_ARM], 0, CH);
            System.arraycopy(ARMS[1], 0, V[PoseClip.LEFT_ARM], 0, CH);
        }
        if (AhfHooks.headTurn(e, TURN)) {
            V[PoseClip.HEAD][3] += TURN[0];
            V[PoseClip.HEAD][5] += TURN[1];
        }
        HumanoidRig.plantFeet(e, pt, V[PoseClip.RIGHT_LEG], V[PoseClip.LEFT_LEG], CARRIED, V[PoseClip.BODY]);
        PoseClip.socket(V, m instanceof BodyRenderer.SlimArms slim && slim.ahf$slim());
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

    private static void unbend(float[] bends, int slot, double[] v) {
        bends[slot * 2] = (float) v[PoseClip.BEND_AXIS];
        bends[slot * 2 + 1] = (float) v[PoseClip.BEND];
    }

    /** {@code ItemInHandLayer} before the item submits: item channels ({@code right_item} / {@code left_item}). */
    public static void item(LivingEntity e, float pt, HumanoidArm arm, PoseStack pose) {
        Frame f = frame(e, pt);
        if (f == null) {
            return;
        }
        f.ensureWhole();
        double[] it = f.whole[arm == HumanoidArm.LEFT ? PoseClip.LEFT_ITEM : PoseClip.RIGHT_ITEM];
        pose.translate(it[0] / 16.0, it[1] / 16.0, it[2] / 16.0);
        pose.mulPose(Axis.ZP.rotation((float) it[5]));
        pose.mulPose(Axis.YP.rotation((float) it[4]));
        pose.mulPose(Axis.XP.rotation((float) it[3]));
    }
}
