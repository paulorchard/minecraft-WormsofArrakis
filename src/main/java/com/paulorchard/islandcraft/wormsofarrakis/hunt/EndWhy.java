package com.paulorchard.islandcraft.wormsofarrakis.hunt;

/**
 * Prompt 21: why the members of a group leave when their event ends, engine-free. It is read from whether the server is still running at that moment, never from a remembered flag: Minecraft
 * clears its running flag before it posts ServerStoppingEvent, so an end during a server stop gives SERVER_STOP and an end at any other time cannot.
 */
public final class EndWhy {
    private EndWhy() {}

    public static SwallowRules.End of(HuntEvent.EndReason reason, boolean serverRunning) {
        if (!serverRunning) return SwallowRules.End.SERVER_STOP;
        return switch (reason) {
            case DONE -> SwallowRules.End.STRIKE_END;
            case FIZZLED -> SwallowRules.End.FIZZLED;
            case STOPPED -> SwallowRules.End.STOPPED;
        };
    }
}
