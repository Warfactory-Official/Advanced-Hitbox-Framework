package com.wf.ahf;

import com.wf.ahf.pose.GunPoses;
import com.wf.ahf.pose.PoseLibrary;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import com.wf.ahf.client.AhfClientConfig;
import com.wf.ahf.client.AhfKeybinds;
import com.wf.ahf.config.AhfConfig;
import com.wf.ahf.config.AhfConfigSpec;
import com.wf.ahf.hook.AhfHooks;
import com.wf.ahf.network.AhfNetwork;
import com.wf.ahf.rig.RigSpecIO;
import com.wf.ahf.rig.RigTuning;
import com.wf.ahf.stance.AhfStance;
import com.wf.ahf.stance.AhfStances;
import com.wf.ahf.stance.PostureStance;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

@Mod(Ahf.MOD_ID)
public final class AhfNeoForge {

    public AhfNeoForge(IEventBus modBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.COMMON, AhfConfigSpec.SPEC);
        modBus.addListener(AhfNeoForge::onConfig);
        AhfNetwork.register(modBus);
        AhfStance.ATTACHMENTS.register(modBus);
        try (InputStream in = AhfNeoForge.class.getResourceAsStream("/assets/ahf/animations/unarmed.glb")) {
            PoseLibrary.register(GunPoses.UNARMED, in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        AhfStances.register(PostureStance.UPRIGHT);
        AhfStances.register(PostureStance.LYING);
        AhfHooks.addGunAimProgress(0, e -> e instanceof Player p ? AhfStance.adsProgress(p) : Double.NaN);

        if (FMLEnvironment.dist == Dist.CLIENT) {
            modBus.addListener(AhfKeybinds::onRegisterKeyMappings);
            modContainer.registerConfig(ModConfig.Type.CLIENT, AhfClientConfig.SPEC);
            modBus.addListener(AhfClientConfig::onConfig);
        }
    }

    private static void onConfig(ModConfigEvent event) {
        if (event.getConfig().getSpec() != AhfConfigSpec.SPEC || event instanceof ModConfigEvent.Unloading) {
            return;
        }
        AhfConfigSpec.bind();
        RigTuning.ACTIVE = AhfConfig.hitboxDebug();
        RigTuning.seedEnvelope(AhfConfig.envelopeReachSnapshot());
        RigSpecIO.reload(FMLPaths.CONFIGDIR.get());
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            server.execute(() -> server.getPlayerList().getPlayers().forEach(AhfNetwork::sendSettings));
        }
    }
}
