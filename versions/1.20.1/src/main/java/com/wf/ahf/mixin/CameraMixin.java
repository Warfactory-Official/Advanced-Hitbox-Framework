package com.wf.ahf.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.wf.ahf.client.body.FirstPersonBody;
import com.wf.ahf.stance.AhfStance;
import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Camera position does not read {@code getEyePosition}: lean offset applied here too, + Arma spine / head view ({@link AhfStance#viewOffset}); {@link FirstPersonBody} anchor. */
@Mixin(Camera.class)
public abstract class CameraMixin {

    @WrapOperation(method = "setup", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Camera;setPosition(DDD)V"))
    private void ahf$leanCamera(Camera camera, double x, double y, double z, Operation<Void> original,
                                BlockGetter level, Entity entity, boolean detached, boolean mirror, float partialTick) {
        if (entity instanceof Player p) {
            Vec3 base = new Vec3(x, y, z);
            Vec3 off = AhfStance.eyeOffset(p, partialTick, base);
            AhfStance.View view = detached ? AhfStance.View.NONE : AhfStance.viewOffset(p, partialTick, base.add(off));
            Vec3 v = view.camera();
            original.call(camera, x + off.x + v.x, y + off.y + v.y, z + off.z + v.z);
            FirstPersonBody.placed(camera, view.head());
            return;
        }
        original.call(camera, x, y, z);
    }
}
