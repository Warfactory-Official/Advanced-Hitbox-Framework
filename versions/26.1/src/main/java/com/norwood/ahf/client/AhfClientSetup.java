package com.norwood.ahf.client;

import com.norwood.ahf.Ahf;
import com.norwood.ahf.client.body.BodyRenderer;
import com.norwood.ahf.client.compat.GemRenderArmorRig;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;

@EventBusSubscriber(modid = Ahf.MOD_ID, value = Dist.CLIENT)
public final class AhfClientSetup {

    private AhfClientSetup() {
    }

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        if (ModList.get().isLoaded("gemrender")) {
            GemRenderArmorRig.install();
        }
    }

    @SubscribeEvent
    public static void onReloadListeners(AddClientReloadListenersEvent event) {
        event.addListener(Identifier.fromNamespaceAndPath(Ahf.MOD_ID, "body"), BodyRenderer.RELOAD);
    }
}
