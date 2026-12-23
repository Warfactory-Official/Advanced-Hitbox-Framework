package com.wf.ahf.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.vertex.PoseStack;
import com.wf.ahf.client.body.FirstPersonBody;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** {@link FirstPersonBody#skipHands}: hands and held items are on the drawn body. */
@Mixin(GameRenderer.class)
public abstract class GameRendererFirstPersonMixin {

    @WrapWithCondition(method = "renderItemInHand", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;renderHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;Lnet/minecraft/client/player/LocalPlayer;I)V"))
    private boolean ahf$hands(ItemInHandRenderer r, float pt, PoseStack pose, MultiBufferSource.BufferSource buffers,
                              LocalPlayer p, int light) {
        return !FirstPersonBody.skipHands();
    }
}
