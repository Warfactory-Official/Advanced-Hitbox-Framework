package com.wf.ahf.stance;

import com.wf.ahf.pose.FootIk;
import com.wf.ahf.pose.GunPoses;
import com.wf.ahf.pose.PoseClip;
import com.wf.ahf.pose.PoseMath;
import com.wf.ahf.rig.HumanoidRig;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaterniond;
import org.joml.Matrix3d;

import java.util.function.ToDoubleFunction;

/**
 * Stance geometry shared by the rig ({@link HumanoidRig}) and the PlayerAnimator layer: per-bone deltas
 * ({@link StanceClips}, PA channels) plus {@link #body} added to PlayerAnimator's {@code body} transform (pivot
 * {@link #PIVOT_Y}). Lying tilt ({@link #lie}) applied after, once, by {@code PlayerRendererTiltMixin} and
 * {@link HumanoidRig#applyVanillaTilt}.
 */
public final class StancePose {

    public static final double PIVOT_Y = 0.7;
    static final double PRONE_LEG_SPREAD = 0.1;
    /** Blocks per climb cycle; 0.35 = hand stroke (grip holds rung) but 6.7 cycles/s => too fast, grip slides ~0.025/0.05 climbed. */
    static final double CLIMB_CYCLE = 0.8;
    /**
     * Transition progress over which the clip eases in / out. Easing clip-to-posture endpoint offsets across instead
     * FORBIDDEN: ends != postures (gun holds, prone levels) => tilted parts swing through the floor.
     */
    static final double TRANSITION_EASE = 0.25;
    /** {@link #lift} bracket, rad; its root refinements (rig computes). */
    static final double MAX_LIFT = Math.PI / 2.0;
    static final int LIFT_STEPS = 5;
    /** DOWNED walk speed at which the crawl fully replaces the idle. */
    static final double DOWNED_CRAWL_SPEED = 0.1;
    private static final int CH = PoseClip.CHANNELS;
    /** Vanilla {@code HumanoidModel} crouch minus upright, [bone * CHANNELS + ch], ModelPart units. */
    private static final double[] CROUCH = new double[PoseClip.BONES.length * CH];
    /** {@code PlayerRenderer.getRenderOffset} while crouching, blocks (x scale). */
    public static final double CROUCH_RENDER_OFFSET = 2.0 / 16.0;

    static {
        CROUCH[PoseClip.HEAD * CH + 1] = 4.2;
        CROUCH[PoseClip.TORSO * CH + 1] = 3.2;
        CROUCH[PoseClip.TORSO * CH + 3] = 0.5;
        for (int arm : new int[]{PoseClip.RIGHT_ARM, PoseClip.LEFT_ARM}) {
            CROUCH[arm * CH + 1] = 3.2;
            CROUCH[arm * CH + 3] = 0.4;
        }
        for (int leg : new int[]{PoseClip.RIGHT_LEG, PoseClip.LEFT_LEG}) {
            CROUCH[leg * CH + 1] = 0.2;
            CROUCH[leg * CH + 2] = 4.0;
        }
    }

    /** Lean roll carried by the pelvis (whole transform); rest = waist bend. */
    public static final double PELVIS_SHARE = 0.2;
    /** Share of the side step's eye shift carried by the waist bend into the step (held arms kept upright). */
    public static final double STEP_SPINE = 0.35;
    /** Share of the step's waist bend the head rolls back (rest = neck tilt); 1 => stiff, off the neck. */
    static final double HEAD_UPRIGHT = 0.5;
    /** Body frame (before {@link #drop}), blocks: STAND / KNEEL waist bend pivot (torso box centre), eye. */
    static final double[] WAIST_Y = {1.056, 0.79}, EYE_Y = {1.62, 1.232};
    static final double NECK_TO_EYE = 0.12;

