package com.wf.ahf.pose;

import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Client: drawn pelvis - entity position, world x / z, from the entity's last draw (stance clips, lying shift,
 * first-person body shift move the drawn body off the entity). Vanilla shadow + sprint dust follow it. Client thread.
 */
public final class DrawnOffset {

    /** x, z, entity {@code tickCount} of the draw; older than a tick => not drawn any more (first person, culled). */
    private static final Map<Entity, double[]> OFFSETS = new WeakHashMap<>();
    /** Shadow draw in progress: its offset. */
    private static double @Nullable [] shadow;

    private DrawnOffset() {
    }

    public static void set(Entity e, double x, double z) {
        double[] o = OFFSETS.computeIfAbsent(e, k -> new double[3]);
        o[0] = x;
        o[1] = z;
        o[2] = e.tickCount;
    }

    public static double @Nullable [] get(Entity e) {
        double[] o = OFFSETS.get(e);
        return o == null || e.tickCount - o[2] > 1 ? null : o;
    }

    public static void shadow(double @Nullable [] offset) {
        shadow = offset;
    }

    /** {@code axis} 0 = x, 1 = z of the shadow draw; 0 outside one. */
    public static double shadow(int axis) {
        return shadow == null ? 0 : shadow[axis];
    }
}
