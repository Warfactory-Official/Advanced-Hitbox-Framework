package com.wf.ahf.client;

import com.wf.ahf.Ahf;
import com.wf.ahf.client.body.BodyRenderer;
import com.wf.ahf.client.compat.GemRenderArmorRig;
import com.wf.ahf.client.compat.PlayerAnimBends;
import com.wf.ahf.client.compat.PlayerAnimSampler;
import com.wf.gemrender.direct.EntityAppearances;
import net.minecraft.client.model.PlayerModel;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;

@EventBusSubscriber(modid = Ahf.MOD_ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class AhfClientSetup {

    private AhfClientSetup() {
    }

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        if (ModList.get().isLoaded("playeranimator")) {
            event.enqueueWork(PlayerAnimSampler::register);
            event.enqueueWork(PlayerAnimBends::register);
        }
        GemRenderArmorRig.install();
        EntityAppearances.register(PlayerModel.class, BodyRenderer.APPEARANCE);
    }

    @SubscribeEvent
    public static void onReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener(BodyRenderer.RELOAD);
    }
}