    public final Posture posture;
    /** Head roll about the forward axis, radians; lean right => negative. Split {@link #pelvis} + waist bend. */
    public final double roll;
    /**
     * STAND / KNEEL: pelvis roll, waist bend roll, of it the step's (held arms counter-rolled, head by {@link
     * #HEAD_UPRIGHT}), pelvis x over the step shift (eye x kept = rigid roll's), pelvis drop (stretched leg back on its
     * floor point), blocks / rad.
     */
    double pelvis, spine, stepSpine, sway, settle;
    /** Right, left leg turn about the parent z keeping the foot's x, rad. */
    private final double[] legTurn = new double[2];
    /** Prone roll turn about the long axis so far, rad (right => positive); 0 when not rolling. */
    public final double rollTurn;
    /** PRONE bones + level from the pose library (GunPoses lying clip, {@link GunPoses#level}) instead of the procedural legs. */
    public final boolean libraryLying;
    /** Lying tilt 0..1, eased + smoothstepped (replaces vanilla's swim tilt): {@link #lieOf}. */
    public double lie;
    /** Transition: pose left behind, weight of this pose over it (0..1); null = settled. */
    private @Nullable StancePose from;
    private double blend = 1.0;
    /** Crouch {@code from} stood in minus the layers' crouch now; see {@link #leaving}. */
    private double fromCrouch;
    private boolean crouchBones;
    private double scale = 1.0;
    /** Walk speed at which a KNEEL lower clip fully replaces the kneel leg deltas. */
    static final double KNEEL_GAIT_SPEED = 0.15;
    /** Walk speed at which STAND walking fully replaces the side step's legs (spread, turn) and floor contact. */
    static final double STAND_GAIT_SPEED = 0.3;
    /** KNEEL / STAND: weight of the walking legs ({@link #gaitLegs} over the lower layers) over this pose's. */
    double legGait;
    /** Leg deltas kept while walking: STAND level; null => none. */
    private double @Nullable [] gaitLegs;
    /** No pose set (vanilla limb swing): arms ride the bent chest; nothing holds them level. */
    private boolean vanillaArms;
    /** DOWNED crawl input: walk speed, walk position, {@code StanceState.WALK_*}. */
    private double gaitSpeed;
    private double gaitPos;
    private int gaitDir;
    /** Climb clip over everything: weight, clip ticks, body turn to the ladder (rad, PA body yaw). */
    private double climb;
    private double climbT;
    private double climbTurn;
    /** Posture transition clip, its time (ticks), its weight over the posture blend; null clip => none. */
    private PoseClip trans;
    private double transT;
    private double transW;
    /**
     * Floor contact ({@link #ground}) of {@link #of} poses: owner, its render time. Channel mix of posture / level
     * clips and gun holds floats the rig (blend 0.15, lowered STAND + gun lower 0.13) => contact whenever posed;
     * eased contact FORBIDDEN: queued -> blend hand-off pops 0.08.
     */
    private @Nullable LivingEntity owner;
    /** Blend / PRONE / queued: held item may dip into the floor ({@link #lift}). */
    private boolean lifting;
    private float partialTick;
    private boolean grounded;
    private double ground;
    /** Arm pitch ({@link #lift}). */
    private boolean lifted;
    private double lift;
    /** [PA bone * CHANNELS + channel] over the layers below: positions added, rotations premultiplied (parent frame). */
    private final double[] delta = new double[PoseClip.BONES.length * CH];

    /**
     * @param height eased level ({@link Posture#minLevel()}..{@link Posture#maxLevel()})
     * @param side   eased side, -1..1
     * @param rollT  prone roll progress 0..1, {@code rollDir} -1 / 0 / +1
     */
    public StancePose(Posture posture, double lean, double height, double side, int rollDir, double rollT,
                      boolean libraryLying) {
        this(posture, lean, height, side, rollDir, rollT, libraryLying, false);
    }

