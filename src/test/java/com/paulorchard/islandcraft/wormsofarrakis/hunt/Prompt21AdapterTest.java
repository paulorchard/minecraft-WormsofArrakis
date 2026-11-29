package com.paulorchard.islandcraft.wormsofarrakis.hunt;

import static org.junit.jupiter.api.Assertions.*;

import com.paulorchard.islandcraft.wormsofarrakis.ServerStateReset;
import com.paulorchard.islandcraft.wormsofarrakis.camera.DeathCamManager;
import com.paulorchard.islandcraft.wormsofarrakis.path.WorldBase;
import com.paulorchard.islandcraft.wormsofarrakis.rumble.RumbleManager;
import java.lang.reflect.Field;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Prompt 21: the game-side objects that live as long as the process. The unit test run loads the mod, so these are the real instances; their collections are filled with placeholder entries
 * (only emptiness is looked at) and the one central reset must empty them. No server is started.
 */
class Prompt21AdapterTest {
    static Object field(Object o, String name) throws ReflectiveOperationException {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static void fill(Object o, String... names) throws ReflectiveOperationException {
        for (String n : names) {
            Object c = field(o, n);
            if (c instanceof Map m) m.put(new UUID(1, 1), null);
            else ((Collection) c).add(null);
        }
    }

    static void assertEmpty(Object o, String... names) throws ReflectiveOperationException {
        for (String n : names) {
            Object c = field(o, n);
            assertTrue(c instanceof Map<?, ?> m ? m.isEmpty() : ((Collection<?>) c).isEmpty(), o.getClass().getSimpleName() + "." + n);
        }
    }

    static final String[] ADAPTER = {"online", "surface", "levelOf", "freezes", "extra", "particleReqs", "roarQueue", "rumbles", "attackRuns"};

    @Test
    void theAdapterAndItsListsAreEmptied() throws ReflectiveOperationException {
        HuntAdapter a = HuntAdapter.instance();
        fill(a, ADAPTER);
        ServerStateReset.reset();
        assertEmpty(a, ADAPTER);
        assertNull(field(a, "server"));
        assertFalse(a.manager().aggro().sourceIds().isEmpty());
    }

    @Test
    void theHeldAndSwallowedMarksAreForgotten() throws ReflectiveOperationException {
        GroupRunner g = HuntAdapter.instance().groups();
        fill(g, "groups", "memberOf");
        g.killed = 3;
        g.swallowed = 3;
        g.releasedAlive = 3;
        ServerStateReset.reset();
        assertEmpty(g, "groups", "memberOf");
        assertEquals(0, g.killed + g.swallowed + g.releasedAlive);
    }

    @Test
    void theStrikesAndTheirChunkTicketsAreForgotten() throws ReflectiveOperationException {
        StrikeRunner s = HuntAdapter.instance().strikes();
        fill(s, "scans", "runs", "forced");
        fill(s.tickets, "held");
        ServerStateReset.reset();
        assertEmpty(s, "scans", "runs", "forced");
        assertEmpty(s.tickets, "held");
    }

    @Test
    void theHazardForgetsItsWormsAndTheDebugDrawing() throws ReflectiveOperationException {
        HazardRunner h = HuntAdapter.instance().hazard();
        fill(h, "states", "debug");
        h.kills = 4;
        ServerStateReset.reset();
        assertEmpty(h, "states", "debug");
        assertEquals(0, h.kills);
    }

    @Test
    void theTwoPreviewsAreForgotten() throws ReflectiveOperationException {
        Object area = field(HuntAdapter.instance(), "areaPreview"), move = field(HuntAdapter.instance(), "cameraMovePreview");
        fill(area, "draws");
        fill(move, "runs");
        ServerStateReset.reset();
        assertEmpty(area, "draws");
        assertEmpty(move, "runs");
    }

    @Test
    void theDeathCamerasAndTheRumblesAreForgotten() throws ReflectiveOperationException {
        fill(DeathCamManager.instance(), "sessions");
        fill(RumbleManager.instance(), "cores", "players");
        ServerStateReset.reset();
        assertEmpty(DeathCamManager.instance(), "sessions");
        assertEmpty(RumbleManager.instance(), "cores", "players");
    }

    @Test
    void theBaseHeightSetByTheCommandGoesBackToTheSeaLevel() {
        WorldBase.mode = "y";
        WorldBase.fixedY = 120;
        ServerStateReset.reset();
        assertEquals("sea", WorldBase.mode);
        assertEquals(WorldBase.BASE_Y, WorldBase.fixedY);
    }
}
