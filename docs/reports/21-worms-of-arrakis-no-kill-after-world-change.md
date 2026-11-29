# Report — Prompt 21 Worms of Arrakis: no kill after world change
Status: done (fixed, tested and deployed; the world change inside one client process rests on the unit tests and the owner's check)   Commit / tag: reload-1

## What was built
- **The flag is gone.** `HuntAdapter.stopping` is deleted. `HuntAdapter.onEnd` passes `server != null && server.isRunning()` to `GroupRunner.finish`, and the new engine-free `hunt/EndWhy.of(reason, serverRunning)` gives `SERVER_STOP` only when the server is not running.
- **One place for per-world reset (server):** `ServerStateReset`. It runs on `ServerStoppedEvent` and again on `ServerStartingEvent` (highest priority, before any other listener). It calls `HuntAdapter.resetServerState()` (which resets `HuntManager`, `AggroEngine`, `GroupRunner`, `StrikeRunner` and its chunk tickets, `HazardRunner`, both previews and the adapter's own lists), `DeathCamManager.resetServerState()`, `RumbleManager.resetServerState()` and `WorldBase.reset()`. Log line: `reset: server stopped: the state of this world is forgotten (...)`.
- **One place for per-world reset (client):** `test/client/ClientStateReset`, on `ClientPlayerNetworkEvent.LoggingOut`: the effect players and puff tracker (`FxClient`) and the renderer's per-entity and per-column maps (`TestWormRenderer`).
- Removed: `RumbleManager.server` (set, never read, kept the old server in memory) and the unused `HuntAdapter.tremorCount`.
- No change to the strike, kill rules, `SwallowRules`, timings, aggro rules or config.

## Confirmed
**Read from the owner's log** (`latest.log` of 2026-11-29, copied before any change): `hunt: server stopping` at 16:56:12 for "Arrakis screenshots"; "New World" starting at 16:56:16 in the same process; `swallowed: SKDasmius by throat at t=2.78` at 16:58:27; `group: SKDasmius is released alive (SERVER_STOP)` and `group: event 1 ended DONE (SERVER_STOP): 0 killed, 1 released alive` at 16:58:32; the next server stop only at 16:59:03. (The stop line of the first world is stamped 16:56:12, the player leaving it 16:56:11.)

**Read from the code before the change:** `onServerStopping` set `stopping = true`; nothing set it back; the adapter is one static instance made in `init()`; `onEnd` passed the flag to `GroupRunner.finish`, which turned any reason into `SERVER_STOP`. The safety-time, log-off and dimension paths call `finishMember` directly and never read it.

**Read from the patched Minecraft sources jar (26.1.2.129):**
- `MinecraftServer.runServer` posts the stopping event (`handleServerStopping`) right after `while (this.running)` ends, so `isRunning()` is false during `ServerStoppingEvent`.
- After a crash of the server thread `ServerStoppingEvent` is not posted, but `handleServerStopped` is (in the `finally`). That is why the reset hangs on the stopped event and the starting event.
- A singleplayer quit calls `halt` from the owner's disconnect.

**Tested, unit tests:** 419 pass (407 before, 12 new).
- `Prompt21Test`: stop, reset, start, then a strike that ends DONE gives `STRIKE_END` and the action for a swallowed player is `KILL`; with the server not running every reason gives `SERVER_STOP` and `RELEASE`; the 99 kept for a log-off during an event does not come back; events, lists, ignore marks, scores and counters are forgotten; registered aggro sources and effect multipliers survive.
- `hunt/Prompt21AdapterTest` (the real instances, since the test run loads the mod; their collections are filled with placeholders and must be empty after the reset): adapter lists, held and swallowed marks, strikes and chunk tickets, hazard, both previews, death cameras and rumbles, the command's base height.

**Tested, dedicated-server smoke start** (`pause-when-empty-seconds=-1`, a fake player on a sand arena):
- A strike that finished on the running server: `group: event 1 ended DONE (STRIKE_END)`, and the kill was attempted. A fake player refuses damage and death, so the line reads `0 killed, 1 released alive` with `could not be killed`. That is the fake player, not the rule.
- `/stop` during a second strike with the player swallowed: `group: WormFake is released alive (SERVER_STOP)`, `event 2 ended STOPPED (SERVER_STOP)`, then the `reset: server stopped` line. No exception.

## Inferred (not verified)
- A real survival player dies after a world change. No client was started, and a dedicated server cannot run two worlds in one process. This rests on the unit tests and the owner's check.
- A dedicated server was not affected by the old bug, because stopping it ends the process.
- `HuntAdapter.onEnd` itself passing the running state is read from the code and exercised by the smoke start, not by a unit test (it needs a real `MinecraftServer`).
- The client reset (`ClientStateReset`) compiles and is in the jar; it was never run.
- That the other leftovers in the table below would have caused visible faults (from the code only; only the flag was seen in play).

## Answers to the prompt's questions
**1. Was the cause as described?** Yes, in every point, confirmed from the code and the log. One addition about stops: in singleplayer the owner's log-off comes **before** the server stops, so quitting to the title while swallowed takes the log-off path (kill), not the server-stop path. That behaviour is unchanged.

**2. Long-lived state.**

| What | Cleared or kept | Why |
|---|---|---|
| `HuntAdapter.stopping` | removed | **The fault seen:** no kill after the first world |
| `AggroEngine.pendingLogin` (99 for a log-off during an event) | cleared | **Fault by reading the code, not seen:** quit during an event, open any world, get 99 aggro |
| `AggroEngine` scores, last positions and dimensions, feeds, multipliers last seen | cleared | keyed by player UUID |
| `AggroEngine` sources, effect multipliers, effect probe | kept | registered at load time |
| `HuntManager` events, per-player lists, shallow-log times, last states, event number, tick number | cleared | per world; times are in ticks |
| `HuntManager` ignore set (`hunt ignore`) | cleared | **would have acted** in the next world: that player was never hunted |
| `HuntAdapter` online, surface, levelOf, server, particle requests | cleared | references to old players, levels and server |
| `HuntAdapter` freezes, attack rumbles, tremor rumble handles | cleared | normally already empty after a stop; not after a crash |
| `HuntAdapter` fake players (test) | cleared | **would have acted:** a fake player of the old level stayed in the hunt |
| `HuntAdapter` roar queue and roar clock | cleared | shots still due would play into the closed level |
| `HuntAdapter` sequence numbers, tick counter, particle and re-centre counts | cleared | counters of one server |
| `HuntAdapter` config, freeze hook, camera peak cache, sand block set, last size mode, one-time log flags | kept | config, registration, pure cache or log-once |
| `GroupRunner` groups, held and swallowed marks, counters | cleared | per world |
| `GroupRunner` disc listeners | kept | registration |
| `StrikeRunner` scans, runs, forced choices; `ChunkTickets` held | cleared | events and old levels; the tickets are never saved |
| `StrikeRunner` move plans, random, damage-type warning flag | kept | pure cache, log-once |
| `HazardRunner` armed worms, refused mobs, debug drawing, counters | cleared | old entities; the drawing **would have stayed on** in the next world |
| `HazardRunner` kill listeners, exemptions, camera test, the worm tick hook | kept | registrations |
| `AreaPreview`, `CameraMovePreview` runs | cleared | old levels and worms |
| `DeathCamManager` sessions, tick, counters | cleared | views are already restored while stopping |
| `RumbleManager` level cores, viewers, tick | cleared | already cleared while stopping, not after a crash |
| `RumbleManager.server` | removed | unused reference to the old server |
| `RumbleManager` fake block state ids; `SwallowGuard`; `TremorFx.camera` | kept | pure cache, no state, registration |
| `WorldBase` mode and fixed height (`base` command) | cleared | a saved position of one world |
| `TestFlags`, `FxFlags`, `LightFlags` | kept | viewer's debug switches, not tied to a world |
| Move, preset, head, anchor and model caches; config spec | kept | pure caches |
| Client `FxClient` effect players and puffs | cleared (also on level close, as before) | keyed by entity id |
| Client `FxClient` puff log clock | cleared | it used the old world's game time |
| Client `TestWormRenderer` per-entity maps and column heights | cleared | **would have acted** with `surface world`: heights of the old world |
| Client `LightClient` worms | kept as is | already dropped while no level is open |
| Client `ShingleStats`, `AutoTest`, renderer log-once strings | kept | statistics and log-once |

Only the flag was already causing a fault that was seen.

**3. Flag or server running state?** The server's running state (`MinecraftServer.isRunning()`). Minecraft clears it before it posts `ServerStoppingEvent` (read from the sources, and seen in the smoke start's `/stop`), so there is nothing to remember or to forget to reset, and `SERVER_STOP` cannot happen while the server runs. One edge: an event that ends in the last tick after `/stop` was given but before the stopping event also counts as a server stop, which is right.

## Numbers
- Tests: 419 pass, 0 fail (12 new).
- Smoke start: two events, one finished (`STRIKE_END`), one stopped by `/stop` (`SERVER_STOP`).
- Jar deployed: `IslandCraft-WormsOfArrakis-0.1.0.jar`, 708,298 bytes; the other mods are unchanged; no GeckoMesh.

## Surprises, problems, deviations from the prompt
- The first smoke start failed to bind port 25565 ("Address already in use"); nothing was listening when I looked afterwards. The rerun used port 25597 and `server.properties` was restored (port 25565, pause 60). The failed start left a crash report in `run-server/crash-reports`; it did show that the stopped event, and with it the reset, runs after a crash.
- "Reset it where it cannot be missed": there is no flag left to reset. The central reset covers the other state.
- The prompt asked for a unit test of "stop, start, then a strike that ends DONE ... the swallowed player is killed". The test checks the end reason and the kill action; the actual damage call needs a real player.
- A test harness that starts and stops two servers in one process does not exist here and was not built.
- Event numbers now start at 1 again in each world, as after a restart.
- The client was not started.

## How the owner can see it
You look:
1. Start Minecraft, open any world, quit to the title screen.
2. Without closing Minecraft, open a test world in survival and let a worm take you: **you die**.
3. Quit to the title screen, open it again, repeat: **you die again**.
4. After a world change, `/arrakis_worm_test hunt status` shows no event from the earlier world, and `hunt aggro` shows no score carried over (try it after quitting **during** a stalk: the old code would have given you 99).

Log lines to look for:
- on every quit: `reset: server stopped: the state of this world is forgotten (...)`
- on every death: `group: <name> is killed (STRIKE_END): ...` and `group: event N ended DONE (STRIKE_END): 1 killed, 0 released alive`
- `SERVER_STOP` should appear only around a server stop.

## Suggested next steps (your view)
- Do the check above; it is the only proof of the real kill after a world change.
- When a later feature keeps state of one world, add its reset to `ServerStateReset` (server) or `ClientStateReset` (client).
- Decide whether quitting to the title while swallowed should keep killing in singleplayer (it counts as a log-off). Not changed here.

## Owner observations (human)
(leave this section empty; the owner fills it in; never overwrite or edit it)
