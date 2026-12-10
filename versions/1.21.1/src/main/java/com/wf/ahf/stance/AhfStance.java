package com.wf.ahf.stance;

import com.wf.ahf.hook.AhfHooks;
import com.wf.ahf.pose.GunPoses;
import com.wf.ahf.Ahf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

/**
 * Stance API. Mechanism here; rules via {@link #addRule}. Server writes go through {@link #request},
 * {@link #setDowned}, {@link #setCrawl}; the owning client through {@code StanceClient.request}.
 */
public final class AhfStance {

    /** Lean clamp: eye stays this far short of the first collider. */
    public static final double LEAN_CLAMP_MARGIN = 0.1;

    public static final DeferredRegister<AttachmentType<?>> ATTACHMENTS =
            DeferredRegister.create(NeoForgeRegistries.ATTACHMENT_TYPES, Ahf.MOD_ID);

    /** Not {@code copyOnDeath}; not serialized. */
    public static final DeferredHolder<AttachmentType<?>, AttachmentType<StanceState>> TYPE = ATTACHMENTS.register(
            "stance", () -> AttachmentType.builder(StanceState::create).sync(new StanceSync()).build());

    private static volatile StanceRule[] rules = new StanceRule[0];

    private AhfStance() {
    }

    public static synchronized void addRule(StanceRule rule) {
        StanceRule[] next = Arrays.copyOf(rules, rules.length + 1);
        next[rules.length] = rule;
        rules = next;
    }

    static StanceRule[] rules() {
        return rules;
    }

    /** Existing state or null; never creates (creation syncs). */
    public static @Nullable StanceState get(Player p) {
        return p.getExistingDataOrNull(TYPE);
    }

    /** State, created when absent (creation syncs). */
    public static StanceState getOrCreate(Player p) {
        return p.getData(TYPE);
    }

    public static Posture posture(Player p) {
        StanceState s = get(p);
        return s == null ? Posture.STAND : s.effective();
    }

    /** Gun shoulder, 0 right .. 1 left (left step, eased 0.4 s); 0: no stance / {@link AhfHooks#rightShoulderOnly}. */
    public static float shoulder(LivingEntity e, float partialTick) {
        StanceState s = e instanceof Player p ? get(p) : null;
        return s == null || AhfHooks.rightShoulderOnly(e.getMainHandItem()) ? 0.0F : s.shoulder(partialTick);
    }

    /** Effective level; 0 without a stance. */
    public static int level(LivingEntity e) {
        StanceState s = e instanceof Player p ? get(p) : null;
        return s == null ? 0 : s.effectiveLevel();
    }

    /** Climb clip weight ({@code StancePose}), 0..1: owns every bone at 1. */
    public static float climb(Player p, float partialTick) {
        StanceState s = get(p);
        return s == null ? 0.0F : s.climb(partialTick);
    }

    /** Gates fire, reload, ADS, co-op, stance requests. */
    public static boolean weaponsBlocked(Player p) {
        StanceState s = get(p);
        return s != null && s.downed;
    }

    /** Server-side request; same validation as a client intent. */
    public static boolean request(ServerPlayer p, StanceRequest r) {
        return StanceLogic.serverRequest(p, r);
    }

    /** DOWNED lock (WFMedical); overrides every request until released. */
    public static void setDowned(ServerPlayer p, boolean downed) {
        StanceLogic.setLock(p, true, downed);
    }

    /** Prone roll toward {@code dir} (+1 right): server start; same rule as the owner's {@code StanceClient.roll}. */
    public static boolean roll(ServerPlayer p, int dir) {
        StanceState s = p.getData(TYPE);
        if (!StanceLogic.rollValid(p, s, dir)) {
            return false;
        }
        s.startRoll(dir);
        s.dirty |= StanceState.TARGETS;
        return true;
    }

    /** External crawl request (WFMedical leg crawl): PRONE shape below DOWNED, above requests. */
    public static void setCrawl(ServerPlayer p, boolean crawl) {
        StanceLogic.setLock(p, false, crawl);
    }

    /** World-space eye displacement from lean, clamped against colliders; ZERO without lean. */
    public static Vec3 eyeOffset(Player p, float partialTick) {
        Vec3 eye = new Vec3(Mth.lerp(partialTick, p.xo, p.getX()),
                Mth.lerp(partialTick, p.yo, p.getY()) + p.getEyeHeight(), Mth.lerp(partialTick, p.zo, p.getZ()));
        return eyeOffset(p, partialTick, eye);
    }

    /** {@link #eyeOffset(Player, float)} with the unleaned eye {@code base} already known. */
    public static Vec3 eyeOffset(Player p, float partialTick, Vec3 base) {
        StancePose pose = StancePose.of(p, partialTick);
        if (pose == null || pose.roll == 0.0 && pose.shift() == 0.0) {
            return Vec3.ZERO;
        }
        StanceState s = get(p);
        Vec3 off = StancePose.localToWorld(pose.eyeOffsetLocal(p.getEyeHeight()), s.bodyYaw(partialTick));
        return clamp(p, base, off);
    }

