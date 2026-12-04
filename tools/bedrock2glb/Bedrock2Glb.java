import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Bedrock / GeckoLib player-animation JSON -> AHF animation GLB (docs/DESIGN.md "Animation files").
 * {@code java -cp gson.jar Bedrock2Glb.java BedrockClip.java in.json out.glb [golden.json]}; golden = legacy
 * evaluator values the runtime loader is tested against.
 */
public final class Bedrock2Glb {

    static final int PER_TICK = 12;
    static final String[] NODES = {"body", "head", "torso", "right_arm", "left_arm", "right_leg", "left_leg",
            "right_item", "left_item", "waist", "right_elbow", "left_elbow", "right_knee", "left_knee"};
    /** BedrockClip bone -> node. */
    static final int[] BONE_NODE = {1, 2, 3, 4, 5, 6, 0, 7, 8};
    /** BedrockClip bone -> bend node, -1 = none. */
    static final int[] BEND_NODE = {-1, -1, 10, 11, 12, 13, 9, -1, -1};
    static final int[] PARENT = {-1, 0, 0, 0, 0, 0, 0, 0, 0, 2, 3, 4, 5, 6};

    private final ByteArrayOutputStream bin = new ByteArrayOutputStream();
    private final JsonArray views = new JsonArray();
    private final JsonArray accessors = new JsonArray();

    public static void main(String[] args) throws IOException {
        JsonObject root;
        try (Reader r = Files.newBufferedReader(Path.of(args[0]))) {
            root = JsonParser.parseReader(r).getAsJsonObject();
        }
        List<BedrockClip> clips = new ArrayList<>();
        for (Map.Entry<String, com.google.gson.JsonElement> e : root.getAsJsonObject("animations").entrySet()) {
            clips.add(BedrockClip.parse(e.getKey(), e.getValue().getAsJsonObject()));
        }
        Files.write(Path.of(args[1]), new Bedrock2Glb().glb(clips));
        if (args.length > 2) {
            Files.writeString(Path.of(args[2]), golden(clips).toString());
        }
        System.out.println(args[0] + ": " + clips.size() + " clips -> " + args[1]);
    }

    private byte[] glb(List<BedrockClip> clips) {
        JsonObject gltf = new JsonObject();
        JsonObject asset = new JsonObject();
        asset.addProperty("version", "2.0");
        asset.addProperty("generator", "ahf bedrock2glb");
        gltf.add("asset", asset);
        JsonArray nodes = new JsonArray();
        for (int i = 0; i < NODES.length; i++) {
            JsonObject n = new JsonObject();
            n.addProperty("name", NODES[i]);
            JsonArray children = new JsonArray();
            for (int c = 0; c < NODES.length; c++) {
                if (PARENT[c] == i) {
                    children.add(c);
                }
            }
            if (children.size() > 0) {
                n.add("children", children);
            }
            int bone = boneOfNode(i);
            if (bone >= 0 && bone != BedrockClip.BODY) {
                n.add("translation", vec(rest(bone)));
            }
            nodes.add(n);
        }
        gltf.add("nodes", nodes);
        JsonObject scene = new JsonObject();
        scene.add("nodes", array(0));
        gltf.add("scenes", array(scene));
        gltf.addProperty("scene", 0);
        JsonArray animations = new JsonArray();
        for (BedrockClip c : clips) {
            animations.add(animation(c));
        }
        gltf.add("animations", animations);
        gltf.add("accessors", accessors);
        gltf.add("bufferViews", views);
        JsonObject buffer = new JsonObject();
        buffer.addProperty("byteLength", bin.size());
        gltf.add("buffers", array(buffer));
        byte[] json = pad(gltf.toString().getBytes(StandardCharsets.UTF_8), (byte) ' ');
        byte[] data = pad(bin.toByteArray(), (byte) 0);
        ByteBuffer out = ByteBuffer.allocate(12 + 8 + json.length + 8 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0x46546C67).putInt(2).putInt(out.capacity());
        out.putInt(json.length).putInt(0x4E4F534A).put(json);
        out.putInt(data.length).putInt(0x004E4942).put(data);
        return out.array();
    }

    private static int boneOfNode(int node) {
        for (int b = 0; b < BONE_NODE.length; b++) {
            if (BONE_NODE[b] == node) {
                return b;
            }
        }
        return -1;
    }

