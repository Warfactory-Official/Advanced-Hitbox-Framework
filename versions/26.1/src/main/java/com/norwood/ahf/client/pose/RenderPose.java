package com.norwood.ahf.client.pose;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.norwood.ahf.client.body.BodyRenderer;
import com.norwood.ahf.pose.GunPoses;
import com.norwood.ahf.pose.PoseClip;
import com.norwood.ahf.rig.HumanoidRig;
import com.norwood.ahf.stance.StancePose;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

/**
 * Drawn pose of stance + {@link GunPoses} sets over the vanilla pose, same arithmetic as {@link HumanoidRig}'s
 * server stand-in (layers lower -> upper -> empty -> rotation, then stance). Render thread. Submit pipeline: per
 * avatar {@link #whole} + {@link #item} at submit, {@link #parts} at every {@code setupAnim} (submit + draw) =>
 * frames cached per entity. No one-shots.
 */
public final class RenderPose {

    private static final int CH = PoseClip.CHANNELS;
    private static final Int2ObjectOpenHashMap<Frame> FRAMES = new Int2ObjectOpenHashMap<>();
    private static final double[][] V = new double[PoseClip.BONES.length][CH];

    private RenderPose() {
    }

    private static final class Frame {
        final LivingEntity entity;
        final float partialTick;
        final int tick;
        final @Nullable StancePose stance;
        final @Nullable GunPoses.Selection sel;
        /** Whole-player + item channels ({@link PoseClip#BONES} order). */
        final double[][] whole = new double[PoseClip.BONES.length][CH];
        boolean wholeDone;

        Frame(LivingEntity e, float pt) {
            entity = e;
            partialTick = pt;
            tick = e.tickCount;
            stance = StancePose.of(e, pt);
            sel = GunPoses.select(e, Math.min(e.walkAnimation.speed(pt), 1.0F));
        }

        boolean active() {
            return stance != null || sel != null;
        }

        void layers(double[][] v, boolean bones) {
            if (sel != null) {
                double walk = entity.walkAnimation.position(partialTick);
                HumanoidRig.layer(sel.set(), sel.lower(), v, walk);
                HumanoidRig.layer(sel.set(), sel.upper(), v, walk);
                HumanoidRig.layer(sel.set(), GunPoses.EMPTY, v, walk);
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
        f.layers(V, true);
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
