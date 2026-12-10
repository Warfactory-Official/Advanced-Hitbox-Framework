package com.wf.ahf.stance;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.neoforge.attachment.IAttachmentHolder;

import java.util.ArrayDeque;

/**
 * Per-player stance attachment. Synced: targets + seq (owner-predicted), locks, body yaw, walk animation, stamp
 * (server-only). Eased {@code lean}/{@code adsProgress} and their previous values are local to each side.
 */
public final class StanceState {

    static final int TARGETS = 1;
    static final int LOCKS = 2;
    static final int YAW = 4;
    static final int WALK = 8;
    static final int LOOK = 16;
    static final int ALL = TARGETS | LOCKS;
    /** Server walk speed: displacement averaged over this many ticks (move packets bunch under jitter). */
    static final int WALK_WINDOW = 3;
    /** Resync when the tracker's dead reckoning ({@code pos += speed} per tick) drifts past these. */
    static final float WALK_SPEED_EPSILON = 0.01F;
    static final float WALK_POS_EPSILON = 0.05F;
    /** {@link #walkDir()}: moving direction relative to the body yaw. */
    public static final int WALK_FORWARD = 0, WALK_LEFT = 1, WALK_BACK = 2, WALK_RIGHT = 3;
    /** Horizontal speed (blocks / tick) below which {@link #walkDir()} keeps its last value. */
    static final double STEER_SPEED = 0.02;
    /** Lateral beats forward / back only past this ratio (diagonals walk forward / back). */
    static final double STRAFE_RATIO = 1.2;
    private static final int MAX_PENDING = 64;
    /**
     * An update stamped this far before the one applied last is a stale copy, not a late one: live stamps only grow.
     * A Flashback recording carries such copies (the replay's initial state, stamped at its first tick, every tick);
     * applied, each puts the body yaw and the walk back to that start state. A replay that seeks back resets the
     * stamp ({@code StanceLogic.REPLAY_REWIND_TICKS}) before older updates arrive.
     */
    static final int STALE_UPDATE_TICKS = 40;

    Posture posture = Posture.STAND;
    int level;
    int side;
    /** Prone roll: started rolls (synced; a newer one starts here), direction, ticks into it (local, both sides). */
    int rollSeq;
    int rollDir;
    int rollTicks;
    float leanTarget;
    Rest rest = Rest.NONE;
    boolean ads;
    float aimYaw;
    float aimPitch;
    int seq;
    /** Head look off the view (free look), deg, MC yaw / pitch signs; owner: live per frame, else synced ({@code LOOK}). */
    float lookYaw;
    float lookPitch;
    float lookYawO;
    float lookPitchO;

    boolean downed;
    boolean crawl;
    /** Client, owner: the stream carries yaw / walk deltas for it (a recording made with the owner fully synced). */
    boolean fullFeed;
    float bodyYaw;
    long stamp;
    /** Vanilla {@code WalkAnimationState} recurrence: server-computed, remote trackers adopt it. */
    float walkPos;
    float walkSpeed;
    boolean walkSynced;
    /** Remote: a {@code WALK} update applied this tick (else dead reckoning). */
    boolean walkApplied;
    /** Server: windowed displacement; owner: own motion; remote: synced with {@code WALK}. */
    int walkDir;
    int sentWalkDir;

    float lean;
    float leanO;
    /** Gun shoulder, 0 right .. 1 left: eased toward a left step ({@link #SHOULDER_RATE}). */
    float shoulder;
    float shoulderO;
    /** Eased {@link #effectiveLevel()} / {@link #effectiveSide()}. */
    float height;
    float heightO;
    float sideAmount;
    float sideAmountO;
    float adsProgress;
    float adsProgressO;
    float bodyYawO;
    /** Turn in place under way ({@link StanceLogic#stepBodyYaw(StanceState, float, boolean)}); local, both sides. */
    boolean turning;
    /** Posture transition: eased pose leaves {@code from} (frozen at {@code fromHeight} / {@code fromSide}). */
    Posture shown = Posture.STAND;
    Posture from = Posture.STAND;
    float fromHeight;
    float fromSide;
    float blend = 1.0F;
    float blendO = 1.0F;
    /** Reversed mid-way an odd number of times: the clip of {@code shown -> from} plays backwards. */
    boolean reversed;
    /** Lying amount (render + rig tilt), 0 upright .. 1 flat. */
    float lie;
    float lieO;
    /** Climb clip weight ({@link StanceLogic#climbing}), eased. */
    float climb;
    float climbO;
    /** Ladder yaw (deg) faced while climbing, last seen; NaN => the body's own. */
    float climbYaw = Float.NaN;