    /** @param unarmed lying clip = the built-in unarmed set's */
    public StancePose(Posture posture, double lean, double height, double side, int rollDir, double rollT,
                      boolean libraryLying, boolean unarmed) {
        this.posture = posture;
        this.libraryLying = libraryLying;
        this.roll = -lean * Math.toRadians(StanceLogic.LEAN_MAX_DEGREES);
        this.rollTurn = rollDir * 2.0 * Math.PI * rollT * rollT * (3.0 - 2.0 * rollT);
        switch (posture) {
            case STAND -> {
                levels(height, Posture.STAND.minLevel(), StanceClips.STAND_LOW, StanceClips.STAND_MID, null);
                gaitLegs = delta.clone();
                step(side, StanceClips.STEP);
            }
            case KNEEL -> {
                levels(height, Posture.KNEEL.minLevel(), StanceClips.KNEEL_LOW, StanceClips.KNEEL,
                        StanceClips.KNEEL_HIGH);
                step(side, StanceClips.KNEEL_STEP);
            }
            case PRONE -> {
                if (!libraryLying) {
                    levels(height, Posture.PRONE.minLevel(), null, StanceClips.PRONE_HIGH);
                }
                lieOnSide(side, unarmed);
                if (rollDir != 0) {
                    StanceClips.add(StanceClips.PRONE_ROLL, rollT * StanceClips.PRONE_ROLL.endTick, 1.0, rollDir < 0,
                            delta);
                }
            }
            case DOWNED -> {
            }
        }
        if (posture.leans()) {
            spineLean();
        } else {
            pelvis = roll;
        }
    }

    /** {@link #pelvis} .. {@link #legTurn} from {@link #roll} + step shift. */
    private void spineLean() {
        int p = posture == Posture.KNEEL ? 1 : 0;
        double eye = EYE_Y[p], waist = WAIST_Y[p];
        double shift = delta[PoseClip.BODY * CH];
        pelvis = PELVIS_SHARE * roll;
        stepSpine = -Math.asin(Math.clamp(STEP_SPINE * shift / (eye - NECK_TO_EYE - waist), -1.0, 1.0));
        spine = roll - pelvis + stepSpine;
        sway = -(eye - PIVOT_Y) * Math.sin(roll) - eye(pelvis, spine, HEAD_UPRIGHT * stepSpine, eye, waist)[0];
        // legs: clip pose (rest + deltas), hip moved by sway + pelvis roll; local px, x right, y up
        for (int i = 0; i < 2; i++) {
            int bone = i == 0 ? PoseClip.RIGHT_LEG : PoseClip.LEFT_LEG;
            double[] v = new double[CH];
            for (int ch = 0; ch < CH; ch++) {
                v[ch] = PoseClip.base(bone, ch);
            }
            addDelta(delta, bone, v);
            double[] f = FootIk.foot(v);
            double fx = -f[0], fy = -f[1];
            double hx = -v[0];
            double t = fx - sway / FootIk.PX - hx * (Math.cos(pelvis) - 1.0);
            double r = Math.hypot(fx, fy);
            double c = Math.acos(Math.clamp(t / r, -1.0, 1.0));
            legTurn[i] = -c - Math.atan2(fy, fx);
            double lift = hx * Math.sin(pelvis) - r * Math.sin(c) - fy;
            settle = Math.max(settle, lift * FootIk.PX);
        }
    }

    /**
     * Eye (x, y) over the pelvis translation, body frame blocks: neck bent about {@code waist} by {@code spine}, eye
     * over it at head roll {@code spine - step}, all rolled about {@link #PIVOT_Y} by {@code pelvis}.
     */
    private static double[] eye(double pelvis, double spine, double step, double eye, double waist) {
        double n = eye - NECK_TO_EYE - waist;
        double x = -n * Math.sin(spine) - NECK_TO_EYE * Math.sin(spine - step);
        double y = waist - PIVOT_Y + n * Math.cos(spine) + NECK_TO_EYE * Math.cos(spine - step);
        return new double[]{x * Math.cos(pelvis) - y * Math.sin(pelvis), x * Math.sin(pelvis) + y * Math.cos(pelvis)
                + PIVOT_Y};
    }

