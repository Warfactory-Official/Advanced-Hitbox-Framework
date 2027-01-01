package com.wf.ahf.client.body;

import com.mojang.blaze3d.vertex.PoseStack;
import com.wf.ahf.Ahf;
import com.wf.ahf.body.BodyMesh;
import com.wf.ahf.body.BodyMesh.Joint;
import com.wf.ahf.body.BodyMesh.Part;
import com.wf.gemrender.asset.GemRenderModels;
import com.wf.gemrender.asset.ModelCache;
import com.wf.gemrender.direct.CoveredSkins;
import com.wf.gemrender.direct.EntityAppearance;
import com.wf.gemrender.direct.TextureSlots;
import com.wf.gemrender.gltf.GemRenderGltfModel;
import com.wf.gemrender.gltf.GltfPaletteLayout;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import org.jetbrains.annotations.Nullable;

/**
 * Draws {@link PlayerModel} as the jointed body GLB instead of its cubes: vanilla part poses, plus PlayerAnimator
 * bends (bendy-lib semantics: lower half turned about the cube centre) and {@link AhfBody} limb overrides. Render
 * thread only.
 */
public final class BodyRenderer {

    public static final ResourceLocation WIDE = ResourceLocation.fromNamespaceAndPath(Ahf.MOD_ID, "models/player_wide.glb");
    public static final ResourceLocation SLIM = ResourceLocation.fromNamespaceAndPath(Ahf.MOD_ID, "models/player_slim.glb");
    /** Bend slots, {@code (axis, angle)} rad, PlayerAnimator {@code getBend} values. */
    public static final int WAIST = 0, RIGHT_ARM = 1, LEFT_ARM = 2, RIGHT_LEG = 3, LEFT_LEG = 4, BENDS = 5;

    /** Off => vanilla cubes. */
    public static boolean enabled = true;

    private static BodyMesh wide;
    private static BodyMesh slim;
    private static volatile BendSource bendSource = (model, out) -> false;
    private static PlayerModel<?> poseModel;
    private static boolean poseRigged;
    private static final float[] POSE_BEND = new float[BENDS * 2];
    /**
     * {@link #pose} memo: {@link #JOINT} / {@link #FRAME} hold this wearer + mesh until its next {@code setupAnim}
     * ({@link #setPoseBends}); armour models' parts = copies of the wearer's => one solve per draw, not per piece.
     */
    private static PlayerModel<?> posedWearer;
    private static BodyMesh posedMesh;

    private static final int J = Joint.VALUES.length;
    private static final Matrix4f[] JOINT = new Matrix4f[J];
    /** Joint frames: root part space (part pivot origin, blocks) -> posed model space. */
    static final Matrix4f[] FRAME = new Matrix4f[J];
    private static final float[] BEND = new float[BENDS * 2];
    private static final PoseStack PART = new PoseStack();
    private static final Matrix4f M = new Matrix4f();
    private static final Matrix4f U = new Matrix4f();
    private static final Matrix4f L = new Matrix4f();
    /** Upper-body bend, model space; head + arms ride it. */
    static final Matrix4f CONJ = new Matrix4f();
    private static final Matrix4f TMP = new Matrix4f();
    private static final Quaternionf Q = new Quaternionf();
    private static final Quaternionf ID = new Quaternionf();

    static {
        for (int i = 0; i < J; i++) {
            JOINT[i] = new Matrix4f();
            FRAME[i] = new Matrix4f();
        }
    }

    private static final ModelCache.Handle<GemRenderGltfModel> WIDE_MODEL = GemRenderModels.handle(WIDE);
    private static final ModelCache.Handle<GemRenderGltfModel> SLIM_MODEL = GemRenderModels.handle(SLIM);
    /** glTF body (y up, front +z) -> PlayerModel rest space (blocks, y down, front -z): BodyMesh's conversion. */
    private static final Matrix4f GLTF_TO_MODEL = new Matrix4f().translation(0, 1.5F, 0).scale(1, -1, -1);
    /** Per imported body: palette slot of each {@link Joint}. */
    private static final Map<GemRenderGltfModel, int[]> JOINT_SLOTS = new IdentityHashMap<>();
    /** Model and skin of the draw {@link #SLOTS} binds. */
    private static PlayerModel<?> drawn;
    private static ResourceLocation skin;
    private static final Map<String, Part> SLOT_PARTS = new HashMap<>();

    static {
        for (Part p : Part.VALUES) {
            SLOT_PARTS.put("player_skin/" + p.name().toLowerCase(Locale.ROOT), p);
        }
    }
    /** {@code player_skin/<part>} -> skin while that part is visible: a hidden part's slot unbound => not drawn. */
    private static final TextureSlots SLOTS = slot -> {
        Part part = SLOT_PARTS.get(slot);
        ModelPart mp = part == null ? null : part(drawn, part);
        return mp != null && mp.visible && !mp.skipDraw ? skin : null;
    };

