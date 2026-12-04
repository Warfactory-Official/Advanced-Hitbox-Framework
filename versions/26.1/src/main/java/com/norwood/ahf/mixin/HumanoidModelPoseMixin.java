package com.norwood.ahf.mixin;

import com.norwood.ahf.client.body.BodyRenderer;
import com.norwood.ahf.client.pose.RenderPose;
import com.norwood.ahf.hook.AhfHooks;
import com.norwood.ahf.pose.PoseClip;
import com.norwood.ahf.rig.HumanoidRig;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Arrays;
import java.util.function.Function;

/**
 * {@link RenderPose}, then {@link AhfHooks.RigPose}, over an avatar's {@code setupAnim}: runs at submit (layers) and
 * again right before each model draws (body, armour).
 */
@Mixin(HumanoidModel.class)
public abstract class HumanoidModelPoseMixin<T extends HumanoidRenderState> extends EntityModel<T> {

    @Unique
    private static final double[][] ahf$POSE = new double[PoseClip.LEFT_LEG + 1][PoseClip.CHANNELS];
    @Unique
    private static final float[] ahf$BEND = new float[BodyRenderer.BENDS * 2];

    private HumanoidModelPoseMixin(ModelPart root, Function<Identifier, RenderType> renderType) {
        super(root, renderType);
    }

    @Inject(method = "setupAnim(Lnet/minecraft/client/renderer/entity/state/HumanoidRenderState;)V",
            at = @At("RETURN"))
    private void ahf$pose(HumanoidRenderState state, CallbackInfo ci) {
        LivingEntity e = RenderPose.entity(state);
        if (e == null) {
            return;
        }
        HumanoidModel<?> self = (HumanoidModel<?>) (Object) this;
        float pt = state.partialTick;
        Arrays.fill(ahf$BEND, 0.0F);
        boolean posed = RenderPose.parts(self, e, pt, ahf$BEND);
        double w = !AhfHooks.rigPosed(e) ? 0.0 : AhfHooks.rigPose(e, pt, Mth.lerp(pt, e.xOld, e.getX()),
                Mth.lerp(pt, e.yOld, e.getY()), Mth.lerp(pt, e.zOld, e.getZ()),
                Mth.rotLerp(pt, e.yBodyRotO, e.yBodyRot), ahf$POSE);
        if (w <= 0.0) {
            BodyRenderer.setPoseBends(posed ? self : null, e.getId(), ahf$BEND, false);
            return;
        }
        ahf$bone(self.head, ahf$POSE[PoseClip.HEAD], w, -1);
        ahf$bone(self.body, ahf$POSE[PoseClip.TORSO], w, BodyRenderer.WAIST);
        ahf$bone(self.rightArm, ahf$POSE[PoseClip.RIGHT_ARM], w, BodyRenderer.RIGHT_ARM);
        ahf$bone(self.leftArm, ahf$POSE[PoseClip.LEFT_ARM], w, BodyRenderer.LEFT_ARM);
        ahf$bone(self.rightLeg, ahf$POSE[PoseClip.RIGHT_LEG], w, BodyRenderer.RIGHT_LEG);
        ahf$bone(self.leftLeg, ahf$POSE[PoseClip.LEFT_LEG], w, BodyRenderer.LEFT_LEG);
        BodyRenderer.setPoseBends(self, e.getId(), ahf$BEND, true);
    }

    @Unique
    private static void ahf$bone(ModelPart p, double[] to, double w, int slot) {
        if (w >= 1.0) {
            p.x = (float) to[0];
            p.y = (float) to[1];
            p.z = (float) to[2];
            p.xRot = (float) to[3];
            p.yRot = (float) to[4];
            p.zRot = (float) to[5];
            if (slot >= 0) {
                ahf$BEND[slot * 2] = (float) to[PoseClip.BEND_AXIS];
                ahf$BEND[slot * 2 + 1] = (float) to[PoseClip.BEND];
            }
            return;
        }
        float t = (float) w;
        p.x += ((float) to[0] - p.x) * t;
        p.y += ((float) to[1] - p.y) * t;
        p.z += ((float) to[2] - p.z) * t;
        double[] angles = HumanoidRig.zyx(new Matrix3d().set(new Quaterniond().rotationZYX(p.zRot, p.yRot, p.xRot)
                .slerp(new Quaterniond().rotationZYX(to[5], to[4], to[3]), w)));
        p.xRot = (float) angles[0];
        p.yRot = (float) angles[1];
        p.zRot = (float) angles[2];
        if (slot >= 0) {
            double axis = ahf$BEND[slot * 2], bend = ahf$BEND[slot * 2 + 1];
            double fromX = Math.cos(axis) * bend, fromZ = Math.sin(axis) * bend;
            double toX = Math.cos(to[PoseClip.BEND_AXIS]) * to[PoseClip.BEND];
            double toZ = Math.sin(to[PoseClip.BEND_AXIS]) * to[PoseClip.BEND];
            double x = fromX + (toX - fromX) * w, z = fromZ + (toZ - fromZ) * w;
            ahf$BEND[slot * 2] = (float) Math.atan2(z, x);
            ahf$BEND[slot * 2 + 1] = (float) Math.hypot(x, z);
        }
    }
}