    /** Null => vanilla pose (no stance, suspended, or STAND without lean / level / side). */
    public static @Nullable StancePose of(LivingEntity e, float partialTick) {
        if (!(e instanceof Player p)) {
            return null;
        }
        StanceState s = AhfStance.get(p);
        if (s == null) {
            return null;
        }
        s.beginTransition();
        Posture eff = s.effective();
        double lean = eff.leans() ? s.lean(partialTick) : 0.0;
        double height = s.height(partialTick);
        double side = s.sideAmount(partialTick);
        double blend = s.blend(partialTick);
        double lie = smooth(s.lie(partialTick));
        double climb = smooth(s.climb(partialTick));
        boolean queued = s.postureQueued();
        if (eff == Posture.STAND && lean == 0.0 && height == 0.0 && side == 0.0 && blend >= 1.0 && lie == 0.0
                && climb == 0.0 && !queued || StanceLogic.suspended(p)) {
            return null;
        }
        StancePose pose = new StancePose(eff, lean, height, side, s.rollDir(), s.rollProgress(partialTick),
                eff == Posture.PRONE && GunPoses.libraryLying(p), GunPoses.set(p) == GunPoses.UNARMED);
        pose.lie = lie;
        pose.vanillaArms = GunPoses.set(p) == null;
        pose.gait(p.level().isClientSide() ? p.walkAnimation.speed(partialTick) : GunPoses.walkSpeed(p),
                p.level().isClientSide() ? p.walkAnimation.position(partialTick) : GunPoses.walkPos(p),
                GunPoses.walkDir(p));
        pose.scale = p.getScale();
        if (eff == Posture.KNEEL) {
            GunPoses.Selection sel = GunPoses.select(p, (float) Math.min(pose.gaitSpeed, 1.0));
            pose.legGait = sel == null || sel.lower() == null ? 0.0
                    : smooth(Math.min(pose.gaitSpeed / KNEEL_GAIT_SPEED, 1.0));
        } else if (eff == Posture.STAND) {
            // walking while side-stepped: the gait's legs under the slid pelvis, not the planted step stance
            pose.legGait = smooth(Math.min(pose.gaitSpeed / STAND_GAIT_SPEED, 1.0));
        }
        if (climb > 0.0) {
            PoseClip c = StanceClips.CLIMB;
            double f = Mth.lerp(partialTick, p.yOld, p.getY()) / CLIMB_CYCLE;
            pose.climb = climb;
            pose.climbT = c.returnTick + (f - Math.floor(f)) * (c.endTick - c.returnTick + 1);
            float yaw = s.climbYaw();
            pose.climbTurn = Float.isNaN(yaw) ? 0.0
                    : -Math.toRadians(Mth.wrapDegrees(yaw - Mth.rotLerp(partialTick, p.yBodyRotO, p.yBodyRot)));
        }
        if (blend < 1.0) {
            Posture from = s.from();
            boolean back = s.transitionReversed();
            // eff's level: target (level set after the posture), or the height a reversal restored
            double level = Math.max(height, s.effectiveLevel());
            PoseClip t = back ? StanceClips.transition(eff, level, from, s.fromHeight())
                    : StanceClips.transition(from, s.fromHeight(), eff, level);
            if (t != null) {
                double u = back ? 1.0 - blend : blend;
                pose.trans = t;
                pose.transT = u * t.endTick;
                // prone roll mid-transition: roll owns the body
                double roll = s.rollDir() == 0 ? 0.0 : Math.min(s.rollProgress(partialTick) / TRANSITION_EASE, 1.0);
                pose.transW = smooth(Math.min(Math.min(u, 1.0 - u) / TRANSITION_EASE, 1.0)) * (1.0 - smooth(roll));
            }
            // Own player: LocalPlayer.isCrouching = sneak key => no vanilla crouch in KNEEL to undo.
            double crouch = Replay.ownerPredicts(p, s) ? 0.0
                    : (from == Posture.KNEEL ? 1.0 : 0.0) - (p.isCrouching() ? 1.0 : 0.0);
            pose.leaving(new StancePose(from, from.leans() ? lean : 0.0, s.fromHeight(), s.fromSide(), 0, 0.0,
                    from == Posture.PRONE && GunPoses.hasLying(p), GunPoses.set(p) == GunPoses.UNARMED),
                    smooth(blend), crouch,
                    GunPoses.select(p, Math.min(GunPoses.walkSpeed(p), 1.0F)) == null);
        }
        pose.lifting = blend < 1.0 || eff == Posture.PRONE || queued;
        pose.owner = p;
        pose.partialTick = partialTick;
        return pose;
    }

