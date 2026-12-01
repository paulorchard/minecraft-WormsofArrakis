# Report — Prompt 22 Worms of Arrakis: hear from the player during the strike camera
Status: done (built, tested, deployed; the hearing itself is for the owner's ears)   Commit / tag: tag `hearing-1` (the commit that holds this report)

## What was built
- While the client's camera entity is a `DeathCamEntity`, the sound listener stands at the local player's eyes. Forward and up stay the camera's, so left and right match the screen. The render camera is not touched.
- The camera entity is read every time (`camera.entity()`), so any end of the strike camera ends it. No behaviour depends on stored state.
- `camera/HearingChoice` (engine-free, tested): the choice of listener position.
- `client/StrikeHearing`: reads the game and writes the two log lines. Its one flag only stops the lines repeating; it is cleared in `ClientStateReset`.
- `mixin/SoundEngineMixin`: changes the position in `SoundEngine.updateSource`.
- `mixin/WeatherEffectRendererMixin`: moves the rain sound with the listener (not asked for by name, see answer 3).
- Client config `islandcraft_wormsofarrakis-client.toml`: `StrikeCamHearFromPlayer`, default true, with name and tooltip in the Mods menu screen.
- This is the repo's first mixin: `islandcraft_wormsofarrakis.mixins.json` (both under `"client"`) and a `[[mixins]]` entry in `neoforge.mods.toml`.
- No packet, no server change, no change to sound sheets, volumes, pitches, timings, ranges, camera path or kill rules.

## Confirmed
Tested:
- 421 tests pass, 0 fail (2 new, `Prompt22Test`).
- One dedicated-server start with `pause-when-empty-seconds=-1`: it reached `Done`, ran, and stopped cleanly. Its log has no missing-class, wrong-dist or mixin error, and no `hearing:` or config-screen line. `server.properties` is restored.
- One dev-client run joined that server. A plain camera preview (`camera preview medium`) gave, in the client log:
  - `[WormsOfArrakis] hearing: from the player (camera 167 blocks away)`
  - 12 s later: `[WormsOfArrakis] hearing: from the camera again (the view is no longer the strike camera, or the switch is off)`
- The client wrote the client toml with `StrikeCamHearFromPlayer = true`.
- The rain mixin loaded with the client without an injection error (the config requires every injection). It was not exercised in rain.

Read from the patched 26.1.2.129 sources:
- `SoundEngine.updateSource` builds the listener transform from `camera.position()`, forward and up. Its one caller is `Minecraft`, each frame.
- A positional sound uses OpenAL linear distance, max distance = `max(volume, 1) x attenuation distance`, reference distance 0 (`SoundEngine.play`, `Channel.linearAttenuation`).
- `handleSetCamera` only calls `setCameraEntity`; no sound is stopped there.

## Inferred
- That the sounds now carry on to the ear without a drop. Nothing was heard or measured; hearing cannot be tested without ears.
- That the rain sound stays audible during the camera in a rainy biome.
- That the Mods menu screen shows the new switch with its name (the keys follow the pattern of the existing ones; the screen was not opened).
- The effect of the cues listed in answer 3 on what the owner notices.

## Answers to the prompt's questions
**1. Was the cause as described?** Yes, as read from the code. Nothing stops sounds at the switch; the listener is the main camera; attenuation is linear and silent at the range and beyond. The framing start-up lines give camera distances of 9.5 to 92.2 blocks. The drop itself was still not measured in game.

**2. Event, hook or mixin, and why; what else reads the listener transform.** A mixin. NeoForge 26.1.2.129 has no event or hook on the listener transform: its sound events cover playing a sound, the sound source and the engine load, and `updateSource` is unpatched. `ViewportEvent` changes the render camera, which is not wanted. The mixin is a MixinExtras `@ModifyExpressionValue` (bundled with NeoForge) on the `camera.position()` call inside `updateSource`.

`getListenerTransform` has one reader in Minecraft and NeoForge: `SubtitleOverlay`. It uses the position to decide which subtitles are audible and forward/right for the arrows. That is right with the change: subtitles match what is heard, and the arrows match the screen. Other installed mods were not searched.

**3. The three "check these too" points.**

*(a) Client code that uses the main camera position for a sound.*
| Where | What it decides | Done |
|---|---|---|
| `WeatherEffectRenderer.tickRainParticles` | places the rain sound (range 16) round the camera | **changed**: with the listener at the player, rain would have gone silent at the switch. The sound moves with the listener; the drops stay round the camera |
| `ClientLevel.playSound` | `distanceDelay` (a delay above 10 blocks, from the camera) | not changed: timing only. The mod's cues pass `false` |
| `LevelEventHandler.globalLevelEvent` | wither spawn, end portal opening, dragon death are placed 2 blocks from the camera | not changed: one that happens **during** a strike camera may not be heard (the small ones have range 16). Nothing already playing is cut |
| `DirectionalSoundInstance` (End flash) | position 10 blocks from the camera, no attenuation | not changed: only its direction would be off, in the End |
| `FireworkParticles` | near or far sound variant by camera distance | not changed |
| `Minecraft.getSituationalMusic` | which background music, from the biome at the camera | not changed: not positional |

Ambient and block sounds from `animateTick` are placed round the player, not the camera.

*(b) Does anything stop sounds at death or Respawn?*
- At death: no. The death screen is not a pause screen, and nothing calls `soundManager.stop()`.
- Respawn in the same dimension: no.
- Respawn that changes dimension (died elsewhere than the respawn point): yes. `handleRespawn` calls `setLevel`, and `updateLevelInEngines` calls `soundManager.stop()`. Vanilla behaviour, not changed.
- Sounds bound to the old player entity stop when it is removed. Vanilla behaviour, not changed.

*(c) Is any cue still due when the worm is removed?* **Yes, for crash and engulf. This could not be confirmed.** With `loop=off` the client clock stops at `playTime - 0.000001` (`MoveFactory.tau`), so a cue later than the run time never plays; the worm is removed 0.5 s later. Crest and emerge have none at any size.

| Move | Size | Run time (s) | Last cue (s) | Cue plays never heard |
|---|---|---|---|---|
| crash | small | 7.73 | 8.22 | 11 |
| crash | medium | 11.84 | 12.29 | 7 |
| crash | large | 19.62 | 19.98 | 6 |
| crash | huge | 27.13 | 27.43 | 4 |
| engulf | small | 5.14 | 8.09 | 23 |
| engulf | medium | 7.38 | 9.60 | 16 |
| engulf | large | 11.91 | 12.86 | 7 |
| engulf | huge | 16.33 | 16.23 | 0 |

The rows affected are tail-end ones: re-entry sand collapse and gravel, fall rushing sand, rise bone creak and sand streaming. Not changed: it is not caused by the switch or by this prompt, no playing sound is stopped, and the fix is a timing change, which the prompt rules out.

## Numbers
- Tests: 421 pass, 0 fail.
- Camera distance by the framing start-up lines: 9.48 to 92.15 blocks.
- Jar deployed: `IslandCraft-WormsOfArrakis-0.1.0.jar`, 714,233 bytes, in ArrakisTest01 `mods` (the old one removed first; other mods untouched; no GeckoMesh).

## Surprises, problems, deviations from the prompt
- The second mixin (rain) goes beyond the listener hook. The prompt allowed changes where sounds are cut at the switch.
- The cue finding in answer 3c contradicts what the prompt expected.
- The first preview tried in the dev run (`camera preview medium crest`) was refused because the player was not on sand. The plain preview was used. Its 167 blocks is that preview in the dev world (it centred at y 106 with the player near y -50), not a strike distance.
- The dev client was ended by stopping its process after the server stop, so no log-off line from it was looked at.
- A real strike, a death, Respawn and a nokill strike were not run with a client.

## How the owner can see it
Log lines (client `latest.log`), once per switch and once at the end:
- `[WormsOfArrakis] hearing: from the player (camera <n> blocks away)`
- `[WormsOfArrakis] hearing: from the camera again (...)`

The switch: Mods menu, Worms of Arrakis, Config, client settings, "Strike camera: hear from the player". It takes effect without a restart (it is read every frame). With it off, no `hearing:` line appears.

You listen:
1. Let a medium worm take you: the sounds carry on through the camera switch without a drop.
2. Turn `StrikeCamHearFromPlayer` off and repeat: they fall away as before.
3. A large or huge worm with the switch on: the roar and the sand are still there during the camera.
4. While the camera sweeps, a sound to the left on screen is on the left in your ears.
5. After Respawn, and after a nokill strike, sounds come from the right places again.
6. If you can, in rain (a biome that has rain): the rain is still heard during a camera preview.

## Suggested next steps (your view)
- Do the listen list, with the switch both ways.
- Decide about the unheard crash and engulf cues (answer 3c). The small and medium engulf lose the most. If you want them, a small prompt could let the effect player finish its sound cues after the worm's run, or the sheet times could be fitted to the run.

## Owner observations (human)
(leave this section empty; the owner fills it in; never overwrite or edit it)
