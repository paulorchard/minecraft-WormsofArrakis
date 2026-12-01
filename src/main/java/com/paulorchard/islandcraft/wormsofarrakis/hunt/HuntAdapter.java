package com.paulorchard.islandcraft.wormsofarrakis.hunt;

import com.paulorchard.islandcraft.wormsofarrakis.WormsOfArrakis;
import com.paulorchard.islandcraft.wormsofarrakis.fx.SizeFactor;
import com.paulorchard.islandcraft.wormsofarrakis.hunt.AggroEngine.PlayerState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Prompt 13: the thin adapter between the engine-free brain ({@link HuntManager}) and the game. It reads the players and the blocks, runs the events once per server tick,
 * and makes the start cue, the tremors (fake blocks sent as block update packets, sound, particles) and the build-up. Nothing in the world is ever edited.
 */
public final class HuntAdapter implements HuntManager.Env, HuntManager.Listener {
    private static HuntAdapter instance;

    public static HuntAdapter instance() { return instance; }

    /** Called once from the mod constructor: the brain exists from the start so other mods can register sources and effect multipliers at load time. */
    public static void init() {
        if (instance != null) return;
        instance = new HuntAdapter();
        NeoForge.EVENT_BUS.register(instance);
        SwallowGuard.init();
    }

    private static final double DT = 0.05;

    private final HuntConfig cfg = new HuntConfig();
    private final HuntManager mgr;
    private MinecraftServer server;
    private final Map<UUID, ServerPlayer> online = new HashMap<>();
    private final Map<UUID, Integer> surface = new HashMap<>();
    private final Map<UUID, ServerLevel> levelOf = new HashMap<>();
    private Set<Block> sandSet = new HashSet<>();
    private List<String> sandKey = List.of();
    private int tickCounter;
    private final List<ParticleReq> particleReqs = new ArrayList<>();
    private long lastParticlesMade;

    private HuntAdapter() {
        this.mgr = new HuntManager(cfg, this, this::onAttack);
        mgr.aggro().setEffectProbe(this::hasEffect);
    }

    private final StrikeRunner strikes = new StrikeRunner(this);
    private final HazardRunner hazard = new HazardRunner(this, strikes);
    private final GroupRunner groups = new GroupRunner(this);
    private final AreaPreview areaPreview = new AreaPreview(this);
    private final CameraMovePreview cameraMovePreview = new CameraMovePreview(this);
    private final Map<String, Double> camPeaks = new HashMap<>();

    /** The highest point of the worm above the sand over the move, from its own frames (cached). */
    public double camPeak(StrikeType t, SizeTable.Size s) {
        return camPeaks.computeIfAbsent(t.label + "/" + s.label, k -> new com.paulorchard.islandcraft.wormsofarrakis.hazard.WormHazard(Alignment.once(t, s), 0, 0, 0, 0, com.paulorchard.islandcraft.wormsofarrakis.hazard.WormHazard.Settings.DEFAULTS).peak(0.1));
    }

    public List<String> previewChoice(ServerPlayer p, SizeTable.Size size, int trials) { return strikes.previewChoice(p, size, trials); }

    public List<String> previewCameraMove(ServerPlayer p, SizeTable.Size size, StrikeType type) { return cameraMovePreview.start(p, size, type); }

    /** A later feature subscribes to the disc crossings here. */
    public void addDiscListener(DiscListener l) { groups.addListener(l); }