    /** {@link PlayerModel} -> jointed body GLB; registered for {@code PlayerModel} and subclasses. */
    public static final EntityAppearance APPEARANCE = new EntityAppearance() {
        @Nullable
        @Override
        public GemRenderGltfModel model(@Nullable LivingEntity entity, EntityModel<?> model) {
            return model instanceof PlayerModel<?> player && mesh(player) != null
                    ? (((SlimArms) player).ahf$slim() ? SLIM_MODEL : WIDE_MODEL).get() : null;
        }

        @Override
        public boolean pose(@Nullable LivingEntity entity, EntityModel<?> model, GemRenderGltfModel gltf,
                            Matrix4f[] palette) {
            PlayerModel<?> player = (PlayerModel<?>) model;
            BodyMesh mesh = mesh(player);
            if (mesh == null) {
                return false;
            }
            BodyRenderer.pose(player, player, mesh);
            int[] slots = JOINT_SLOTS.computeIfAbsent(gltf, BodyRenderer::jointSlots);
            for (int i = 0; i < J; i++) {
                palette[slots[i]].set(JOINT[i]).mul(GLTF_TO_MODEL);
            }
            return true;
        }

        @Override
        public TextureSlots slots(@Nullable LivingEntity entity, EntityModel<?> model, ResourceLocation texture) {
            drawn = (PlayerModel<?>) model;
            skin = entity == null ? texture : CoveredSkins.of(entity, texture, ((SlimArms) drawn).ahf$slim());
            return SLOTS;
        }
    };

    private BodyRenderer() {
    }

    /** {@code out[slot * 2] = axis, out[slot * 2 + 1] = angle} of the model's current draw; false => no bends. */
    @FunctionalInterface
    public interface BendSource {
        boolean bends(PlayerModel<?> model, float[] out);
    }

    public static void setBendSource(BendSource source) {
        bendSource = source;
        posedWearer = null;
    }

    /** Bends of {@code model}'s current draw; {@code rigged} (a {@code RigPose}) => arm / leg overrides off. Null model => none. */
    public static void setPoseBends(PlayerModel<?> model, float[] bends, boolean rigged) {
        posedWearer = null;
        poseModel = model;
        poseRigged = rigged;
        if (model != null) {
            System.arraycopy(bends, 0, POSE_BEND, 0, POSE_BEND.length);
        }
    }

    /** {@code out[slot * 2] = axis, out[slot * 2 + 1] = angle} of {@code model}'s current draw; false => none. */
    public static boolean bends(PlayerModel<?> model, float[] out) {
        if (model == poseModel) {
            System.arraycopy(POSE_BEND, 0, out, 0, POSE_BEND.length);
            return true;
        }
        return bendSource.bends(model, out);
    }

    /** {@link BendSource} of the draw, {@link #setPoseBends} ignored. */
    public static void sourceBends(PlayerModel<?> model, float[] out) {
        Arrays.fill(out, 0);
        bendSource.bends(model, out);
    }

    public static final ResourceManagerReloadListener RELOAD = BodyRenderer::reload;

    private static void reload(ResourceManager rm) {
        posedWearer = null;
        wide = load(rm, WIDE);
        slim = load(rm, SLIM);
        JOINT_SLOTS.clear();
    }

