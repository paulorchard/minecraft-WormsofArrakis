package com.paulorchard.islandcraft.wormsofarrakis;

import com.paulorchard.islandcraft.wormsofarrakis.camera.DeathCamManager;
import com.paulorchard.islandcraft.wormsofarrakis.hunt.HuntAdapter;
import com.paulorchard.islandcraft.wormsofarrakis.path.WorldBase;
import com.paulorchard.islandcraft.wormsofarrakis.rumble.RumbleManager;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

/**
 * Prompt 21: THE one place where the state of a world is reset on the server side. The managers of this mod live as long as the Java process, and a client starts a new server for every world it
 * opens, so everything that belongs to one server is forgotten here. A later feature that keeps such state adds its reset to {@link #reset()}. State that mods register at load time stays.
 * (The client side has its own: {@code test.client.ClientStateReset}.)
 *
 * <p>Twice on purpose: after a server has stopped (so no old level, player or server stays in memory; this event comes also after a crash, when ServerStoppingEvent does not), and before a new one
 * starts, ahead of every other listener of the starting event.
 */
public final class ServerStateReset {
    private static final ServerStateReset INSTANCE = new ServerStateReset();

    private ServerStateReset() {}

    static void init() { NeoForge.EVENT_BUS.register(INSTANCE); }

    public static void reset() {
        if (HuntAdapter.instance() != null) HuntAdapter.instance().resetServerState();
        DeathCamManager.instance().resetServerState();
        RumbleManager.instance().resetServerState();
        WorldBase.reset();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onStarting(ServerStartingEvent e) { reset(); }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onStopped(ServerStoppedEvent e) {
        reset();
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] reset: server stopped: the state of this world is forgotten (events, aggro, marks, cameras, rumbles)");
    }
}
