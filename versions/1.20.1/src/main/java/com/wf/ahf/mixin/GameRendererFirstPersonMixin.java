package com.wf.ahf.mixin;

import com.wf.ahf.client.body.FirstPersonBody;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** {@link FirstPersonBody} real arms drawn in the level => no vanilla first-person hands. */
@Mixin(GameRenderer.class)
public abstract class GameRendererFirstPersonMixin {

    @Inject(method = "renderItemInHand", at = @At("HEAD"), cancellable = true)
    private void ahf$bodyArms(CallbackInfo ci) {
        if (FirstPersonBody.skipHands()) {
            ci.cancel();
        }
    }
}
