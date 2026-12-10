package com.wf.ahf.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.wf.ahf.client.body.FirstPersonBody;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.Entity;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** {@link FirstPersonBody}: camera entity passes the attached-camera skip; its draw scoped. */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererFirstPersonMixin {

    private static final String RENDER_LEVEL = "renderLevel(Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;"
            + "Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;"
            + "Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V";

    /** Only call: entity == camera entity. */
    @WrapOperation(method = RENDER_LEVEL, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;isDetached()Z"))
    private boolean ahf$ownBody(Camera camera, Operation<Boolean> original) {
        return original.call(camera) || FirstPersonBody.shows(camera);
    }

    @WrapOperation(method = RENDER_LEVEL, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;renderEntity(Lnet/minecraft/world/entity/Entity;DDDFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;)V"))
    private void ahf$scope(LevelRenderer self, Entity e, double x, double y, double z, float pt, PoseStack pose,
                           MultiBufferSource buffers, Operation<Void> original, DeltaTracker delta,
                           boolean outline, Camera camera, GameRenderer gameRenderer, LightTexture light,
                           Matrix4f frustum, Matrix4f projection) {
        FirstPersonBody.begin(e, pt, camera, pose);
        try {
            original.call(self, e, x, y, z, pt, pose, buffers);
        } finally {
            FirstPersonBody.end();
        }
    }
}
