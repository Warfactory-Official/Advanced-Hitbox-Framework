package com.wf.ahf.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.wf.ahf.client.body.FirstPersonBody;
import com.wf.ahf.pose.DrawnOffset;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * {@link FirstPersonBody}: eye pinned to the camera after the pose; head-side and held-item layers skipped.
 * {@link DrawnOffset} of every player draw.
 */
@Mixin(LivingEntityRenderer.class)
public abstract class LivingEntityRendererFirstPersonMixin {

    private static final String RENDER = "render(Lnet/minecraft/world/entity/LivingEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;I)V";

    @Unique
    private static final Matrix4f ahf$ENTRY = new Matrix4f();
    @Unique
    private static final PoseStack ahf$BODY = new PoseStack();
    @Unique
    private static final Vector3f ahf$PELVIS = new Vector3f();

    @Inject(method = RENDER, at = @At("HEAD"))
    private void ahf$entry(LivingEntity e, float yaw, float pt, PoseStack pose, MultiBufferSource buffers, int light,
                           CallbackInfo ci) {
        ahf$ENTRY.set(pose.last().pose());
    }

    /** First-person eye pin; then drawn pelvis (body cube bottom) -> {@link DrawnOffset}. */
    @Inject(method = RENDER, at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/model/EntityModel;setupAnim(Lnet/minecraft/world/entity/Entity;FFFFF)V"))
    private void ahf$align(LivingEntity e, float yaw, float pt, PoseStack pose, MultiBufferSource buffers, int light,
                           CallbackInfo ci) {
        if (!(((LivingEntityRenderer<?, ?>) (Object) this).getModel() instanceof PlayerModel<?> model)) {
            return;
        }
        if (FirstPersonBody.drawing(e)) {
            FirstPersonBody.align(e, model, pose);
        }
        ahf$BODY.setIdentity();
        model.body.translateAndRotate(ahf$BODY);
        ahf$BODY.last().pose().transformPosition(ahf$PELVIS.set(0, 12 / 16F, 0));
        pose.last().pose().transformPosition(ahf$PELVIS);
        ahf$ENTRY.invertAffine().transformPosition(ahf$PELVIS);
        DrawnOffset.set(e, ahf$PELVIS.x, ahf$PELVIS.z);
    }

    @WrapOperation(method = RENDER, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/layers/RenderLayer;render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/entity/Entity;FFFFFF)V"))
    private void ahf$layer(RenderLayer<?, ?> layer, PoseStack pose, MultiBufferSource buffers, int light, Entity e,
                           float a, float b, float c, float d, float f, float g, Operation<Void> original) {
        if (!(FirstPersonBody.drawing(e) && FirstPersonBody.hidesLayer(layer))) {
            original.call(layer, pose, buffers, light, e, a, b, c, d, f, g);
        }
    }
}
