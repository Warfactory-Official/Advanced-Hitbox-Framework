package com.wf.ahf.client.body;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.layers.CustomHeadLayer;
import net.minecraft.client.renderer.entity.layers.Deadmau5EarsLayer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.layers.SpinAttackEffectLayer;
import net.minecraft.client.renderer.entity.layers.StuckInBodyLayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Own body in first person: camera entity drawn while the camera is attached. Head, arms, head-slot armour and
 * held items hidden (viewmodel owns arms + items); drawn eye pinned to the camera. Render thread.
 */
public final class FirstPersonBody {

    /** Client config. */
    public static boolean enabled = true;
    /**
     * Neck -> eye, model units: vanilla standing pose => eye == camera. {@code PlayerRenderer.scale} 0.9375,
     * neck {@code 1.501} below the model origin.
     */
    private static final float EYE_Y = -(Player.DEFAULT_EYE_HEIGHT / 0.9375F - 1.501F);
    /** Neck -> eye along the look, model units. Face plane (4 px) => shoulder tops hide the legs looking down. */
    private static final float FACE = 6 / 16F;

    private static @Nullable Camera placedCamera;
    private static @Nullable Vec3 placed;
    private static @Nullable Entity drawing;
    private static final Matrix4f NECK = new Matrix4f();
    private static final Vector3f EYE = new Vector3f();
    private static final Vector3f SCALE = new Vector3f();
    /** Body yaw, horizontal, in the level pose frame; camera off it 90 -> 135 deg => 1 -> 0. */
    private static final Vector3f FORWARD = new Vector3f();

    private FirstPersonBody() {
    }

    /** {@code Camera.setup}: position AHF gave it; moved later by anyone => body not drawn (eye != camera). */
    public static void placed(Camera camera) {
        placedCamera = camera;
        placed = camera.getPosition();
    }

    /** Attached {@code camera}'s entity drawn in the level pass. */
    public static boolean shows(Camera camera) {
        return enabled && camera == placedCamera && camera.getPosition() == placed
                && camera.getEntity() instanceof AbstractClientPlayer p && !p.isSpectator();
    }

    /** Level pass, around each entity draw; {@code level} = pass pose stack (camera origin). */
    public static void begin(Entity e, float pt, Camera camera, PoseStack level) {
        drawing = e == camera.getEntity() && !camera.isDetached() ? e : null;
        if (drawing instanceof LivingEntity living) {
            float body = Mth.rotLerp(pt, living.yBodyRotO, living.yBodyRot);
            float off = Math.abs(Mth.wrapDegrees(camera.getYRot() - body));
            float reach = off <= 90 ? 1 : Math.max(0, Mth.cos((off - 90) * 2 * Mth.DEG_TO_RAD));
            body *= Mth.DEG_TO_RAD;
            FORWARD.set(-Mth.sin(body), 0, Mth.cos(body)).mul(reach);
            level.last().pose().transformDirection(FORWARD);
        }
    }

    public static void end() {
        drawing = null;
    }

    /** {@code e} is being drawn as the camera's own first-person body. */
    public static boolean drawing(Entity e) {
        return drawing == e;
    }

    /** Any draw of the first-person body in progress (armour, layers). */
    public static boolean drawing() {
        return drawing != null;
    }

    public static void hideParts(PlayerModel<?> m) {
        m.head.visible = m.hat.visible = false;
        m.rightArm.visible = m.rightSleeve.visible = false;
        m.leftArm.visible = m.leftSleeve.visible = false;
    }

    public static boolean hidesLayer(RenderLayer<?, ?> layer) {
        return layer instanceof ItemInHandLayer || layer instanceof CustomHeadLayer
                || layer instanceof Deadmau5EarsLayer || layer instanceof StuckInBodyLayer
                || layer instanceof SpinAttackEffectLayer;
    }

    /**
     * After {@code setupAnim}: whole draw shifted so the posed eye lands on the camera (pose stack origin = camera).
     * Eye = neck + {@link #EYE_Y} up the chest + {@link #FACE} x {@link #FORWARD}. Head pitch FORBIDDEN: looking
     * down lifts the body 0.23. Camera-yaw direction FORBIDDEN: body orbits the camera while turning inside the
     * planted-yaw gap; free look past 90 deg puts the eye behind the back. Camera + shot origin untouched.
     */
    public static void align(PlayerModel<?> model, PoseStack pose) {
        Matrix4f m = pose.last().pose();
        m.mul(BodyRenderer.neckFrame(model, NECK), NECK).transformPosition(EYE.set(0, EYE_Y, 0));
        EYE.fma(FACE * m.getScale(SCALE).x, FORWARD);
        m.translateLocal(-EYE.x, -EYE.y, -EYE.z);
    }
}
