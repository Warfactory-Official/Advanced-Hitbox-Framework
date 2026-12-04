package com.norwood.ahf.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.norwood.ahf.client.body.ArmorRenderer;
import com.norwood.ahf.client.body.BodyRenderer;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.player.PlayerModel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Player cubes -> jointed body ({@link BodyRenderer}), armour cubes -> {@link ArmorRenderer}. {@code renderToBuffer}
 * is final: hooked here, {@link PlayerModel} only.
 */
@Mixin(Model.class)
public abstract class ModelRenderMixin {

    @Inject(method = "renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V",
            at = @At("HEAD"), cancellable = true)
    private void ahf$body(PoseStack pose, VertexConsumer vc, int light, int overlay, int color, CallbackInfo ci) {
        if ((Object) this instanceof PlayerModel model && (BodyRenderer.isBody(model)
                ? BodyRenderer.render(model, ((BodyRenderer.SlimArms) model).ahf$slim(), pose, vc, light, overlay, color)
                : ArmorRenderer.render(model, pose, vc, light, overlay, color))) {
            ci.cancel();
        }
    }
}
