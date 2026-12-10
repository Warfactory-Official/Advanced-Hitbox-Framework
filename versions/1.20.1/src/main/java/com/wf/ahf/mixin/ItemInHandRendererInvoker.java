package com.wf.ahf.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ItemInHandRenderer.class)
public interface ItemInHandRendererInvoker {

    @Invoker("renderArmWithItem")
    void ahf$arm(AbstractClientPlayer p, float pt, float pitch, InteractionHand hand, float swing, ItemStack stack,
                 float equip, PoseStack pose, MultiBufferSource buffers, int light);

    @Accessor("mainHandItem")
    ItemStack ahf$mainItem();

    @Accessor("offHandItem")
    ItemStack ahf$offItem();

    @Accessor("mainHandHeight")
    float ahf$mainHeight();

    @Accessor("oMainHandHeight")
    float ahf$mainHeightO();

    @Accessor("offHandHeight")
    float ahf$offHeight();

    @Accessor("oOffHandHeight")
    float ahf$offHeightO();
}
