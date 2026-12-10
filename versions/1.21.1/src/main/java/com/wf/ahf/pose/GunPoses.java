package com.wf.ahf.pose;

import com.wf.ahf.Ahf;
import com.wf.ahf.config.AhfConfig;
import com.wf.ahf.hook.AhfHooks;
import com.wf.ahf.lagcomp.EntityHistory;
import com.wf.ahf.stance.AhfStance;
import com.wf.ahf.stance.Posture;
import com.wf.ahf.stance.StanceLogic;
import com.wf.ahf.stance.StancePose;
import com.wf.ahf.stance.StanceState;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Gun-hold clip selection (TACZ {@code AnimationManager} + {@code AdjustmentYRotModifier}), shared by the rig
 * ({@code HumanoidRig}: loop clips at rest frame) and the render layers of the mod owning the pose set (full clips).
 * Divergences from TACZ: KNEEL at rest / lowered STAND => no lower clip (AHF level legs; stacked bent knees sank the
 * head below KNEEL high), KNEEL moving => {@code crouch_walk*_lower} ({@code StancePose} fades its kneel legs out); lying = AHF PRONE only; a clip missing from the set
 * falls back along {@link #fallback} instead of leaving the previous one playing; moving lowers by walk
 * direction ({@link #directed}), moving uppers too ({@code walk_left_upper}, aiming {@code aim_walk_*_upper}); crouched
 * (vanilla sneak, KNEEL) idle / aim / fire / reload uppers {@code crouch_*}.
 */
public final class GunPoses {

    public static final String EMPTY = "empty";
    /** Built-in set of players without a consumer set under {@link AhfConfig#fullOverride}. */
    public static final ResourceLocation UNARMED = ResourceLocation.fromNamespaceAndPath(Ahf.MOD_ID, "unarmed");
    /** Upper-clip suffix: the same pose with the gun on the left shoulder. */
    public static final String MIRROR = "_mirror";
    private static final float MOVING = 0.05F;
    private static final float YAW_CLAMP = 85.0F;
    private static final double DEG = Math.PI / 180.0;
    /** Pitch carried by the waist bend; the rest by head + arms (shoulders). */
    public static final double SPINE_SHARE = 0.35;
    /** Lying: pitch down drawn at most this (rad): chest on the ground. */
    static final double LIE_PITCH_DOWN = Math.toRadians(20.0);
    /** Share of the eased PRONE level at each end over which the level transition clip eases in / out. */
    static final double LEVEL_EASE = 0.25;
    /** Turn-in-place step: thigh swing, rad, at full turn rate. */
    static final double STEP_LIFT = 0.35;
    /** Vanilla limb cycle, walk-position units ({@code cos(pos * 0.6662)}). */
    public static final double STRIDE = 2.0 * Math.PI / 0.6662;

    /** One-shot upper-body clips (TACZ {@code playOnceAnimation}). */
    public enum Once {
        FIRE, RELOAD
    }

    /** Server: one-shot clip per entity id, started at a history key ({@code EntityHistory.broadcastTick}). Dropped by {@link #forget}. */
    private static final Map<Integer, Playing> ONCE = new ConcurrentHashMap<>();
    /** Client: one-shot clip per entity id, started at the level game time. Separate: integrated server shares ids. */
    private static final Map<Integer, Playing> CLIENT_ONCE = new ConcurrentHashMap<>();

    private record Playing(ResourceLocation set, String clip, long start) {
    }

    private GunPoses() {
    }

    /**
     * Clips of one moment; {@code lower} null => none (lying, KNEEL, or absent from the set); {@code mirror} => the
     * gun is on the left shoulder ({@code *_mirror} upper): standing / crouched left step ({@link AhfStance#shoulder});
     * {@code sit}: lying, PRONE level 1 clip ({@link #level}), null => none in the set (moving: crawl).
     */
    public record Selection(ResourceLocation set, @Nullable String lower, @Nullable String upper, boolean lying,
                            boolean crouch, boolean mirror, @Nullable String sit) {
    }

    /** Null => no gun pose: no set for the held item, or sleeping / climbing / swimming / elytra. */
    @Nullable
    public static Selection select(LivingEntity e, float limbSwingAmount) {
        ResourceLocation set = set(e);
        if (set == null || e.getPose() == Pose.SLEEPING || e.onClimbable() || e.isSwimming()
                || e.getPose() == Pose.FALL_FLYING) {
            return null;
        }
        boolean flying = e instanceof Player p && !p.onGround() && p.getAbilities().flying;
        boolean aiming = set != UNARMED && AhfHooks.gunAimProgress(e) > 0.0F;
        boolean moving = !flying && limbSwingAmount > MOVING;
        boolean sprint = !flying && e.isSprinting();
        Posture posture = e instanceof Player p ? AhfStance.posture(p) : Posture.STAND;
        if (posture == Posture.DOWNED) {
            return null;
        }
        boolean lying = posture == Posture.PRONE && e.getPose() == Pose.SWIMMING;
        if (lying) {
            String crawl = directed("lie_move", walkDir(e), "");
            String upper = aiming ? moving ? crawl : "lie_aim" : sprint || moving ? crawl : "lie";
            upper = resolve(set, upper);
            return upper == null ? null : new Selection(set, null, upper, true, false, false,
                    resolve(set, sprint || moving ? directed("sit_move", walkDir(e), "") : "sit"));
        }
        boolean crouch = e.getPose() == Pose.CROUCHING;
        String lower;
        if (posture == Posture.KNEEL && !sprint && !moving || posture == Posture.STAND && AhfStance.level(e) < 0) {
            lower = null;
        } else if (e.getVehicle() != null) {
            lower = "ride_lower";
        } else if (flying) {
            lower = "hold_lower";
        } else if (sprint || moving) {
            lower = sprint && !crouch ? "run_lower" : directed(crouch ? "crouch_walk" : "walk", walkDir(e), "_lower");
        } else {
            lower = crouch ? "crouch_lower" : "hold_lower";
        }
        String upper;
        if (sprint && !crouch && !aiming) {
            upper = "run_upper";
        } else if (sprint || moving) {
            String walk = directed(crouch ? "crouch_walk" : "walk", walkDir(e), "_upper");
            upper = aiming && !crouch ? "aim_" + walk : walk;
        } else {
            upper = aiming ? crouch ? "crouch_aim_upper" : "aim_upper" : crouch ? "crouch_upper" : "hold_upper";
        }
        String shown = resolve(set, upper);
        boolean mirror = !sprint && AhfStance.shoulder(e, 1.0F) > 0.5F && shown != null
                && PoseLibrary.clip(set, shown + MIRROR) != null;
        return new Selection(set, lower == null ? null : resolve(set, lower), mirror ? shown + MIRROR : shown, false,
                crouch, mirror, null);
    }

    /** Consumer set of {@code e}'s held item, else {@link #UNARMED} under {@link AhfConfig#fullOverride}; null => none. */
    @Nullable
    public static ResourceLocation set(LivingEntity e) {
        ResourceLocation set = AhfHooks.poseSet(e);
        return set != null || !(e instanceof Player) || !AhfConfig.fullOverride(e.level().isClientSide()) ? set
                : UNARMED;
    }

    /** Arms stay with the layers below (vanilla swing, item use): {@link #UNARMED} while swinging or using an item. */
    public static boolean armsFree(LivingEntity e) {
        return (e.swinging || e.isUsingItem()) && AhfHooks.poseSet(e) == null;
    }

    /** {@code base} + {@code _back|_left|_right} by {@link StanceState#walkDir} + {@code layer}. */
    static String directed(String base, int dir, String layer) {
        return base + switch (dir) {
            case StanceState.WALK_BACK -> "_back";
            case StanceState.WALK_LEFT -> "_left";
            case StanceState.WALK_RIGHT -> "_right";
            default -> "";
        } + layer;
    }

    public static int walkDir(LivingEntity e) {
        if (e instanceof Player p) {
            StanceState s = AhfStance.get(p);
            if (s != null) {
                return s.walkDir();
            }
        }
        return StanceState.WALK_FORWARD;
    }

    /** {@code name} or its first present fallback; null => none. */
    @Nullable
    public static String resolve(ResourceLocation set, String name) {
        for (String n = name; n != null; n = fallback(n)) {
            if (PoseLibrary.clip(set, n) != null) {
                return n;
            }
        }
        return null;
    }

    @Nullable
    static String fallback(String name) {
        if (name.endsWith(MIRROR)) {
            return name.substring(0, name.length() - MIRROR.length());
        }
        return switch (name) {
            case "walk_back_upper", "walk_left_upper", "walk_right_upper" -> "walk_upper";
            case "aim_walk_back_upper", "aim_walk_left_upper", "aim_walk_right_upper" -> "aim_walk_upper";
            case "aim_walk_upper" -> "aim_upper";
            case "crouch_walk_back_upper", "crouch_walk_left_upper", "crouch_walk_right_upper" -> "crouch_walk_upper";
            case "crouch_walk_upper", "run_upper" -> "walk_upper";
            case "crouch_upper" -> "hold_upper";
            case "crouch_aim_upper" -> "aim_upper";
            case "crouch_aim_fire_upper" -> "aim_fire_upper";
            case "crouch_normal_fire_upper" -> "normal_fire_upper";
            case "crouch_reload_upper" -> "reload_upper";
            case "walk_upper", "aim_upper" -> "hold_upper";
            case "walk_back_lower", "walk_left_lower", "walk_right_lower" -> "walk_lower";
            case "crouch_walk_back_lower", "crouch_walk_left_lower", "crouch_walk_right_lower" -> "crouch_walk_lower";
            case "crouch_walk_lower" -> "crouch_lower";
            case "run_lower" -> "walk_lower";
            case "walk_lower", "crouch_lower", "ride_lower" -> "hold_lower";
            case "lie_move_back", "lie_move_left", "lie_move_right" -> "lie_move";
            case "sit_move_back", "sit_move_left", "sit_move_right" -> "sit_move";
            case "lie_move", "lie_aim" -> "lie";
            default -> null;
        };
    }

    /**
     * Moving loops (strides) play by walk position on both sides, one loop per vanilla limb cycle: the synced walk
     * position keeps the drawn stride and the server rig in phase. Other loops play by time on the render, rest frame
     * on the rig.
     */
    public static boolean phased(String clip) {
        return clip.contains("walk") || clip.startsWith("run") || clip.startsWith("lie_move")
                || clip.startsWith("sit_move");
    }

    /** Clip time, ticks, of a phased clip at walk position {@code walkPos}. */
    public static double phaseTicks(PoseClip clip, double walkPos) {
        double f = walkPos / STRIDE * clip.strideRate;
        f -= Math.floor(f);
        int from = clip.looped ? clip.returnTick : 0;
        return from + f * (clip.endTick - from + 1);
    }

    /**
     * PRONE level layer, after the one-shot: {@code v} toward {@code sit} ({@code v} under {@link Selection#sit}) by
     * the eased level; mid-way toward {@code lie_to_sit} / {@code sit_to_lie} scrubbed by the level (A3 turns over
     * between the two: no pose blend passes through it).
     */
    public static void level(LivingEntity e, float pt, Selection sel, double[][] sit, double[][] v) {
        StanceState s = e instanceof Player p ? AhfStance.get(p) : null;
        if (s == null || !sel.lying()) {
            return;
        }
        double h = Mth.clamp(s.height(pt), 0.0F, 1.0F);
        if (h == 0.0) {
            return;
        }
        boolean up = s.effectiveLevel() > 0;
        PoseClip t = h < 1.0 ? PoseLibrary.clip(sel.set(), up ? "lie_to_sit" : "sit_to_lie") : null;
        double w = StancePose.smooth(h);
        double tw = t == null ? 0.0 : StancePose.smooth(Math.min(Math.min(h, 1.0 - h) / LEVEL_EASE, 1.0));
        double[] c = new double[PoseClip.CHANNELS];
        for (int b = 0; b < v.length; b++) {
            StancePose.mix(v[b], sit[b], w);
            if (tw > 0.0 && (b == PoseClip.BODY || t.animates(b))) {
                System.arraycopy(sit[b], 0, c, 0, c.length);
                t.applyAt(b, (up ? h : 1.0 - h) * t.endTick, c);
                StancePose.mix(sit[b], c, tw);
                System.arraycopy(c, 0, v[b], 0, c.length);
            } else {
                System.arraycopy(sit[b], 0, v[b], 0, c.length);
            }
        }
    }

    /** One-shot clip for {@code kind} in {@code sel}, {@link #resolve}d; null => none. */
    @Nullable
    public static String onceClip(Selection sel, boolean aiming, Once kind) {
        String crouch = sel.crouch() ? "crouch_" : "";
        return resolve(sel.set(), switch (kind) {
            case FIRE -> sel.lying() ? aiming ? "lie_aim_fire" : "lie_normal_fire"
                    : crouch + (aiming ? "aim_fire_upper" : "normal_fire_upper") + (sel.mirror() ? MIRROR : "");
            case RELOAD -> sel.lying() ? "lie_reload" : crouch + "reload_upper";
        });
    }

    /**
     * {@code kind} starts on {@code e} now (server: rig; client: render, {@code RenderPose}); the same clip still
     * playing => ignored (TACZ), another => replaced (reload over a fire kick).
     */
    public static void playOnce(LivingEntity e, Once kind) {
        boolean client = e.level().isClientSide();
        long now = client ? e.level().getGameTime() : EntityHistory.broadcastTick((ServerLevel) e.level());
        Map<Integer, Playing> once = client ? CLIENT_ONCE : ONCE;
        Selection sel = select(e, Math.min(walkSpeed(e), 1.0F));
        String name = sel == null ? null : onceClip(sel, AhfHooks.gunAimProgress(e) > 0.0F, kind);
        PoseClip clip = name == null ? null : PoseLibrary.clip(sel.set(), name);
        if (clip == null) {
            return;
        }
        Playing cur = once.get(e.getId());
        if (cur != null && cur.set.equals(sel.set()) && cur.clip.equals(name) && now - cur.start <= clip.stopTick) {
            return;
        }
        once.put(e.getId(), new Playing(sel.set(), name, now));
    }

    public static void forget(LivingEntity e) {
        (e.level().isClientSide() ? CLIENT_ONCE : ONCE).remove(e.getId());
    }

    /** {@link #applyOnce(LivingEntity, double[][], float)} at the end of the tick. */
    public static void applyOnce(LivingEntity e, double[][] bones) {
        applyOnce(e, bones, 1.0F);
    }

    /**
     * The playing one-shot over {@code bones} ({@link PoseClip#BONES} order), faded in ({@link PoseClip#fadeTicks});
     * {@code pt}: render partial tick (client; the server rig ticks whole).
     */
    public static void applyOnce(LivingEntity e, double[][] bones, float pt) {
        boolean client = e.level().isClientSide();
        Playing cur = (client ? CLIENT_ONCE : ONCE).get(e.getId());
        if (cur == null) {
            return;
        }
        PoseClip c = PoseLibrary.clip(cur.set, cur.clip);
        double t = client ? e.level().getGameTime() + pt - cur.start
                : EntityHistory.broadcastTick((ServerLevel) e.level()) - cur.start;
        if (c == null || t > c.stopTick) {
            (client ? CLIENT_ONCE : ONCE).remove(e.getId());
            return;
        }
        float w = PoseClip.fadeIn(t, c.fadeTicks);
        double[] v = new double[PoseClip.CHANNELS];
        for (int b = 0; b < bones.length; b++) {
            double[] in = bones[b];
            System.arraycopy(in, 0, v, 0, PoseClip.CHANNELS);
            c.applyAt(b, t, v);
            for (int ch = 0; ch < PoseClip.CHANNELS; ch++) {
                in[ch] += (v[ch] - in[ch]) * w;
            }
        }
    }

    /**
     * Walk speed the rig uses: server players AHF's synced walk (vanilla's is ~0 for a player on a server: the
     * connection resets {@code xo} before the player ticks); else the entity's (remote players follow the synced one).
     */
    public static float walkSpeed(LivingEntity e) {
        if (!e.level().isClientSide && e instanceof Player p) {
            StanceState s = AhfStance.get(p);
            if (s != null) {
                return s.walkSpeed();
            }
        }
        return e.walkAnimation.speed();
    }

    public static float walkPos(LivingEntity e) {
        if (!e.level().isClientSide && e instanceof Player p) {
            StanceState s = AhfStance.get(p);
            if (s != null) {
                return s.walkPos();
            }
        }
        return e.walkAnimation.position();
    }

    /** Head-minus-body yaw, degrees, wrapped and clamped as TACZ. */
    public static float headYaw(LivingEntity e, float pt) {
        float body = Mth.rotLerp(pt, e.yBodyRotO, e.yBodyRot);
        float head = Mth.rotLerp(pt, e.yHeadRotO, e.yHeadRot);
        return Mth.clamp(Mth.wrapDegrees(head - body), -YAW_CLAMP, YAW_CLAMP);
    }

    public static float pitch(LivingEntity e, float pt) {
        return Mth.wrapDegrees(Mth.lerp(pt, e.xRotO, e.getXRot()));
    }

    /**
     * Rotation layer (added after every clip), {@code v} = {@link PoseClip#CHANNELS} of {@code bone}, in place; each
     * channel group (position, rotation, bend) reads only its own input. Riding => pitch only.
     * <ul>
     * <li>{@code body}: +(0, -yaw, 0) standing, +(0, 0, -yaw) lying (split by {@code lie}, 0..1: follows the tilt);
     * waist bend {@link #SPINE_SHARE} of the pitch about the parent x ({@code torso}: the torso part's channels,
     * read for {@code body} only; lying: looking up only).</li>
     * <li>{@code head}, arms (consumer sets only: {@link #UNARMED} arms hang): the rest of the pitch about the parent x (Euler add = about the part's own x: off-plane
     * arms swing the held gun sideways); lying, pitch down capped {@link #LIE_PITCH_DOWN}.</li>
     * <li>legs: turned back to the body yaw about the pelvis (planted while the upper body aims), about the parent
     * vertical; step lift while the body yaw turns.</li>
     * </ul>
     */
    public static void adjust(LivingEntity e, float pt, double lie, int bone, double[] v, @Nullable double[] torso) {
        boolean riding = e.getVehicle() != null;
        double pitch = pitch(e, pt) * DEG;
        if (pitch > 0.0) {
            pitch += (Math.min(pitch, LIE_PITCH_DOWN) - pitch) * lie;
        }
        double spine = riding ? 0.0 : SPINE_SHARE * pitch * (pitch < 0.0 ? 1.0 : 1.0 - lie);
        double yaw = riding ? 0.0 : -headYaw(e, pt) * DEG;
        switch (bone) {
            case PoseClip.BODY -> {
                v[4] += yaw * (1.0 - lie);
                v[5] += yaw * lie;
                PoseMath.addTorsoBend(v, spine, torso);
            }
            case PoseClip.HEAD -> PoseMath.preRotateX(v, pitch - spine);
            case PoseClip.RIGHT_ARM, PoseClip.LEFT_ARM -> {
                if (AhfHooks.poseSet(e) != null) {
                    PoseMath.preRotateX(v, pitch - spine);
                }
            }
            case PoseClip.RIGHT_LEG, PoseClip.LEFT_LEG -> {
                double legYaw = yaw * (1.0 - lie);
                double c = Math.cos(legYaw), sn = Math.sin(legYaw);
                double x = v[0], z = v[2];
                v[0] = x * c + z * sn;
                v[2] = -x * sn + z * c;
                PoseMath.preRotateY(v, legYaw);
                float turn = Math.abs(Mth.wrapDegrees(e.yBodyRot - e.yBodyRotO));
                double phase = Math.sin(4.0 * Mth.rotLerp(pt, e.yBodyRotO, e.yBodyRot) * DEG);
                double lift = STEP_LIFT * Math.min(turn / StanceLogic.TURN_RATE, 1.0F) * (1.0 - lie);
                v[3] -= lift * Math.max(0.0, bone == PoseClip.RIGHT_LEG ? phase : -phase);
            }
            default -> {
            }
        }
    }

    /** Lying weight for {@link #adjust}: the stance tilt ({@link StancePose#lie}), else vanilla's swim amount. */
    public static double lie(LivingEntity e, float pt) {
        double lie = StancePose.lieOf(e, pt);
        return Double.isNaN(lie) ? e.getSwimAmount(pt) : lie;
    }

    /** Held set has lying clips. */
    public static boolean hasLying(LivingEntity e) {
        ResourceLocation set = set(e);
        return set != null && resolve(set, "lie") != null;
    }

    /** Library prone (clip replaces AHF's procedural PRONE legs). */
    public static boolean libraryLying(LivingEntity e) {
        if (!(e instanceof Player p)) {
            return false;
        }
        StanceState s = AhfStance.get(p);
        if (s == null || s.effective() != Posture.PRONE) {
            return false;
        }
        Selection sel = select(e, Math.min(walkSpeed(e), 1.0F));
        return sel != null && sel.lying();
    }
}
