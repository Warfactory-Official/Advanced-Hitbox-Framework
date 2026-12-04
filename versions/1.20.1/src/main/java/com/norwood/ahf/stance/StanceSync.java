package com.norwood.ahf.stance;

import com.norwood.ahf.network.AhfNetwork;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

/**
 * Delta sync: {@code dirty} fields + body yaw + stamp; the client merges instead of replacing. 1.20.1: own
 * {@link StanceSyncPacket} in place of NeoForge attachment sync; initial syncs from {@link StanceEvents}.
 */
final class StanceSync {

    static final StanceSync INSTANCE = new StanceSync();

    // Every delta goes to the owner too, yaw and walk included. Its live client ignores them (it predicts its own body
    // yaw and walks its own legs), but a Flashback recording is made from the owner's packets: without them a replay
    // has no body yaw to show, and the recorded player turns, crouches and peeks relative to a guess.

    void write(FriendlyByteBuf buf, StanceState s, boolean initialSync) {
        s.write(buf, initialSync ? StanceState.ALL : s.dirty);
    }

    StanceState read(Player holder, StanceState.Update u, @Nullable StanceState previous) {
        if (previous == null) {
            StanceState s = new StanceState();
            s.apply(u);
            s.bodyYawO = s.bodyYaw;
            s.lean = s.leanO = s.effective().leans() ? s.leanTarget : 0.0F;
            s.settleShoulder();
            s.height = s.heightO = s.effectiveLevel();
            s.sideAmount = s.sideAmountO = s.effectiveSide();
            return s;
        }
        if (holder.isLocalPlayer()) {
            // A delta of yaw / walk alone is only ever sent to an owner by a server that syncs it fully.
            previous.fullFeed |= (u.mask & (StanceState.TARGETS | StanceState.LOCKS)) == 0;
        }
        if (Replay.ownerPredicts(holder, previous)) {
            previous.mergeOwner(u);
        } else {
            previous.enqueue(u);
        }
        return previous;
    }

    /** {@code syncData}: holder and its trackers. */
    static void sync(ServerPlayer holder, StanceState s) {
        StanceSyncPacket packet = new StanceSyncPacket(holder.getId(), s, false);
        AhfNetwork.sendToPlayer(holder, packet);
        AhfNetwork.sendToTracking(holder, packet);
    }

    /** Initial sync of {@code holder}'s existing state to {@code to}. */
    static void syncInitial(Player holder, ServerPlayer to) {
        StanceState s = AhfStance.get(holder);
        if (s != null) {
            AhfNetwork.sendToPlayer(to, new StanceSyncPacket(holder.getId(), s, true));
        }
    }

    static void receive(Player holder, StanceState.Update u) {
        ((StanceHolder) holder).ahf$setStance(INSTANCE.read(holder, u, AhfStance.get(holder)));
    }
}
