package com.norwood.ahf.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.norwood.ahf.client.pose.RenderPose;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** {@link RenderPose#whole} after the vanilla transforms; first-person hands keep the vanilla pose. */
@Mixin(PlayerRenderer.class)
public abstract class PlayerRendererWholeMixin {

    @Inject(method = "setupRotations(Lnet/minecraft/client/player/AbstractClientPlayer;"
            + "Lcom/mojang/blaze3d/vertex/PoseStack;FFFF)V", at = @At("RETURN"))
    private void ahf$whole(AbstractClientPlayer e, PoseStack pose, float bob, float bodyYaw, float pt, float scale,
                           CallbackInfo ci) {
        RenderPose.whole(e, pt, pose);
    }

    @Inject(method = "renderHand", at = @At("HEAD"))
    private void ahf$handBegin(PoseStack pose, MultiBufferSource buffers, int light, AbstractClientPlayer e,
                               ModelPart arm, ModelPart sleeve, CallbackInfo ci) {
        RenderPose.firstPerson = true;
    }

    @Inject(method = "renderHand", at = @At("RETURN"))
    private void ahf$handEnd(PoseStack pose, MultiBufferSource buffers, int light, AbstractClientPlayer e,
                             ModelPart arm, ModelPart sleeve, CallbackInfo ci) {
        RenderPose.firstPerson = false;
    }
}
