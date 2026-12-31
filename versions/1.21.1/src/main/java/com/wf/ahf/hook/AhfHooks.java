package com.wf.ahf.hook;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3fc;
import org.joml.Vector3f;

import java.util.Arrays;
import java.util.Comparator;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

public final class AhfHooks {

    @SuppressWarnings("unchecked")
    private static volatile Predicate<ItemStack>[] heldGun = new Predicate[0];
    @SuppressWarnings("unchecked")
    private static volatile Predicate<ItemStack>[] rightShoulder = new Predicate[0];
    @SuppressWarnings("unchecked")
    private static volatile Predicate<Entity>[] envelopeTarget = new Predicate[0];
    private static volatile AimProvider[] gunAimProgress = new AimProvider[0];
    @SuppressWarnings("unchecked")
    private static volatile Function<LivingEntity, ResourceLocation>[] poseSet = new Function[0];
    private static volatile Function<LivingEntity, Vector3fc>[] itemOffset = new Function[0];
    private static volatile HandTargets[] handTargets = new HandTargets[0];
    private static volatile HeadTurn[] headTurn = new HeadTurn[0];
    private static volatile HeldOutline[] heldOutline = new HeldOutline[0];
    private static volatile RigPose[] rigPose = new RigPose[0];
    private static volatile Footing[] footing = new Footing[0];
    @SuppressWarnings("unchecked")
    private static volatile Predicate<Player>[] flying = new Predicate[0];

    private AhfHooks() {
    }

    /** Any registered predicate true => gun. */
    public static synchronized void addHeldGun(Predicate<ItemStack> predicate) {
        heldGun = append(heldGun, predicate);
    }

    /** Any registered predicate true => held item never swaps shoulder. */
    public static synchronized void addRightShoulderOnly(Predicate<ItemStack> predicate) {
        rightShoulder = append(rightShoulder, predicate);
    }

    public static boolean rightShoulderOnly(ItemStack stack) {
        for (Predicate<ItemStack> p : rightShoulder) {
            if (p.test(stack)) {
                return true;
            }
        }
        return false;
    }

    /** Any registered predicate true => the player is in powered flight (a jetpack, a glider): no gait, no stance. */
    public static synchronized void addFlying(Predicate<Player> predicate) {
        flying = append(flying, predicate);
    }

    /** Creative flight or a registered {@link #addFlying} predicate, while off the ground. */
    public static boolean flying(Player p) {
        if (p.onGround()) {
            return false;
        }
        if (p.getAbilities().flying) {
            return true;
        }
        for (Predicate<Player> f : flying) {
            if (f.test(p)) {
                return true;
            }
        }
        return false;
    }

    /** Any registered predicate true => envelope target. Players always are. */
    public static synchronized void addEnvelopeTarget(Predicate<Entity> predicate) {
        envelopeTarget = append(envelopeTarget, predicate);
    }

    /**
     * Aim progress in [0, 1] (0 = hold, 1 = ADS), or NaN for no opinion. Highest priority non-NaN answer wins;
     * all NaN => 0. Equal priorities: first registered wins.
     */
    public static synchronized void addGunAimProgress(int priority, ToDoubleFunction<LivingEntity> provider) {
        AimProvider[] next = Arrays.copyOf(gunAimProgress, gunAimProgress.length + 1);
        next[next.length - 1] = new AimProvider(priority, provider);
        Arrays.sort(next, Comparator.comparingInt(AimProvider::priority).reversed());
        gunAimProgress = next;
    }

    /**
     * {@code PoseLibrary} set posing a gun holder (rig + the owner's render layers), or null for no opinion. First
     * non-null answer wins; all null => procedural gun pose.
     */
    public static synchronized void addPoseSet(Function<LivingEntity, ResourceLocation> provider) {
        poseSet = append(poseSet, provider);
    }