    int dirty;
    int intents;
    float sentBodyYaw;
    float sentWalkPos;
    float sentWalkSpeed;
    /** Server ticks since the last {@code WALK} went out. */
    int walkSentAge;
    /** Server: last {@link #WALK_WINDOW} + 1 horizontal positions, ring. */
    final double[] walkX = new double[WALK_WINDOW + 1];
    final double[] walkZ = new double[WALK_WINDOW + 1];
    int walkSamples;
    boolean ownsForcedPose;
    Posture appliedShape = Posture.STAND;
    int appliedLevel;
    final ArrayDeque<Update> pending = new ArrayDeque<>();

    StanceState() {
    }

    static StanceState create(IAttachmentHolder holder) {
        StanceState s = new StanceState();
        if (holder instanceof LivingEntity e) {
            s.bodyYaw = e.yBodyRot;
            s.bodyYawO = e.yBodyRot;
        }
        s.dirty = ALL;
        return s;
    }

    /** DOWNED > crawl (PRONE) > requested. */
    public Posture effective() {
        return downed ? Posture.DOWNED : crawl ? Posture.PRONE : posture;
    }

    public Posture requested() {
        return posture;
    }

    public int level() {
        return level;
    }

    public int side() {
        return side;
    }

    /** Requested level while the requested posture is the effective one; else 0. */
    public int effectiveLevel() {
        return effective() == posture ? level : 0;
    }

    public int effectiveSide() {
        return effective() == posture ? side : 0;
    }

    public float height(float partialTick) {
        return Mth.lerp(partialTick, heightO, height);
    }

    public float sideAmount(float partialTick) {
        return Mth.lerp(partialTick, sideAmountO, sideAmount);
    }

    public Posture from() {
        return from;
    }

    public float fromHeight() {
        return fromHeight;
    }

    public float fromSide() {
        return fromSide;
    }

    /** See {@link #reversed}. */
    public boolean transitionReversed() {
        return reversed;
    }

    /** Transition progress from {@link #from()} to the effective posture, 0..1 (1 = settled). */
    public float blend(float partialTick) {
        return Mth.lerp(partialTick, blendO, blend);
    }

    public float lie(float partialTick) {
        return Mth.lerp(partialTick, lieO, lie);
    }

    public float climb(float partialTick) {
        return Mth.lerp(partialTick, climbO, climb);
    }

    public float climbYaw() {
        return climbYaw;
    }

    /** {@code yaw}: the climbable's ({@link StanceLogic#ladderYaw}), kept while easing out. */
    void stepClimb(boolean on, float yaw) {
        climbO = climb;
        climb = approach(climb, on ? 1.0F : 0.0F, StanceLogic.CLIMB_RATE);
        if (on) {
            climbYaw = yaw;
        }
    }

    public boolean rolling() {
        return rollDir != 0;
    }

    public int rollDir() {
        return rollDir;
    }

    /** Roll progress [0, 1]; 0 when not rolling. */
    public float rollProgress(float partialTick) {
        return rollDir == 0 ? 0.0F : Math.min((rollTicks + partialTick) / StanceLogic.ROLL_TICKS, 1.0F);
    }

    void startRoll(int dir) {
        rollSeq++;
        rollDir = dir;
        rollTicks = 0;
    }

    void stepRoll() {
        if (rollDir != 0 && ++rollTicks >= StanceLogic.ROLL_TICKS) {
            rollDir = 0;
        }
    }

    public float leanTarget() {
        return leanTarget;
    }

    /** Shoulder swap per tick: 8 ticks = 0.4 s. */
    static final float SHOULDER_RATE = 0.125F;

    /** Left step: the gun goes to the left shoulder; lean never. */
    boolean leftTarget(Posture eff) {
        return (eff == Posture.STAND || eff == Posture.KNEEL) && side < 0;
    }

    /** Settled shoulder for the current targets (first sync). */
    void settleShoulder() {
        shoulder = shoulderO = leftTarget(effective()) ? 1.0F : 0.0F;
    }

    public float shoulder(float partialTick) {
        return Mth.lerp(partialTick, shoulderO, shoulder);
    }