    /** Start-up (prompt 18): the disc numbers, the expected disc times for a player at the entry crossing, the camera distances and the retired keys. */
    private void logDiscsAndCamera() {
        long t0 = System.nanoTime();
        for (String k : cfg.weightProblems()) WormsOfArrakis.LOGGER.warn("[WormsOfArrakis] config: {}", k);
        for (String k : cfg.retiredKeysInUse()) WormsOfArrakis.LOGGER.warn("[WormsOfArrakis] config: the key {} no longer does anything (prompt 18)", k);
        StringBuilder g = new StringBuilder();
        for (SizeTable.Size s : SizeTable.Size.values()) {
            var h = new com.paulorchard.islandcraft.wormsofarrakis.hazard.WormHazard(Alignment.once(StrikeType.CRASH, s), 0, 0, 0, 0, com.paulorchard.islandcraft.wormsofarrakis.hazard.WormHazard.Settings.DEFAULTS);
            h.discs = cfg.discSpec();
            g.append(String.format(Locale.ROOT, " %s: R %s HL %s throat disc z 0 radius %s, mouth disc z %s radius %s;", s.label, fmt(h.R), fmt(h.headLength()), fmt(h.throatDisc().radius()), fmt(h.mouthDisc().z()), fmt(h.mouthDisc().radius())));
        }
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] discs: thickness {} blocks (throat {} mouth {} enabled);{}", fmt(cfg.discThickness), cfg.throatDiscEnabled, cfg.mouthDiscEnabled, g);
        int vd = server == null ? 10 : server.getPlayerList().getViewDistance();
        var P = cfg.strikeCam();
        for (StrikeType t : StrikeType.values()) {
            StringBuilder tm = new StringBuilder(), cd = new StringBuilder();
            for (SizeTable.Size s : SizeTable.Size.values()) {
                var h = new com.paulorchard.islandcraft.wormsofarrakis.hazard.WormHazard(Alignment.once(t, s), 0, 0, 0, 0, com.paulorchard.islandcraft.wormsofarrakis.hazard.WormHazard.Settings.DEFAULTS);
                h.discs = cfg.discSpec();
                double ez = Alignment.entryZ(h.move);
                double m = com.paulorchard.islandcraft.wormsofarrakis.hazard.DiscTimes.first(h, h.mouthDisc(), ez), th = com.paulorchard.islandcraft.wormsofarrakis.hazard.DiscTimes.first(h, h.throatDisc(), ez);
                tm.append(String.format(Locale.ROOT, " %s: mouth %s s throat %s s gap %s s;", s.label, m < 0 ? "never" : fmt(m), th < 0 ? "never" : fmt(th), m < 0 || th < 0 ? "-" : fmt(th - m)));
                double peak = camPeak(t, s);
                var d = com.paulorchard.islandcraft.wormsofarrakis.camera.StrikeCam.distance(P, h.R, h.headLength(), peak, vd);
                cd.append(String.format(Locale.ROOT, " %s: peak %s D_base %s D_fit %s D %s%s;", s.label, fmt(peak), fmt(d.base()), fmt(d.fit()), fmt(d.value()), d.cappedMax() ? " (capped by StrikeCamMaxDistance)" : d.cappedView() ? " (clamped to the loaded area)" : ""));
            }
            WormsOfArrakis.LOGGER.info("[WormsOfArrakis] discs: expected times for a player at the entry crossing, {}:{}", t.label, tm);
            WormsOfArrakis.LOGGER.info("[WormsOfArrakis] camera: framing {} (clearance n = {} x R, FOV {} fill {}, view distance {} chunks):{}", t.label, fmt(P.clearanceFactor()), fmt(P.fov()), fmt(P.fill()), vd, cd);
        }
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] discs: the start-up tables took {} ms", (System.nanoTime() - t0) / 1_000_000);
    }

    /** The command hunt preview area: see {@link AreaPreview}. */
    public List<String> previewArea(ServerPlayer p, SizeTable.Size size, String move) { return areaPreview.start(p, size, move); }

    /** One line per move at the start of the server (prompt 17 part 2). */
    private void logStrikeAreas() {
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] strike area: the largest ring or disc of the eruption rows is {} units of r0 ({}); radius = that x r0 + StrikeAreaMargin {} (a value above 0 in the toml replaces it)", fmt(StrikeArea.largestRingUnits()), StrikeArea.largestRingRow(), fmt(cfg.strikeAreaMargin));
        for (StrikeType t : StrikeType.values()) {
            StringBuilder b = new StringBuilder();
            for (SizeTable.Size s : SizeTable.Size.values()) b.append(' ').append(s.label).append('=').append(fmt(strikeAreaRadius(t, s)));
            WormsOfArrakis.LOGGER.info("[WormsOfArrakis] strike area: {}{}", t.label, b);
        }
        StringBuilder b = new StringBuilder();
        for (SizeTable.Size s : SizeTable.Size.values()) b.append(' ').append(s.label).append('=').append(fmt(maxStrikeArea(s)));
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] strike area: maximum (the group at the start of the freeze){}", b);
    }
    private volatile FreezeHook freezeHook = FreezeHook.LOGGING;
    private final Map<UUID, FreezeRun> freezes = new HashMap<>();
    private final List<ServerPlayer> extra = new ArrayList<>();

    /** Test only (the smoke start): a fake player standing at a place; it is hunted like a real one. Revived if it was killed before. */
    public ServerPlayer fakePlayer(ServerLevel level, double x, double y, double z) { return fakePlayer(level, "WormFake", x, y, z); }

    /** Test only: several fake players with their own names stand in for a group (prompt 17); the first one made is the one the fake trigger hunts. */
    public ServerPlayer fakePlayer(ServerLevel level, String name, double x, double y, double z) {
        net.neoforged.neoforge.common.util.FakePlayer fp = net.neoforged.neoforge.common.util.FakePlayerFactory.get(level, new com.mojang.authlib.GameProfile(UUID.nameUUIDFromBytes(name.getBytes()), name));
        if (!fp.isAlive()) fp.revive();
        fp.setInvisible(false);
        fp.setPos(x, y, z);
        if (!extra.contains(fp)) extra.add(fp);
        return fp;
    }

    public ServerPlayer fakePlayerOrNull() { return extra.isEmpty() ? null : extra.get(0); }

    public void removeFakePlayers() { for (ServerPlayer p : extra) mgr.logoff(p.getUUID()); extra.clear(); }

    /** The camera prompt plugs in here. */
    public void setFreezeHook(FreezeHook h) { this.freezeHook = h == null ? FreezeHook.LOGGING : h; }

    public HuntManager manager() { return mgr; }

    /** hunt sizemode: sets the mode (saved to the config); the log line is the one of the change. Returns the previous mode. */
    public String setSizeMode(String word) {
        String prev = SizeTable.mode(cfg.sizeMode), mode = SizeTable.mode(word);
        try { HuntConfigSpec.setSizeMode(mode); } catch (RuntimeException ex) { WormsOfArrakis.LOGGER.warn("[WormsOfArrakis] size: could not save the config ({}); the mode is changed for this run only", ex.toString()); }
        cfg.sizeMode = mode;
        lastMode = mode;
        if (!prev.equals(mode)) WormsOfArrakis.LOGGER.info("[WormsOfArrakis] size: mode changed to {} (new events use it; a running event keeps its own)", mode);
        return prev;
    }

    /** hunt preview size [players]: what both rules would give at the caller (nothing starts). */
    java.util.List<String> previewSize(ServerPlayer p, Integer playersGiven) {
        java.util.List<String> out = new java.util.ArrayList<>();
        PlayerState me = stateNow(p);
        int depth = depthNow(p);
        SizeTable.Size byDepth = SizeTable.forDepth(depth, cfg);
        out.add("current mode: " + SizeTable.mode(cfg.sizeMode) + (SizeTable.mode(cfg.sizeMode).equals("depth") ? " (the depth rule decides)" : " (the players rule decides)"));
        out.add("depth rule: depth " + depth + " -> " + (byDepth == null ? "too shallow (no event, the score loses " + trim(cfg.shallowPenalty) + ")" : byDepth.label + " W" + trim(byDepth.width)));
        long t0 = System.nanoTime();
        Corridor.Terrain terrain = strikes.terrainOf(p.level());
        OpenDesert.Verdict v = OpenDesert.check(terrain, p.getX(), p.getZ(), null, cfg);
        double ms = (System.nanoTime() - t0) / 1e6;
        out.add("open desert: " + v.percentText() + "% of " + v.samples() + " samples are sand (needs " + trim(v.needPercent()) + "%, radius " + cfg.openDesertRadius + " every " + cfg.openDesertSpacing + " blocks, " + v.unloaded() + " in unloaded chunks) -> " + (v.open() ? "OPEN" : "NOT open") + " (" + String.format(java.util.Locale.ROOT, "%.2f", ms) + " ms)");
        if (!v.open()) {
            for (OpenDesert.Fail fl : v.firstFails()) {
                int x = (int) Math.floor(p.getX()) + fl.dx(), z = (int) Math.floor(p.getZ()) + fl.dz();
                String block = fl.kind() == Corridor.Kind.UNLOADED ? "unloaded chunk" : BuiltInRegistries.BLOCK.getKey(p.level().getBlockState(new net.minecraft.core.BlockPos(x, terrain.top(x, z).y(), z)).getBlock()).toString();
                out.add("  fails: " + block + " at offset " + fl.dx() + "," + fl.dz() + " (x " + x + " z " + z + ")");
            }
        }
        int n = playersGiven != null ? Math.max(1, playersGiven) : SizeTable.countPlayers(mgr.rosterOf(me, new java.util.ArrayList<>(mgr.lastStatesView().values())));
        SizeTable.Size byPlayers = SizeTable.forPlayers(n, v.open(), cfg);
        out.add("players rule: " + n + " player(s)" + (playersGiven != null ? " (given)" : " (the list a trigger here would lock)") + ", " + (v.open() ? "open" : "not open") + " -> " + byPlayers.label + " W" + trim(byPlayers.width) + "   [with " + n + ": open " + SizeTable.forPlayers(n, true, cfg).label + ", not open " + SizeTable.forPlayers(n, false, cfg).label + "]");
        if (depth <= cfg.depthShallowMax) out.add("note: the sand here is too shallow: in both modes no event starts");
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] size: preview for {}: {}", p.getGameProfile().name(), String.join(" | ", out));
        return out;
    }
    public HuntConfig config() { return cfg; }
    public ServerPlayer player(UUID id) { return online.get(id); }
    public long lastParticlesMade() { return lastParticlesMade; }

    // ---- reading the game ----

    /** Whether a mob effect of this id exists in the registry now (Equipment of Arrakis installed, for its shield effect). */
    public boolean effectExists(String effectId) {
        Identifier rl = Identifier.tryParse(effectId);
        return rl != null && BuiltInRegistries.MOB_EFFECT.get(rl).isPresent();
    }

    private boolean hasEffect(UUID id, String effectId) {
        ServerPlayer p = online.get(id);
        Identifier rl = Identifier.tryParse(effectId);
        if (p == null || rl == null) return false;
        Optional<Holder.Reference<MobEffect>> h = BuiltInRegistries.MOB_EFFECT.get(rl);
        return h.isPresent() && p.hasEffect(h.get());
    }

    private String lastMode;   // the size mode last seen in the config (the Mods menu screen and the file change it without the command)

    private void refreshConfig() {
        HuntConfigSpec.refresh(cfg);
        String mode = SizeTable.mode(cfg.sizeMode);
        if (lastMode == null) lastMode = mode;
        else if (!lastMode.equals(mode)) { lastMode = mode; WormsOfArrakis.LOGGER.info("[WormsOfArrakis] size: mode changed to {} (new events use it; a running event keeps its own)", mode); }
        if (mgr.aggro().setShieldFactor(cfg.shieldAggroMultiplier))
            WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: effect multiplier {} = {} (config ShieldAggroMultiplier; an effect that does not exist, Equipment of Arrakis not installed, is never active); effect multipliers now {}",
                    AggroEngine.SHIELD_EFFECT, cfg.shieldAggroMultiplier, mgr.aggro().effectMultipliers());
        if (!cfg.sandBlocks.equals(sandKey)) {
            Set<Block> s = new HashSet<>();
            for (String id : cfg.sandBlocks) {
                Identifier rl = Identifier.tryParse(id);
                if (rl == null) continue;
                Optional<Holder.Reference<Block>> b = BuiltInRegistries.BLOCK.get(rl);
                if (b.isPresent()) s.add(b.get().value());
            }
            sandSet = s;
            sandKey = new ArrayList<>(cfg.sandBlocks);
            WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: sand blocks in use: {} (ids that do not exist are skipped)", cfg.sandBlocks.stream().filter(id -> {
                Identifier rl = Identifier.tryParse(id);
                return rl != null && BuiltInRegistries.BLOCK.get(rl).isPresent();
            }).toList());
        }
    }

    private SandProbe.Cls classOf(ServerLevel level, int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        if (!level.hasChunkAt(pos)) return SandProbe.Cls.OTHER;
        BlockState st = level.getBlockState(pos);
        if (sandSet.contains(st.getBlock())) return SandProbe.Cls.SAND;
        return st.isAir() ? SandProbe.Cls.AIR : SandProbe.Cls.OTHER;
    }

    private PlayerState stateOf(ServerPlayer p) {
        ServerLevel level = p.level();
        int bx = (int) Math.floor(p.getX()), bz = (int) Math.floor(p.getZ());
        int sy = SandProbe.surface(p.onGround(), p.getY(), cfg.sandTolerance, y -> classOf(level, bx, y, bz));
        surface.put(p.getUUID(), sy);
        levelOf.put(p.getUUID(), level);
        boolean eligible = p.isAlive() && !p.isCreative() && !p.isSpectator() && !mgr.ignored(p.getUUID());
        return new PlayerState(p.getUUID(), p.getGameProfile().name(), level.dimension().toString(), p.getX(), p.getY(), p.getZ(), p.onGround(), p.isSprinting(), p.isShiftKeyDown(),
                p.getAbilities().flying, p.isSwimming() || p.isInWater(), p.isPassenger(), p.isFallFlying(), eligible, sy != SandProbe.NONE);
    }

    @Override
    public List<PlayerState> players() {
        List<PlayerState> l = new ArrayList<>();
        online.clear();
        surface.clear();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            online.put(p.getUUID(), p);
            l.add(stateOf(p));
        }
        for (ServerPlayer p : extra) {   // test-only fake players (hunt fake): the dedicated-server smoke start has no real player
            online.put(p.getUUID(), p);
            l.add(stateOf(p));
        }
        return l;
    }

    @Override
    public int depth(UUID id) {
        ServerPlayer p = online.get(id);
        Integer sy = surface.get(id);
        if (p == null || sy == null || sy == SandProbe.NONE) return 0;
        ServerLevel level = levelOf.get(id);
        int bx = (int) Math.floor(p.getX()), bz = (int) Math.floor(p.getZ());
        return SandProbe.depth(sy, y -> classOf(level, bx, y, bz));
    }

    @Override
    public OpenDesert.Verdict openDesert(UUID id, SizeTable.Size size) {
        ServerPlayer p = online.get(id);
        if (p == null) return OpenDesert.NOT_READ;
        return OpenDesert.check(strikes.terrainOf(p.level()), p.getX(), p.getZ(), size, cfg);
    }

    /** The depth D under a player right now (for the commands); 0 when not on sand. */
    public int depthNow(ServerPlayer p) {
        PlayerState s = stateOf(p);
        online.put(p.getUUID(), p);
        return s.onSand() ? depth(p.getUUID()) : 0;
    }

    public PlayerState stateNow(ServerPlayer p) { online.put(p.getUUID(), p); return stateOf(p); }

    // ---- events of the game ----

    @SubscribeEvent
    public void onServerStarting(ServerStartingEvent e) {
        server = e.getServer();
        refreshConfig();
        logConfig();
        strikes.warmUp();
        logStrikeAreas();
        logDiscsAndCamera();
    }

    private boolean configLogged;

    private void logConfig() {
        if (configLogged) return;
        configLogged = true;
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: config file islandcraft_wormsofarrakis-common.toml, keys:");
        for (String line : cfg.describe()) WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt config: {}", line);
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: aggro sources {}; effect multipliers {} (the Holtzman shield effect is registered by Worms itself from the ShieldAggroMultiplier key, by name only)",
                mgr.aggro().sourceIds(), mgr.aggro().effectMultipliers());
    }

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post e) {
        server = e.getServer();
        if (tickCounter++ % 40 == 0) refreshConfig();
        particleReqs.clear();
        mgr.tick(DT, this);
        tickFreezes();
        tickAttackRumbles();
        groups.tick();
        areaPreview.tick();
        cameraMovePreview.tick();
        playRoarShots();
        strikes.tick();
        hazard.purge();
        hazard.drawDebug();
        flushParticles();
    }

    @SubscribeEvent
    public void onLoggedOut(PlayerEvent.PlayerLoggedOutEvent e) {
        UUID id = e.getEntity().getUUID();
        boolean in = mgr.inEvent(id);
        mgr.logoff(id);
        if (e.getEntity() instanceof ServerPlayer sp) groups.onLogout(sp);   // a swallowed player is killed at once: no dodging by logging out
        online.remove(id);
        if (in) WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: {} logged off inside an event: removed from the list, aggro kept at 99 until they log in again", e.getEntity().getGameProfile().name());
    }

    @SubscribeEvent
    public void onLoggedIn(PlayerEvent.PlayerLoggedInEvent e) { 
        mgr.login(e.getEntity().getUUID());
        if (e.getEntity() instanceof ServerPlayer sp) FreezeRun.clean(sp);   // belt and braces: a modifier left by a crash is removed (they are transient, so none is saved)
    }

    /** A swallowed player who changes dimension is killed at once, a held one is released. */
    @SubscribeEvent
    public void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent e) {
        if (e.getEntity() instanceof ServerPlayer sp) groups.onDimension(sp);
    }

    /** Prompt 17 part 0.4: when a strike worm stops being tracked by a player, say who, how far, and what their camera was (to find out why the worm vanished in the owner's test of prompt 16). */
    @SubscribeEvent
    public void onStopTracking(PlayerEvent.StopTracking e) {
        if (!(e.getTarget() instanceof com.paulorchard.islandcraft.wormsofarrakis.test.TestWormEntity w) || !w.isStrikeWorm() || !(e.getEntity() instanceof ServerPlayer sp)) return;
        var cam = com.paulorchard.islandcraft.wormsofarrakis.camera.DeathCamManager.instance().sessionOf(sp.getUUID());
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] tracking: worm {} no longer tracked by {} (distance {}, player alive {}, camera {})", w.getId(), sp.getGameProfile().name(), fmt(Math.sqrt(sp.distanceToSqr(w))), sp.isAlive(), cam == null ? "self" : "entity " + cam.entity.getId());
    }

    @SubscribeEvent
    public void onDeath(LivingDeathEvent e) { if (e.getEntity() instanceof ServerPlayer sp) mgr.died(sp.getUUID()); }

    /**
     * Forgets everything that belongs to the server that has stopped (prompt 21): this object lives as long as the Java process, and a client runs one server per world opened. Called only by
     * {@link com.paulorchard.islandcraft.wormsofarrakis.ServerStateReset}. A new field of this class (or of what it owns) that holds state of one world is cleared HERE.
     * Kept on purpose: the config, the registrations (aggro sources, effect multipliers, disc listeners, kill listeners, the freeze hook), the pure caches (camPeaks, the move plans, the sand
     * block set) and the one-time log flags (configLogged, budgetLogged).
     */
    public void resetServerState() {
        mgr.reset();
        groups.reset();
        strikes.reset();
        hazard.reset();
        areaPreview.reset();
        cameraMovePreview.reset();
        server = null;
        online.clear();
        surface.clear();
        levelOf.clear();
        freezes.clear();
        extra.clear();
        particleReqs.clear();
        roarQueue.clear();
        rumbles.clear();
        attackRuns.clear();
        attackSeq = 1;
        previewSeq = -1;
        attackRecentred = 0;
        roarTick = 0;
        tremorSeq = 0;
        tickCounter = 0;
        lastParticlesMade = 0;
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent e) {
        int n = mgr.stop(null);
        stopAllRumbles();
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: server stopping: {} event(s) stopped, every fake cell restored", n);
    }

    /** Ends events and restores every fake block (the command and the server stop). */
    public int stopAll(UUID player) { return mgr.stop(player); }

    // ---- the listener ----

    @Override
    public void onStart(HuntEvent e, PlayerState t) {
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] {}", e.sizeInfo());
        ServerPlayer p = online.get(t.id());
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: event {} started on {} (size mode {}): {} worm W{} ({}), stalk {} s, list {} ({})", e.id, t.name(), e.sizeMode(), e.size.label, trim(e.width), "size factor " + fmt(e.factor), trim(e.stalkSeconds),
                e.members().size(), names(e.members()));
        if (p == null) return;
        playRoar(p, e.size, e.id * 0x9E3779B97F4A7C15L ^ t.id().getLeastSignificantBits());   // the only thing that plays at the start (prompt 15 part 4): no explosion, no puff
    }

    @Override
    public void onShallow(PlayerState p, int depth, double newScore) {
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: {} reached the threshold on shallow sand (D={}, an event needs {} or more): aggro lowered by {} to {}", p.name(), depth,
                cfg.depthShallowMax + 1, trim(cfg.shallowPenalty), trim(newScore));
    }

    @Override
    public void onPhaseChange(HuntEvent e, HuntEvent.Phase from, HuntEvent.Phase to) {
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: event {} phase {} -> {}", e.id, from, to);
    }

    @Override
    public void onStrike(HuntEvent e) { strikes.onStrike(e); }

    @Override
    public void onEnd(HuntEvent e, HuntEvent.EndReason reason) {
        groups.finish(e, reason, server != null && server.isRunning());   // survivors released, the swallowed killed (released when the server itself is stopping: it is no longer running then)
        strikes.onEnd(e, reason);
        int restored = stopRumbles(e.id);
        com.paulorchard.islandcraft.wormsofarrakis.camera.DeathCamManager.instance().onEventEnd(e.id);
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: event {} ended {} (list scores set to 0; {} tremor rumble(s) stopped, their cells restored)", e.id, reason, restored);
    }

    @Override
    public void onTremor(HuntEvent e, UUID player, double strength, double progress) {
        ServerPlayer p = online.get(player);
        if (p == null) return;
        playTremor(p, e.id, e.factor, strength);
    }

    @Override
    public void onBuildUp(HuntEvent e, UUID player, int count, double rate, double progress) {
        ServerPlayer p = online.get(player);
        if (p == null) return;
        BlockState sand = sandStateUnder(p.level(), p);
        particleReqs.add(new ParticleReq(p.level(), sand, p.getX(), p.getY() + 0.1, p.getZ(), count, 0.7, 0.1, 0.7, 0.12));
    }

    // ---- the freeze (prompt 14 part 1) ----

    /** The start of FREEZE: the log line of prompt 13 (unchanged) and the victim is held. */
    private void onAttack(HuntEvent e, UUID victim, double w, String sizeName) {
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] {}", StrikeHook.attackLine(e, w, sizeName));
        ServerPlayer p = online.get(victim);
        if (p == null) return;
        groups.start(e, p);   // the victim and everybody on Dune Sand in the strike area: each is held and rumbled by the same code (holdMember)
    }

    /** One member of a group is held: the freeze of prompt 14 (a 4 s linear slowdown, the jump block, the dismount, the push-back) and the attack rumble round them. */
    void holdMember(HuntEvent e, ServerPlayer p, double freezeSeconds) {
        UUID id = p.getUUID();
        FreezeRun old = freezes.remove(id);
        if (old != null) old.freeze.release();
        FreezeRun run = new FreezeRun(p, e, freezeSeconds);
        freezes.put(id, run);
        run.freeze.tick(0);   // nothing moves yet, but the jump block applies from this very tick
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: freeze start victim={} for {} s (speed cut linearly to zero, jumping blocked, held on the spot); nothing else of the world is changed", p.getGameProfile().name(), trim(freezeSeconds));
        freezeHook.onFreezeStart(id, e);
        if (freezeSeconds > 0) startAttackRumble(e, p);
    }

    /** One member is let go: their freeze (modifiers removed) and their rumble end; nothing else is touched. */
    void releaseMember(UUID id, HuntEvent e) {
        FreezeRun r = freezes.remove(id);
        stopAttackRumbleOf(id, "the player is released or gone");
        if (r == null) return;
        r.freeze.release();
        ServerPlayer p = online.get(id);
        FreezeRun.clean(r.player);
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: freeze end victim={} (modifiers removed)", p == null ? r.player.getGameProfile().name() : p.getGameProfile().name());
        freezeHook.onFreezeEnd(id, e);
    }

    private void tickFreezes() {
        for (FreezeRun r : new ArrayList<>(freezes.values())) {
            ServerPlayer cur = online.get(r.victim);
            if (cur != null && cur != r.player) r.player = cur;   // a new object after a respawn: nothing to hold
            if (r.event.phase() == HuntEvent.Phase.FREEZE || r.event.phase() == HuntEvent.Phase.STRIKE) r.freeze.tick(r.event.phase() == HuntEvent.Phase.FREEZE ? DT : 0);
        }
    }

    /** Every player that can take part (the server's and the test fake players). */
    List<ServerPlayer> allPlayers() {
        List<ServerPlayer> l = new ArrayList<>();
        if (server != null) l.addAll(server.getPlayerList().getPlayers());
        for (ServerPlayer p : extra) if (!l.contains(p)) l.add(p);
        return l;
    }

    /** Prompt 17 part 1: is this being standing on Dune Sand (the worm's ground) now? A placed block under the feet is not sand; in the air up to 1.5 blocks of air above sand count. */
    boolean onSandNow(net.minecraft.world.entity.LivingEntity e) {
        if (!(e.level() instanceof ServerLevel level)) return false;
        int bx = (int) Math.floor(e.getX()), bz = (int) Math.floor(e.getZ());
        return EntitySand.onSand(e.onGround(), e.getY(), cfg.sandTolerance, y -> classOf(level, bx, y, bz));
    }

    /** The strike area radius of a move and size (prompt 17 part 2). */
    double strikeAreaRadius(StrikeType t, SizeTable.Size s) {
        return StrikeArea.radius(strikes.plan(t, s).r0(), cfg.strikeAreaRadius[t.ordinal()][s.ordinal()], cfg.strikeAreaMargin);
    }

    /** The largest strike area of the four moves of a size: the group at the start of the freeze. */
    double maxStrikeArea(SizeTable.Size s) {
        double m = 0;
        for (StrikeType t : StrikeType.values()) m = Math.max(m, strikeAreaRadius(t, s));
        return m;
    }

    GroupRunner groups() { return groups; }

    boolean isSand(BlockState st) { return sandSet.contains(st.getBlock()); }
    /** The set SandBlocks of the config (prompt 13): Dune Sand, sand, red sand. */
    public boolean isSandBlock(BlockState st) { return sandSet.contains(st.getBlock()); }
    Integer surfaceOf(UUID id) { return surface.get(id); }
    StrikeRunner strikes() { return strikes; }
    public HazardRunner hazard() { return hazard; }

    /** What the camera needs to know about the strike of a worm entity (null when it is not a strike worm). */
    public record StrikeInfo(long eventId, int sizeOrdinal, boolean noKill) {}

    public StrikeInfo strikeInfo(com.paulorchard.islandcraft.wormsofarrakis.test.TestWormEntity w) {
        StrikeRunner.Run r = strikes.runOfWorm(w);
        return r == null ? null : new StrikeInfo(r.event.id, (r.strikeSize == null ? r.event.size : r.strikeSize).ordinal(), r.event.noKill());
    }
    MinecraftServer server() { return server; }

    public boolean frozen(UUID id) { FreezeRun r = freezes.get(id); return r != null && r.freeze.started() && !r.freeze.released(); }

    /** The attribute modifiers and the hold of one frozen victim. */
    private static final class FreezeRun implements Freeze.Body {
        static final Identifier SPEED = Identifier.fromNamespaceAndPath(WormsOfArrakis.MOD_ID, "freeze_speed");
        static final Identifier JUMP = Identifier.fromNamespaceAndPath(WormsOfArrakis.MOD_ID, "freeze_jump");
        final UUID victim;
        final HuntEvent event;
        ServerPlayer player;
        final Freeze freeze;
        double ax, az;
        boolean anchored;
        int lastLogged = -1;

        FreezeRun(ServerPlayer p, HuntEvent e, double seconds) {
            this.victim = p.getUUID();
            this.event = e;
            this.player = p;
            this.freeze = new Freeze(seconds, this);
        }

        static void clean(ServerPlayer p) {
            var sp = p.getAttribute(Attributes.MOVEMENT_SPEED);
            if (sp != null) sp.removeModifier(SPEED);
            var ju = p.getAttribute(Attributes.JUMP_STRENGTH);
            if (ju != null) ju.removeModifier(JUMP);
        }

        @Override public void apply(double cut, boolean jumpBlocked) {
            var sp = player.getAttribute(Attributes.MOVEMENT_SPEED);
            if (sp != null) {
                sp.removeModifier(SPEED);
                if (cut > 0) sp.addTransientModifier(new AttributeModifier(SPEED, -cut, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
            }
            var ju = player.getAttribute(Attributes.JUMP_STRENGTH);
            if (ju != null && jumpBlocked && !ju.hasModifier(JUMP)) ju.addTransientModifier(new AttributeModifier(JUMP, -1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
            if (player.isPassenger()) player.stopRiding();   // dismounted at the start and never allowed to mount again
            if (player.isFallFlying()) player.stopFallFlying();
            int tenth = (int) Math.floor(cut * 4);
            if (tenth != lastLogged) { lastLogged = tenth; WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: freeze {} cut={}% of the speed", player.getGameProfile().name(), Math.round(cut * 100)); }
        }

        @Override public void hold() {
            if (!anchored) { anchored = true; ax = player.getX(); az = player.getZ(); return; }
            double d = Math.hypot(player.getX() - ax, player.getZ() - az);
            if (d > FREEZE_HOLD_TOLERANCE && player.connection != null) {
                player.connection.teleport(ax, player.getY(), az, player.getYRot(), player.getXRot());   // pushed or pearled away: put back on the spot (only past the tolerance)
                WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: freeze {} was moved {} blocks from the spot, put back", player.getGameProfile().name(), trim(d));
            }
        }

        @Override public void release() { clean(player); }
    }

    /** Past this distance (blocks) from the spot a held victim is put back; below it nothing is done (no rubber band for a nudge). */
    public static final double FREEZE_HOLD_TOLERANCE = 0.6;

    // ---- the distant roar (prompt 15 part 4) ----

    private record RoarShot(ServerLevel level, double x, double y, double z, long due, String sound, float volume, float pitch) {}

    private final List<RoarShot> roarQueue = new ArrayList<>();
    private long roarTick;

    /** The roar of an event of this size for this player: one shared origin at RoarDistance on a bearing seeded by the event; the volume is computed so the range reaches the player with the margin. */
    public void playRoar(ServerPlayer p, SizeTable.Size size, long seed) {
        ServerLevel level = p.level();
        double d = Roar.distance(size, cfg);
        double b0 = Roar.bearing(seed);
        double bearing = b0;
        double[] xz = Roar.origin(p.getX(), p.getZ(), b0, d);
        Double oy = null;
        // ground level on sand where possible: the seeded bearing first, then the seven others 45 degrees apart (only loaded chunks are read, none is loaded)
        for (int k = 0; k < 8 && oy == null; k++) {
            double b = (b0 + 45.0 * k) % 360.0;
            double[] c = Roar.origin(p.getX(), p.getZ(), b, d);
            Double y = sandTop(level, (int) Math.floor(c[0]), (int) Math.floor(c[1]));
            if (y != null) { oy = y; xz = c; bearing = b; }
        }
        if (oy == null) {
            Double y = surfaceTop(level, (int) Math.floor(xz[0]), (int) Math.floor(xz[1]));
            oy = y != null ? y : p.getY();
        }
        double volume = Roar.volume(d, cfg.roarRangeMargin);
        double pitchFactor = cfg.roarFarPitch;
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] {}", Roar.line(xz[0], oy, xz[1], bearing, d, volume, size));
        List<Roar.Shot> shots = Roar.shots(volume, pitchFactor, seed);
        double lowest = Double.MAX_VALUE;
        for (Roar.Shot s : shots) lowest = Math.min(lowest, s.pitch());
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: roar {} sounds over {} s, pitch x{} ({} the game's minimum 0.5), heard within {} blocks of the origin (loudness at the trigger player {})", shots.size(), fmt(shots.get(shots.size() - 1).t()),
                fmt(pitchFactor), lowest < Roar.MIN_PITCH ? "some below" : "none below", trim(Roar.range(volume)), fmt(Roar.loudness(d, volume)));
        for (Roar.Shot s : shots) roarQueue.add(new RoarShot(level, xz[0], oy, xz[1], roarTick + Math.round(s.t() / DT), s.sound(), (float) s.volume(), (float) Roar.playedPitch(s.pitch())));
    }

    /** The y above the top block when the top block of the column is sand and its chunk is loaded; else null. */
    private Double sandTop(ServerLevel level, int x, int z) {
        var ch = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (ch == null) return null;
        int top = ch.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);   // the y of the top block
        return isSandBlock(ch.getBlockState(new BlockPos(x, top, z))) ? Double.valueOf(top + 1) : null;
    }

    private Double surfaceTop(ServerLevel level, int x, int z) {
        var ch = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        return ch == null ? null : Double.valueOf(ch.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) + 1);
    }

    private void playRoarShots() {
        roarTick++;
        if (roarQueue.isEmpty()) return;
        for (var it = roarQueue.iterator(); it.hasNext(); ) {
            RoarShot s = it.next();
            if (s.due() > roarTick) continue;
            it.remove();
            SoundEvent ev = sound(s.sound());
            if (ev != null) s.level().playSound(null, s.x(), s.y(), s.z(), ev, SoundSource.HOSTILE, s.volume(), s.pitch());
        }
    }

    // ---- tremors ----

    private long tremorSeq;

    /** One tremor under a player: a sand rumble (Rumble.play), sound, particles, and the camera hook. Also the preview command. */
    public Tremor.Plan playTremor(ServerPlayer p, long eventId, double factor, double strength) {
        Tremor.Plan plan = Tremor.plan(strength, factor, cfg);
        ServerLevel level = p.level();
        double x = p.getX(), y = p.getY(), z = p.getZ();
        tremorFx(p, plan);
        var h = rumbleFor(eventId, p, plan, eventId * 0x9E3779B97F4A7C15L + (tremorSeq++));
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: tremor rumble S={} radius {} blocks max {}/16 share of columns {} columns drawn {}", fmt(plan.strength()), fmt(plan.radius()), plan.maxSixteenths(), fmt(Tremor.share(plan.strength())), h.columns());
        for (String n : h.notes()) WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: tremor rumble: {}", n);
        TremorFx.onTremor(p, strength);
        return plan;
    }

    /** The sound and the sand particles of one tremor under a player (prompt 13), also repeated by the attack rumble at strength 1. */
    private void tremorFx(ServerPlayer p, Tremor.Plan plan) {
        ServerLevel level = p.level();
        double x = p.getX(), y = p.getY(), z = p.getZ();
        SoundEvent low = sound("entity.warden.step"), crack = sound("block.sand.break");
        if (low != null) level.playSound(null, x, y, z, low, SoundSource.HOSTILE, (float) plan.volume(), 0.5f);
        if (crack != null) level.playSound(null, x, y, z, crack, SoundSource.BLOCKS, (float) Math.max(0.5, plan.volume() * 0.7), 0.6f);
        BlockState sand = sandStateUnder(level, p);
        particleReqs.add(new ParticleReq(level, sand, x, y + 0.2, z, plan.particles(), plan.radius() * 0.4, 0.3, plan.radius() * 0.4, 0.25));
    }

    private BlockState sandStateUnder(ServerLevel level, ServerPlayer p) {
        Integer sy = surface.get(p.getUUID());
        if (sy != null && sy != SandProbe.NONE) {
            BlockPos pos = new BlockPos((int) Math.floor(p.getX()), sy, (int) Math.floor(p.getZ()));
            if (level.hasChunkAt(pos)) {
                BlockState st = level.getBlockState(pos);
                if (sandSet.contains(st.getBlock())) return st;
            }
        }
        return net.minecraft.world.level.block.Blocks.SAND.defaultBlockState();
    }

    private SoundEvent sound(String id) { return BuiltInRegistries.SOUND_EVENT.getValue(Identifier.withDefaultNamespace(id)); }

    private record ParticleReq(ServerLevel level, BlockState sand, double x, double y, double z, int count, double dx, double dy, double dz, double speed) {}

    private void flushParticles() {
        int total = 0;
        for (ParticleReq r : particleReqs) total += r.count();
        double ratio = Tremor.ratio(total, cfg.tremorParticleBudgetPerTick);
        long made = 0;
        for (ParticleReq r : particleReqs) {
            int n = Tremor.thin(r.count(), ratio);
            r.level().sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, r.sand()), r.x(), r.y(), r.z(), n, r.dx(), r.dy(), r.dz(), r.speed());
            made += n;
        }
        lastParticlesMade = made;
        if (ratio < 1 && !budgetLogged) {
            budgetLogged = true;
            WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: tremor particles over the budget ({} wanted, {} allowed per tick): every player thinned by one ratio {} (none below 1)", total, cfg.tremorParticleBudgetPerTick, fmt(ratio));
        }
    }

    private boolean budgetLogged;

    /** The sand rumbles of the tremors of each event (stopped when the event ends; the rumble itself ends after one second). */
    private final Map<Long, List<com.paulorchard.islandcraft.wormsofarrakis.rumble.Rumble.Handle>> rumbles = new HashMap<>();

    private int stopRumbles(long eventId) {
        for (AttackRun ar : new ArrayList<>(attackRuns.values())) if (ar.event != null && ar.event.id == eventId) stopAttackRun(ar, "the event ended or the server is stopping");
        List<com.paulorchard.islandcraft.wormsofarrakis.rumble.Rumble.Handle> l = rumbles.remove(eventId);
        int n = 0;
        if (l != null) for (var h : l) if (h.running()) { h.stop(); n++; }
        return n;
    }

    private void stopAllRumbles() {
        for (AttackRun ar : new ArrayList<>(attackRuns.values())) stopAttackRun(ar, "server stopping");
        for (long id : new ArrayList<>(rumbles.keySet())) stopRumbles(id);
    }

    /** The tremor rumble of one player: a Rumble.play centred on them (see {@link #playTremor}). */
    private com.paulorchard.islandcraft.wormsofarrakis.rumble.Rumble.Handle rumbleFor(long eventId, ServerPlayer p, Tremor.Plan plan, long seed) {
        ServerLevel level = p.level();
        List<ServerPlayer> viewers = new ArrayList<>();
        viewers.add(p);
        double vd2 = cfg.tremorViewDistance * cfg.tremorViewDistance;
        for (ServerPlayer v : level.players()) if (v != p && v.distanceToSqr(p.getX(), v.getY(), p.getZ()) <= vd2) viewers.add(v);
        for (ServerPlayer v : extra) if (v != p && v.level() == level && !viewers.contains(v) && v.distanceToSqr(p.getX(), v.getY(), p.getZ()) <= vd2) viewers.add(v);
        final double s = plan.strength();
        var params = com.paulorchard.islandcraft.wormsofarrakis.rumble.Rumble.Params.of(plan.radius(), Tremor.RUMBLE_SECONDS).withMax(plan.maxSixteenths()).withSeed(seed)
                .withStrength(t -> s).withShare(Tremor::share);
        var h = com.paulorchard.islandcraft.wormsofarrakis.rumble.Rumble.play(level, p.getX(), p.getZ(), params, viewers);
        rumbles.computeIfAbsent(eventId, k -> new ArrayList<>()).add(h);
        rumbles.get(eventId).removeIf(x -> !x.running());
        return h;
    }

    // ---- the attack rumble (prompt 16 part 1, prompt 17 parts 0.1 and 4): one long rumble round every held player, following them while they slow, pinned once they are held ----

    /** One running attack rumble: of a member of an event (until they are released, swallowed-and-killed or the event ends), or a preview (until its seconds are over). */
    private static final class AttackRun {
        final long key;
        final HuntEvent event;   // null for a preview
        final UUID victim;       // the player the rumble is round (a member of the group)
        final ServerLevel level;
        com.paulorchard.islandcraft.wormsofarrakis.rumble.Rumble.Handle handle;
        AttackRumble.Plan plan;   // replaced at the choice when the strike is smaller than the event (prompt 19)
        final AttackRumble.FxClock fx;
        Tremor.Plan fxPlan;
        final RumbleFollow follow;   // null for a preview
        final List<Retired> retired = new ArrayList<>();
        double t, viewerT;
        int viewerChanges;
        double previewSeconds;

        AttackRun(long key, HuntEvent event, UUID victim, ServerLevel level, com.paulorchard.islandcraft.wormsofarrakis.rumble.Rumble.Handle handle, AttackRumble.Plan plan, long seed, Tremor.Plan fxPlan, RumbleFollow follow) {
            this.key = key;
            this.event = event;
            this.victim = victim;
            this.level = level;
            this.handle = handle;
            this.plan = plan;
            this.fx = new AttackRumble.FxClock(seed);
            this.fxPlan = fxPlan;
            this.follow = follow;
        }
    }

    /** A rumble that has been replaced by one at a new centre and is stopped after a short overlap (so the sand never flickers back to real for a moment). */
    private record Retired(com.paulorchard.islandcraft.wormsofarrakis.rumble.Rumble.Handle handle, double stopAt) {}

    /** How long the old rumble stays after the new one has started (seconds): one pulse period of the prompt 15 rumble. */
    private static final double FOLLOW_OVERLAP = 0.25;

    private final Map<Long, AttackRun> attackRuns = new HashMap<>();
    private long attackSeq = 1;
    private long previewSeq = -1;
    public int attackRecentred;

    /** The players who see the rumble round a player: they themselves and everybody within TremorViewDistance of the centre, in the same dimension. */
    private List<ServerPlayer> viewersOf(ServerPlayer p) { return viewersAt(p, p.getX(), p.getZ()); }

    private List<ServerPlayer> viewersAt(ServerPlayer p, double x, double z) {
        List<ServerPlayer> viewers = new ArrayList<>();
        viewers.add(p);
        double vd2 = cfg.tremorViewDistance * cfg.tremorViewDistance;
        ServerLevel level = p.level();
        for (ServerPlayer v : level.players()) if (v != p && v.distanceToSqr(x, v.getY(), z) <= vd2) viewers.add(v);
        for (ServerPlayer v : extra) if (v != p && v.level() == level && !viewers.contains(v) && v.distanceToSqr(x, v.getY(), z) <= vd2) viewers.add(v);
        return viewers;
    }

    private double longestPlay(SizeTable.Size size) {
        double m = 0;
        for (StrikeType t : StrikeType.values()) m = Math.max(m, strikes.plan(t, size).playTime());
        return m;
    }

    /** The rumble round one member of an event, from the start of the freeze. Each member has their own, seeded apart so the sound and particles do not beat together. */
    private void startAttackRumble(HuntEvent e, ServerPlayer p) {
        AttackRumble.Plan plan = AttackRumble.plan(e.factor, cfg, longestPlay(e.size));
        long seed = e.id * 0x9E3779B97F4A7C15L ^ 0xA77ACCL ^ (p.getUUID().getLeastSignificantBits() * 31);
        var params = com.paulorchard.islandcraft.wormsofarrakis.rumble.Rumble.Params.of(plan.radius(), plan.seconds()).withMax(plan.maxSixteenths()).withSeed(seed)
                .withStrength(plan.asFraction()).withShare(Tremor::share);
        var h = com.paulorchard.islandcraft.wormsofarrakis.rumble.Rumble.play(p.level(), p.getX(), p.getZ(), params, viewersOf(p));
        AttackRun r = new AttackRun(attackSeq++, e, p.getUUID(), p.level(), h, plan, seed ^ 0x5EED, Tremor.plan(1.0, e.factor, cfg), new RumbleFollow(cfg.attackRumbleFollowSeconds, p.getX(), p.getZ()));
        attackRuns.put(r.key, r);
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: attack rumble start victim={} radius {} blocks max {}/16 strength {} -> 1.0 over {} s then 1.0 until the end (limit {} s), {} columns drawn, viewers within {} blocks re-chosen every {} s; it follows the player every {} s while they slow and is pinned where they are held",
                p.getGameProfile().name(), fmt(plan.radius()), plan.maxSixteenths(), fmt(plan.start()), trim(plan.freezeSeconds()), fmt(plan.seconds()), h.columns(), trim(cfg.tremorViewDistance), trim(AttackRumble.VIEWER_PERIOD), trim(cfg.attackRumbleFollowSeconds));
        for (String n : h.notes()) WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: attack rumble: {}", n);
    }

    /** The command: the attack rumble of a size on the caller with the same curve, for {@code seconds}, then it stops. */
    public AttackRumble.Plan previewAttackRumble(ServerPlayer p, SizeTable.Size size, double seconds) {
        double factor = SizeFactor.of(size.width);
        AttackRumble.Plan plan = AttackRumble.plan(factor, cfg, 0);
        plan = new AttackRumble.Plan(plan.radius(), plan.maxSixteenths(), plan.start(), plan.freezeSeconds(), seconds, factor);
        long key = previewSeq--;
        long seed = System.nanoTime();
        var params = com.paulorchard.islandcraft.wormsofarrakis.rumble.Rumble.Params.of(plan.radius(), seconds).withMax(plan.maxSixteenths()).withSeed(seed).withStrength(plan.asFraction()).withShare(Tremor::share);
        var h = com.paulorchard.islandcraft.wormsofarrakis.rumble.Rumble.play(p.level(), p.getX(), p.getZ(), params, viewersOf(p));
        AttackRun r = new AttackRun(key, null, p.getUUID(), p.level(), h, plan, seed ^ 0x5EED, Tremor.plan(1.0, factor, cfg), null);
        r.previewSeconds = seconds;
        attackRuns.put(key, r);
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: attack rumble preview {} W{} radius {} max {}/16 strength {} -> 1.0 over {} s, {} s in all, {} columns drawn", p.getGameProfile().name(), trim(size.width), fmt(plan.radius()), plan.maxSixteenths(), fmt(plan.start()), trim(plan.freezeSeconds()), fmt(seconds), h.columns());
        for (String n : h.notes()) WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: attack rumble preview: {}", n);
        return plan;
    }

    private void tickAttackRumbles() {
        if (attackRuns.isEmpty()) return;
        for (AttackRun r : new ArrayList<>(attackRuns.values())) {
            ServerPlayer p = online.get(r.victim);
            String why = null;
            if (!r.handle.running()) why = "the rumble ran out (hard timeout)";
            else if (r.event != null && r.event.ended()) why = "the event ended";
            else if (p == null) why = "the player logged off";
            else if (p.level() != r.level) why = "the player changed dimension";
            else if (!p.isAlive()) why = "the player is dead";
            else if (r.event == null && r.t >= r.previewSeconds) why = "the preview is over";
            if (why != null) { stopAttackRun(r, why); continue; }
            r.t += DT;
            r.viewerT += DT;
            for (var it = r.retired.iterator(); it.hasNext(); ) {
                Retired o = it.next();
                if (r.t >= o.stopAt()) { o.handle().stop(); it.remove(); }
            }
            if (r.follow != null) {
                FreezeRun fr = freezes.get(r.victim);
                boolean held = fr != null && fr.freeze.held();
                double[] c = r.follow.update(DT, p.getX(), p.getZ(), held);
                if (c != null) recentre(r, p, c[0], c[1], held);
            }
            if (r.viewerT >= AttackRumble.VIEWER_PERIOD - 1e-9) {
                r.viewerT = 0;
                int[] ar = r.handle.setViewers(viewersAt(p, r.follow != null ? r.follow.x() : p.getX(), r.follow != null ? r.follow.z() : p.getZ()));
                if (ar[0] + ar[1] > 0) {
                    r.viewerChanges += ar[0] + ar[1];
                    WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: attack rumble viewers changed: {} came into range, {} left (their blocks are real again)", ar[0], ar[1]);
                }
            }
            if (r.fx.due(r.t)) {
                r.fx.fired(r.t);
                tremorFx(p, r.fxPlan);
            }
        }
    }

    /**
     * The rumble of a member moves with them (prompt 17 part 0.1): a new rumble is started at the new centre with the strength curve where it is now and the same end time, and the old one is
     * stopped after FOLLOW_OVERLAP seconds (the claim rule of prompt 15 lets the two share columns; the sender restores a column only when nobody claims it).
     */
    private void recentre(AttackRun r, ServerPlayer p, double x, double z, boolean pinned) {
        double remaining = Math.max(1.0, r.plan.seconds() - r.t);
        long seed = r.key * 0x9E3779B97F4A7C15L ^ attackRecentred;
        var params = com.paulorchard.islandcraft.wormsofarrakis.rumble.Rumble.Params.of(r.plan.radius(), remaining).withMax(r.plan.maxSixteenths()).withSeed(seed)
                .withStrength(r.plan.asFractionFrom(r.t, remaining)).withShare(Tremor::share);
        var old = r.handle;
        r.handle = com.paulorchard.islandcraft.wormsofarrakis.rumble.Rumble.play(p.level(), x, z, params, viewersAt(p, x, z));
        r.retired.add(new Retired(old, r.t + FOLLOW_OVERLAP));
        attackRecentred++;
        if (pinned) WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: attack rumble of {} is pinned on the block they are held on ({}, {}) after {} s", p.getGameProfile().name(), fmt(x), fmt(z), fmt(r.t));
    }

    /**
     * The strike is of another size than the event (the huge fallback, prompt 19): from the choice on the rumble of every member of the event has the radius, height and effects of the STRIKE size. A
     * new rumble is started at the held block with the new numbers and the old one stops after the overlap (the claim rule restores a column only when nobody claims it: no fake block is left).
     */
    void resizeAttackRumbles(HuntEvent e, SizeTable.Size strikeSize) {
        double factor = SizeFactor.of(strikeSize.width);
        for (AttackRun r : new ArrayList<>(attackRuns.values())) {
            if (r.event != e) continue;
            ServerPlayer p = online.get(r.victim);
            if (p == null) continue;
            AttackRumble.Plan np = AttackRumble.plan(factor, cfg, 0);
            AttackRumble.Plan old = r.plan;
            r.plan = new AttackRumble.Plan(np.radius(), np.maxSixteenths(), np.start(), np.freezeSeconds(), old.seconds(), factor);
            r.fxPlan = Tremor.plan(1.0, factor, cfg);
            double x = r.follow != null ? r.follow.x() : p.getX(), z = r.follow != null ? r.follow.z() : p.getZ();
            recentre(r, p, x, z, true);
            WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: attack rumble of {} resized at the choice: radius {} to {} blocks, max {}/16 to {}/16 (the strike is a {} worm, the event a {} one)", p.getGameProfile().name(), fmt(old.radius()), fmt(r.plan.radius()), old.maxSixteenths(), r.plan.maxSixteenths(), strikeSize.label, e.size.label);
        }
    }

    private void stopAttackRun(AttackRun r, String why) {
        if (attackRuns.remove(r.key) == null) return;
        boolean was = r.handle.running();
        r.handle.stop();
        for (Retired o : r.retired) o.handle().stop();
        r.retired.clear();
        UUID id = r.victim;
        ServerPlayer p = online.get(id);
        WormsOfArrakis.LOGGER.info("[WormsOfArrakis] hunt: attack rumble of {} stopped after {} s: {} (cells restored: {}; {} viewer changes{})", p == null ? id.toString() : p.getGameProfile().name(), fmt(r.t), why, was ? "yes" : "already ended", r.viewerChanges, r.follow == null ? "" : "; centred again " + r.follow.recentred + " time(s)");
    }

    /** The attack rumble round one player stops now (they are released, killed, or gone). Returns true when one was running. */
    boolean stopAttackRumbleOf(UUID id, String why) {
        boolean any = false;
        for (AttackRun r : new ArrayList<>(attackRuns.values())) if (r.event != null && r.victim.equals(id)) { stopAttackRun(r, why); any = true; }
        return any;
    }

    /** Test and status: the number of attack rumbles running. */
    public int attackRumblesRunning() { return attackRuns.size(); }

    // ---- helpers ----

    private String names(List<UUID> ids) {
        List<String> l = new ArrayList<>();
        for (UUID id : ids) { ServerPlayer p = online.get(id); l.add(p == null ? id.toString() : p.getGameProfile().name()); }
        return String.join(", ", l);
    }

    static String trim(double v) { return v == Math.rint(v) ? Long.toString((long) v) : String.format(Locale.ROOT, "%.2f", v); }
    static String fmt(double v) { return String.format(Locale.ROOT, "%.2f", v); }
    static double factorOf(double width) { return SizeFactor.of(width); }
}
