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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Prompt 23: the shield aggro factor (maths with the cap, walking and sprinting, one-off adds, absent effect) and nokill reaching the event. No Minecraft type is used. */
class Prompt23Test {
    static final double DT = 0.05;
    static final UUID A = new UUID(0, 1);

    static PlayerState at(double x, boolean sprint) { return new PlayerState(A, "a", "overworld", x, 65, 0, true, sprint, false, false, false, false, false, true, true); }

    /** Walks 4 blocks per second (or sprints) for 20 ticks and returns the aggro gained. */
    static double gainOver(AggroEngine a, boolean sprint) {
        a.setAggro(A, 0);
        double x = 0;
        a.update(at(x, sprint), 0, DT, false);
        for (int i = 1; i <= 20; i++) { x += 4 * DT; a.update(at(x, sprint), i, DT, false); }
        return a.getAggro(A);
    }

    @Test
    void shieldIsThreeTimesForWalkingAndSprintingAndOneWhenAbsent() {
        HuntConfig c = new HuntConfig();
        assertEquals(3.0, c.shieldAggroMultiplier, "default 3");
        AggroEngine a = new AggroEngine(c);
        Set<String> active = new HashSet<>();
        a.setEffectProbe((id, e) -> active.contains(e));
        assertTrue(a.setShieldFactor(c.shieldAggroMultiplier));
        assertEquals(AggroEngine.SHIELD_EFFECT, "islandcraft_equipmentofarrakis:shield_up");
        for (boolean sprint : new boolean[]{false, true}) {
            double off = gainOver(a, sprint);
            assertTrue(off > 0);
            active.add(AggroEngine.SHIELD_EFFECT);
            assertEquals(3 * off, gainOver(a, sprint), 1e-9, "shield up: 3 times, sprint=" + sprint);
            active.clear();
            assertEquals(off, gainOver(a, sprint), 1e-9, "shield down: back to normal");
        }
        // Equipment not installed: the effect is never active, nothing changes
        assertEquals(1.0, a.effectFactor(A));
    }

    @Test
    void factorCombinesByProductIsCappedAndReregistersWithoutDuplicates() {
        HuntConfig c = new HuntConfig();
        AggroEngine a = new AggroEngine(c);
        Set<String> active = new HashSet<>(Set.of(AggroEngine.SHIELD_EFFECT));
        a.setEffectProbe((id, e) -> active.contains(e));
        a.setShieldFactor(3);
        assertEquals(3.0, a.effectFactor(A));
        a.registerEffectMultiplier("minecraft:speed", 4);
        active.add("minecraft:speed");
        assertEquals(12.0, a.effectFactor(A), "product with another effect");
        a.registerEffectMultiplier("minecraft:haste", 2);
        active.add("minecraft:haste");
        assertEquals(20.0, a.effectFactor(A), "24 capped at AggroMultiplierMax 20");
        c.aggroMultiplierMax = 10;
        assertEquals(10.0, a.effectFactor(A), "a lowered cap applies at once");
        // a config reload with another value replaces the registration, one entry only
        assertFalse(a.setShieldFactor(3), "same value: no change");
        assertTrue(a.setShieldFactor(1));
        assertEquals(1, a.effectMultipliers().keySet().stream().filter(AggroEngine.SHIELD_EFFECT::equals).count());
        active.remove("minecraft:speed"); active.remove("minecraft:haste");
        assertEquals(1.0, a.effectFactor(A), "factor 1 = no change");
        assertTrue(a.setShieldFactor(20));
        assertEquals(10.0, a.effectFactor(A), "factor 20, cap now 10");
        c.aggroMultiplierMax = 20;
        assertEquals(20.0, a.effectFactor(A));
        // one-off adds are never multiplied; reset() keeps the registration
        a.setAggro(A, 0);
        a.addAggro(A, 10, "cmd");
        assertEquals(10.0, a.getAggro(A), 1e-9);
        a.reset();
        assertEquals(20.0, a.effectFactor(A), "registration survives a world change");
    }

    static final HuntManager.Env WORLD = new HuntManager.Env() {
        @Override public List<PlayerState> players() { return List.of(at(0, false)); }
        @Override public int depth(UUID id) { return 10; }
    };

    static final class Server implements HuntManager.Listener {
        final List<Boolean> noKillAtStart = new ArrayList<>();
        final List<SwallowRules.End> ends = new ArrayList<>();
        @Override public void onStart(HuntEvent e, PlayerState t) { noKillAtStart.add(e.noKill()); }
        @Override public void onStrike(HuntEvent e) {}
        @Override public void onEnd(HuntEvent e, HuntEvent.EndReason r) { ends.add(EndWhy.of(r, true)); }
    }

    @Test
    void noKillIsOnTheEventFromTheStartAndReleasesAtTheStrikeEnd() {
        for (boolean nokill : new boolean[]{false, true}) {
            Server s = new Server();
            HuntManager m = new HuntManager(new HuntConfig(), s, (e, v, w, size) -> {});
            m.tick(DT, WORLD);
            assertEquals(HuntManager.TriggerResult.STARTED, m.forceTrigger(A, SizeTable.Size.SMALL, WORLD, nokill));
            assertEquals(List.of(nokill), s.noKillAtStart, "set before the start listener, so before any strike");
            HuntEvent e = m.eventOf(A);
            assertEquals(nokill, e.noKill());
            for (int i = 0; i < 2000 && e.phase() != HuntEvent.Phase.STRIKE; i++) m.tick(DT, WORLD);
            e.finishStrike();
            m.tick(DT, WORLD);
            SwallowRules.Action act = SwallowRules.actionFor(SwallowRules.State.SWALLOWED, s.ends.get(0), e.noKill());
            assertEquals(nokill ? SwallowRules.Action.RELEASE : SwallowRules.Action.KILL, act, "nokill=" + nokill);
        }
        // the old overload (no nokill) still kills
        HuntManager m = new HuntManager(new HuntConfig(), new Server(), (e, v, w, size) -> {});
        m.tick(DT, WORLD);
        m.forceTrigger(A, SizeTable.Size.SMALL, WORLD);
        assertFalse(m.eventOf(A).noKill());
    }
}
