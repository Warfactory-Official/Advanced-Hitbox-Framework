package com.wf.ahf.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.wf.ahf.client.body.BodyRenderer;
import com.wf.ahf.client.body.FirstPersonBody;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Slim arms for {@link BodyRenderer}; held items follow the bends. */
@Mixin(PlayerModel.class)
public abstract class PlayerModelMixin<T extends LivingEntity> extends HumanoidModel<T> implements BodyRenderer.SlimArms {

    @Shadow
    @Final
    private boolean slim;

    private PlayerModelMixin(ModelPart root) {
        super(root);
    }

    @Override
    public boolean ahf$slim() {
        return slim;
    }

    /** {@link FirstPersonBody} real arm: solved forearm frame replaces the arm transform + bends. */
    @Inject(method = "translateToHand", at = @At("HEAD"), cancellable = true)
    private void ahf$handPre(HumanoidArm side, PoseStack stack, CallbackInfo ci) {
        if (FirstPersonBody.hand(side, stack)) {
            ci.cancel();
            return;
        }
        BodyRenderer.handPre((PlayerModel<?>) (Object) this, slim, stack);
    }

    @Inject(method = "translateToHand", at = @At("RETURN"))
    private void ahf$handPost(HumanoidArm side, PoseStack stack, CallbackInfo ci) {
        BodyRenderer.handPost((PlayerModel<?>) (Object) this, slim, side, stack);
    }
}