    /** DOWNED crawl input ({@code dir}: {@code StanceState.WALK_*}). */
    public StancePose gait(double speed, double pos, int dir) {
        gaitSpeed = speed;
        gaitPos = pos;
        gaitDir = dir;
        return this;
    }

    /**
     * This pose reached from {@code from} by {@code blend} (0 = {@code from}, 1 = this); {@code fromCrouch} = vanilla
     * crouch {@code from} stood in minus the crouch the layers below carry now; {@code crouchBones} false => gun
     * clips own the bones (upper overwritten, lower faded by the consumer), render offset only.
     */
    StancePose leaving(StancePose from, double blend, double fromCrouch, boolean crouchBones) {
        this.from = from.gait(gaitSpeed, gaitPos, gaitDir);
        this.blend = blend;
        this.fromCrouch = fromCrouch;
        this.crouchBones = crouchBones;
        return this;
    }

    /**
     * {@link #lie} without building the pose; NaN => vanilla tilt (no stance, or upright + settled + no lying update
     * queued: vanilla crawl).
     */
    public static double lieOf(LivingEntity e, float partialTick) {
        StanceState s = e instanceof Player p && !StanceLogic.suspended(p) ? AhfStance.get(p) : null;
        if (s == null) {
            return Double.NaN;
        }
        float lie = s.lie(partialTick);
        return lie == 0.0F && !s.effective().lying() && !s.lyingQueued() ? Double.NaN : smooth(lie);
    }

    public static double smooth(double t) {
        return t * t * (3.0 - 2.0 * t);
    }

    /** Clip per level from {@code min}; null = the posture's own pose. Blend between neighbours eased INOUTSINE. */
    private void levels(double h, int min, PoseClip... clips) {
        double i = Math.clamp(h - min, 0, clips.length - 1);
        int lo = (int) Math.floor(i);
        int hi = Math.min(lo + 1, clips.length - 1);
        double e = PoseClip.fadeIn(i - lo, 1);
        StanceClips.add(clips[lo], Double.NaN, 1.0 - e, false, delta);
        StanceClips.add(clips[hi], Double.NaN, e, false, delta);
    }

    /** Step clip scrubbed by eased side (0 -> 1 = step out, back = reversed). */
    private void step(double side, PoseClip right) {
        StanceClips.add(right, Math.abs(side) * right.endTick, 1.0, side < 0, delta);
    }

    private void lieOnSide(double side, boolean unarmed) {
        boolean left = side < 0;
        PoseClip clip = !libraryLying ? StanceClips.PRONE_SIDE
                : unarmed ? left ? StanceClips.PRONE_SIDE_LEFT_UNARMED : StanceClips.PRONE_SIDE_UNARMED
                : left ? StanceClips.PRONE_SIDE_LEFT_LIBRARY : StanceClips.PRONE_SIDE_LIBRARY;
        StanceClips.add(clip, Double.NaN, PoseClip.fadeIn(Math.abs(side), 1), left && !libraryLying, delta);
    }

    /** Body drop, blocks (PA {@code body} y down). */
    public double drop() {
        return blended(s -> -s.delta[PoseClip.BODY * CH + 1]);
    }

    /** Side step, blocks, rig local x (right +). */
    public double shift() {
        return blended(s -> s.delta[PoseClip.BODY * CH]);
    }

