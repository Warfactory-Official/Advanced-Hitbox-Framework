package com.wf.ahf.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.wf.ahf.pose.DrawnOffset;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LevelReader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Shadow under the drawn body ({@link DrawnOffset}): pose moved and the sampled position too (vertices = block -
 * sampled position, relative to the pose).
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherShadowMixin {

    private static final String SHADOW = "renderShadow(Lcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/world/entity/Entity;FFLnet/minecraft/world/level/LevelReader;F)V";

    @WrapOperation(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;" + SHADOW))
    private void ahf$shadowAt(PoseStack pose, MultiBufferSource buffers, Entity e, float strength, float pt,
                              LevelReader level, float radius, Operation<Void> original) {
        double[] off = DrawnOffset.get(e);
        if (off == null) {
            original.call(pose, buffers, e, strength, pt, level, radius);
            return;
        }
        pose.pushPose();
        pose.translate(off[0], 0, off[1]);
        DrawnOffset.shadow(off);
        try {
            original.call(pose, buffers, e, strength, pt, level, radius);
        } finally {
            DrawnOffset.shadow(null);
            pose.popPose();
        }
    }

    @WrapOperation(method = SHADOW, at = @At(value = "INVOKE", target = "Lnet/minecraft/util/Mth;lerp(DDD)D", ordinal = 0))
    private static double ahf$shadowX(double t, double a, double b, Operation<Double> original) {
        return original.call(t, a, b) + DrawnOffset.shadow(0);
    }

    @WrapOperation(method = SHADOW, at = @At(value = "INVOKE", target = "Lnet/minecraft/util/Mth;lerp(DDD)D", ordinal = 2))
    private static double ahf$shadowZ(double t, double a, double b, Operation<Double> original) {
        return original.call(t, a, b) + DrawnOffset.shadow(1);
    }
}