    public float lean(float partialTick) {
        return Mth.lerp(partialTick, leanO, lean);
    }

    public Rest rest() {
        return rest;
    }

    public boolean ads() {
        return ads;
    }

    public float adsProgress(float partialTick) {
        return Mth.lerp(partialTick, adsProgressO, adsProgress);
    }

    public float aimYaw() {
        return aimYaw;
    }

    public float aimPitch() {
        return aimPitch;
    }

    public float lookYaw() {
        return lookYaw;
    }

    public float lookPitch() {
        return lookPitch;
    }

    /** Owner: live head look (deg), per frame. */
    public void ownLook(float yaw, float pitch) {
        lookYaw = lookYawO = yaw;
        lookPitch = lookPitchO = pitch;
    }

    /** {@code out} = head look yaw, pitch (deg) off the view. */
    public void look(float partialTick, float[] out) {
        out[0] = Mth.lerp(partialTick, lookYawO, lookYaw);
        out[1] = Mth.lerp(partialTick, lookPitchO, lookPitch);
    }

    public float bodyYaw(float partialTick) {
        return Mth.rotLerp(partialTick, bodyYawO, bodyYaw);
    }

    public boolean downed() {
        return downed;
    }

    public boolean crawl() {
        return crawl;
    }

    public int seq() {
        return seq;
    }

    public float walkPos() {
        return walkPos;
    }

    public float walkSpeed() {
        return walkSpeed;
    }

    public int walkDir() {
        return walkDir;
    }

    /** {@link #walkDir} from a horizontal motion {@code (dx, dz)} per tick at body yaw {@code yawDeg}. */
    void steer(double dx, double dz, float yawDeg) {
        if (dx * dx + dz * dz < STEER_SPEED * STEER_SPEED) {
            return;
        }
        double yaw = Math.toRadians(yawDeg);
        double forward = -dx * Math.sin(yaw) + dz * Math.cos(yaw);
        double right = -dx * Math.cos(yaw) - dz * Math.sin(yaw);
        walkDir = Math.abs(right) > STRAFE_RATIO * Math.abs(forward) ? right > 0 ? WALK_RIGHT : WALK_LEFT
                : forward >= 0 ? WALK_FORWARD : WALK_BACK;
    }

    /** Server tick: vanilla's walk recurrence over the windowed horizontal displacement. */
    void stepWalk(double x, double z) {
        int k = walkSamples % walkX.length;
        walkX[k] = x;
        walkZ[k] = z;
        int n = Math.min(walkSamples, WALK_WINDOW);
        walkSamples++;
        float d = 0.0F;
        if (n > 0) {
            int o = (walkSamples - 1 - n) % walkX.length;
            d = (float) (Math.sqrt((x - walkX[o]) * (x - walkX[o]) + (z - walkZ[o]) * (z - walkZ[o])) / n);
            steer((x - walkX[o]) / n, (z - walkZ[o]) / n, bodyYaw);
        }
        walkSpeed += (Math.min(d * 4.0F, 1.0F) - walkSpeed) * 0.4F;
        walkPos += walkSpeed;
        walkSentAge++;
        if (Math.abs(walkSpeed - sentWalkSpeed) > WALK_SPEED_EPSILON
                || Math.abs(walkPos - (sentWalkPos + sentWalkSpeed * walkSentAge)) > WALK_POS_EPSILON
                || walkDir != sentWalkDir) {
            dirty |= WALK;
        }
    }

    /** Server flush carrying {@code WALK}: dead reckoning restarts from it. */
    void walkSent() {
        sentWalkPos = walkPos;
        sentWalkSpeed = walkSpeed;
        sentWalkDir = walkDir;
        walkSentAge = 0;
    }

    /** Remote tick without a {@code WALK} update: the server's recurrence at the last synced speed. */
    void reckonWalk() {
        if (walkSynced && !walkApplied) {
            walkPos += walkSpeed;
        }
        walkApplied = false;
    }

    /** Server tick whose broadcast first carried this state. */
    public long stamp() {
        return stamp;
    }

    boolean hasTargets() {
        return posture != Posture.STAND || level != 0 || side != 0 || leanTarget != 0.0F || rest != Rest.NONE;
    }

    void applyTargets(StanceRequest r) {
        posture = r.posture();
        level = r.level();
        side = r.side();
        leanTarget = r.lean();
        rest = r.rest();
        ads = r.ads();
        aimYaw = r.aimYaw();
        aimPitch = r.aimPitch();
        dirty |= TARGETS;
    }

