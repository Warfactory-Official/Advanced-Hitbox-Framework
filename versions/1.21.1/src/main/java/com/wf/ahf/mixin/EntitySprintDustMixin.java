package com.wf.ahf.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.wf.ahf.pose.DrawnOffset;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Sprint dust under the drawn body ({@link DrawnOffset}); client only. */
@Mixin(Entity.class)
public abstract class EntitySprintDustMixin {

    @WrapOperation(method = "spawnSprintParticle", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"))
    private void ahf$dustAt(Level level, ParticleOptions particle, double x, double y, double z, double vx, double vy,
                            double vz, Operation<Void> original) {
        double[] off = level.isClientSide() ? DrawnOffset.get((Entity) (Object) this) : null;
        if (off != null) {
            x += off[0];
            z += off[1];
        }
        original.call(level, particle, x, y, z, vx, vy, vz);
    }
}