    /** Adds this stance to a PA {@code body} transform {@code x, y, z, pitch, yaw, roll, bend axis, bend} (PA frame). */
    public void body(double[] w) {
        if (from == null) {
            ownBody(w);
        } else {
            double[] b = w.clone();
            from.ownBody(b);
            b[1] -= fromCrouch * CROUCH_RENDER_OFFSET * scale;
            ownBody(w);
            blend(PoseClip.BODY, b, w);
        }
        // world drop inside the lying tilt (rig x): rig (y, z) = g (-cos, sin), PA z = -rig z
        // upright walk: the gait owns the body height, FootIk the feet; contact here = the stride's swing in the body
        double g = posture == Posture.STAND ? ground() * (1.0 - legGait * blend) : ground();
        w[1] -= g * Math.cos(tiltAngle(lie));
        w[2] -= g * Math.sin(tiltAngle(lie));
        climb(PoseClip.BODY, w);
    }

    /** Drop (blocks, world down) putting the lowest rig point on the floor ({@link #owner}); 0 while measuring. */
    public double ground() {
        if (!grounded) {
            grounded = true;
            ground = owner != null ? HumanoidRig.floor(owner, this, partialTick) : 0.0;
        }
        return ground;
    }

    private void ownBody(double[] w) {
        for (int ch = 0; ch < CH; ch++) {
            w[ch] += delta[PoseClip.BODY * CH + ch];
        }
        w[0] += sway;
        w[1] -= settle;
        w[5] += pelvis;
        w[4] += rollTurn;
        if (spine != 0.0) {
            PoseMath.addBend(w, 0.0, spine);
        }
        if (posture == Posture.DOWNED) {
            double[] b = new double[CH];
            downed(PoseClip.BODY, b);
            for (int ch = 0; ch < CH; ch++) {
                w[ch] += b[ch];
            }
        }
    }

    /** PA bone {@code bone} ({@link PoseClip#HEAD}..{@link PoseClip#LEFT_LEG}), {@link PoseClip#CHANNELS} values, in place. */
    public void apply(int bone, double[] v) {
        if (from == null) {
            own(bone, v);
        } else {
            double[] b = v.clone();
            if (crouchBones) {
                for (int ch = 0; ch < CH; ch++) {
                    b[ch] += fromCrouch * CROUCH[bone * CH + ch];
                }
            }
            from.own(bone, b);
            own(bone, v);
            blend(bone, b, v);
        }
        climb(bone, v);
        if ((bone == PoseClip.RIGHT_ARM || bone == PoseClip.LEFT_ARM) && lifting && lift() != 0.0) {
            eulerZYX(new Quaterniond().rotationX(-lift).mul(new Quaterniond().rotationZYX(v[5], v[4], v[3])), v);
        }
    }

    /**
     * Arm pitch (rad, about rig x, + raises) putting the lowest held outline point ({@link HumanoidRig#heldLow}) on the
     * floor while {@link #lifting} and below it: get-up / dive torsos tip the gun hold 0.3-0.7 into the floor. 0 while
     * measuring.
     */
    private double lift() {
        if (!lifted) {
            lifted = true;
            ground();
            double lo = 0.0;
            double fLo = heldLow(lo);
            double hi = MAX_LIFT;
            double fHi = fLo < 0.0 ? heldLow(hi) : 0.0;
            if (fLo < 0.0 && fHi > 0.0) {
                // Illinois: heldLow rises with the lift (item swung up about the shoulders)
                int side = 0;
                for (int i = 0; i < LIFT_STEPS; i++) {
                    double m = lo - fLo * (hi - lo) / (fHi - fLo);
                    double f = heldLow(m);
                    if (f < 0.0) {
                        lo = m;
                        fLo = f;
                        fHi = side == -1 ? fHi / 2.0 : fHi;
                        side = -1;
                    } else {
                        hi = m;
                        fHi = f;
                        fLo = side == 1 ? fLo / 2.0 : fLo;
                        side = 1;
                    }
                }
            }
            // no root (lying torso: arm pitch swings the item along the floor) => higher end
            lift = fLo >= 0.0 ? 0.0 : fHi > 0.0 || fHi > fLo ? hi : lo;
        }
        return lift;
    }

    /** {@link #lift}, rad; 0 unless {@link #lifting}. */
    public double armLift() {
        return lifting ? lift() : 0.0;
    }

