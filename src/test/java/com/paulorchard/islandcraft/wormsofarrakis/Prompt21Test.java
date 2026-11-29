package com.paulorchard.islandcraft.wormsofarrakis;

import static org.junit.jupiter.api.Assertions.*;

import com.paulorchard.islandcraft.wormsofarrakis.hunt.AggroEngine;
import com.paulorchard.islandcraft.wormsofarrakis.hunt.AggroEngine.PlayerState;
import com.paulorchard.islandcraft.wormsofarrakis.hunt.EndWhy;
import com.paulorchard.islandcraft.wormsofarrakis.hunt.HuntConfig;
import com.paulorchard.islandcraft.wormsofarrakis.hunt.HuntEvent;
import com.paulorchard.islandcraft.wormsofarrakis.hunt.HuntManager;
import com.paulorchard.islandcraft.wormsofarrakis.hunt.SizeTable;
import com.paulorchard.islandcraft.wormsofarrakis.hunt.SwallowRules;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Prompt 21: no kill after a world change. The end reason comes from the server's running state, and the engine-free state is reset between servers. No Minecraft type is used. */
class Prompt21Test {
    static final UUID A = new UUID(0, 1);

    static PlayerState player() { return new PlayerState(A, "a", "overworld", 0, 65, 0, true, false, false, false, false, false, false, true, true); }

    static final HuntManager.Env WORLD = new HuntManager.Env() {
        @Override public List<PlayerState> players() { return List.of(player()); }
        @Override public int depth(UUID id) { return 10; }
    };

    /** A "server": its running flag, and the reason each event of the manager ended with. */
    static final class Server implements HuntManager.Listener {
        boolean running = true;
        final List<SwallowRules.End> ends = new ArrayList<>();
        @Override public void onStrike(HuntEvent e) {}
        @Override public void onEnd(HuntEvent e, HuntEvent.EndReason r) { ends.add(EndWhy.of(r, running)); }
    }

    static HuntManager manager(Server s) { return new HuntManager(new HuntConfig(), s, (e, v, w, size) -> {}); }

    static HuntEvent strike(HuntManager m) {
        m.tick(0.05, WORLD);
        assertEquals(HuntManager.TriggerResult.STARTED, m.forceTrigger(A, SizeTable.Size.SMALL, WORLD));
        HuntEvent e = m.eventOf(A);
        for (int i = 0; i < 2000 && e.phase() != HuntEvent.Phase.STRIKE; i++) m.tick(0.05, WORLD);
        assertEquals(HuntEvent.Phase.STRIKE, e.phase());
        return e;
    }

    @Test
    void afterAStopAndAStartAFinishedStrikeKillsTheSwallowedPlayer() {
        Server s = new Server();
        HuntManager m = manager(s);
        strike(m);
        s.running = false;   // the first server stops during the strike
        m.stop(null);
        m.reset();
        s.running = true;    // the second server of the same process
        strike(m).finishStrike();
        m.tick(0.05, WORLD);   // the event sees the finished move on its next tick
        assertEquals(List.of(SwallowRules.End.SERVER_STOP, SwallowRules.End.STRIKE_END), s.ends);
        assertEquals(SwallowRules.Action.KILL, SwallowRules.actionFor(SwallowRules.State.SWALLOWED, s.ends.get(1), false));
    }

    @Test
    void aRealServerStopStillReleasesAlive() {
        for (HuntEvent.EndReason r : HuntEvent.EndReason.values()) {
            assertEquals(SwallowRules.End.SERVER_STOP, EndWhy.of(r, false), r.name());
            assertNotEquals(SwallowRules.End.SERVER_STOP, EndWhy.of(r, true), r.name());
            assertEquals(SwallowRules.Action.RELEASE, SwallowRules.actionFor(SwallowRules.State.SWALLOWED, EndWhy.of(r, false), false), r.name());
        }
    }

    @Test
    void theAggroOfALogOffInAnEventDoesNotComeBackInTheNextWorld() {
        HuntManager m = manager(new Server());
        strike(m);
        m.logoff(A);   // quitting to the title screen in the middle of an event
        assertTrue(m.aggro().hasPendingLogin(A));
        m.reset();
        m.login(A);
        assertEquals(0, m.aggro().getAggro(A));
        assertFalse(m.aggro().hasPendingLogin(A));
    }

    @Test
    void eventsListsIgnoreMarksScoresAndCountsAreForgotten() {
        HuntManager m = manager(new Server());
        strike(m);
        m.toggleIgnore(new UUID(0, 2));
        m.aggro().setAggro(new UUID(0, 3), 50);
        m.reset();
        assertTrue(m.events().isEmpty());
        assertFalse(m.inEvent(A));
        assertTrue(m.ignoredSet().isEmpty());
        assertTrue(m.lastStatesView().isEmpty());
        assertEquals(0, m.tickNo());
        assertEquals(0, m.aggro().getAggro(new UUID(0, 3)));
        assertEquals(1, strike(m).id, "event numbers start again, as after a restart");
    }

    @Test
    void whatWasRegisteredAtLoadTimeSurvivesTheReset() {
        HuntManager m = manager(new Server());
        m.aggro().registerSource(new AggroEngine.AggroSource("extra", t -> 1.0, t -> true));
        m.aggro().registerEffectMultiplier("mod:shield", 10);
        m.aggro().setEffectProbe((u, e) -> true);
        m.reset();
        assertEquals(List.of(AggroEngine.SOURCE_MOVE, "extra"), m.aggro().sourceIds());
        assertEquals(10.0, m.aggro().effectFactor(A));
    }
}
