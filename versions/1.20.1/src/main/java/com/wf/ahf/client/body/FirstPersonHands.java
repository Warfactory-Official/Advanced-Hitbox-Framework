package com.wf.ahf.client.body;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.wf.ahf.mixin.ItemInHandRendererInvoker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * {@code ItemInHandRenderer.renderHandsWithItems} minus bob, hand event, {@code endBatch}: same-frame hand spots for
 * {@link FirstPersonBody}, draws cancelled by {@code ItemInHandRendererFirstPersonMixin}.
 */
final class FirstPersonHands {

    private static final PoseStack STACK = new PoseStack();

    private FirstPersonHands() {
    }

    static void dryRun(LocalPlayer p, float pt) {
        Minecraft mc = Minecraft.getInstance();
        ItemInHandRendererInvoker r = (ItemInHandRendererInvoker) mc.getEntityRenderDispatcher().getItemInHandRenderer();
        float attack = p.getAttackAnim(pt);
        InteractionHand swung = p.swingingArm == null ? InteractionHand.MAIN_HAND : p.swingingArm;
        float pitch = Mth.lerp(pt, p.xRotO, p.getXRot());
        STACK.setIdentity();
        STACK.mulPose(Axis.XP.rotationDegrees((p.getViewXRot(pt) - Mth.lerp(pt, p.xBobO, p.xBob)) * 0.1F));
        STACK.mulPose(Axis.YP.rotationDegrees((p.getViewYRot(pt) - Mth.lerp(pt, p.yBobO, p.yBob)) * 0.1F));
        var buffers = mc.renderBuffers().bufferSource();
        for (InteractionHand hand : InteractionHand.values()) {
            if (shown(p, hand)) {
                boolean main = hand == InteractionHand.MAIN_HAND;
                r.ahf$arm(p, pt, pitch, hand, swung == hand ? attack : 0,
                        main ? r.ahf$mainItem() : r.ahf$offItem(),
                        1 - (main ? Mth.lerp(pt, r.ahf$mainHeightO(), r.ahf$mainHeight())
                                : Mth.lerp(pt, r.ahf$offHeightO(), r.ahf$offHeight())),
                        STACK, buffers, 0);
            }
        }
    }

    /** {@code evaluateWhichHandsToRender}. */
    private static boolean shown(LocalPlayer p, InteractionHand hand) {
        ItemStack main = p.getMainHandItem(), off = p.getOffhandItem();
        if (!(bowLike(main) || bowLike(off)) || hand == InteractionHand.MAIN_HAND && !p.isUsingItem()) {
            return true;
        }
        if (!p.isUsingItem()) {
            return !charged(main);
        }
        if (bowLike(p.getUseItem())) {
            return hand == p.getUsedItemHand();
        }
        return hand == InteractionHand.MAIN_HAND || !(p.getUsedItemHand() == InteractionHand.MAIN_HAND && charged(off));
    }

    private static boolean bowLike(ItemStack s) {
        return s.is(Items.BOW) || s.is(Items.CROSSBOW);
    }

    private static boolean charged(ItemStack s) {
        return s.is(Items.CROSSBOW) && CrossbowItem.isCharged(s);
    }
}
