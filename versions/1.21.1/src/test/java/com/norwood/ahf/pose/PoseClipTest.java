package com.norwood.ahf.pose;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GLB loader vs the Bedrock evaluator the clips were converted from ({@code tools/bedrock2glb}; golden = its values at
 * every tick x sub-tick): TACZ rifle set + bend clips.
 */
class PoseClipTest {

    /** Baked at 12 samples / tick: sine ease error, rad. */
    private static final double TOLERANCE = 5e-3;
    /** Same, pivot px. */
    private static final double TOLERANCE_PX = 3e-2;

    private static byte[] resource(String name) throws IOException {
        try (InputStream in = PoseClipTest.class.getResourceAsStream("/pose/" + name)) {
            assertNotNull(in, name);
            return in.readAllBytes();
        }
    }

    private static JsonObject golden(String name) throws IOException {
        try (InputStream in = PoseClipTest.class.getResourceAsStream("/pose/" + name)) {
            assertNotNull(in, name);
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static void matches(String glb, String golden) throws IOException {
        Map<String, PoseClip> clips = PoseClip.read(resource(glb));
        JsonObject expected = golden(golden);
        assertEquals(expected.keySet(), clips.keySet());
        int compared = 0;
        for (Map.Entry<String, JsonElement> e : expected.entrySet()) {
            PoseClip c = clips.get(e.getKey());
            assertEquals(e.getValue().getAsJsonObject().get("end_tick").getAsInt(), c.endTick, c.name);
            for (JsonElement se : e.getValue().getAsJsonObject().getAsJsonArray("samples")) {
                JsonObject s = se.getAsJsonObject();
                double t = s.get("t").getAsDouble();
                for (int b = 0; b < PoseClip.BONES.length; b++) {
                    JsonArray want = s.getAsJsonArray(PoseClip.BONES[b]);
                    assertEquals(want != null, c.animates(b), c.name + " " + PoseClip.BONES[b]);
                    if (want == null) {
                        continue;
                    }
                    double[] v = new double[PoseClip.CHANNELS];
                    for (int ch = 0; ch < v.length; ch++) {
                        v[ch] = PoseClip.base(b, ch);
                    }
                    c.applyAt(b, t, v);
                    String at = c.name + " " + PoseClip.BONES[b] + " t=" + t;
                    for (int ch = 0; ch < PoseClip.BEND_AXIS; ch++) {
                        double w = want.get(ch).getAsDouble();
                        double d = ch < 3 ? v[ch] - w : Math.IEEEremainder(v[ch] - w, 2 * Math.PI);
                        assertEquals(0.0, d, ch < 3 ? TOLERANCE_PX : TOLERANCE, at + " ch" + ch);
                    }
                    // (axis, bend) == (axis + pi, -bend): compare the swing vector
                    double wa = want.get(PoseClip.BEND_AXIS).getAsDouble(), wb = want.get(PoseClip.BEND).getAsDouble();
                    assertEquals(wb * Math.cos(wa), v[PoseClip.BEND] * Math.cos(v[PoseClip.BEND_AXIS]), TOLERANCE, at);
                    assertEquals(wb * Math.sin(wa), v[PoseClip.BEND] * Math.sin(v[PoseClip.BEND_AXIS]), TOLERANCE, at);
                    compared++;
                }
            }
        }
        assertTrue(compared > 100, "compared " + compared);
    }

    @Test
    void rifleSetMatchesBedrockEvaluator() throws IOException {
        matches("rifle_default.glb", "rifle_default.golden.json");
    }

    /** Keyed + bare, limb + torso bends; hold + loop clips; rifle walk chest keys: opposite swing forms. */
    @Test
    void bendsMatchBedrockEvaluator() throws IOException {
        matches("bends.glb", "bends.golden.json");
    }

    @Test
    void oneShotFadesBackToIncomingAfterItsLastFrame() throws IOException {
        PoseClip c = PoseClip.read(resource("bends.glb")).get("bent");
        assertFalse(c.looped);
        double[] v = {0, 0, 0, 1.0, 0, 0, 0, 0};
        c.applyAt(PoseClip.RIGHT_ITEM, c.endTick, v);
        double at = v[3];
        v = new double[]{0, 0, 0, 1.0, 0, 0, 0, 0};
        c.applyAt(PoseClip.RIGHT_ITEM, c.stopTick, v);
        assertEquals(1.0, v[3], 1e-9);
        assertEquals(Math.toRadians(-29), at, TOLERANCE);
    }
}
