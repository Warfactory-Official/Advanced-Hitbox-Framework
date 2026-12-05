package com.wf.ahf.stance;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wf.ahf.pose.PoseClip;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/**
 * {@code assets/ahf/animations/} GLBs named by {@code manifest.json}, both sides. Clips ADD their delta from
 * {@link PoseClip#base} onto the layers below (gun hold, vanilla crouch). {@code *_right} clips mirror for left.
 * {@code downed} / {@code ladder} / {@code transitions}: absolute every bone.
 */
final class StanceClips {

    private static final String DIR = "/assets/ahf/animations/";
    static final PoseClip STAND_LOW, STAND_MID, STEP, KNEEL_LOW, KNEEL, KNEEL_HIGH, KNEEL_STEP, PRONE_HIGH, PRONE_SIDE,
            PRONE_ROLL, DOWNED_IDLE, CLIMB;
    /** Over a pose-library lying clip (delta from its rest pose): on the side (left != mirrored right: base asymmetric). */
    static final PoseClip PRONE_SIDE_LIBRARY, PRONE_SIDE_LEFT_LIBRARY;
    /** Over the built-in unarmed lying clip. */
    static final PoseClip PRONE_SIDE_UNARMED, PRONE_SIDE_LEFT_UNARMED;
    /** By walk direction: forward, left, back, right ({@code StanceState.WALK_*}). */
    static final PoseClip[] DOWNED_CRAWL;
    /** KNEEL <-> PRONE level 1. */
    static final PoseClip KNEEL_TO_SIT, SIT_TO_KNEEL;
    /** [from][to] posture ordinal; null => none. */
    private static final PoseClip[][] TRANSITIONS = new PoseClip[Posture.VALUES.length][Posture.VALUES.length];
    private static final int[] MIRROR = {PoseClip.HEAD, PoseClip.TORSO, PoseClip.LEFT_ARM, PoseClip.RIGHT_ARM,
            PoseClip.LEFT_LEG, PoseClip.RIGHT_LEG, PoseClip.BODY, PoseClip.LEFT_ITEM, PoseClip.RIGHT_ITEM};
    /** Mirror sign per channel x, y, z, pitch, yaw, roll, bend axis, bend angle. */
    private static final double[] FLIP = {-1, 1, 1, 1, -1, -1, -1, 1};

    static {
        JsonObject manifest = manifest();
        Map<String, PoseClip> m = read(manifest, "stance");
        STAND_LOW = need(m, "stand_low");
        STAND_MID = need(m, "stand_mid");
        STEP = need(m, "step_right");
        KNEEL_LOW = need(m, "kneel_low");
        KNEEL = need(m, "kneel");
        KNEEL_HIGH = need(m, "kneel_high");
        KNEEL_STEP = need(m, "kneel_step_right");
        PRONE_HIGH = need(m, "prone_high");
        PRONE_SIDE = need(m, "prone_side_right");
        PRONE_ROLL = need(m, "prone_roll_right");
        PRONE_SIDE_LIBRARY = need(m, "prone_side_right_library");
        PRONE_SIDE_LEFT_LIBRARY = need(m, "prone_side_left_library");
        PRONE_SIDE_UNARMED = need(m, "prone_side_right_unarmed");
        PRONE_SIDE_LEFT_UNARMED = need(m, "prone_side_left_unarmed");
        Map<String, PoseClip> d = read(manifest, "downed");
        DOWNED_IDLE = need(d, "idle");
        DOWNED_CRAWL = new PoseClip[]{need(d, "crawl"), need(d, "crawl_left"), need(d, "crawl_back"),
                need(d, "crawl_right")};
        CLIMB = need(read(manifest, "ladder"), "climb");
        Map<String, PoseClip> t = read(manifest, "transitions");
        KNEEL_TO_SIT = need(t, "kneel_to_sit");
        SIT_TO_KNEEL = need(t, "sit_to_kneel");
        int found = 2;
        for (Posture a : Posture.VALUES) {
            for (Posture b : Posture.VALUES) {
                PoseClip c = t.get(a.name().toLowerCase(Locale.ROOT) + "_to_" + b.name().toLowerCase(Locale.ROOT));
                TRANSITIONS[a.ordinal()][b.ordinal()] = c;
                found += c == null ? 0 : 1;
            }
        }
        if (found != t.size()) {
            throw new IllegalStateException("unknown transition clips: " + t.keySet());
        }
    }

    /** {@code from} -> {@code to} clip at their levels; null => none. */
    static PoseClip transition(Posture from, double fromLevel, Posture to, double toLevel) {
        if (from == Posture.KNEEL && to == Posture.PRONE && toLevel > 0.5) {
            return KNEEL_TO_SIT;
        }
        if (from == Posture.PRONE && fromLevel > 0.5 && to == Posture.KNEEL) {
            return SIT_TO_KNEEL;
        }
        return TRANSITIONS[from.ordinal()][to.ordinal()];
    }

    private static JsonObject manifest() {
        try (InputStream in = open(DIR + "manifest.json")) {
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Map<String, PoseClip> read(JsonObject manifest, String key) {
        try (InputStream in = open(DIR + manifest.get(key).getAsString())) {
            return PoseClip.read(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static InputStream open(String path) {
        InputStream in = StanceClips.class.getResourceAsStream(path);
        if (in == null) {
            throw new IllegalStateException("missing " + path);
        }
        return in;
    }

    private StanceClips() {
    }

    private static PoseClip need(Map<String, PoseClip> m, String name) {
        PoseClip c = m.get(name);
        if (c == null) {
            throw new IllegalStateException("missing stance clip " + name);
        }
        return c;
    }

    /** {@code out[bone * CHANNELS + ch] += w * delta} of {@code c} at {@code t} ticks; NaN {@code t} => rest frame. */
    static void add(PoseClip c, double t, double w, boolean mirror, double[] out) {
        if (c == null || w == 0.0) {
            return;
        }
        double[] v = new double[PoseClip.CHANNELS];
        for (int b = 0; b < PoseClip.BONES.length; b++) {
            if (!c.animates(b)) {
                continue;
            }
            for (int ch = 0; ch < PoseClip.CHANNELS; ch++) {
                v[ch] = PoseClip.base(b, ch);
            }
            if (Double.isNaN(t)) {
                c.applyRest(b, v);
            } else {
                c.applyAt(b, t, v);
            }
            int to = mirror ? MIRROR[b] : b;
            for (int ch = 0; ch < PoseClip.CHANNELS; ch++) {
                out[to * PoseClip.CHANNELS + ch] += w * (mirror ? FLIP[ch] : 1.0) * (v[ch] - PoseClip.base(b, ch));
            }
        }
    }
}