    private static float[] rest(int bone) {
        return new float[]{BedrockClip.base(bone, 0) / 16, -BedrockClip.base(bone, 1) / 16,
                -BedrockClip.base(bone, 2) / 16};
    }

    private JsonObject animation(BedrockClip c) {
        int range = (c.looped ? c.endTick + 1 : c.endTick) * PER_TICK;
        int n = range + 1;
        float[] time = new float[n];
        for (int k = 0; k < n; k++) {
            time[k] = k / (float) (PER_TICK * 20);
        }
        int timeAccessor = -1;
        JsonArray samplers = new JsonArray();
        JsonArray channels = new JsonArray();
        for (int b = 0; b < BedrockClip.BONES.length; b++) {
            boolean pos = c.tracks[b][0] != null, rot = c.tracks[b][3] != null;
            boolean bend = c.tracks[b][BedrockClip.BEND] != null;
            if (!pos && !rot && !bend) {
                continue;
            }
            if (timeAccessor < 0) {
                timeAccessor = accessor(floats(time), 5126, n, "SCALAR", time[0], time[n - 1]);
            }
            float[] p = new float[n * 3];
            float[] q = new float[n * 4];
            float[] bq = new float[n * 4];
            for (int k = 0; k < n; k++) {
                double t = k / (double) PER_TICK;
                int tick = (int) Math.floor(t);
                float delta = (float) (t - tick);
                boolean started = tick >= c.returnTick;
                float scale = b == BedrockClip.BODY ? 1 : 1 / 16f;
                if (pos) {
                    for (int i = 0; i < 3; i++) {
                        float v = c.value(b, i, tick, delta, started, BedrockClip.base(b, i)) * scale;
                        p[k * 3 + i] = i == 0 ? v : -v;
                    }
                }
                if (rot) {
                    float rx = c.value(b, 3, tick, delta, started, 0), ry = c.value(b, 4, tick, delta, started, 0),
                            rz = c.value(b, 5, tick, delta, started, 0);
                    quat(q, k, rx, -ry, -rz);
                }
                if (bend) {
                    float[] io = {0, 0};
                    c.bendAt(b, t, io);
                    double x = io[1] * Math.cos(io[0]), z = io[1] * Math.sin(io[0]);
                    double len = Math.hypot(x, z);
                    double s = len < 1e-9 ? 0 : Math.sin(len / 2) / len;
                    bq[k * 4] = (float) (x * s);
                    bq[k * 4 + 2] = (float) (z * s);
                    bq[k * 4 + 3] = (float) Math.cos(len / 2);
                }
                if (k > 0) {
                    hemisphere(q, k);
                    hemisphere(bq, k);
                }
            }
            if (pos) {
                channel(samplers, channels, timeAccessor, accessor(floats(p), 5126, n, "VEC3", null, null),
                        BONE_NODE[b], "translation");
            }
            if (rot) {
                channel(samplers, channels, timeAccessor, accessor(floats(q), 5126, n, "VEC4", null, null),
                        BONE_NODE[b], "rotation");
            }
            if (bend) {
                channel(samplers, channels, timeAccessor, accessor(floats(bq), 5126, n, "VEC4", null, null),
                        BEND_NODE[b], "rotation");
            }
        }
        JsonObject a = new JsonObject();
        a.addProperty("name", c.name);
        a.add("channels", channels);
        a.add("samplers", samplers);
        JsonObject ahf = new JsonObject();
        ahf.addProperty("loop", c.looped);
        ahf.addProperty("end_tick", c.endTick);
        ahf.addProperty("return_tick", c.returnTick);
        ahf.addProperty("stride_rate", c.strideRate);
        ahf.addProperty("fade_in", c.fadeTicks);
        JsonObject extras = new JsonObject();
        extras.add("ahf", ahf);
        a.add("extras", extras);
        return a;
    }

