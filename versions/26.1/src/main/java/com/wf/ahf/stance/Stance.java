package com.wf.ahf.stance;

import com.wf.ahf.config.AhfConfig;
import com.wf.ahf.rig.HumanoidRig;
import net.minecraft.world.entity.LivingEntity;

public interface Stance {

    String id();

    default int priority() {
        return 0;
    }

    boolean appliesTo(LivingEntity entity);

    default boolean upright() {
        return false;
    }

    default double envelopeReachHorizontal() {
        return AhfConfig.stanceEnvelopeReachHorizontal();
    }

    default double envelopeReachVertical() {
        return AhfConfig.stanceEnvelopeReachVertical();
    }

    void apply(LivingEntity entity, HumanoidRig.LocalRig rig);

    /** {@link #apply(LivingEntity, HumanoidRig.LocalRig)} at render time {@code partialTick}. */
    default void apply(LivingEntity entity, HumanoidRig.LocalRig rig, float partialTick) {
        apply(entity, rig);
    }
}
