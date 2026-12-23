package com.wf.ahf.client.body;

import com.mojang.blaze3d.vertex.PoseStack;
import com.wf.ahf.hook.AhfHooks;
import com.wf.ahf.mixin.HumanoidArmorLayerInvoker;
import com.wf.ahf.mixin.LivingEntityRendererAccessor;
import com.wf.ahf.pose.PoseClip;
import com.wf.ahf.rig.ArmSolver;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.CustomHeadLayer;
import net.minecraft.client.renderer.entity.layers.Deadmau5EarsLayer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.layers.SpinAttackEffectLayer;
import net.minecraft.client.renderer.entity.layers.StuckInBodyLayer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Own body in first person: camera entity drawn while the camera is attached and a gun is held
 * ({@link AhfHooks#isHeldGun}) or {@link #unarmed}. Head + head-slot armour hidden; drawn eye pinned to
 * the camera; held-item layer hidden. Gun: arms hidden (consumer viewmodel owns them). Else: vanilla first-person
 * items drawn, vanilla arms skipped, real arms reach the item spots of a dry run of the same frame. Also: chestplate
 * sleeve on the vanilla first-person hand. Render thread.
 */
public final class FirstPersonBody {

    /** Client config. */
    public static boolean enabled = true;
    /** Client config: body without a gun too; independent of {@code rig.fullOverride}. */
    public static boolean unarmed = false;
    /**
     * Neck -> eye, model units: vanilla standing pose => eye == camera. {@code PlayerRenderer.scale} 0.9375,
     * neck {@code 1.501} below the model origin.
     */
    private static final float EYE_Y = -(Player.DEFAULT_EYE_HEIGHT / 0.9375F - 1.501F);
    /**
     * Neck -> eye along the body yaw, model units: shoulder 0.33 behind the eye. 2 px => shoulders under the eye looking
     * down. Shadow + sprint dust follow the drawn body ({@code DrawnOffset}), not this.
     */
    private static final float FACE = 6 / 16F;
    /**
     * Right arm pivot, hand space: {@code renderPlayerArm} at rest (swing 0, equip 0) x arm pivot (-5, 2) px; x by side.
     * Fist 1.44 out, arm 0.63.
     */
    private static final Vector3f HAND_SHOULDER = new Vector3f(0.504F, -0.819F, -0.663F);
    /** {@code GameRenderer.renderItemInHand}: fov 70 regardless of the setting. */
    private static final float HAND_TAN = (float) Math.tan(35 * Mth.DEG_TO_RAD);
    /** Right fist, {@code PlayerRenderer.renderHand} space: arm pivot (-5, 2) + cube bottom centre (-1, 10); x by side. */
    private static final float FIST_X = -6 / 16F, FIST_Y = 12 / 16F;

    private static @Nullable Camera placedCamera;
    private static @Nullable Vec3 placed;
    private static Vec3 headOffset = Vec3.ZERO;
    private static @Nullable Entity drawing;
    private static boolean gun;
    /** Weight of a {@link AhfHooks.RigPose} on the drawn body; 1 => it lies where the pose puts it, arms its own. */
    private static double rig;
    private static final double[][] RIG = new double[PoseClip.LEFT_LEG + 1][PoseClip.CHANNELS];
    /** Level pass drew a body under a full {@link AhfHooks.RigPose} => no first-person hand pass this frame. */
    private static boolean limp;
    private static float partialTick;
    /** Level pass drew real arms => vanilla first-person arms skipped this frame. */
    private static boolean armsDrawn;
    /** {@link FirstPersonHands#dryRun} in progress: draws cancelled, hand spots recorded. */
    private static boolean capturing;
    /** Vanilla first-person hand pass drawing the chestplate sleeve of this arm. */
    private static @Nullable HumanoidArm handPass;

    private static final Matrix4f NECK = new Matrix4f();
    private static final Matrix4f INV = new Matrix4f();
    private static final Matrix4f WAIST = new Matrix4f();
    private static final Matrix4f TURN = new Matrix4f();
    private static final Matrix4f UPPER = new Matrix4f();
    private static final Matrix4f LOWER = new Matrix4f();
    /** Vanilla first-person hand spot per arm, view space; valid while {@link #HELD}. */
    private static final Vector3f[] SPOT = {new Vector3f(), new Vector3f()};
    private static final boolean[] HELD = new boolean[2];
    private static final PoseStack WAIST_STACK = new PoseStack();
    private static final ArmSolver IK = new ArmSolver();
    private static final Vector3f EYE = new Vector3f();
    private static final Vector3f SCALE = new Vector3f();
    /** Body yaw x face offset, horizontal, level pose frame, model units; camera off body yaw 90 -> 135 deg => x 1 -> 0. */
    private static final Vector3f FORWARD = new Vector3f();
    /** Eye-about-neck part of the camera ({@code AhfStance.View#head}), level pose frame: not drawn by the body. */
    private static final Vector3f PIVOT = new Vector3f();
    /** Camera view axes (x right, y up, +z behind), level pose frame. */
    private static final Vector3f RIGHT = new Vector3f(), UP = new Vector3f(), BACK = new Vector3f();
    private static final Vector3f DOWN = new Vector3f();
    private static final Vector3f SHOULDER = new Vector3f();
    private static final Vector3f TARGET = new Vector3f();
    private static final Vector3f POLE = new Vector3f();
    /** Gun body shoulders this frame, camera space (x right, y up, +z behind), blocks; valid while {@link #shoulderAt} == {@link #placed}. */
    private static final Vector3f[] SHOULDERS = {new Vector3f(), new Vector3f()};
    private static @Nullable Vec3 shoulderAt;

    private FirstPersonBody() {
    }

    /**
     * {@code Camera.setup}: position AHF gave it, {@code head} = its eye-about-neck part; moved later by anyone => body
     * not drawn (eye != camera).
     */
    public static void placed(Camera camera, Vec3 head) {
        placedCamera = camera;
        placed = camera.getPosition();
        headOffset = head;
        armsDrawn = limp = false;
    }

    private static boolean gun(Player p) {
        return AhfHooks.isHeldGun(p.getMainHandItem());
    }

    /** Attached {@code camera}'s entity drawn in the level pass. */
    public static boolean shows(Camera camera) {
        return enabled && camera == placedCamera
                && camera.getEntity() instanceof AbstractClientPlayer p && !p.isSpectator()
                && (camera.getPosition() == placed || AhfHooks.rigPosed(p))
                && (gun(p) || unarmed);
    }

    /** Level pass, around each entity draw; {@code level} = pass pose stack (camera origin). */
    public static void begin(Entity e, float pt, Camera camera, PoseStack level) {
        drawing = e == camera.getEntity() && !camera.isDetached() ? e : null;
        if (drawing instanceof LivingEntity living) {
            Matrix4f base = level.last().pose();
            rig = !AhfHooks.rigPosed(living) ? 0 : AhfHooks.rigPose(living, pt, Mth.lerp(pt, living.xOld, living.getX()),
                    Mth.lerp(pt, living.yOld, living.getY()), Mth.lerp(pt, living.zOld, living.getZ()),
                    Mth.rotLerp(pt, living.yBodyRotO, living.yBodyRot), RIG);
            gun = rig < 1 && living instanceof Player p && gun(p);
            partialTick = pt;
            HELD[0] = HELD[1] = false;
            float body = Mth.rotLerp(pt, living.yBodyRotO, living.yBodyRot);
            float off = Math.abs(Mth.wrapDegrees(camera.getYRot() - body));
            float reach = off <= 90 ? 1 : Math.max(0, Mth.cos((off - 90) * 2 * Mth.DEG_TO_RAD));
            reach *= FACE;
            body *= Mth.DEG_TO_RAD;
            base.transformDirection(FORWARD.set(-Mth.sin(body), 0, Mth.cos(body)).mul(reach));
            base.transformDirection(PIVOT.set((float) headOffset.x, (float) headOffset.y, (float) headOffset.z));
            base.transformDirection(camera.rotation().transform(RIGHT.set(1, 0, 0)));
            base.transformDirection(camera.rotation().transform(UP.set(0, 1, 0)));
            base.transformDirection(camera.rotation().transform(BACK.set(0, 0, 1)));
            base.transformDirection(DOWN.set(0, -1, 0));
        }
    }

    public static void end() {
        if (drawing != null && (HELD[0] || HELD[1])) {
            AhfBody.clear();
        }
        drawing = null;
    }

    /** {@code e} is being drawn as the camera's own first-person body. */
    public static boolean drawing(Entity e) {
        return drawing == e;
    }

    /** First-person body or vanilla hand sleeve draw in progress: armour parts follow {@link #hidden}. */
    public static boolean hiding() {
        return drawing != null || handPass != null;
    }

    /** Armour part of {@code wearer} not drawn: hand pass => all but the hand's arm; body => {@code !visible}. */
    public static boolean hidden(ModelPart part, HumanoidModel<?> wearer) {
        if (handPass != null) {
            return part != (handPass == HumanoidArm.RIGHT ? wearer.rightArm : wearer.leftArm);
        }
        return !part.visible;
    }

    /** {@code HumanoidArmorLayer.setPartVisibility} RETURN. */
    public static void armourVisibility(HumanoidModel<?> model) {
        if (handPass != null) {
            model.setAllVisible(false);
            (handPass == HumanoidArm.RIGHT ? model.rightArm : model.leftArm).visible = true;
        } else if (drawing != null && gun) {
            model.rightArm.visible = model.leftArm.visible = false;
        }
    }

    public static void hideParts(PlayerModel<?> m) {
        m.head.visible = m.hat.visible = false;
        if (gun) {
            m.rightArm.visible = m.rightSleeve.visible = false;
            m.leftArm.visible = m.leftSleeve.visible = false;
        }
    }

    public static boolean hidesLayer(RenderLayer<?, ?> layer) {
        return (gun || armsDrawn) && !limp && layer instanceof ItemInHandLayer || layer instanceof CustomHeadLayer
                || layer instanceof Deadmau5EarsLayer || layer instanceof StuckInBodyLayer
                || layer instanceof SpinAttackEffectLayer;
    }

    /**
     * After {@code setupAnim}: whole draw shifted so the posed neck + {@link #EYE_Y} world up + {@link #FORWARD} lands on
     * the camera minus its eye-about-neck part {@link #PIVOT} (pose stack origin = camera): the drawn spine bend carries
     * the camera's spine part. Head pitch in the pin FORBIDDEN (fixed camera: looking down lifted the body 0.23).
     * Camera-yaw direction FORBIDDEN: body orbits the camera while turning inside the planted-yaw gap; free look past
     * 90 deg puts the eye behind the back. {@link AhfHooks.RigPose} owner puts the camera on the head => no shift.
     */
    public static void align(LivingEntity e, PlayerModel<?> model, PoseStack pose) {
        if (rig >= 1) {
            limp = e == Minecraft.getInstance().player;
            return;
        }
        Matrix4f m = pose.last().pose();
        m.mul(BodyRenderer.neckFrame(model, NECK), NECK).transformPosition(EYE.set(0, 0, 0));
        float scale = m.getScale(SCALE).x;
        EYE.fma(EYE_Y * scale, DOWN).fma(scale, FORWARD).add(PIVOT).mul((float) (1 - rig));
        m.translateLocal(-EYE.x, -EYE.y, -EYE.z);
        if (gun && e == Minecraft.getInstance().player) {
            shoulders(model, m);
        }
        if (!gun && e == Minecraft.getInstance().player) {
            armsDrawn = true;
            capturing = true;
            try {
                FirstPersonHands.dryRun((LocalPlayer) e, partialTick);
            } finally {
                capturing = false;
            }
            m.invertAffine(INV);
            for (HumanoidArm side : HumanoidArm.values()) {
                if (HELD[side.ordinal()]) {
                    reach(model, m, side, SPOT[side.ordinal()]);
                }
            }
        }
    }

    public static boolean capturing() {
        return capturing;
    }

    /** Dry run {@code ItemInHandRenderer.renderItem}: item origin = hand spot. */
    public static void captureItem(boolean left, PoseStack pose) {
        capture(left ? HumanoidArm.LEFT : HumanoidArm.RIGHT, pose, 0, 0);
    }

    /** Dry run vanilla arm draw ({@code renderRightHand} / {@code renderLeftHand}): fist = hand spot. */
    public static void captureArm(HumanoidArm side, PoseStack pose) {
        capture(side, pose, side == HumanoidArm.LEFT ? -FIST_X : FIST_X, FIST_Y);
    }

    private static void capture(HumanoidArm side, PoseStack pose, float x, float y) {
        HELD[side.ordinal()] = true;
        pose.last().pose().transformPosition(SPOT[side.ordinal()].set(x, y, 0));
    }

    /**
     * {@code side} arm rooted at vanilla's first-person shoulder (not the drawn body's: 0.38 behind the eye, hand <= 0.18
     * before it => arm through the face), hand on {@code spot}: vanilla's picture. Both hand space (FOV 70 fixed) ->
     * world FOV by depth: same screen point, {@code tan 35 / tan(fov / 2)} = 1 / 1.7 deep at FOV 100.
     */
    private static void reach(PlayerModel<?> model, Matrix4f m, HumanoidArm side, Vector3f spot) {
        boolean left = side == HumanoidArm.LEFT;
        boolean slim = ((BodyRenderer.SlimArms) model).ahf$slim();
        ArmSolver.Landmarks lm = ArmSolver.Landmarks.vanilla(left, slim);
        WAIST_STACK.setIdentity();
        BodyRenderer.handPre(model, slim, WAIST_STACK);
        WAIST.set(WAIST_STACK.last().pose()).invertAffine(TURN);
        float depth = HAND_TAN / (float) Math.tan(Minecraft.getInstance().options.fov().get() * Mth.DEG_TO_RAD / 2);
        level(SHOULDER.set(left ? -HAND_SHOULDER.x : HAND_SHOULDER.x, HAND_SHOULDER.y, HAND_SHOULDER.z), depth);
        level(TARGET.set(spot), depth);
        TURN.transformPosition(INV.transformPosition(SHOULDER)).mul(16);
        TURN.transformPosition(INV.transformPosition(TARGET));
        IK.solve(SHOULDER.x, SHOULDER.y, SHOULDER.z, lm, TARGET,
                ArmSolver.hangPole(INV.transformDirection(POLE.set(DOWN)), left, TURN, POLE), UPPER, LOWER);
        UPPER.mulLocal(WAIST);
        LOWER.mulLocal(WAIST);
        ArmSolver.partFrames(lm, UPPER, LOWER, UPPER, LOWER);
        AhfBody.overrideArm(side, UPPER, LOWER);
    }

    /** Hand space -> level pass pose space, z scaled by {@code depth}. */
    private static void level(Vector3f v, float depth) {
        float x = v.x, y = v.y, z = v.z * depth;
        v.set(RIGHT).mul(x).fma(y, UP).fma(z, BACK);
    }

    private static void shoulders(PlayerModel<?> model, Matrix4f m) {
        WAIST_STACK.setIdentity();
        BodyRenderer.handPre(model, ((BodyRenderer.SlimArms) model).ahf$slim(), WAIST_STACK);
        WAIST.set(WAIST_STACK.last().pose());
        for (HumanoidArm side : HumanoidArm.values()) {
            ModelPart arm = side == HumanoidArm.LEFT ? model.leftArm : model.rightArm;
            m.transformPosition(WAIST.transformPosition(SHOULDER.set(arm.x / 16, arm.y / 16, arm.z / 16)));
            SHOULDERS[side.ordinal()].set(SHOULDER.dot(RIGHT), SHOULDER.dot(UP), SHOULDER.dot(BACK));
        }
        shoulderAt = placed;
    }

    /**
     * Shoulder of the drawn gun body ({@code left} side) this frame, camera space (x right, y up, +z behind), blocks.
     * False: no gun body drawn for the current camera placement.
     */
    public static boolean shoulder(boolean left, Vector3f out) {
        if (shoulderAt == null || shoulderAt != placed) {
            return false;
        }
        out.set(SHOULDERS[(left ? HumanoidArm.LEFT : HumanoidArm.RIGHT).ordinal()]);
        return true;
    }

    /** First-person hand pass skipped: hands and items drawn on the body. */
    public static boolean skipHands() {
        return limp;
    }

    /** Vanilla first-person arm draw skipped: real arms drawn in the level. */
    public static boolean skipArms() {
        return armsDrawn;
    }

    /** {@code PlayerRenderer.renderHand} RETURN: worn chestplate's sleeve over the vanilla hand {@code arm}. */
    public static void handArmour(PlayerRenderer renderer, PoseStack pose, MultiBufferSource buffers, int light,
                                  AbstractClientPlayer p, ModelPart arm) {
        if (p.getItemBySlot(EquipmentSlot.CHEST).isEmpty()) {
            return;
        }
        for (RenderLayer<?, ?> layer : ((LivingEntityRendererAccessor) renderer).ahf$layers()) {
            if (layer instanceof HumanoidArmorLayer<?, ?, ?> armour) {
                HumanoidArmorLayerInvoker invoker = (HumanoidArmorLayerInvoker) armour;
                handPass = arm == renderer.getModel().rightArm ? HumanoidArm.RIGHT : HumanoidArm.LEFT;
                try {
                    invoker.ahf$piece(pose, buffers, p, EquipmentSlot.CHEST, light,
                            invoker.ahf$armourModel(EquipmentSlot.CHEST));
                } finally {
                    handPass = null;
                }
                return;
            }
        }
    }
}
