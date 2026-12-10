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

/** Camera position does not read {@code getEyePosition}: lean offset applied here too, + free-look neck orbit; {@link FirstPersonBody} anchor. */
@Mixin(Camera.class)
public abstract class CameraMixin {

    @WrapOperation(method = "setup", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Camera;setPosition(DDD)V"))
    private void ahf$leanCamera(Camera camera, double x, double y, double z, Operation<Void> original,
                                BlockGetter level, Entity entity, boolean detached, boolean mirror, float partialTick) {
        if (entity instanceof Player p) {
            Vec3 base = new Vec3(x, y, z);
            Vec3 off = AhfStance.eyeOffset(p, partialTick, base);
            Vec3 look = detached ? Vec3.ZERO : AhfStance.lookOffset(p, partialTick, base.add(off));
            original.call(camera, x + off.x + look.x, y + off.y + look.y, z + off.z + look.z);
            FirstPersonBody.placed(camera, look);
            return;
        }
        original.call(camera, x, y, z);
    }
}
