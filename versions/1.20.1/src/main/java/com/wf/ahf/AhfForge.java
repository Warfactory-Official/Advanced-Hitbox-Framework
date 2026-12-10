package com.wf.ahf;

import com.wf.ahf.client.AhfClientConfig;
import com.wf.ahf.client.AhfKeybinds;
import com.wf.ahf.compat.tacz.TaczCompat;
import com.wf.ahf.compat.tacz.TaczGunState;
import com.wf.ahf.config.AhfConfig;
import com.wf.ahf.config.AhfConfigSpec;
import com.wf.ahf.hook.AhfHooks;
import com.wf.ahf.network.AhfNetwork;
import com.wf.ahf.pose.GunPoses;
import com.wf.ahf.pose.PoseLibrary;
import com.wf.ahf.rig.RigSpecIO;
import com.wf.ahf.rig.RigTuning;
import com.wf.ahf.stance.AhfStance;
import com.wf.ahf.stance.AhfStances;
import com.wf.ahf.stance.PostureStance;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.server.ServerLifecycleHooks;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

@Mod(Ahf.MOD_ID)
public final class AhfForge {

    public AhfForge(FMLJavaModLoadingContext context) {
        IEventBus modBus = context.getModEventBus();
        context.registerConfig(ModConfig.Type.COMMON, AhfConfigSpec.SPEC);
        modBus.addListener(AhfForge::onConfig);
        AhfNetwork.register();
        try (InputStream in = AhfForge.class.getResourceAsStream("/assets/ahf/animations/unarmed.glb")) {
            PoseLibrary.register(GunPoses.UNARMED, in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        AhfStances.register(PostureStance.UPRIGHT);
        AhfStances.register(PostureStance.LYING);
        AhfHooks.addGunAimProgress(0, e -> e instanceof Player p ? AhfStance.adsProgress(p) : Double.NaN);
        if (TaczCompat.isLoaded()) {
            AhfHooks.addHeldGun(TaczCompat::isHeldGun);
            AhfHooks.addGunAimProgress(-1, TaczGunState::aimingProgress);
        }

        if (FMLEnvironment.dist == Dist.CLIENT) {
            modBus.addListener(AhfKeybinds::onRegisterKeyMappings);
            context.registerConfig(ModConfig.Type.CLIENT, AhfClientConfig.SPEC);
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