    private double heldLow(double l) {
        lift = l;
        return HumanoidRig.heldLow(owner, this, partialTick);
    }

    /** {@code to} := {@code from} blended into {@code to}, then toward the transition clip (absolute). Arms: the gun's. */
    private void blend(int bone, double[] from, double[] to) {
        mix(from, to, blend);
        if (trans == null || transW == 0.0 || bone == PoseClip.RIGHT_ARM || bone == PoseClip.LEFT_ARM
                || !trans.animates(bone)) {
            return;
        }
        double[] c = new double[CH];
        for (int ch = 0; ch < CH; ch++) {
            c[ch] = PoseClip.base(bone, ch);
        }
        trans.applyAt(bone, transT, c);
        mix(to, c, transW);
        System.arraycopy(c, 0, to, 0, CH);
    }

    /** {@code v} toward the climb clip (absolute) by {@link #climb}; body turned to the ladder. */
    private void climb(int bone, double[] v) {
        if (climb == 0.0) {
            return;
        }
        double[] c = new double[CH];
        for (int ch = 0; ch < CH; ch++) {
            c[ch] = PoseClip.base(bone, ch);
        }
        StanceClips.CLIMB.applyAt(bone, climbT, c);
        if (bone == PoseClip.BODY) {
            c[4] += climbTurn;
        }
        mix(v, c, climb);
        System.arraycopy(c, 0, v, 0, CH);
    }

    /** {@code to = from + (to - from) * t}: positions + bend linear, ZYX rotation slerped. */
    public static void mix(double[] from, double[] to, double t) {
        for (int ch : new int[]{0, 1, 2, PoseClip.BEND_AXIS, PoseClip.BEND}) {
            to[ch] = from[ch] + (to[ch] - from[ch]) * t;
        }
        eulerZYX(new Quaterniond().rotationZYX(from[5], from[4], from[3])
                .slerp(new Quaterniond().rotationZYX(to[5], to[4], to[3]), t), to);
    }

    /**
     * {@code v[3..5] = (x, y, z)} with {@code q = Rz Ry Rx}. JOML 1.10.5 {@code getEulerAnglesZYX} FORBIDDEN: x off
     * (0.1 -> 0.0966 round trip).
     */
    static void eulerZYX(Quaterniond q, double[] v) {
        Matrix3d m = new Matrix3d().set(q);
        v[3] = Math.atan2(m.m12, m.m22);
        v[4] = Math.asin(Math.clamp(-m.m02, -1.0, 1.0));
        v[5] = Math.atan2(m.m01, m.m00);
    }

    private void own(int bone, double[] v) {
        boolean leg = bone == PoseClip.RIGHT_LEG || bone == PoseClip.LEFT_LEG;
        boolean arm = bone == PoseClip.RIGHT_ARM || bone == PoseClip.LEFT_ARM;
        double sideSign = bone == PoseClip.RIGHT_ARM || bone == PoseClip.RIGHT_LEG ? 1.0 : -1.0;
        if (posture == Posture.PRONE && leg && !libraryLying) {
            v[3] = 0.0;
            v[4] = 0.0;
            v[5] = sideSign * PRONE_LEG_SPREAD;
        } else if (posture == Posture.DOWNED) {
            downed(bone, v);
        }
        double[] walk = leg && legGait > 0.0 ? v.clone() : null;
        addDelta(delta, bone, v);
        // Rz outermost: Euler z add = turn about the parent z
        if (leg) {
            v[5] += legTurn[bone == PoseClip.RIGHT_LEG ? 0 : 1];
            if (walk != null) {
                if (gaitLegs != null) {
                    addDelta(gaitLegs, bone, walk);
                }
                mix(walk, v, 1.0 - legGait);
            }
            v[5] -= pelvis;
        } else if (arm && !vanillaArms) {
            v[5] -= stepSpine;
        } else if (bone == PoseClip.HEAD) {
            v[5] -= HEAD_UPRIGHT * stepSpine;
        }
    }