    private static Vec3 clamp(Player p, Vec3 base, Vec3 off) {
        double len = off.length();
        if (len < 1.0E-9) {
            return Vec3.ZERO;
        }
        Vec3 dir = off.scale(1.0 / len);
        BlockHitResult hit = p.level().clip(new ClipContext(base, base.add(dir.scale(len + LEAN_CLAMP_MARGIN)),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p));
        if (hit.getType() == HitResult.Type.MISS) {
            return off;
        }
        double allowed = Math.max(0.0, hit.getLocation().distanceTo(base) - LEAN_CLAMP_MARGIN);
        return allowed >= len ? off : dir.scale(allowed);
    }

    /** Head turn limit off the body, deg (head look on top of the vanilla head yaw). */
    public static final float HEAD_YAW_MAX = 85.0F;
    /** Neck pivot -> eye along the head's look, blocks; up = {@link StancePose#NECK_TO_EYE}. */
    static final double EYE_FORWARD = 0.1;

    /** Head look off the view (free look), deg, clamped to the head's reach: {@code out} = yaw, pitch; false => none. */
    public static boolean headLook(LivingEntity e, float partialTick, float[] out) {
        StanceState s = e instanceof Player p ? get(p) : null;
        if (s == null) {
            return false;
        }
        s.look(partialTick, out);
        if (out[0] == 0.0F && out[1] == 0.0F) {
            return false;
        }
        float head = Mth.wrapDegrees(Mth.rotLerp(partialTick, e.yHeadRotO, e.yHeadRot)
                - Mth.rotLerp(partialTick, e.yBodyRotO, e.yBodyRot));
        out[0] = Mth.clamp(head + out[0], -HEAD_YAW_MAX, HEAD_YAW_MAX) - head;
        float pitch = e.getViewXRot(partialTick);
        out[1] = Mth.clamp(pitch + out[1], -90.0F, 90.0F) - pitch;
        return true;
    }

    /** Camera displacement off the posture eye, world: {@code camera} (clamped against colliders), its {@code head} part. */
    public record View(Vec3 camera, Vec3 head) {
        public static final View NONE = new View(Vec3.ZERO, Vec3.ZERO);
    }

    /**
     * Arma first-person view, camera only (shots keep {@code getEyePosition}): neck swung about the waist by the drawn
     * spine bend ({@link GunPoses#SPINE_SHARE} of the pitch; pose set active, STAND / KNEEL, x (1 - lie)), eye orbiting
     * the neck by the view pitch + {@link #headLook}. No pose set => head look orbit only.
     */
    public static View viewOffset(Player p, float partialTick, Vec3 base) {
        float[] look = new float[2];
        headLook(p, partialTick, look);
        float yaw = p.getViewYRot(partialTick), pitch = p.getViewXRot(partialTick);
        Posture posture = posture(p);
        double w = GunPoses.set(p) == null || p.isPassenger() || posture != Posture.STAND && posture != Posture.KNEEL
                ? 0.0 : 1.0 - GunPoses.lie(p, partialTick);
        Vec3 spine = Vec3.ZERO;
        if (w > 0.0) {
            int i = posture == Posture.KNEEL ? 1 : 0;
            double neck = StancePose.EYE_Y[i] - StancePose.NECK_TO_EYE - StancePose.WAIST_Y[i];
            double a = GunPoses.SPINE_SHARE * pitch * Mth.DEG_TO_RAD * w;
            spine = Vec3.directionFromRotation(0.0F, yaw).scale(neck * Math.sin(a)).add(0.0, neck * (Math.cos(a) - 1.0), 0.0);
        }
        Vec3 head = eyeFromNeck(pitch + look[1], yaw + look[0]).subtract(eyeFromNeck((float) ((1.0 - w) * pitch), yaw));
        if (spine == Vec3.ZERO && look[0] == 0.0F && look[1] == 0.0F) {
            return View.NONE;
        }
        return new View(clamp(p, base, spine.add(head)), head);
    }

    private static Vec3 eyeFromNeck(float pitch, float yaw) {
        return Vec3.directionFromRotation(pitch, yaw).scale(EYE_FORWARD)
                .add(Vec3.directionFromRotation(pitch - 90.0F, yaw).scale(StancePose.NECK_TO_EYE));
    }

    /** Leaned eye for the {@code getEyePosition} mixins. */
    public static Vec3 leanEye(Player p, Vec3 eye, float partialTick) {
        Vec3 off = eyeOffset(p, partialTick, eye);
        return off == Vec3.ZERO ? eye : eye.add(off);
    }

    /** First-person camera roll / body roll (Insurgency Sandstorm, Arma Reforger: camera rolls well under the body). */
    public static final float CAMERA_ROLL_FRACTION = 0.4F;

    /** First-person camera roll, degrees; right lean => positive. */
    public static float cameraRoll(Player p, float partialTick) {
        StancePose pose = StancePose.of(p, partialTick);
        return pose == null ? 0.0F
                : (float) (-Math.toDegrees(pose.viewRoll()) * CAMERA_ROLL_FRACTION + Math.toDegrees(pose.rollTurn));
    }

    /** Eased ADS in [0, 1]; NaN when no state or not aiming (no opinion for {@code AhfHooks.gunAimProgress}). */
    public static double adsProgress(Player p) {
        StanceState s = get(p);
        return s == null || s.adsProgress == 0.0F ? Double.NaN : s.adsProgress;
    }
}
