package com.wf.ahf.client.compat;

import com.wf.ahf.body.BodyMesh;
import com.wf.ahf.body.BodyMesh.Joint;
import com.wf.ahf.client.body.ArmorRenderer;
import com.wf.ahf.client.body.BodyRenderer;
import com.wf.ahf.client.body.FirstPersonBody;
import com.wf.gemrender.direct.ArmorRig;
import com.wf.gemrender.direct.ArmorAppearances;
import com.wf.gemrender.gltf.NodeTable;
import com.wf.gemrender.gltf.RigPatch;
import com.wf.gemrender.vendor.jgltf.model.NodeModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * GemRender armour on the jointed body. Import: each unskinned limb/body node gains {@code <node>.ahf_ring} +
 * {@code <node>.ahf_bent} joints; triangles sliced at the body's cut plane, vertices rigid / ring (on the plane) /
 * bent = the body mesh's own split (a weight band != body => armour shears through the bent skin). Draw: root nodes + joints set from
 * {@link BodyRenderer} frames. Space: glTF = {@code S} model, {@code S = diag(-1, -1, 1)}; node rest translation
 * {@code r} = bone origin; part space = {@code S r - p}, {@code p} = wide-body rest pivot.
 */
public final class GemRenderArmorRig implements ArmorRig {

    public static final String RING = ".ahf_ring", BENT = ".ahf_bent";
    /** |d| below, blocks => on the cut plane (ring). */
    private static final float ON = 1e-5F;
    /** Per {@link ArmorRig#PARTS}: rigid, ring, bent; ring null = unsplit. */
    private static final Joint[][] JOINTS = {
            {Joint.HEAD, null, null},
            {Joint.BODY, Joint.WAIST, Joint.CHEST},
            {Joint.LEFT_ARM, Joint.LEFT_ELBOW, Joint.LEFT_FOREARM},
            {Joint.RIGHT_ARM, Joint.RIGHT_ELBOW, Joint.RIGHT_FOREARM},
            {Joint.LEFT_LEG, Joint.LEFT_KNEE, Joint.LEFT_SHIN},
            {Joint.RIGHT_LEG, Joint.RIGHT_KNEE, Joint.RIGHT_SHIN}};

    private final Map<NodeTable, Table> tables = new WeakHashMap<>();
    private final Matrix4f g = new Matrix4f();
    private final Matrix4f gc = new Matrix4f();
    private final Matrix4f inverse = new Matrix4f();
    private final Quaternionf q = new Quaternionf();

    public static void install() {
        ArmorAppearances.setRig(new GemRenderArmorRig());
    }

    @Override
    public void patch(RigPatch.Rig rig, Map<String, String> bones) {
        BodyMesh mesh = BodyRenderer.wide();
        if (mesh == null) {
            return;
        }
        for (int i = 0; i < JOINTS.length; i++) {
            Joint[] j = JOINTS[i];
            String name = bones.get(ArmorRig.PARTS.get(i));
            NodeModel owner = name == null || j[1] == null ? null : rig.node(name);
            if (owner == null || owner.getSkinModel() != null) {
                continue;
            }
            NodeModel ring = rig.addJoint(owner, name + RING);
            NodeModel bent = rig.addJoint(owner, name + BENT);
            float[] r = owner.getTranslation() == null ? new float[3] : owner.getTranslation();
            float[] rr = owner.getRotation() == null ? new float[]{0, 0, 0, 1} : owner.getRotation();
            Quaternionf restRot = new Quaternionf(rr[0], rr[1], rr[2], rr[3]);
            // part y = -(r.y + (R x).y) - p.y; d > 0 => bent side
            float cut = (mesh.pivot(j[1], 1) - mesh.pivot(j[0], 1)) / 16;
            float py = mesh.pivot(j[0], 1) / 16;
            float sign = j[0] == Joint.BODY ? -1 : 1;
            Vector3f v = new Vector3f();
            RigPatch.Plane plane = (x, y, z) -> {
                restRot.transform(v.set(x, y, z));
                return sign * (-(r[1] + v.y) - py - cut);
            };
            rig.slice(owner, plane);
            rig.weigh(owner, (x, y, z, out, w) -> {
                float d = plane.distance(x, y, z);
                out[0] = d < -ON ? owner : d > ON ? bent : ring;
                w[0] = 1;
                return 1;
            });
        }
    }

