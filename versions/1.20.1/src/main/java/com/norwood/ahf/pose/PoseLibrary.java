package com.norwood.ahf.pose;

import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Animation GLBs as rig data, both sides: gun-hold poses read by {@code HumanoidRig} and the render.
 * Sets registered once (mod construction / setup).
 */
public final class PoseLibrary {

    private static final Map<ResourceLocation, Map<String, PoseClip>> SETS = new ConcurrentHashMap<>();

    private PoseLibrary() {
    }

    /** Every animation of an AHF animation GLB; duplicate id => error. */
    public static void register(ResourceLocation id, InputStream glb) throws IOException {
        Map<String, PoseClip> clips = Map.copyOf(PoseClip.read(glb));
        if (SETS.putIfAbsent(id, clips) != null) {
            throw new IllegalStateException("pose set " + id + " registered twice");
        }
    }

    public static boolean has(ResourceLocation id) {
        return SETS.containsKey(id);
    }

    @Nullable
    public static PoseClip clip(ResourceLocation set, String name) {
        Map<String, PoseClip> clips = SETS.get(set);
        return clips == null ? null : clips.get(name);
    }
}