    private static void addDelta(double[] delta, int bone, double[] v) {
        int o = bone * CH;
        v[0] += delta[o];
        v[1] += delta[o + 1];
        v[2] += delta[o + 2];
        if (delta[o + 3] != 0.0 || delta[o + 4] != 0.0 || delta[o + 5] != 0.0) {
            // Parent frame: Euler add would turn a clip's lean with the gun hold's yaw (bladed torso leans sideways).
            eulerZYX(new Quaterniond().rotationZYX(delta[o + 5], delta[o + 4], delta[o + 3])
                    .mul(new Quaterniond().rotationZYX(v[5], v[4], v[3])), v);
        }
        v[PoseClip.BEND_AXIS] += delta[o + PoseClip.BEND_AXIS];
        v[PoseClip.BEND] += delta[o + PoseClip.BEND];
    }

    /**
     * DOWNED channels of {@code bone}, absolute: the idle (rest frame) crossed into the crawl clip of {@link #gaitDir}
     * (phased by walk position) by walk speed.
     */
    private void downed(int bone, double[] v) {
        double[] idle = new double[CH];
        for (int ch = 0; ch < CH; ch++) {
            idle[ch] = PoseClip.base(bone, ch);
        }
        double[] crawl = idle.clone();
        StanceClips.DOWNED_IDLE.applyRest(bone, idle);
        double w = Math.min(gaitSpeed / DOWNED_CRAWL_SPEED, 1.0);
        if (w > 0.0) {
            PoseClip c = StanceClips.DOWNED_CRAWL[gaitDir];
            c.applyAt(bone, GunPoses.phaseTicks(c, gaitPos), crawl);
            mix(idle, crawl, w);
            idle = crawl;
        }
        System.arraycopy(idle, 0, v, 0, CH);
    }

    /** Eye displacement in the rig local frame (x right, y up, z front) for camera eye height {@code eyeHeight}. */
    public Vec3 eyeOffsetLocal(double eyeHeight) {
        double drop = drop();
        double[] e = eye(blended(s -> s.pelvis), blended(s -> s.spine), blended(s -> HEAD_UPRIGHT * s.stepSpine),
                eyeHeight + drop, WAIST_Y[posture == Posture.KNEEL ? 1 : 0]);
        return new Vec3(shift() + blended(s -> s.sway) + e[0],
                e[1] - drop - blended(s -> s.settle) - eyeHeight, 0.0);
    }

    private double blended(ToDoubleFunction<StancePose> f) {
        double d = f.applyAsDouble(this);
        if (from == null) {
            return d;
        }
        double b = from.blended(f);
        return b + (d - b) * blend;
    }

    /** Body roll seen by the camera, rad (lean right => negative; PRONE side roll right => negative). */
    public double viewRoll() {
        double r = posture == Posture.PRONE ? roll - delta[PoseClip.BODY * CH + 4] : roll;
        return from == null ? r : from.viewRoll() + (r - from.viewRoll()) * blend;
    }

    /** Lying tilt at {@code lie} ({@link #lieOf}): about rig x, radians (vanilla swim tilt sign). */
    public static double tiltAngle(double lie) {
        return lie * Math.PI / 2.0;
    }

    /**
     * Lying tilt shift, rig frame {@code (y, z)} blocks: vanilla's flat end {@code (0.3, -1)} reached linearly, pivot
     * at the feet (vanilla's rotated-frame shift sinks the body 1 block at the start of the tilt).
     */
    public static double tiltShiftY(double lie) {
        return 0.3 * lie;
    }

    public static double tiltShiftZ(double lie) {
        return -lie;
    }

    /** Rig local -> world direction at body yaw {@code yawDeg}. */
    public static Vec3 localToWorld(Vec3 local, float yawDeg) {
        double yaw = Math.toRadians(yawDeg);
        double sin = Math.sin(yaw);
        double cos = Math.cos(yaw);
        return new Vec3(-cos * local.x - sin * local.z, local.y, -sin * local.x + cos * local.z);
    }
}
