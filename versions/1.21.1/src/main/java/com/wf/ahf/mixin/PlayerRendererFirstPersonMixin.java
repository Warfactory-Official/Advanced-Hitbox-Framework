package com.wf.ahf.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.wf.ahf.client.body.FirstPersonBody;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerRenderer.class)
public abstract class PlayerRendererFirstPersonMixin {

    @Inject(method = "setModelProperties", at = @At("RETURN"))
    private void ahf$hide(AbstractClientPlayer e, CallbackInfo ci) {
        if (FirstPersonBody.drawing(e)) {
            FirstPersonBody.hideParts(((PlayerRenderer) (Object) this).getModel());
        }
    }

    @Inject(method = "renderHand", at = @At("RETURN"))
    private void ahf$handArmour(PoseStack pose, MultiBufferSource buffers, int light, AbstractClientPlayer e,
                                ModelPart arm, ModelPart sleeve, CallbackInfo ci) {
        FirstPersonBody.handArmour((PlayerRenderer) (Object) this, pose, buffers, light, e, arm);
    }
}
