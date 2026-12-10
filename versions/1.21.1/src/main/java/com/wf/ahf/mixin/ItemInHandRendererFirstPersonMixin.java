package com.wf.ahf.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.wf.ahf.client.body.FirstPersonBody;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** {@link FirstPersonBody}: dry run records hand spots instead of drawing; real arms drawn => vanilla arms skipped. */
@Mixin(ItemInHandRenderer.class)
public abstract class ItemInHandRendererFirstPersonMixin {

    @Inject(method = "renderItem", at = @At("HEAD"), cancellable = true)
    private void ahf$item(LivingEntity e, ItemStack stack, ItemDisplayContext context, boolean left, PoseStack pose,
                          MultiBufferSource buffers, int light, CallbackInfo ci) {
        if (FirstPersonBody.capturing()) {
            FirstPersonBody.captureItem(left, pose);
            ci.cancel();
        }
    }

    @Inject(method = "renderMap", at = @At("HEAD"), cancellable = true)
    private void ahf$map(CallbackInfo ci) {
        if (FirstPersonBody.capturing()) {
            ci.cancel();
        }
    }

    @WrapOperation(method = {"renderPlayerArm", "renderMapHand"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/player/PlayerRenderer;renderRightHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;)V"))
    private void ahf$right(PlayerRenderer r, PoseStack pose, MultiBufferSource buffers, int light, AbstractClientPlayer p,
                           Operation<Void> original) {
        ahf$arm(HumanoidArm.RIGHT, r, pose, buffers, light, p, original);
    }

    @WrapOperation(method = {"renderPlayerArm", "renderMapHand"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/player/PlayerRenderer;renderLeftHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;)V"))
    private void ahf$left(PlayerRenderer r, PoseStack pose, MultiBufferSource buffers, int light, AbstractClientPlayer p,
                          Operation<Void> original) {
        ahf$arm(HumanoidArm.LEFT, r, pose, buffers, light, p, original);
    }

    private static void ahf$arm(HumanoidArm side, PlayerRenderer r, PoseStack pose, MultiBufferSource buffers, int light,
                                AbstractClientPlayer p, Operation<Void> original) {
        if (FirstPersonBody.capturing()) {
            FirstPersonBody.captureArm(side, pose);
        } else if (!FirstPersonBody.skipArms()) {
            original.call(r, pose, buffers, light, p);
        }
    }
}