    void clearTargets() {
        posture = Posture.STAND;
        level = 0;
        side = 0;
        leanTarget = 0.0F;
        rest = Rest.NONE;
        dirty |= TARGETS;
    }

    void reset() {
        clearTargets();
        ads = false;
        aimYaw = 0.0F;
        aimPitch = 0.0F;
        downed = false;
        crawl = false;
        lean = leanO = 0.0F;
        shoulder = shoulderO = 0.0F;
        height = heightO = sideAmount = sideAmountO = 0.0F;
        shown = from = Posture.STAND;
        blend = blendO = 1.0F;
        reversed = false;
        lie = lieO = 0.0F;
        climb = climbO = 0.0F;
        rollDir = 0;
        adsProgress = adsProgressO = 0.0F;
        dirty |= ALL;
    }

    void ease(float leanRate, float adsRate, float stepRate, float sideRate) {
        Posture eff = effective();
        float leanTo = eff.leans() ? leanTarget : 0.0F;
        leanO = lean;
        lean = approach(lean, leanTo, leanRate);
        shoulderO = shoulder;
        shoulder = approach(shoulder, leftTarget(eff) ? 1.0F : 0.0F, SHOULDER_RATE);
        heightO = height;
        sideAmountO = sideAmount;
        blendO = blend;
        beginTransition();
        blend = approach(blend, 1.0F, StanceLogic.transitionRate(from, eff));
        height = approach(height, effectiveLevel(), eff == Posture.PRONE ? StanceLogic.PRONE_STEP_RATE : stepRate);
        sideAmount = approach(sideAmount, effectiveSide(), sideRate);
        lieO = lie;
        lie = approach(lie, eff.lying() ? 1.0F : 0.0F, StanceLogic.LIE_RATE);
        adsProgressO = adsProgress;
        adsProgress = approach(adsProgress, ads && !downed ? 1.0F : 0.0F, adsRate);
    }

    /**
     * Starts the transition to {@link #effective()} if it is not under way. Idempotent: the render reads it ahead of
     * the tick's {@link #ease} (owner prediction / sync change the target between ticks), else the new posture shows
     * fully settled for that tick and then restarts from the old one.
     */
    void beginTransition() {
        Posture eff = effective();
        if (eff == shown) {
            return;
        }
        if (eff == from && blend < 1.0F) {
            // Reversed mid-way: back along the same blend, no jump.
            float h = fromHeight, sd = fromSide;
            fromHeight = height;
            fromSide = sideAmount;
            height = heightO = h;
            sideAmount = sideAmountO = sd;
            blend = blendO = 1.0F - blend;
            reversed = !reversed;
        } else {
            fromHeight = height;
            fromSide = sideAmount;
            height = heightO = effectiveLevel();
            sideAmount = sideAmountO = 0.0F;
            blend = blendO = 0.0F;
            reversed = false;
        }
        from = shown;
        shown = eff;
    }

    static float approach(float from, float to, float step) {
        return from < to ? Math.min(from + step, to) : Math.max(from - step, to);
    }

    /** Owner: locks always adopted; targets only once the server has processed every request sent. */
    void mergeOwner(Update u) {
        stamp = u.stamp;
        if ((u.mask & LOCKS) != 0) {
            downed = u.downed;
            crawl = u.crawl;
        }
        if ((u.mask & TARGETS) != 0 && u.seq - seq >= 0) {
            adoptTargets(u);
        }
    }

    /** Remote tracker: held until the view tick reaches the stamp. */
    void enqueue(Update u) {
        if (pending.size() >= MAX_PENDING) {
            apply(pending.poll());
        }
        pending.add(u);
    }

    /** A queued update lies: vanilla SWIMMING (entity data, undelayed) shows before it. */
    boolean lyingQueued() {
        for (Update u : pending) {
            if ((u.mask & TARGETS) != 0 && u.posture.lying() || (u.mask & LOCKS) != 0 && u.crawl) {
                return true;
            }
        }
        return false;
    }

    /** A queued update changes the posture: vanilla crouch / SWIMMING (entity data, undelayed) shows before it. */
    boolean postureQueued() {
        for (Update u : pending) {
            if ((u.mask & TARGETS) != 0 && u.posture != effective()) {
                return true;
            }
        }
        return false;
    }