    @Override
    public void pose(HumanoidModel<?> parts, NodeTable table, float[] state, int[] slots) {
        PlayerModel<?> wearer = ArmorRenderer.wearer();
        BodyMesh wide = BodyRenderer.wide();
        if (wearer != null && wide != null) {
            BodyRenderer.pose(parts, wearer, BodyRenderer.mesh(wearer));
            write(table, state, slots, wide);
        }
        if (FirstPersonBody.hiding()) {
            hide(parts, table, state, slots);
        }
    }

    /** GemRender draws every node whatever {@code ModelPart.visible}: {@link FirstPersonBody#hidden} part => node scaled to 0. */
    private static void hide(HumanoidModel<?> parts, NodeTable table, float[] state, int[] slots) {
        ModelPart[] byPart = {parts.head, parts.body, parts.leftArm, parts.rightArm, parts.leftLeg, parts.rightLeg};
        for (int i = 0; i < slots.length; i++) {
            if (slots[i] >= 0 && FirstPersonBody.hidden(byPart[i], parts)) {
                table.setScale(state, slots[i], 0, 0, 0);
            }
        }
    }

    /** Root nodes + split joints from {@link BodyRenderer#frame}. */
    void write(NodeTable table, float[] state, int[] slots, BodyMesh wide) {
        Table cached = tables.get(table);
        if (cached == null || cached.wide != wide) {
            cached = new Table(table, slots, wide);
            tables.put(table, cached);
        }
        int[] split = cached.split;
        int[] parents = table.parentSlots();
        for (int i = 0; i < slots.length; i++) {
            int slot = slots[i];
            if (slot < 0 || parents[slot] >= 0) {
                continue;
            }
            Matrix4f rest = cached.rest[i];
            global(BodyRenderer.frame(JOINTS[i][0]), rest, g);
            table.setTranslation(state, slot, g.m30(), g.m31(), g.m32());
            table.setRotation(state, slot, g.getNormalizedRotation(q));
            if (split[i * 2] >= 0 || split[i * 2 + 1] >= 0) {
                inverse.set(g).invertAffine();
            }
            for (int k = 1; k <= 2; k++) {
                int joint = split[i * 2 + k - 1];
                if (joint >= 0) {
                    global(BodyRenderer.frame(JOINTS[i][k]), rest, gc);
                    gc.mulLocal(inverse);
                    table.setTranslation(state, joint, gc.m30(), gc.m31(), gc.m32());
                    table.setRotation(state, joint, gc.getNormalizedRotation(q));
                }
            }
        }
    }

    /** {@code out = S F rest}: node space -> glTF model space under part frame {@code frame}. */
    private static void global(Matrix4f frame, Matrix4f rest, Matrix4f out) {
        out.set(frame).scaleLocal(-1, -1, 1).mul(rest);
    }

    /** Per node table: split joint slots + {@code T(S r - p) S R_rest} per root part (constant per table + mesh). */
    private static final class Table {
        final BodyMesh wide;
        final int[] split;
        final Matrix4f[] rest;

        Table(NodeTable table, int[] slots, BodyMesh wide) {
            this.wide = wide;
            split = lookup(table, slots);
            rest = new Matrix4f[slots.length];
            Quaternionf q = new Quaternionf();
            for (int i = 0; i < slots.length; i++) {
                int slot = slots[i];
                if (slot < 0) {
                    continue;
                }
                Joint root = JOINTS[i][0];
                table.restRotation(slot, q);
                rest[i] = new Matrix4f().translation(-table.restTranslation(slot, 0) - wide.pivot(root, 0) / 16,
                                -table.restTranslation(slot, 1) - wide.pivot(root, 1) / 16,
                                table.restTranslation(slot, 2) - wide.pivot(root, 2) / 16)
                        .scale(-1, -1, 1)
                        .rotate(q);
            }
        }
    }

    private static int[] lookup(NodeTable table, int[] slots) {
        int[] out = new int[slots.length * 2];
        for (int i = 0; i < slots.length; i++) {
            String name = slots[i] < 0 ? null : table.nodeName(slots[i]);
            out[i * 2] = name == null ? -1 : table.slotOfName(name + RING);
            out[i * 2 + 1] = name == null ? -1 : table.slotOfName(name + BENT);
        }
        return out;
    }
}
