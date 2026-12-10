package com.wf.ahf.network;

import com.wf.ahf.config.AhfConfig;
import com.wf.ahf.lagcomp.RttProbe;
import com.wf.ahf.stance.StanceLogic;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.HandlerThread;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class AhfNetwork {

    private AhfNetwork() {
    }

    public static void register(IEventBus modBus) {
        modBus.addListener(AhfNetwork::onRegisterPayloads);
    }

    private static void onRegisterPayloads(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("3");

        registrar.playToServer(
                PoseStreamPacket.TYPE,
                PoseStreamPacket.STREAM_CODEC,
                (packet, ctx) -> ctx.enqueueWork(() -> packet.handleServer(ctx.player() instanceof ServerPlayer sp ? sp : null))
        );

        registrar.playToClient(
                HitAuthorityPacket.TYPE,
                HitAuthorityPacket.STREAM_CODEC,
                (packet, ctx) -> ctx.enqueueWork(packet::handleClient)
        );

        registrar.playToClient(FullOverridePacket.TYPE, FullOverridePacket.STREAM_CODEC,
                (packet, ctx) -> ctx.enqueueWork(packet::handleClient));

        registrar.playToServer(StanceRollPacket.TYPE, StanceRollPacket.STREAM_CODEC,
                (packet, ctx) -> ctx.enqueueWork(() -> StanceLogic.handleRoll((ServerPlayer) ctx.player(), packet.dir())));
        registrar.playToServer(StanceLookPacket.TYPE, StanceLookPacket.STREAM_CODEC,
                (packet, ctx) -> ctx.enqueueWork(
                        () -> StanceLogic.handleLook((ServerPlayer) ctx.player(), packet.yaw(), packet.pitch())));
        registrar.playToServer(StanceIntentPacket.TYPE, StanceIntentPacket.STREAM_CODEC,
                (packet, ctx) -> ctx.enqueueWork(
                        () -> StanceLogic.handleIntent((ServerPlayer) ctx.player(), packet.seq(), packet.request())));

        PayloadRegistrar net = registrar.executesOn(HandlerThread.NETWORK);
        net.playToClient(RttPingPacket.TYPE, RttPingPacket.STREAM_CODEC,
                (packet, ctx) -> ctx.reply(new RttPongPacket(packet.seq())));
        net.playToServer(RttPongPacket.TYPE, RttPongPacket.STREAM_CODEC,
                (packet, ctx) -> RttProbe.onPong((ServerPlayer) ctx.player(), packet.seq(), System.nanoTime()));
    }

    public static void sendToServer(Object packet) {
        if (packet instanceof PoseStreamPacket p) {
            PacketDistributor.sendToServer(p);
        }
    }

    public static void sendToPlayer(ServerPlayer player, Object packet) {
        if (packet instanceof HitAuthorityPacket p) {
            PacketDistributor.sendToPlayer(player, p);
        }
    }

    /** Server settings clients act on: login, config reload. */
    public static void sendSettings(ServerPlayer player) {
        PacketDistributor.sendToPlayer(player, new HitAuthorityPacket(AhfConfig.useClientPose()));
        PacketDistributor.sendToPlayer(player, new FullOverridePacket(AhfConfig.fullOverride(false)));
    }
}
