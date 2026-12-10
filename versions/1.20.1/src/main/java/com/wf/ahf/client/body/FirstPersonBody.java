package com.wf.ahf.client.body;

import com.mojang.blaze3d.vertex.PoseStack;
import com.wf.ahf.config.AhfConfig;
import com.wf.ahf.hook.AhfHooks;
import com.wf.ahf.mixin.HumanoidArmorLayerInvoker;
import com.wf.ahf.mixin.LivingEntityRendererAccessor;
import com.wf.ahf.rig.ArmSolver;
import net.minecraft.client.Camera;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.AbstractClientPlayer;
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
import net.minecraft.world.InteractionHand;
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
 * ({@link AhfHooks#isHeldGun}) or {@code rig.fullOverride} is on. Head + head-slot armour hidden; drawn eye pinned to
 * the camera. Gun: arms + held items hidden (consumer viewmodel owns them). Else: real arms reach the vanilla
 * first-person hand spot, vanilla hands skipped. Also: chestplate sleeve on the vanilla first-person hand. Render
 * thread.
 */
public final class FirstPersonBody {

    /** Client config. */
    public static boolean enabled = true;
    /**
     * Neck -> eye, model units: vanilla standing pose => eye == camera. {@code PlayerRenderer.scale} 0.9375,
     * neck {@code 1.501} below the model origin.
     */
    private static final float EYE_Y = -(Player.DEFAULT_EYE_HEIGHT / 0.9375F - 1.501F);
    /**
     * Neck -> eye along the body yaw, model units. 6 px => shoulder 0.33 behind the eye, real arm reaches 0.31 out on
     * the vanilla item ray (hand at the face); 2 px => 0.63.
     */
    private static final float FACE = 2 / 16F;
    /** Vanilla first-person item origin, view space ({@code ItemInHandRenderer.applyItemArmTransform}, equip 0). */
    private static final float HAND_X = 0.56F, HAND_Y = -0.52F, HAND_Z = -0.72F;
    /** Hand target distance from the shoulder / arm length. */
    private static final float REACH = 0.95F;
    /**
     * Fist in arm part space as the item layer places it ({@code ItemInHandLayer}: {@code Rx(-90) Ry(180)
     * T(sx/16, 0.125, -0.625)}), x by the arm side.
     */
    private static final float FIST_X = -1 / 16F, FIST_Y = 0.625F, FIST_Z = -0.125F;

    private static @Nullable Camera placedCamera;
    private static @Nullable Vec3 placed;
    private static Vec3 headOffset = Vec3.ZERO;
    private static @Nullable Entity drawing;
    private static boolean gun;
    private static float partialTick;
    /** Level pass drew real arms => vanilla first-person hands skipped this frame. */
    private static boolean armsDrawn;
    /** Vanilla first-person hand pass drawing the chestplate sleeve of this arm. */
    private static @Nullable HumanoidArm handPass;

    private static final Matrix4f NECK = new Matrix4f();
    private static final Matrix4f INV = new Matrix4f();
    private static final Matrix4f WAIST = new Matrix4f();
    private static final Matrix4f TURN = new Matrix4f();
    private static final Matrix4f UPPER = new Matrix4f();
    private static final Matrix4f LOWER = new Matrix4f();
    /** Held item frame per arm: forearm rotation, fist at the solved hand, scaled to the vanilla screen size. */
    private static final Matrix4f[] HAND = {new Matrix4f(), new Matrix4f()};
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
    private static final Vector3f DIR = new Vector3f();
    private static final Vector3f SHOULDER = new Vector3f();
    private static final Vector3f TARGET = new Vector3f();
    private static final Vector3f POLE = new Vector3f();
    private static final Vector3f FIST = new Vector3f();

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
        armsDrawn = false;
    }

    private static boolean gun(Player p) {
        return AhfHooks.isHeldGun(p.getMainHandItem());
    }

    /** Attached {@code camera}'s entity drawn in the level pass. */
    public static boolean shows(Camera camera) {
        return enabled && camera == placedCamera && camera.getPosition() == placed
                && camera.getEntity() instanceof AbstractClientPlayer p && !p.isSpectator()
                && (gun(p) || AhfConfig.fullOverride(true));
    }

    /** Level pass, around each entity draw; {@code level} = pass pose stack (camera origin). */
    public static void begin(Entity e, float pt, Camera camera, PoseStack level) {
        drawing = e == camera.getEntity() && !camera.isDetached() ? e : null;
        if (drawing instanceof LivingEntity living) {
            Matrix4f base = level.last().pose();
            gun = living instanceof Player p && gun(p);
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
        return gun && layer instanceof ItemInHandLayer || layer instanceof CustomHeadLayer
                || layer instanceof Deadmau5EarsLayer || layer instanceof StuckInBodyLayer
                || layer instanceof SpinAttackEffectLayer;
    }

    /**
     * After {@code setupAnim}: whole draw shifted so the posed neck + {@link #EYE_Y} world up + {@link #FORWARD} lands on
     * the camera minus its eye-about-neck part {@link #PIVOT} (pose stack origin = camera): the drawn spine bend carries
     * the camera's spine part. Head pitch in the pin FORBIDDEN (fixed camera: looking down lifted the body 0.23).
     * Camera-yaw direction FORBIDDEN: body orbits the camera while turning inside the planted-yaw gap; free look past
     * 90 deg puts the eye behind the back.
     */
    public static void align(LivingEntity e, PlayerModel<?> model, PoseStack pose) {
        Matrix4f m = pose.last().pose();
        m.mul(BodyRenderer.neckFrame(model, NECK), NECK).transformPosition(EYE.set(0, 0, 0));
        float scale = m.getScale(SCALE).x;
        EYE.fma(EYE_Y * scale, DOWN).fma(scale, FORWARD).add(PIVOT);
        m.translateLocal(-EYE.x, -EYE.y, -EYE.z);
        if (!gun && e instanceof Player p) {
            armsDrawn = true;
            m.invertAffine(INV);
            HumanoidArm main = p.getMainArm();
            reach(p, model, m, main);
            if (!p.getOffhandItem().isEmpty()) {
                reach(p, model, m, main.getOpposite());
            }
        }
    }

    /**
     * {@code side} arm solved onto the view ray of the vanilla first-person item spot (same screen place), as far out
     * as the arm reaches; vanilla swing offsets added. Frames -> {@link AhfBody#overrideArm} + {@link #HAND}: item
     * scaled about the fist by reached / vanilla distance (unscaled at ~0.3 of vanilla's distance: item ~3x on screen).
     */
    private static void reach(Player p, PlayerModel<?> model, Matrix4f m, HumanoidArm side) {
        boolean left = side == HumanoidArm.LEFT;
        float sx = left ? -1 : 1;
        float x = HAND_X * sx, y = HAND_Y, z = HAND_Z;
        InteractionHand swung = p.swingingArm;
        if (swung != null && (swung == InteractionHand.MAIN_HAND ? p.getMainArm() : p.getMainArm().getOpposite()) == side) {
            float f = p.getAttackAnim(partialTick), r = Mth.sqrt(f);
            x += sx * -0.4F * Mth.sin(r * Mth.PI);
            y += 0.2F * Mth.sin(r * Mth.TWO_PI);
            z += -0.2F * Mth.sin(f * Mth.PI);
        }
        DIR.set(RIGHT).mul(x).fma(y, UP).fma(z, BACK).normalize();
        ModelPart arm = left ? model.leftArm : model.rightArm;
        boolean slim = ((BodyRenderer.SlimArms) model).ahf$slim();
        ArmSolver.Landmarks lm = ArmSolver.Landmarks.vanilla(left, slim);
        WAIST_STACK.setIdentity();
        BodyRenderer.handPre(model, slim, WAIST_STACK);
        WAIST.set(WAIST_STACK.last().pose());
        m.transformPosition(WAIST.transformPosition(SHOULDER.set(arm.x / 16, arm.y / 16, arm.z / 16)));
        float length = (Vector3f.length(lm.centerX(), lm.elbowY(), lm.centerZ()) + lm.wristY() - lm.elbowY()) / 16;
        float r = length * REACH * m.getScale(SCALE).x;
        float b = DIR.dot(SHOULDER), disc = b * b - SHOULDER.lengthSquared() + r * r;
        float t = disc >= 0 ? b + (float) Math.sqrt(disc) : b;
        INV.transformPosition(TARGET.set(DIR).mul(t));
        FIST.set(TARGET);
        WAIST.invertAffine(TURN).transformPosition(TARGET);
        IK.solve(arm.x, arm.y, arm.z, lm, TARGET,
                ArmSolver.hangPole(INV.transformDirection(POLE.set(DOWN)), left, TURN, POLE), UPPER, LOWER);
        UPPER.mulLocal(WAIST);
        LOWER.mulLocal(WAIST);
        ArmSolver.partFrames(lm, UPPER, LOWER, UPPER, LOWER);
        AhfBody.overrideArm(side, UPPER, LOWER);
        float k = t / Vector3f.length(x, y, z);
        Matrix4f hand = HAND[side.ordinal()].set3x3(LOWER).setTranslation(0, 0, 0);
        hand.transformDirection(SHOULDER.set(FIST_X * sx, FIST_Y, FIST_Z)).mul(-k).add(FIST);
        hand.setTranslation(SHOULDER).scale(k);
        HELD[side.ordinal()] = true;
    }

    /** {@code translateToHand} HEAD: solved forearm frame of the first-person body; false => vanilla. */
    public static boolean hand(HumanoidArm side, PoseStack stack) {
        if (drawing == null || gun || !HELD[side.ordinal()]) {
            return false;
        }
        stack.mulPoseMatrix(HAND[side.ordinal()]);
        return true;
    }

    /** {@code GameRenderer.renderItemInHand} HEAD: true => skipped (real arms drawn in the level). */
    public static boolean skipHands() {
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
