package com.paulorchard.islandcraft.wormsofarrakis;

import com.paulorchard.islandcraft.wormsofarrakis.camera.HearingChoice;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Prompt 22: where the player hears from. */
class Prompt22Test {
    private static final String EYES = "eyes", CAMERA = "camera";

    @Test
    void strikeCameraWithTheSwitchOnHearsFromTheEyes() {
        assertEquals(EYES, HearingChoice.listenerPosition(true, true, EYES, CAMERA));
    }

    @Test
    void otherwiseFromTheCamera() {
        assertEquals(CAMERA, HearingChoice.listenerPosition(false, true, EYES, CAMERA), "another camera");
        assertEquals(CAMERA, HearingChoice.listenerPosition(true, false, EYES, CAMERA), "switch off");
        assertEquals(CAMERA, HearingChoice.listenerPosition(true, true, null, CAMERA), "no player");
    }
}
