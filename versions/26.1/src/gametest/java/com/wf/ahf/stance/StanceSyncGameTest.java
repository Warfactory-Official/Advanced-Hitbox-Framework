package com.wf.ahf.stance;

import com.mojang.authlib.GameProfile;
import com.wf.ahf.gametest.AhfGameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.common.util.FakePlayer;

import java.util.UUID;

public class StanceSyncGameTest {

    @AhfGameTest
    public void fakePlayersAreNeverSent(GameTestHelper helper) {
        FakePlayer owner = new FakePlayer(helper.getLevel(), new GameProfile(UUID.randomUUID(), "ahf_owner"));
        helper.assertFalse(new StanceSync().sendToPlayer(owner, owner), "FakePlayer has no connection channel");
        helper.succeed();
    }
}