    void applyDue(long viewTick) {
        Update u;
        while ((u = pending.peek()) != null && u.stamp <= viewTick) {
            apply(pending.poll());
        }
    }

    void apply(Update u) {
        if (stamp - u.stamp > STALE_UPDATE_TICKS) {
            return;
        }
        stamp = u.stamp;
        bodyYaw = u.bodyYaw;
        if ((u.mask & WALK) != 0) {
            walkPos = u.walkPos;
            walkSpeed = u.walkSpeed;
            walkDir = u.walkDir;
            walkSynced = walkApplied = true;
        }
        if ((u.mask & LOCKS) != 0) {
            downed = u.downed;
            crawl = u.crawl;
        }
        if ((u.mask & TARGETS) != 0) {
            adoptTargets(u);
        }
        if ((u.mask & LOOK) != 0) {
            lookYaw = u.lookYaw;
            lookPitch = u.lookPitch;
        }
    }

    private void adoptTargets(Update u) {
        if (u.rollSeq - rollSeq > 0) {
            rollDir = u.rollDir;
            rollTicks = 0;
        } else if (u.rollSeq != rollSeq) {
            rollDir = 0;
        }
        rollSeq = u.rollSeq;
        posture = u.posture;
        level = u.level;
        side = u.side;
        leanTarget = u.leanTarget;
        rest = u.rest;
        ads = u.ads;
        aimYaw = u.aimYaw;
        aimPitch = u.aimPitch;
        seq = u.seq;
    }

    void write(FriendlyByteBuf buf, int mask) {
        buf.writeByte(mask);
        if ((mask & TARGETS) != 0) {
            buf.writeEnum(posture);
            buf.writeByte(level);
            buf.writeByte(side);
            buf.writeVarInt(rollSeq);
            buf.writeByte(rollDir);
            buf.writeFloat(leanTarget);
            buf.writeEnum(rest);
            buf.writeBoolean(ads);
            buf.writeFloat(aimYaw);
            buf.writeFloat(aimPitch);
            buf.writeVarInt(seq);
        }
        if ((mask & LOCKS) != 0) {
            buf.writeBoolean(downed);
            buf.writeBoolean(crawl);
        }
        if ((mask & WALK) != 0) {
            buf.writeFloat(walkPos);
            buf.writeFloat(walkSpeed);
            buf.writeByte(walkDir);
        }
        if ((mask & LOOK) != 0) {
            buf.writeFloat(lookYaw);
            buf.writeFloat(lookPitch);
        }
        buf.writeFloat(bodyYaw);
        buf.writeVarLong(stamp);
    }

    /** One sync payload; fields outside {@code mask} are unset. */
    static final class Update {
        int mask;
        Posture posture;
        int level;
        int side;
        int rollSeq;
        int rollDir;
        float leanTarget;
        Rest rest;
        boolean ads;
        float aimYaw;
        float aimPitch;
        int seq;
        boolean downed;
        boolean crawl;
        float bodyYaw;
        long stamp;
        float walkPos;
        float walkSpeed;
        int walkDir;
        float lookYaw;
        float lookPitch;

        static Update read(FriendlyByteBuf buf) {
            Update u = new Update();
            u.mask = buf.readByte();
            if ((u.mask & TARGETS) != 0) {
                u.posture = buf.readEnum(Posture.class);
                u.level = buf.readByte();
                u.side = buf.readByte();
                u.rollSeq = buf.readVarInt();
                u.rollDir = buf.readByte();
                u.leanTarget = buf.readFloat();
                u.rest = buf.readEnum(Rest.class);
                u.ads = buf.readBoolean();
                u.aimYaw = buf.readFloat();
                u.aimPitch = buf.readFloat();
                u.seq = buf.readVarInt();
            }
            if ((u.mask & LOCKS) != 0) {
                u.downed = buf.readBoolean();
                u.crawl = buf.readBoolean();
            }
            if ((u.mask & WALK) != 0) {
                u.walkPos = buf.readFloat();
                u.walkSpeed = buf.readFloat();
                u.walkDir = buf.readByte();
            }
            if ((u.mask & LOOK) != 0) {
                u.lookYaw = buf.readFloat();
                u.lookPitch = buf.readFloat();
            }
            u.bodyYaw = buf.readFloat();
            u.stamp = buf.readVarLong();
            return u;
        }
    }
}
