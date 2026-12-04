package com.norwood.ahf.client.body;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.world.entity.HumanoidArm;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * Jointed player body API, render thread. Limb override = the limb's upper and lower (elbow / knee down) frames of
 * avatar {@code entityId}, part space (limb pivot origin, ModelPart axes, blocks) -> model space; replaces the posed
 * limb + bend. Models draw after the render event (submit pipeline) => keyed by entity, kept until {@link #clear}.
 */
public final class AhfBody {

    public record Override(Matrix4f upper, Matrix4f lower) {
    }

    /** Per entity: right arm, left arm, right leg, left leg; null = not set. */
    private static final Int2ObjectOpenHashMap<Override[]> LIMBS = new Int2ObjectOpenHashMap<>();

    private AhfBody() {
    }

    public static void overrideArm(int entityId, HumanoidArm side, Matrix4fc upper, Matrix4fc lower) {
        set(entityId, side.ordinal(), upper, lower);
    }

    /** Frames may scale along the leg (stretched reach). */
    public static void overrideLeg(int entityId, HumanoidArm side, Matrix4fc upper, Matrix4fc lower) {
        set(entityId, 2 + side.ordinal(), upper, lower);
    }

    private static void set(int entityId, int i, Matrix4fc upper, Matrix4fc lower) {
        Override[] o = LIMBS.computeIfAbsent(entityId, k -> new Override[4]);
        if (o[i] == null) {
            o[i] = new Override(new Matrix4f(), new Matrix4f());
        }
        o[i].upper().set(upper);
        o[i].lower().set(lower);
    }

    public static void clear(int entityId) {
        LIMBS.remove(entityId);
    }

    public static @Nullable Override override(int entityId, HumanoidArm side) {
        Override[] o = LIMBS.get(entityId);
        return o == null ? null : o[side.ordinal()];
    }

    public static @Nullable Override legOverride(int entityId, HumanoidArm side) {
        Override[] o = LIMBS.get(entityId);
        return o == null ? null : o[2 + side.ordinal()];
    }
}
