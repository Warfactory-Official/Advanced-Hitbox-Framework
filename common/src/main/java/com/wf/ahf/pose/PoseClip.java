package com.wf.ahf.pose;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * One animation of an AHF animation GLB (docs/DESIGN.md "Animation files"): LINEAR TRS tracks on named bone nodes,
 * decoded once to rig channels ({@link #CHANNELS}, ModelPart units: pivot px, Euler rad; {@code body} = whole-player
 * transform, position blocks). No Minecraft, no animation library: runs on a dedicated server.
 */
public final class PoseClip {

    /** Bone order of rig arrays; {@code torso} = ModelPart {@code body}, {@code body} = whole player; items render-only. */
    public static final String[] BONES = {"head", "torso", "rightArm", "leftArm", "rightLeg", "leftLeg", "body",
            "rightItem", "leftItem"};
    public static final int HEAD = 0, TORSO = 1, RIGHT_ARM = 2, LEFT_ARM = 3, RIGHT_LEG = 4, LEFT_LEG = 5, BODY = 6,
            RIGHT_ITEM = 7, LEFT_ITEM = 8;
    /** Channels per bone: x, y, z, pitch, yaw, roll, bend axis, bend angle. */
    public static final int CHANNELS = 8;
    public static final int BEND_AXIS = 6, BEND = 7;
    /** Default fade-in of a one-shot, ticks. */
    public static final int FADE_TICKS = 8;
    /** Ticks a one-shot fades out over after its last frame. */
    public static final int STOP_TICKS = 3;

    /** Slim-model arm pivot y; wide = {@link #DEFAULT_POS}. */
    public static final double SLIM_ARM_Y = 2.5;

    /** Head + arm pivots onto {@code v[TORSO]}'s frame: clip offsets off the chest dropped. */
    public static void socket(double[][] v, boolean slim) {
        double[] t = v[TORSO];
        double cx = Math.cos(t[3]), sx = Math.sin(t[3]), cy = Math.cos(t[4]), sy = Math.sin(t[4]);
        double cz = Math.cos(t[5]), sz = Math.sin(t[5]);
        for (int b : new int[]{HEAD, RIGHT_ARM, LEFT_ARM}) {
            double x = DEFAULT_POS[b][0], y = b == HEAD ? 0 : slim ? SLIM_ARM_Y : DEFAULT_POS[b][1];
            // Rz Ry Rx (x, y, 0)
            double y1 = cx * y, z1 = sx * y;
            double x2 = cy * x + sy * z1, z2 = -sy * x + cy * z1;
            v[b][0] = t[0] + cz * x2 - sz * y1;
            v[b][1] = t[1] + sz * x2 + cz * y1;
            v[b][2] = t[2] + z2;
        }
    }

    private static final float[][] DEFAULT_POS = {
            {0, 0, 0}, {0, 0, 0}, {-5, 2, 0}, {5, 2, 0}, {-1.9F, 12, 0.1F}, {1.9F, 12, 0.1F}, {0, 0, 0}, {0, 0, 0},
            {0, 0, 0}};
    /** Node -> bone, bend nodes -> bone whose bend they carry. */
    private static final Map<String, Integer> NODE_BONE = Map.ofEntries(Map.entry("head", HEAD),
            Map.entry("torso", TORSO), Map.entry("right_arm", RIGHT_ARM), Map.entry("left_arm", LEFT_ARM),
            Map.entry("right_leg", RIGHT_LEG), Map.entry("left_leg", LEFT_LEG), Map.entry("body", BODY),
            Map.entry("right_item", RIGHT_ITEM), Map.entry("left_item", LEFT_ITEM));
    private static final Map<String, Integer> BEND_BONE = Map.of("waist", BODY, "right_elbow", RIGHT_ARM,
            "left_elbow", LEFT_ARM, "right_knee", RIGHT_LEG, "left_knee", LEFT_LEG);
    private static final int POS = 0, ROT = 1, BENDS = 2;
    private static final int GLB_MAGIC = 0x46546C67, CHUNK_JSON = 0x4E4F534A, CHUNK_BIN = 0x004E4942;

    public final String name;
    /** Last frame, ticks. */
    public final int endTick;
    /** {@code endTick} + {@link #STOP_TICKS}: one-shots are over. */
    public final int stopTick;
    public final boolean looped;
    /** Loop restart, ticks; looped clips run {@code returnTick .. endTick + 1}. */
    public final int returnTick;
    /** One-shot fade-in, ticks. */
    public final int fadeTicks;
    /** Loop turns per vanilla limb cycle. */
    public final double strideRate;
    /** [bone][pos / rot / bend]; null = not animated (incoming value kept). */
    private final Track[][] tracks = new Track[BONES.length][3];

    private PoseClip(String name, JsonObject ahf) {
        this.name = name;
        endTick = Math.max(1, ahf.get("end_tick").getAsInt());
        stopTick = endTick + STOP_TICKS;
        looped = ahf.get("loop").getAsBoolean();
        returnTick = ahf.get("return_tick").getAsInt();
        fadeTicks = ahf.has("fade_in") ? ahf.get("fade_in").getAsInt() : FADE_TICKS;
        strideRate = ahf.has("stride_rate") ? ahf.get("stride_rate").getAsDouble() : 1.0;
    }

    /** Value of a channel no clip animates: default position, rotation 0. */
    public static float base(int bone, int ch) {
        return ch < 3 ? DEFAULT_POS[bone][ch] : 0.0F;
    }

    public static int bone(String name) {
        for (int i = 0; i < BONES.length; i++) {
            if (BONES[i].equals(name)) {
                return i;
            }
        }
        return -1;
    }

    /** Every animation of a GLB, by lower-case name, file order. */
    public static Map<String, PoseClip> read(InputStream glb) throws IOException {
        return read(glb.readAllBytes());
    }

    public static Map<String, PoseClip> read(byte[] glb) {
        ByteBuffer b = ByteBuffer.wrap(glb).order(ByteOrder.LITTLE_ENDIAN);
        if (b.getInt() != GLB_MAGIC || b.getInt() != 2) {
            throw new IllegalArgumentException("not a glTF 2 binary");
        }
        b.getInt();
        JsonObject json = null;
        ByteBuffer bin = null;
        while (b.remaining() >= 8) {
            int length = b.getInt();
            int type = b.getInt();
            if (type == CHUNK_JSON) {
                json = JsonParser.parseString(new String(glb, b.position(), length, StandardCharsets.UTF_8))
                        .getAsJsonObject();
            } else if (type == CHUNK_BIN) {
                bin = ByteBuffer.wrap(glb, b.position(), length).slice().order(ByteOrder.LITTLE_ENDIAN);
            }
            b.position(b.position() + length);
        }
        if (json == null || bin == null || !json.has("animations")) {
            throw new IllegalArgumentException("glTF without animations");
        }
        Map<String, PoseClip> out = new LinkedHashMap<>();
        for (JsonElement e : json.getAsJsonArray("animations")) {
            PoseClip c = animation(json, bin, e.getAsJsonObject());
            if (out.put(c.name, c) != null) {
                throw new IllegalArgumentException("duplicate animation " + c.name);
            }
        }
        return out;
    }

    private static PoseClip animation(JsonObject json, ByteBuffer bin, JsonObject a) {
        String name = a.get("name").getAsString().toLowerCase(Locale.ROOT);
        JsonObject extras = a.has("extras") ? a.getAsJsonObject("extras") : null;
        if (extras == null || !extras.has("ahf")) {
            throw new IllegalArgumentException(name + ": missing extras.ahf");
        }
        PoseClip c = new PoseClip(name, extras.getAsJsonObject("ahf"));
        JsonArray samplers = a.getAsJsonArray("samplers");
        for (JsonElement ce : a.getAsJsonArray("channels")) {
            JsonObject ch = ce.getAsJsonObject();
            JsonObject target = ch.getAsJsonObject("target");
            String node = json.getAsJsonArray("nodes").get(target.get("node").getAsInt()).getAsJsonObject()
                    .get("name").getAsString();
            String path = target.get("path").getAsString();
            JsonObject sampler = samplers.get(ch.get("sampler").getAsInt()).getAsJsonObject();
            if (sampler.has("interpolation") && !sampler.get("interpolation").getAsString().equals("LINEAR")) {
                throw new IllegalArgumentException(name + ": only LINEAR interpolation");
            }
            float[] time = floats(json, bin, sampler.get("input").getAsInt(), 1);
            Integer bend = BEND_BONE.get(node);
            Integer bone = NODE_BONE.get(node);
            if (bend != null && path.equals("rotation")) {
                c.tracks[bend][BENDS] = bendTrack(time, floats(json, bin, sampler.get("output").getAsInt(), 4));
            } else if (bone != null && path.equals("translation")) {
                c.tracks[bone][POS] = posTrack(bone, time, floats(json, bin, sampler.get("output").getAsInt(), 3));
            } else if (bone != null && path.equals("rotation")) {
                c.tracks[bone][ROT] = rotTrack(time, floats(json, bin, sampler.get("output").getAsInt(), 4));
            } else {
                throw new IllegalArgumentException(name + ": unsupported target " + node + "." + path);
            }
        }
        return c;
    }

    private static float[] floats(JsonObject json, ByteBuffer bin, int accessor, int width) {
        JsonObject a = json.getAsJsonArray("accessors").get(accessor).getAsJsonObject();
        if (a.get("componentType").getAsInt() != 5126 || a.has("sparse")) {
            throw new IllegalArgumentException("accessor " + accessor + ": float, dense only");
        }
        JsonObject view = json.getAsJsonArray("bufferViews").get(a.get("bufferView").getAsInt()).getAsJsonObject();
        int count = a.get("count").getAsInt();
        int stride = view.has("byteStride") ? view.get("byteStride").getAsInt() : width * 4;
        int at = (view.has("byteOffset") ? view.get("byteOffset").getAsInt() : 0)
                + (a.has("byteOffset") ? a.get("byteOffset").getAsInt() : 0);
        float[] out = new float[count * width];
        for (int i = 0; i < count; i++) {
            for (int j = 0; j < width; j++) {
                out[i * width + j] = bin.getFloat(at + i * stride + j * 4);
            }
        }
        return out;
    }

    /** glTF y-up -> ModelPart y-down: {@code (x, -y, -z)}; px, body = blocks. */
    private static Track posTrack(int bone, float[] time, float[] v) {
        float scale = bone == BODY ? 1.0F : 16.0F;
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i += 3) {
            out[i] = v[i] * scale;
            out[i + 1] = -v[i + 1] * scale;
            out[i + 2] = -v[i + 2] * scale;
        }
        return new Track(ticks(time), out, 3);
    }

    /** glTF quaternion -> {@code Rz Ry Rx} of the y-down frame (conjugated by Rx(pi)), unwrapped across samples. */
    private static Track rotTrack(float[] time, float[] q) {
        int n = q.length / 4;
        float[] out = new float[n * 3];
        for (int k = 0; k < n; k++) {
            double x = q[k * 4], y = q[k * 4 + 1], z = q[k * 4 + 2], w = q[k * 4 + 3];
            double m10 = 2 * (x * y + z * w), m00 = 1 - 2 * (y * y + z * z), m20 = 2 * (x * z - y * w),
                    m21 = 2 * (y * z + x * w), m22 = 1 - 2 * (x * x + y * y);
            double rx = Math.atan2(m21, m22), ry = Math.asin(Math.max(-1.0, Math.min(1.0, m20))),
                    rz = Math.atan2(-m10, m00);
            if (k > 0) {
                rx = unwrap(rx, out[(k - 1) * 3]);
                rz = unwrap(rz, out[(k - 1) * 3 + 2]);
            }
            out[k * 3] = (float) rx;
            out[k * 3 + 1] = (float) ry;
            out[k * 3 + 2] = (float) rz;
        }
        return new Track(ticks(time), out, 3);
    }

    private static double unwrap(double v, double prev) {
        return v + 2 * Math.PI * Math.rint((prev - v) / (2 * Math.PI));
    }

    /** Rotation vector of a planar bend: {@code (bend cos axis, bend sin axis)} = its x, z. */
    private static Track bendTrack(float[] time, float[] q) {
        int n = q.length / 4;
        float[] out = new float[n * 2];
        for (int k = 0; k < n; k++) {
            double x = q[k * 4], y = q[k * 4 + 1], z = q[k * 4 + 2], w = q[k * 4 + 3];
            double len = Math.sqrt(x * x + y * y + z * z);
            if (len < 1e-12) {
                continue;
            }
            double angle = 2 * Math.atan2(len, Math.abs(w));
            double s = (w < 0 ? -1 : 1) * angle / len;
            out[k * 2] = (float) (x * s);
            out[k * 2 + 1] = (float) (z * s);
        }
        return new Track(ticks(time), out, 2);
    }

    private static float[] ticks(float[] seconds) {
        float[] t = new float[seconds.length];
        for (int i = 0; i < t.length; i++) {
            t[i] = seconds[i] * 20.0F;
        }
        return t;
    }

    /** Rest frame (tick 0) of {@code bone}; animated channels overwrite {@code v} ({@link #CHANNELS}). */
    public void applyRest(int bone, double[] v) {
        write(bone, 0.0, v);
    }

    /**
     * Animated channels of {@code bone} at clip time {@code t} ticks; {@code v} as {@link #applyRest}. A one-shot
     * fades back to the incoming {@code v} over {@link #STOP_TICKS} after {@link #endTick}.
     */
    public void applyAt(int bone, double t, double[] v) {
        if (looped || t <= endTick) {
            write(bone, t, v);
            return;
        }
        double[] last = v.clone();
        write(bone, endTick, last);
        double w = fadeIn(t - endTick, STOP_TICKS);
        for (int ch = 0; ch < CHANNELS; ch++) {
            v[ch] = last[ch] + (v[ch] - last[ch]) * w;
        }
    }

    private void write(int bone, double t, double[] v) {
        Track p = tracks[bone][POS], r = tracks[bone][ROT], b = tracks[bone][BENDS];
        if (p != null) {
            for (int i = 0; i < 3; i++) {
                v[i] = p.at(t, i);
            }
        }
        if (r != null) {
            for (int i = 0; i < 3; i++) {
                v[3 + i] = clampToRadian(r.at(t, i));
            }
        }
        if (b != null) {
            double x = b.at(t, 0), z = b.at(t, 1), len = Math.hypot(x, z);
            if (len > 1e-9) {
                double axis = Math.atan2(z, x);
                double bend = len;
                if (Math.abs(clampToRadian(axis - v[BEND_AXIS])) > Math.PI / 2) {
                    axis += Math.PI;
                    bend = -bend;
                }
                v[BEND_AXIS] = clampToRadian(axis);
                v[BEND] = bend;
            } else {
                v[BEND] = 0.0;
            }
        }
    }

    /** Fade-in weight (INOUTSINE) {@code t} ticks into a {@code length}-tick fade. */
    public static float fadeIn(double t, int length) {
        float f = (float) Math.min(Math.max(t / length, 0), 1);
        return f < 0.5F ? sine(f * 2F) / 2F : 1 - sine((1 - f) * 2F) / 2F;
    }

    private static float sine(float n) {
        return 1 - (float) Math.cos(n * Math.PI / 2F);
    }

    public boolean animates(int bone) {
        return tracks[bone][POS] != null || tracks[bone][ROT] != null || tracks[bone][BENDS] != null;
    }

    private static double clampToRadian(double f) {
        double b = (f + Math.PI) % (Math.PI * 2);
        if (b < 0) {
            b += Math.PI * 2;
        }
        return b - Math.PI;
    }

    /** Samples of one channel group: {@code times} ticks ascending, {@code width} floats per sample. */
    private record Track(float[] times, float[] values, int width) {

        double at(double t, int i) {
            int n = times.length;
            if (t <= times[0] || n == 1) {
                return values[i];
            }
            if (t >= times[n - 1]) {
                return values[(n - 1) * width + i];
            }
            int hi = Arrays.binarySearch(times, (float) t);
            if (hi >= 0) {
                return values[hi * width + i];
            }
            hi = -hi - 1;
            int lo = hi - 1;
            double f = (t - times[lo]) / (times[hi] - times[lo]);
            return values[lo * width + i] + (values[hi * width + i] - values[lo * width + i]) * f;
        }
    }
}
