package com.wf.ahf.client;

import com.wf.ahf.client.body.FirstPersonBody;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.ModConfigSpec;

public final class AhfClientConfig {

    public static final ModConfigSpec SPEC;
    private static final ModConfigSpec.BooleanValue FIRST_PERSON_BODY;
    private static final ModConfigSpec.BooleanValue FULL_OVERRIDE_FIRST_PERSON;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        b.push("render");
        FIRST_PERSON_BODY = b.comment("First person: own body drawn (head, arms, held items hidden).")
                .define("firstPersonBody", FirstPersonBody.enabled);
        FULL_OVERRIDE_FIRST_PERSON = b.comment("First person: own body drawn without a gun too; real arms hold vanilla",
                        "first-person items. Independent of the server's rig.fullOverride (third-person unarmed set).")
                .define("fullOverrideFirstPerson", FirstPersonBody.unarmed);
        b.pop();
        SPEC = b.build();
    }

    private AhfClientConfig() {
    }

    public static void onConfig(ModConfigEvent event) {
        if (event.getConfig().getSpec() == SPEC && !(event instanceof ModConfigEvent.Unloading)) {
            FirstPersonBody.enabled = FIRST_PERSON_BODY.get();
            FirstPersonBody.unarmed = FULL_OVERRIDE_FIRST_PERSON.get();
        }
    }
}
