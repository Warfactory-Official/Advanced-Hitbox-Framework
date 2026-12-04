package com.norwood.ahf.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.norwood.ahf.client.body.BodyRenderer;
import com.norwood.ahf.client.pose.RenderPose;
import com.norwood.ahf.hook.AhfHooks;
import com.norwood.ahf.pose.PoseClip;
import com.norwood.ahf.stance.StancePose;
import com.mojang.math.Axis;
import net.minecraft.util.Mth;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Avatar draw: registers the body model, {@link RenderPose#whole} after the vanilla transforms, and the stance's
 * lying tilt ({@link StancePose#lieOf}, shift {@link StancePose#tiltShiftY} / Z, rig frame) in place of the swim
 * tilt; a {@link AhfHooks.RigPose} at weight 1 => yaw only.
 */
@Mixin(AvatarRenderer.class)
public abstract class AvatarRendererMixin {

    @Unique
    private static final String SETUP = "setupRotations(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;"
            + "Lcom/mojang/blaze3d/vertex/PoseStack;FF)V";

    /** This draw's lie (NaN = vanilla); render thread. */
    @Unique
    private double ahf$lie = Double.NaN;

    @Unique
    private static final double[][] ahf$POSE = new double[PoseClip.LEFT_LEG + 1][PoseClip.CHANNELS];

    @Inject(method = "<init>(Lnet/minecraft/client/renderer/entity/EntityRendererProvider$Context;Z)V",
            at = @At("TAIL"))
    private void ahf$body(CallbackInfo ci) {
        BodyRenderer.registerBody(((AvatarRenderer<?>) (Object) this).getModel());
    }

    @Inject(method = SETUP, at = @At("HEAD"), cancellable = true)
    private void ahf$yawOnly(AvatarRenderState state, PoseStack pose, float bodyRot, float scale, CallbackInfo ci) {
        LivingEntity e = RenderPose.entity(state);
        float pt = state.partialTick;
        if (e != null && AhfHooks.rigPosed(e) && AhfHooks.rigPose(e, pt, Mth.lerp(pt, e.xOld, e.getX()),
                Mth.lerp(pt, e.yOld, e.getY()), Mth.lerp(pt, e.zOld, e.getZ()), bodyRot, ahf$POSE) >= 1.0) {
            pose.mulPose(Axis.YP.rotationDegrees(180.0F - bodyRot));
            ci.cancel();
        }
    }

    @ModifyVariable(method = SETUP, at = @At("STORE"), index = 5)
    private float ahf$swimAmount(float swimAmount, AvatarRenderState state) {
        LivingEntity e = RenderPose.entity(state);
        ahf$lie = e == null || state.isFallFlying ? Double.NaN : StancePose.lieOf(e, state.partialTick);
        return Double.isNaN(ahf$lie) ? swimAmount : (float) ahf$lie;
    }

    @WrapOperation(method = SETUP, at = @At(value = "FIELD", opcode = 180,
            target = "Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;isVisuallySwimming:Z"))
    private boolean ahf$shifted(AvatarRenderState state, Operation<Boolean> original) {
        return !Double.isNaN(ahf$lie) || original.call(state);
    }

    @WrapOperation(method = SETUP,
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;translate(FFF)V"))
    private void ahf$shift(PoseStack pose, float x, float y, float z, Operation<Void> original) {
        double lie = ahf$lie;
        if (Double.isNaN(lie)) {
            original.call(pose, x, y, z);
            return;
        }
        // Rig (y, z) -> the tilted frame vanilla translates in: [[c, -s], [-s, -c]], phi = -tilt (its own inverse).
        double c = Math.cos(-StancePose.tiltAngle(lie));
        double s = Math.sin(-StancePose.tiltAngle(lie));
        double sy = StancePose.tiltShiftY(lie);
        double sz = StancePose.tiltShiftZ(lie);
        original.call(pose, 0.0F, (float) (c * sy - s * sz), (float) (-s * sy - c * sz));
    }

    @Inject(method = SETUP, at = @At("RETURN"))
    private void ahf$whole(AvatarRenderState state, PoseStack pose, float bodyRot, float scale, CallbackInfo ci) {
        LivingEntity e = RenderPose.entity(state);
        if (e != null) {
            RenderPose.whole(e, state.partialTick, pose);
        }
    }
}
