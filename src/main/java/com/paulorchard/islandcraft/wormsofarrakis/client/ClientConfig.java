package com.paulorchard.islandcraft.wormsofarrakis.client;

import net.neoforged.neoforge.common.ModConfigSpec;

/** Prompt 22: the client settings (islandcraft_wormsofarrakis-client.toml). */
public final class ClientConfig {
    private ClientConfig() {}

    private static final ModConfigSpec.Builder B = new ModConfigSpec.Builder();
    private static final ModConfigSpec.BooleanValue STRIKE_CAM_HEAR_FROM_PLAYER = B
            .comment("While the strike camera has the view, hear from your own player's position instead of the camera's (left and right still follow the screen).")
            .define("StrikeCamHearFromPlayer", true);
    public static final ModConfigSpec SPEC = B.build();

    /** The switch; the default while the config is not loaded. */
    public static boolean strikeCamHearFromPlayer() {
        return SPEC.isLoaded() ? STRIKE_CAM_HEAR_FROM_PLAYER.get() : STRIKE_CAM_HEAR_FROM_PLAYER.getDefault();
    }
}
