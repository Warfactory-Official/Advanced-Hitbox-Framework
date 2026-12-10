package com.wf.ahf.network;

import com.wf.ahf.Ahf;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Owner's head look off the view (free look), deg. */
public record StanceLookPacket(float yaw, float pitch) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<StanceLookPacket> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(Ahf.MOD_ID, "stance_look"));

    public static final StreamCodec<FriendlyByteBuf, StanceLookPacket> STREAM_CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeFloat(p.yaw);
                buf.writeFloat(p.pitch);
            },
            buf -> new StanceLookPacket(buf.readFloat(), buf.readFloat()));

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