    /** {@code Rz(z) Ry(y) Rx(x)} -> xyzw at {@code k}. */
    private static void quat(float[] q, int k, double x, double y, double z) {
        double cx = Math.cos(x / 2), sx = Math.sin(x / 2), cy = Math.cos(y / 2), sy = Math.sin(y / 2),
                cz = Math.cos(z / 2), sz = Math.sin(z / 2);
        q[k * 4] = (float) (sx * cy * cz - cx * sy * sz);
        q[k * 4 + 1] = (float) (cx * sy * cz + sx * cy * sz);
        q[k * 4 + 2] = (float) (cx * cy * sz - sx * sy * cz);
        q[k * 4 + 3] = (float) (cx * cy * cz + sx * sy * sz);
    }

    private static void hemisphere(float[] q, int k) {
        float dot = 0;
        for (int i = 0; i < 4; i++) {
            dot += q[k * 4 + i] * q[(k - 1) * 4 + i];
        }
        if (dot < 0) {
            for (int i = 0; i < 4; i++) {
                q[k * 4 + i] = -q[k * 4 + i];
            }
        }
    }

    private static void channel(JsonArray samplers, JsonArray channels, int in, int out, int node, String path) {
        JsonObject s = new JsonObject();
        s.addProperty("input", in);
        s.addProperty("output", out);
        s.addProperty("interpolation", "LINEAR");
        samplers.add(s);
        JsonObject target = new JsonObject();
        target.addProperty("node", node);
        target.addProperty("path", path);
        JsonObject c = new JsonObject();
        c.addProperty("sampler", samplers.size() - 1);
        c.add("target", target);
        channels.add(c);
    }

    private int accessor(byte[] data, int componentType, int count, String type, Float min, Float max) {
        JsonObject view = new JsonObject();
        view.addProperty("buffer", 0);
        view.addProperty("byteOffset", bin.size());
        view.addProperty("byteLength", data.length);
        views.add(view);
        bin.writeBytes(data);
        JsonObject a = new JsonObject();
        a.addProperty("bufferView", views.size() - 1);
        a.addProperty("componentType", componentType);
        a.addProperty("count", count);
        a.addProperty("type", type);
        if (min != null) {
            a.add("min", array(min));
            a.add("max", array(max));
        }
        accessors.add(a);
        return accessors.size() - 1;
    }

    private static byte[] floats(float[] v) {
        ByteBuffer b = ByteBuffer.allocate(v.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float f : v) {
            b.putFloat(f);
        }
        return b.array();
    }

    private static byte[] pad(byte[] in, byte fill) {
        byte[] out = java.util.Arrays.copyOf(in, (in.length + 3) & ~3);
        java.util.Arrays.fill(out, in.length, out.length, fill);
        return out;
    }

    private static JsonArray vec(float[] v) {
        JsonArray a = new JsonArray();
        for (float f : v) {
            a.add(f);
        }
        return a;
    }

    private static JsonArray array(Number n) {
        JsonArray a = new JsonArray();
        a.add(n);
        return a;
    }

    private static JsonArray array(JsonObject o) {
        JsonArray a = new JsonArray();
        a.add(o);
        return a;
    }

    /** Legacy evaluator values over every tick x sub-tick; deltas stay under 11/12 (baked steps ramp over the last 1/12 tick). */
    private static JsonObject golden(List<BedrockClip> clips) {
        float[] deltas = {0F, 0.25F, 0.5F, 0.7F};
        JsonObject out = new JsonObject();
        for (BedrockClip c : clips) {
            JsonObject clip = new JsonObject();
            clip.addProperty("end_tick", c.endTick);
            JsonArray samples = new JsonArray();
            int last = c.looped ? c.endTick : c.endTick - 1;
            for (int tick = 0; tick <= last; tick++) {
                for (float d : deltas) {
                    double t = tick + d;
                    JsonObject s = new JsonObject();
                    s.addProperty("t", t);
                    for (int b = 0; b < BedrockClip.BONES.length; b++) {
                        if (!c.animates(b)) {
                            continue;
                        }
                        double[] v = new double[BedrockClip.CHANNELS];
                        for (int ch = 0; ch < v.length; ch++) {
                            v[ch] = BedrockClip.base(b, ch);
                        }
                        c.applyAt(b, t, v);
                        JsonArray vals = new JsonArray();
                        for (double x : v) {
                            vals.add(x);
                        }
                        s.add(BedrockClip.BONES[b], vals);
                    }
                    samples.add(s);
                }
            }
            clip.add("samples", samples);
            out.add(c.name, clip);
        }
        return out;
    }
}