    /**
     * Held-item offset, blocks, added to the {@code right_item} / {@code left_item} channels while a pose set poses
     * {@code e}. First non-null answer wins.
     */
    public static synchronized void addItemOffset(Function<LivingEntity, Vector3fc> provider) {
        itemOffset = append(itemOffset, provider);
    }

    public static @Nullable Vector3fc itemOffset(LivingEntity e) {
        for (Function<LivingEntity, Vector3fc> f : itemOffset) {
            Vector3fc v = f.apply(e);
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    public static ResourceLocation poseSet(LivingEntity e) {
        for (Function<LivingEntity, ResourceLocation> f : poseSet) {
            ResourceLocation id = f.apply(e);
            if (id != null) {
                return id;
            }
        }
        return null;
    }

    /**
     * Rig hand targets: arms solved to them ({@link com.wf.ahf.rig.ArmSolver}) in place of the posed arms.
     * First non-zero answer wins.
     */
    public static synchronized void addHandTargets(HandTargets provider) {
        handTargets = append(handTargets, provider);
    }

    public static boolean hasHandTargets() {
        return handTargets.length > 0;
    }

    /** {@link HandTargets#targets} of the first provider with an opinion; 0 => none. */
    public static int handTargets(LivingEntity e, HandFrame frame, long tick, Vector3f right, Vector3f left) {
        for (HandTargets t : handTargets) {
            int mask = t.targets(e, frame, tick, right, left);
            if (mask != 0) {
                return mask;
            }
        }
        return 0;
    }

    /**
     * Held item outline: kept above the floor in posture transitions / prone by pitching the arms up
     * ({@code StancePose} floor contact). First non-zero answer wins.
     */
    public static synchronized void addHeldOutline(HeldOutline provider) {
        heldOutline = append(heldOutline, provider);
    }

    /** {@link HeldOutline#points} of the first provider with an opinion; 0 => none. */
    public static int heldOutline(LivingEntity e, HandFrame frame, float[] out) {
        for (HeldOutline h : heldOutline) {
            int n = h.points(e, frame, out);
            if (n != 0) {
                return n;
            }
        }
        return 0;
    }

    /**
     * Whole-body pose owner (physics): bones replace every animation layer, stance and tilt, rig and render alike.
     * First non-zero answer wins.
     */
    public static synchronized void addRigPose(RigPose provider) {
        rigPose = append(rigPose, provider);
    }

    /** A {@link RigPose} owns {@code e} now. */
    public static boolean rigPosed(LivingEntity e) {
        for (RigPose p : rigPose) {
            if (p.active(e)) {
                return true;
            }
        }
        return false;
    }

    /** {@link RigPose#pose} of the first provider with an opinion; 0 => none. */
    public static double rigPose(LivingEntity e, float partialTick, double x, double y, double z, double bodyYaw,
                                 double[][] out) {
        for (RigPose p : rigPose) {
            double w = p.pose(e, partialTick, x, y, z, bodyYaw, out);
            if (w > 0.0) {
                return w;
            }
        }
        return 0.0;
    }

    public interface RigPose {
        boolean active(LivingEntity e);

        /**
         * @param x       feet position at {@code partialTick}, as the renderer's
         * @param bodyYaw degrees at {@code partialTick}, as the renderer's
         * @param out     {@code [PoseClip bone][PoseClip.CHANNELS]}, {@code ModelPart} conventions, bones
         *                {@code HEAD..LEFT_LEG}; expressed for that position and yaw
         * @return weight over the normal pose, 0..1; 0 => {@code out} unread
         */
        double pose(LivingEntity e, float partialTick, double x, double y, double z, double bodyYaw, double[][] out);
    }

    /**
     * Feet and lean of a body whose own animation keeps the rest (recovery steps): legs solved to the soles, whole
     * player leant about the hips, rig and render alike. First non-zero answer wins; none while lying, riding, climbing
     * or swimming.
     */
    public static synchronized void addFooting(Footing provider) {
        footing = append(footing, provider);
    }

    /** {@link Footing#footing} of the first provider with an opinion; 0 => none. */
    public static double footing(LivingEntity e, float partialTick, double x, double y, double z, double[] out) {
        for (Footing f : footing) {
            double w = f.footing(e, partialTick, x, y, z, out);
            if (w > 0.0) {
                return w;
            }
        }
        return 0.0;
    }

    @FunctionalInterface
    public interface Footing {
        /** Values in {@code out}. */
        int VALUES = 8;

        /**
         * @param x   feet position at {@code partialTick}, as the renderer's
         * @param out right, left sole centre from that position (x, y, z each; world axes, blocks), then the lean towards
         *            world x, z (rad)
         * @return weight over the normal pose, 0..1; 0 => {@code out} unread
         */
        double footing(LivingEntity e, float partialTick, double x, double y, double z, double[] out);
    }

    @FunctionalInterface
    public interface HeldOutline {
        /** Points written (x, y, z each), vanilla model space as {@link HandTargets#targets}; at most {@link #MAX}. */
        int points(LivingEntity e, HandFrame frame, float[] out);

        int MAX = 16;
    }

    @FunctionalInterface
    public interface HandTargets {
        /**
         * Wrist targets, vanilla model space (blocks, +Y down, -Z forward); bit {@code 1 << arm.ordinal()} per target
         * written, 0 = no opinion. {@code tick}: game tick the rig is for (history key on capture).
         */
        int targets(LivingEntity e, HandFrame frame, long tick, Vector3f right, Vector3f left);
    }

    /** Held item frame of the rig being computed. */
    public interface HandFrame {
        /**
         * {@code PlayerModel.translateToHand(arm)} (AHF: waist + elbow bends) x {@code ItemInHandLayer} x PlayerAnimator
         * item channel (posed, pre-solve arm): item -> model space, blocks.
         */
        Matrix4f heldItem(HumanoidArm arm, Matrix4f out);

        /** Slim (3 px) arms: skin model of the profile's textures. */
        boolean slim();

        /** Upper-body (waist) bend the head + arms ride: model space, blocks. */
        Matrix4f upper(Matrix4f out);

        /**
         * Posed part channels {@code x, y, z} (px), {@code xRot, yRot, zRot}; {@code bone} = {@code PoseClip} HEAD /
         * TORSO / RIGHT_ARM / LEFT_ARM.
         */
        float[] part(int bone, float[] out);

        /** World direction -> model space (body yaw, whole-player + stance transforms), in place. */
        Vector3f toModel(Vector3f dir);
    }

    public static boolean isHeldGun(ItemStack stack) {
        for (Predicate<ItemStack> p : heldGun) {
            if (p.test(stack)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isEnvelopeTarget(Entity e) {
        if (e instanceof Player) {
            return true;
        }
        for (Predicate<Entity> p : envelopeTarget) {
            if (p.test(e)) {
                return true;
            }
        }
        return false;
    }

    /** Head turn added over the posed head (cheek weld), drawn pose + rig. First provider answering wins. */
    public static synchronized void addHeadTurn(HeadTurn provider) {
        headTurn = append(headTurn, provider);
    }

    /** {@code out}: pitch, roll (rad, added to the head part's {@code xRot} / {@code zRot}); false => none. */
    public static boolean headTurn(LivingEntity e, float[] out) {
        for (HeadTurn p : headTurn) {
            if (p.turn(e, out)) {
                return true;
            }
        }
        return false;
    }

    @FunctionalInterface
    public interface HeadTurn {
        boolean turn(LivingEntity e, float[] out);
    }

    public static float gunAimProgress(LivingEntity e) {
        for (AimProvider p : gunAimProgress) {
            double v = p.provider.applyAsDouble(e);
            if (!Double.isNaN(v)) {
                return (float) v;
            }
        }
        return 0.0F;
    }

    private static <T> T[] append(T[] a, T v) {
        T[] next = Arrays.copyOf(a, a.length + 1);
        next[a.length] = v;
        return next;
    }

    private record AimProvider(int priority, ToDoubleFunction<LivingEntity> provider) {
    }
}
