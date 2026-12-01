package com.paulorchard.islandcraft.wormsofarrakis.camera;

/** Prompt 22: where the player hears from. Engine-free. */
public final class HearingChoice {
    private HearingChoice() {}

    /** The player's eyes when the camera is the strike camera, the switch is on and there is a player; else the camera's own position. */
    public static <P> P listenerPosition(boolean strikeCamera, boolean switchOn, P playerEyes, P camera) {
        return strikeCamera && switchOn && playerEyes != null ? playerEyes : camera;
    }
}
