package com.norwood.ahf.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.norwood.ahf.client.body.BodyRenderer;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.HumanoidArm;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Held items follow the bends of the jointed body ({@link BodyRenderer}). */
@Mixin(PlayerModel.class)
public abstract class PlayerModelMixin implements BodyRenderer.SlimArms {

    private static final String HAND = "translateToHand(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;"
            + "Lnet/minecraft/world/entity/HumanoidArm;Lcom/mojang/blaze3d/vertex/PoseStack;)V";

    @Shadow
    @Final
    private boolean slim;

    @Override
    public boolean ahf$slim() {
        return slim;
    }

    @Inject(method = HAND, at = @At("HEAD"))
    private void ahf$handPre(AvatarRenderState state, HumanoidArm side, PoseStack stack, CallbackInfo ci) {
        BodyRenderer.handPre((PlayerModel) (Object) this, slim, stack);
    }

    @Inject(method = HAND, at = @At("RETURN"))
    private void ahf$handPost(AvatarRenderState state, HumanoidArm side, PoseStack stack, CallbackInfo ci) {
        BodyRenderer.handPost((PlayerModel) (Object) this, slim, side, stack);
    }
}
