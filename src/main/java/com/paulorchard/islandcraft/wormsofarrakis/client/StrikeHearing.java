package com.paulorchard.islandcraft.wormsofarrakis.client;

import com.paulorchard.islandcraft.wormsofarrakis.WormsOfArrakis;
import com.paulorchard.islandcraft.wormsofarrakis.camera.DeathCamEntity;
import com.paulorchard.islandcraft.wormsofarrakis.camera.HearingChoice;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Prompt 22: while the client's camera entity is the mod's {@link DeathCamEntity}, the sound listener stands at the local player's eyes. The camera
 * entity is read every time, so nothing has to be switched back: any end of the strike camera ends this. Called by the two mixins; client only.
 */
public final class StrikeHearing {
    private StrikeHearing() {}

    /** For the two log lines only; what is heard never depends on it. */
    private static boolean logged;

    private static Vec3 choose(Camera camera) {
        LocalPlayer player = Minecraft.getInstance().player;
        return HearingChoice.listenerPosition(camera.entity() instanceof DeathCamEntity, ClientConfig.strikeCamHearFromPlayer(),
                player == null ? null : player.getEyePosition(), camera.position());
    }

    /** The listener position of this frame ({@code SoundEngine.updateSource}), with one log line when it moves to the player and one when it moves back. */
    public static Vec3 listenerPosition(Camera camera) {
        Vec3 position = choose(camera);
        boolean fromPlayer = position != camera.position();
        if (fromPlayer && !logged) {
            Entity cam = camera.entity();   // the entity, not camera.position(): on the first frame the render camera has not moved to it yet
            WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hearing: from the player (camera {} blocks away)", Math.round(cam.position().distanceTo(position)));
        } else if (!fromPlayer && logged) {
            logEnd("the view is no longer the strike camera, or the switch is off");
        }
        logged = fromPlayer;
        return position;
    }

    /** A sound that the game places round the camera (rain), moved to the same place round the listener. Unchanged unless hearing from the player. */
    public static BlockPos roundListener(BlockPos pos, Camera camera) {
        BlockPos ears = BlockPos.containing(choose(camera));
        return pos.offset(ears.subtract(BlockPos.containing(camera.position())));
    }

    /** The client has left a world. */
    public static void resetWorldState() {
        if (logged) logEnd("left the world");
        logged = false;
    }

    private static void logEnd(String why) {
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hearing: from the camera again ({})", why);
    }
}