    private static BodyMesh load(ResourceManager rm, ResourceLocation id) {
        try (InputStream in = rm.open(id)) {
            return BodyMesh.read(in.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(id.toString(), e);
        }
    }

    private static int[] jointSlots(GemRenderGltfModel gltf) {
        GltfPaletteLayout layout = gltf.layout();
        GltfPaletteLayout.SkinBlock block = layout.skins().getFirst();
        int[] slots = new int[J];
        Arrays.fill(slots, -1);
        for (int j = 0; j < block.jointSlots().length; j++) {
            Joint joint = Joint.valueOf(layout.nodes().get(block.jointSlots()[j]).getName().toUpperCase(Locale.ROOT));
            slots[joint.ordinal()] = block.base() + j;
        }
        for (Joint j : Joint.VALUES) {
            if (slots[j.ordinal()] < 0) {
                throw new IllegalStateException(WIDE + ": skin lacks joint " + j);
            }
        }
        return slots;
    }

    /** {@link #pose}'s frame for {@code j}. */
    public static Matrix4f frame(Joint j) {
        return FRAME[j.ordinal()];
    }

    /** Wide-arm mesh; null before the first resource load. */
    public static BodyMesh wide() {
        return wide;
    }

    /** Mesh drawn for {@code model}; null => vanilla cubes. */
    public static BodyMesh mesh(PlayerModel<?> model) {
        BodyMesh mesh = ((SlimArms) model).ahf$slim() ? slim : wide;
        return enabled && !model.young ? mesh : null;
    }

    /**
     * The model's current joint skin matrices (rest model space -> posed model space, blocks), {@link Joint} order,
     * into {@code out}; false => vanilla cubes drawn.
     */
    public static boolean skin(PlayerModel<?> model, Matrix4f[] out) {
        BodyMesh mesh = mesh(model);
        if (mesh == null) {
            return false;
        }
        pose(model, model, mesh);
        for (int i = 0; i < J; i++) {
            out[i].set(JOINT[i]);
        }
        return true;
    }

    /** {@code PlayerModel} slim arms (mixin). */
    public interface SlimArms {
        boolean ahf$slim();
    }

    /**
     * {@link #JOINT} + {@link #FRAME} from {@code model}'s part transforms and {@code wearer}'s bends ({@code model}
     * = armour => its copied parts).
     */
    public static void pose(HumanoidModel<?> model, PlayerModel<?> wearer, BodyMesh mesh) {
        if (wearer == posedWearer && mesh == posedMesh) {
            return;
        }
        posedWearer = wearer;
        posedMesh = mesh;
        Arrays.fill(BEND, 0);
        bends(wearer, BEND);
        boolean posed = wearer == poseModel && poseRigged;
        // Torso: lower half rigid, upper half bent about the cube centre; head + arms follow the upper half.
        transform(model.body, M);
        bent(M, mesh, Joint.BODY, Joint.WAIST, WAIST, U, L);
        skin(U, mesh, Joint.BODY, Joint.BODY);
        skin(L, mesh, Joint.CHEST, Joint.BODY);
        half(U, L, mesh, Joint.BODY, Joint.WAIST);
        CONJ.set(M).invertAffine().mulLocal(L);
        transform(model.head, M);
        skin(M.mulLocal(CONJ), mesh, Joint.HEAD, Joint.HEAD);
        limb(model.rightArm, mesh, Joint.RIGHT_ARM, Joint.RIGHT_ELBOW, Joint.RIGHT_FOREARM, RIGHT_ARM,
                posed ? null : AhfBody.override(HumanoidArm.RIGHT), true);
        limb(model.leftArm, mesh, Joint.LEFT_ARM, Joint.LEFT_ELBOW, Joint.LEFT_FOREARM, LEFT_ARM,
                posed ? null : AhfBody.override(HumanoidArm.LEFT), true);
        limb(model.rightLeg, mesh, Joint.RIGHT_LEG, Joint.RIGHT_KNEE, Joint.RIGHT_SHIN, RIGHT_LEG,
                posed ? null : AhfBody.legOverride(HumanoidArm.RIGHT), false);
        limb(model.leftLeg, mesh, Joint.LEFT_LEG, Joint.LEFT_KNEE, Joint.LEFT_SHIN, LEFT_LEG,
                posed ? null : AhfBody.legOverride(HumanoidArm.LEFT), false);
    }

    private static final Matrix4f HEAD_BODY = new Matrix4f();
    private static final Matrix4f HEAD_UPPER = new Matrix4f();
    private static final Matrix4f HEAD_LOWER = new Matrix4f();

    /**
     * {@link #FRAME} of {@link Joint#HEAD} without the head's own rotation, for {@code model}'s current parts + bends,
     * into {@code out}; {@link #pose} memo untouched (limb overrides may still change before the draw).
     */
    public static Matrix4f neckFrame(PlayerModel<?> model, Matrix4f out) {
        out.translation(model.head.x / 16, model.head.y / 16, model.head.z / 16);
        BodyMesh mesh = mesh(model);
        if (mesh == null) {
            return out;
        }
        Arrays.fill(BEND, 0);
        bends(model, BEND);
        transform(model.body, HEAD_BODY);
        bent(HEAD_BODY, mesh, Joint.BODY, Joint.WAIST, WAIST, HEAD_UPPER, HEAD_LOWER);
        return out.mulLocal(HEAD_BODY.invertAffine().mulLocal(HEAD_LOWER));
    }

    private static void limb(ModelPart part, BodyMesh mesh, Joint rigid, Joint mid, Joint moving, int slot,
                             AhfBody.Override override, boolean upper) {
        if (override != null) {
            U.set(override.upper());
            L.set(override.lower());
        } else {
            transform(part, M);
            if (upper) {
                M.mulLocal(CONJ);
            }
            bent(M, mesh, rigid, mid, slot, U, L);
        }
        skin(U, mesh, rigid, rigid);
        skin(L, mesh, moving, rigid);
        half(U, L, mesh, rigid, mid);
    }

    /** {@code upper = base}, {@code lower = base T(c) R(bend) T(-c)}, {@code c} = {@code mid} in part space. */
    private static void bent(Matrix4f base, BodyMesh mesh, Joint rigid, Joint mid, int slot, Matrix4f upper,
                             Matrix4f lower) {
        upper.set(base);
        lower.set(base);
        float angle = BEND[slot * 2 + 1];
        if (angle != 0) {
            float axis = -BEND[slot * 2];
            float cx = (mesh.pivot(mid, 0) - mesh.pivot(rigid, 0)) / 16;
            float cy = (mesh.pivot(mid, 1) - mesh.pivot(rigid, 1)) / 16;
            float cz = (mesh.pivot(mid, 2) - mesh.pivot(rigid, 2)) / 16;
            lower.translate(cx, cy, cz).rotate(Q.identity().rotateAxis(angle, (float) Math.cos(axis), 0,
                    (float) Math.sin(axis))).translate(-cx, -cy, -cz);
        }
    }

    /** Half-angle ring between {@code upper} and {@code lower} about {@code mid}. */
    private static void half(Matrix4f upper, Matrix4f lower, BodyMesh mesh, Joint rigid, Joint mid) {
        float cx = (mesh.pivot(mid, 0) - mesh.pivot(rigid, 0)) / 16;
        float cy = (mesh.pivot(mid, 1) - mesh.pivot(rigid, 1)) / 16;
        float cz = (mesh.pivot(mid, 2) - mesh.pivot(rigid, 2)) / 16;
        TMP.set(upper).invertAffine().mul(lower).getNormalizedRotation(Q);
        ID.identity().slerp(Q, 0.5F, Q);
        TMP.set(upper).translate(cx, cy, cz).rotate(Q).translate(-cx, -cy, -cz);
        skin(TMP, mesh, mid, rigid);
    }

    /** {@code JOINT[j] = frame T(-rest)}, rest = the part pivot ({@code root}) in model px. */
    private static void skin(Matrix4f frame, BodyMesh mesh, Joint j, Joint root) {
        FRAME[j.ordinal()].set(frame);
        JOINT[j.ordinal()].set(frame).translate(-mesh.pivot(root, 0) / 16, -mesh.pivot(root, 1) / 16,
                -mesh.pivot(root, 2) / 16);
    }

    private static void transform(ModelPart part, Matrix4f out) {
        PART.setIdentity();
        part.translateAndRotate(PART);
        out.set(PART.last().pose());
    }

    /**
     * {@code translateToHand} for bends: {@code pre} = upper-body bend before the arm transform, {@code post} =
     * elbow bend after it. Skipped when bendy-lib bends PlayerAnimator's own item ({@code bendyLib}).
     */
    public static void handPre(PlayerModel<?> model, boolean slimArms, PoseStack stack) {
        BodyMesh mesh = slimArms ? slim : wide;
        if (!enabled || mesh == null || AhfBody.bendyLib()) {
            return;
        }
        Arrays.fill(BEND, 0);
        if (!bends(model, BEND) || BEND[WAIST * 2 + 1] == 0) {
            return;
        }
        transform(model.body, M);
        bent(M, mesh, Joint.BODY, Joint.WAIST, WAIST, U, L);
        stack.mulPose(CONJ.set(M).invertAffine().mulLocal(L));
    }

    public static void handPost(PlayerModel<?> model, boolean slimArms, HumanoidArm side, PoseStack stack) {
        BodyMesh mesh = slimArms ? slim : wide;
        if (!enabled || mesh == null || AhfBody.bendyLib() || !(model == poseModel && poseRigged) && AhfBody.override(side) != null) {
            return;
        }
        Arrays.fill(BEND, 0);
        int slot = side == HumanoidArm.RIGHT ? RIGHT_ARM : LEFT_ARM;
        if (!bends(model, BEND) || BEND[slot * 2 + 1] == 0) {
            return;
        }
        Joint rigid = side == HumanoidArm.RIGHT ? Joint.RIGHT_ARM : Joint.LEFT_ARM;
        Joint mid = side == HumanoidArm.RIGHT ? Joint.RIGHT_ELBOW : Joint.LEFT_ELBOW;
        bent(M.identity(), mesh, rigid, mid, slot, U, L);
        stack.mulPose(L);
    }

    private static ModelPart part(PlayerModel<?> m, Part p) {
        return switch (p) {
            case HEAD -> m.head;
            case HAT -> m.hat;
            case BODY -> m.body;
            case JACKET -> m.jacket;
            case RIGHT_ARM -> m.rightArm;
            case RIGHT_SLEEVE -> m.rightSleeve;
            case LEFT_ARM -> m.leftArm;
            case LEFT_SLEEVE -> m.leftSleeve;
            case RIGHT_LEG -> m.rightLeg;
            case RIGHT_PANTS -> m.rightPants;
            case LEFT_LEG -> m.leftLeg;
            case LEFT_PANTS -> m.leftPants;
        };
    }
}
