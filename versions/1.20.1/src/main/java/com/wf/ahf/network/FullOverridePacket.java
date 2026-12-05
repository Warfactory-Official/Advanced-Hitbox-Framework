package com.wf.ahf.network;

import com.wf.ahf.config.AhfConfig;

/** Server's {@code fullOverride} setting; clients select clips by it ({@link AhfConfig#fullOverride}). */
public record FullOverridePacket(boolean on) {

    public void handleClient() {
        AhfConfig.setRemoteFullOverride(on);
    }
}
