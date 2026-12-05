package com.wf.ahf.network;

import com.wf.ahf.Ahf;
import com.wf.ahf.config.AhfConfig;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Server's {@code fullOverride} setting; clients select clips by it ({@link AhfConfig#fullOverride}). */
public record FullOverridePacket(boolean on) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<FullOverridePacket> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(Ahf.MOD_ID, "full_override"));

    public static final StreamCodec<FriendlyByteBuf, FullOverridePacket> STREAM_CODEC =
            StreamCodec.of((buf, p) -> buf.writeBoolean(p.on), buf -> new FullOverridePacket(buf.readBoolean()));

    public void handleClient() {
        AhfConfig.setRemoteFullOverride(on);
    }

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
