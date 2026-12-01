package com.paulorchard.islandcraft.wormsofarrakis.test.client;

import com.paulorchard.islandcraft.wormsofarrakis.WormsOfArrakis;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;

/**
 * Prompt 21: THE one place where the client side forgets the state of a world, when it leaves a world or a server. (LightClient also drops its worms on its own while no level is open.)
 * A later client feature that keeps state of one world adds its reset here.
 */
@EventBusSubscriber(modid = WormsOfArrakis.MOD_ID, value = Dist.CLIENT)
public final class ClientStateReset {
    private ClientStateReset() {}

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        FxClient.resetWorldState();
        TestWormRenderer.resetWorldState();
        com.paulorchard.islandcraft.wormsofarrakis.client.StrikeHearing.resetWorldState();
    }
}
