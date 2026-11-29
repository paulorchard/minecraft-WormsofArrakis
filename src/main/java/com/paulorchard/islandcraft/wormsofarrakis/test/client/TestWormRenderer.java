package com.paulorchard.islandcraft.wormsofarrakis.test.client;

import com.geckolib.constant.dataticket.DataTicket;
import com.geckolib.renderer.GeoEntityRenderer;
import com.geckolib.renderer.base.BoneSnapshots;
import com.geckolib.renderer.base.RenderPassInfo;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.paulorchard.islandcraft.wormsofarrakis.WormsOfArrakis;
import com.paulorchard.islandcraft.wormsofarrakis.geometry.ChainMath;
import com.paulorchard.islandcraft.wormsofarrakis.geometry.Frustum;
import com.paulorchard.islandcraft.wormsofarrakis.geometry.HeadMouth;
import com.paulorchard.islandcraft.wormsofarrakis.path.MouthAnim;
import com.paulorchard.islandcraft.wormsofarrakis.geometry.ScaleMath;
import com.paulorchard.islandcraft.wormsofarrakis.geometry.ShingleMath;
import com.paulorchard.islandcraft.wormsofarrakis.geometry.WormMath;
import com.paulorchard.islandcraft.wormsofarrakis.path.HeadSpec;
import com.paulorchard.islandcraft.wormsofarrakis.path.Moves;
import com.paulorchard.islandcraft.wormsofarrakis.path.SurfaceProvider;
import com.paulorchard.islandcraft.wormsofarrakis.path.WormPose;
import com.paulorchard.islandcraft.wormsofarrakis.path.WormSkin;
import com.paulorchard.islandcraft.wormsofarrakis.test.MoveFactory;
import com.paulorchard.islandcraft.wormsofarrakis.test.TestFlags;
import com.paulorchard.islandcraft.wormsofarrakis.test.TestAnim;
import com.paulorchard.islandcraft.wormsofarrakis.test.TestWormEntity;
import com.paulorchard.islandcraft.wormsofarrakis.test.WormSpec;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;

/**
 * Renderer of the test worm (GeckoLib GeoEntityRenderer).
 * Per-frame hook for bones: adjustModelBonesForRender (GeoRenderer default method, called once per render pass with
 * the BoneSnapshots of this pass). Closer "loft" bypasses the bone model and submits generated quads through
 * SubmitNodeCollector.submitCustomGeometry.
 */
public class TestWormRenderer extends GeoEntityRenderer<TestWormEntity, EntityRenderState> {
    static final DataTicket<String> SPEC = DataTicket.create("arrakis_spec", String.class);
    static final DataTicket<Float> YAW = DataTicket.create("arrakis_yaw", Float.class);
    static final DataTicket<Double> AGE = DataTicket.create("arrakis_age", Double.class);
    static final DataTicket<Integer> ID = DataTicket.create("arrakis_id", Integer.class);

    private static final Map<String, Double> REACH = new HashMap<>();

    public TestWormRenderer(EntityRendererProvider.Context context) {
        super(context, new TestWormModel());
    }

    @Override
    public void addRenderData(TestWormEntity entity, Void relatedObject, EntityRenderState state, float partialTick) {
        state.addGeckolibData(SPEC, entity.getSpecString());
        state.addGeckolibData(YAW, entity.getYRot());
        state.addGeckolibData(AGE, entity.tickCount + (double) partialTick);
        state.addGeckolibData(ID, entity.getId());
    }

    /** Back faces culled (entityCutoutCull): the faces are one-sided, nothing shows from inside the tube. */
    @Override
    public RenderType getRenderType(EntityRenderState state, Identifier texture) {
        return RenderTypes.entityCutoutCull(texture);
    }

    /**
     * A 48-wide, 100-segment worm is hundreds of blocks long, far outside a normal entity box. The vanilla frustum test
     * uses this box, so it is made loose enough to cover everything the spec draws from every horizontal heading.
     */
    @Override
    protected AABB getBoundingBoxForCulling(TestWormEntity entity) {
        WormSpec spec = WormSpec.parse(entity.getSpecString());
        double reach = REACH.computeIfAbsent(spec.serialize(), k -> {
            int n = WormModels.faces(spec);
            return TestAnim.reach(spec, WormMath.circumradius(n, WormMath.FACE_WIDTH));
        });
        double x = entity.getX(), y = entity.getY(), z = entity.getZ();
        return new AABB(x - reach, y - 1, z - reach, x + reach, y + reach, z + reach);
    }

    @Override
    public void adjustRenderPose(RenderPassInfo<EntityRenderState> info) {
        // plain Entity has no body rotation of its own: rotate the model so model -Z (head side) is the entity's forward
        info.poseStack().mulPose(Axis.YP.rotationDegrees(-info.renderState().getGeckolibData(YAW)));
    }

    // ---- head-leading moves (prompts 03 and 04): the head is the lead ring of the chain, drawn with the skin ----

    private static final class MoveCache {
        String key;
        double s = Double.NaN;
        long swayTick;
        WormSkin skin;
        int exposed;
        double[] heights;
    }

    private static final Map<Integer, MoveCache> MOVE_CACHE = new HashMap<>();
    private static final Map<Integer, Integer> BODY_BUILDS = new HashMap<>();
    private static final Map<String, Integer> MESH_LAST = new HashMap<>();

    /** Prompt 10 (H4): counts the quads of a built mesh with a zero or tiny normal, a collapsed area or a NaN, and logs one line when the count changes (silent while it is 0). */
    private static void checkMesh(String part, int id, ShingleMath.Result r, String what) {
        com.paulorchard.islandcraft.wormsofarrakis.light.QuadCheck.Count c = com.paulorchard.islandcraft.wormsofarrakis.light.QuadCheck.check(r.v, r.quads);
        if (MESH_LAST.size() > 256) MESH_LAST.clear();
        Integer prev = MESH_LAST.put(id + part, c.bad());
        if (prev != null && prev == c.bad()) return;
        String line = com.paulorchard.islandcraft.wormsofarrakis.light.QuadCheck.line(part, what, c);
        if (line != null) WormsOfArrakis.LOGGER.warn(line);
    }
    private static final Map<Integer, Boolean> HOLD_LOGGED = new HashMap<>();
    private static final Map<Integer, String> PHASE_LAST = new HashMap<>();
    private static final Map<Long, Double> COLUMN_CACHE = new HashMap<>();
    private static String LAST_MOVE_LOG = "";

    /** The client has left a world: what is keyed by entity id or by a column of that world goes. The pure caches (REACH) stay. */
    static void resetWorldState() {
        MOVE_CACHE.clear();
        BODY_BUILDS.clear();
        MESH_LAST.clear();
        HOLD_LOGGED.clear();
        PHASE_LAST.clear();
        COLUMN_CACHE.clear();
        MOUTH_CACHE.clear();
        CACHE.clear();
    }

    /** The seed of the variety: the command's seed, or the entity id. */
    private static long seedFor(int entityId) {
        return TestFlags.seed >= 0 ? TestFlags.seed : entityId;
    }

    private static ShingleMath.Options visual(ShingleMath.Options base, int entityId) {
        return base.withVariety(TestFlags.stagger, seedFor(entityId), TestFlags.offset, TestFlags.jitter);
    }

    private static SurfaceProvider surfaceFor(EntityRenderState state) {
        if (!TestFlags.worldSurface) return SurfaceProvider.PLANE;
        double yawRad = Math.toRadians(state.getGeckolibData(YAW));
        double sx = state.x, sy = state.y, sz = state.z;
        return z -> {
            double wx = sx - Math.sin(yawRad) * z, wz = sz + Math.cos(yawRad) * z;
            long key = (((long) Math.floor(wx)) << 32) ^ (((long) Math.floor(wz)) & 0xFFFFFFFFL);
            Double h = COLUMN_CACHE.get(key);
            if (h == null) {
                net.minecraft.world.level.Level level = net.minecraft.client.Minecraft.getInstance().level;
                h = level == null ? 0.0 : (double) level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(wx), (int) Math.floor(wz));
                if (COLUMN_CACHE.size() > 4096) COLUMN_CACHE.clear();
                COLUMN_CACHE.put(key, h);
            }
            return h - sy;
        };
    }

    /** Head-leading move: the skin is drawn only for the segments above the base level (plus one neighbour each side); segment 0 is the head ring and carries the flaps. */
    private void submitMove(WormSpec spec, EntityRenderState state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera) {
        Moves.Move m = MoveFactory.get(spec);
        double age = state.getGeckolibData(AGE);
        double tau = MoveFactory.tau(spec, age);
        double[] at = m.at(tau);
        double s = at[0];
        Integer pid = state.getGeckolibData(ID);
        Moves.Move.PhaseAt phase = m.phaseAt(tau);
        double mouthDeg = MoveFactory.mouthAngle(spec, tau);
        if (!phase.name().equals(PHASE_LAST.put(pid, phase.name()))) {
            if (PHASE_LAST.size() > 64) { PHASE_LAST.clear(); PHASE_LAST.put(pid, phase.name()); }
            WormsOfArrakis.LOGGER.info("[WormsOfArrakis] {} phase {} t={}s (phase length {}s, script time {}s) mouth={}deg", m.label(), phase.name(),
                    String.format("%.2f", phase.t()), String.format("%.2f", phase.duration()), String.format("%.2f", tau), String.format("%.1f", mouthDeg));
        }
        int n = WormMath.faceCount(m.width);
        double linerMode = spec.p(16, 1);
        Integer id = state.getGeckolibData(ID);
        MoveCache c = MOVE_CACHE.get(id);
        String key = spec.serialize() + "|" + TestFlags.visualKey();
        long swayTick = MoveFactory.swayParams(spec).on() ? (long) Math.floor(tau * 20) : 0;   // prompt 11: the sway moves the rings every tick, also while the head stands still
        boolean rebuild = c == null || c.s != s || !key.equals(c.key) || TestFlags.worldSurface || c.swayTick != swayTick;
        long t0 = System.nanoTime();
        if (rebuild) {
            c = new MoveCache();
            c.key = key;
            c.s = s;
            c.swayTick = swayTick;
            WormPose pose = m.pose(s);
            ShingleMath.Options opt = visual(ShingleMath.Options.defaults(ScaleMath.LIP_LENGTH, linerMode > 0), id)
                    .withLinerColor(linerMode >= 1.5 ? ShingleMath.LINER_DARK : ShingleMath.LINER_TINT);
            c.skin = WormSkin.build(pose, n, m.r0, surfaceFor(state), opt, 0.0, MoveFactory.tailSpec(spec), m.width, MoveFactory.swayOffsets(spec, m, tau, pose.joints));
            c.exposed = pose.exposedBody(0);
            c.heights = m.headHeights(s);
            if (MOVE_CACHE.size() > 64) MOVE_CACHE.clear();
            MOVE_CACHE.put(id, c);
            if (BODY_BUILDS.merge(id, 1, Integer::sum) % 10 == 1) checkMesh("body", id, c.skin.result, m.label() + " W" + m.width + " n=" + n);
            if (c.skin.tail.quads > 0 && BODY_BUILDS.get(id) % 10 == 1) checkMesh("tail", id, c.skin.tail, m.label() + " W" + m.width + " segments=" + m.segments);   // prompt 10 (H4): every 10th rebuild is enough
            String sig = spec.mode() + n + "/" + m.segments + key;
            if (!sig.equals(LAST_MOVE_LOG)) {
                LAST_MOVE_LOG = sig;
                ShingleMath.Result x = c.skin.result;
                WormsOfArrakis.LOGGER.info("[WormsOfArrakis] path {}: width={} segments={} built segments {}..{} quads={} (liner/skin/lip/rims {}/{}/{}/{}) of which head flaps {}, HEAD_LENGTH={}, stagger={} seed={} offset={} jitter={}, liner inset {}..{}",
                        spec.mode(), m.width, m.segments, c.skin.from, c.skin.to, x.quads, x.byKind[0], x.byKind[1], x.byKind[2], x.byKind[3] + x.byKind[4], c.skin.flapQuads,
                        String.format("%.2f", HeadSpec.headLength(m.width)), TestFlags.stagger, seedFor(id), TestFlags.offset, TestFlags.jitter,
                        String.format("%.3f", x.linerInsetMin), String.format("%.3f", x.linerInsetUsed));
            }
        }
        long buildNs = System.nanoTime() - t0;
        ShingleStats.frame(rebuild, buildNs, c.skin.result, Math.max(0, c.skin.to - c.skin.from + 1), n);
        if (at[1] == 1) {
            if (HOLD_LOGGED.put(id, true) == null) {
                WormsOfArrakis.LOGGER.info("[WormsOfArrakis] path {} hold: exposed={} headBaseHeight={} headTopHeight={} (n={})", spec.mode(), c.exposed,
                        String.format("%.2f", c.heights[0]), String.format("%.2f", c.heights[1]), (int) spec.p(2, 0));
            }
        } else HOLD_LOGGED.remove(id);
        final ShingleMath.Result res = c.skin.result;
        int light = LightClient.lightFor(id, spec, state.lightCoords);
        poseStack.pushPose();
        poseStack.mulPose(Axis.YP.rotationDegrees(-state.getGeckolibData(YAW)));
        if (res.quads > 0) {
            collector.submitCustomGeometry(poseStack, RenderTypes.entityCutoutCull(TestWormModel.TEXTURE), (pose, buffer) -> {
                long s0 = System.nanoTime();
                Matrix4f mm = pose.pose();
                Matrix3f nm = pose.normal();
                Vector3f out = new Vector3f(), p = new Vector3f();
                float[] v = res.v;
                for (int q = 0; q < res.quads; q++) {
                    int b = q * 32;
                    int color = res.color[q];
                    nm.transform(v[b + 5], v[b + 6], v[b + 7], out);
                    for (int k = 0; k < 4; k++) {
                        int atv = b + k * 8;
                        mm.transformPosition(v[atv], v[atv + 1], v[atv + 2], p);
                        buffer.addVertex(p.x, p.y, p.z, color, v[atv + 3], v[atv + 4],
                                net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY, light, out.x, out.y, out.z);
                    }
                }
                ShingleStats.submitted(System.nanoTime() - s0);
            });
        }
        if (c.skin.tail.quads > 0) {   // prompt 10: the tapering tail of a crest, the same texture as the body (its quads are already in the model frame)
            final ShingleMath.Result tl = c.skin.tail;
            collector.submitCustomGeometry(poseStack, RenderTypes.entityCutoutCull(TestWormModel.TEXTURE), (pose, buffer) -> emit(tl, pose, new Matrix4f(), new Matrix3f(), buffer, light));
        }
        if (c.skin.hasHead()) submitMouth(spec, id, n, m, c.skin, id, mouthDeg, tau, poseStack, collector, light);
        poseStack.popPose();
    }

    // ---- prompt 08: the mouth (mandible shells, fixed throat, teeth), built in the head's local frame and cached per angle ----

    /** The flat vanilla texture of the throat (tinted by vertex colour; no PNG is shipped), and the teeth's two choices. */
    static final Identifier FLAT_TEXTURE = Identifier.parse("minecraft:textures/block/white_concrete.png");
    static final Identifier BONE_TEXTURE = Identifier.parse("minecraft:textures/block/bone_block_side.png");

    private static final class MouthCache {
        String key;
        int angleKey = -1;
        HeadMouth.Mesh mand, thr;
        int builds;          // rebuilds of the mandibles since the mouth last opened
        boolean closedLogged;
    }

    private static final Map<Integer, MouthCache> MOUTH_CACHE = new HashMap<>();
    private static String LAST_MOUTH_LOG = "";

    private void submitMouth(WormSpec spec, Integer pid, int n, Moves.Move m, WormSkin skin, Integer id, double mouthDeg, double tau,
                             PoseStack poseStack, SubmitNodeCollector collector, int light) {
        ShingleMath.Options opt = visual(ShingleMath.Options.defaults(ScaleMath.LIP_LENGTH, true), id);
        double R = m.r0;
        double delta0 = WormSkin.headDelta(opt, n);
        boolean teeth = MoveFactory.teethOn(spec);
        MouthCache mc = MOUTH_CACHE.get(pid);
        String key = n + "|" + R + "|" + m.width + "|" + delta0 + "|" + teeth + "|" + opt.jitter() + "|" + opt.seed() + "|" + HeadMouth.BONE_TEETH;
        if (mc == null || !key.equals(mc.key)) {
            if (MOUTH_CACHE.size() > 64) MOUTH_CACHE.clear();
            mc = new MouthCache();
            mc.key = key;
            mc.thr = HeadMouth.throat(m.width, n, R, delta0, teeth);   // fixed: built once
            checkMesh("throat", pid, mc.thr.flat, "W" + m.width + " n=" + n);
            checkMesh("teeth (throat)", pid, mc.thr.bristles, "W" + m.width + " n=" + n);
            MOUTH_CACHE.put(pid, mc);
        }
        int ak = MouthAnim.angleKey(mouthDeg);
        if (ak != mc.angleKey) {   // the cache key includes the mouth angle; once it is 0 (closed) it never changes again
            if (mouthDeg > 0 && mc.angleKey == 0) { mc.builds = 0; mc.closedLogged = false; }   // a new loop: the mouth is open again
            mc.mand = HeadMouth.mandibles(m.width, n, R, delta0, HeadSpec.coneHeight(m.width), ak / 10.0, opt, teeth);
            mc.angleKey = ak;
            mc.builds++;
            if (mc.builds % 5 == 1 || ak == 0) {
                checkMesh("shell", pid, mc.mand.shell, "W" + m.width + " n=" + n + " angle=" + ak / 10.0);
                checkMesh("teeth (mandibles)", pid, mc.mand.bristles, "W" + m.width + " n=" + n + " angle=" + ak / 10.0);
            }
            String sig = key + "|" + ak;
            if (ak == 0 || !LAST_MOUTH_LOG.startsWith(key)) {
                LAST_MOUTH_LOG = sig;
                WormsOfArrakis.LOGGER.info("[WormsOfArrakis] mouth build: width={} n={} R={} angle={}deg thickness={} blocks shell quads={} mandible teeth={} ({} quads, {} ms) throat quads={} throat teeth={} ({} quads, {} ms) teeth={}",
                        m.width, n, String.format("%.3f", R), String.format("%.1f", ak / 10.0), String.format("%.3f", mc.mand.thickness), mc.mand.shell.quads, mc.mand.mandibleTeeth,
                        mc.mand.toothQuads, String.format("%.2f", mc.mand.buildMs), mc.thr.flat.quads, mc.thr.throatTeeth, mc.thr.toothQuads, String.format("%.2f", mc.thr.buildMs), teeth ? "on" : "off");
            }
        }
        if (ak == 0 && !mc.closedLogged && (int) spec.p(8, 0) == MoveFactory.MOUTH_ANIM && spec.p(25, -1) < 0) {
            mc.closedLogged = true;
            WormsOfArrakis.LOGGER.info("[WormsOfArrakis] mouth closed t={}s (script time; {} mandible rebuilds since it opened, none from here until the loop restarts)", String.format("%.2f", tau % m.cycle), mc.builds);
        }
        var chain = skin.chain;
        double[][] F = chain.frame[0];
        double[] C = chain.center[0];
        final Matrix4f l2w = new Matrix4f((float) F[0][0], (float) F[1][0], (float) F[2][0], 0f, (float) F[0][1], (float) F[1][1], (float) F[2][1], 0f,
                (float) F[0][2], (float) F[1][2], (float) F[2][2], 0f, (float) C[0], (float) C[1], (float) C[2], 1f);
        final Matrix3f l2n = new Matrix3f((float) F[0][0], (float) F[1][0], (float) F[2][0], (float) F[0][1], (float) F[1][1], (float) F[2][1], (float) F[0][2], (float) F[1][2], (float) F[2][2]);
        final HeadMouth.Mesh mand = mc.mand, thr = mc.thr;
        // the shells keep back-face culling: the outer skin, the inner skin and the walls are separate faces wound for their own side
        collector.submitCustomGeometry(poseStack, RenderTypes.entityCutoutCull(TestWormModel.TEXTURE), (pose, buffer) -> emit(mand.shell, pose, l2w, l2n, buffer, light));
        // the throat and the bristles are single triangles seen from both sides: RenderTypes.entityCutout(texture) is the pipeline with withCull(false)
        collector.submitCustomGeometry(poseStack, RenderTypes.entityCutout(FLAT_TEXTURE), (pose, buffer) -> emit(thr.flat, pose, l2w, l2n, buffer, light));
        if (teeth) {
            Identifier tt = HeadMouth.BONE_TEETH ? BONE_TEXTURE : FLAT_TEXTURE;
            collector.submitCustomGeometry(poseStack, RenderTypes.entityCutout(tt), (pose, buffer) -> {
                emit(mand.bristles, pose, l2w, l2n, buffer, light);
                emit(thr.bristles, pose, l2w, l2n, buffer, light);
            });
        }
    }

    private static void emit(ShingleMath.Result res, PoseStack.Pose pose, Matrix4f l2w, Matrix3f l2n, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light) {
        if (res.quads == 0) return;
        Matrix4f mm = new Matrix4f(pose.pose()).mul(l2w);
        Matrix3f nm = new Matrix3f(pose.normal()).mul(l2n);
        Vector3f out = new Vector3f(), p = new Vector3f();
        float[] v = res.v;
        for (int q = 0; q < res.quads; q++) {
            int b = q * 32;
            int color = res.color[q];
            nm.transform(v[b + 5], v[b + 6], v[b + 7], out);
            for (int k = 0; k < 4; k++) {
                int atv = b + k * 8;
                mm.transformPosition(v[atv], v[atv + 1], v[atv + 2], p);
                buffer.addVertex(p.x, p.y, p.z, color, v[atv + 3], v[atv + 4], net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY, light, out.x, out.y, out.z);
            }
        }
    }


    @Override
    public void adjustModelBonesForRender(RenderPassInfo<EntityRenderState> info, BoneSnapshots bones) {
        WormSpec spec = WormSpec.parse(info.renderState().getGeckolibData(SPEC));
        if (spec.kind().equals("mouth") || spec.kind().equals("move")) {
            // the frame bones only orient each flap (120 degrees apart); the flaps themselves are moved by the GeckoLib animation
            for (int j = 0; j < MouthModel.FLAPS; j++) {
                final float rot = (float) (2 * Math.PI * j / MouthModel.FLAPS);
                bones.ifPresent("flap_frame_" + j, snap -> snap.setRotation(0f, 0f, rot));
            }
        }
        if (spec.kind().equals("chain") || spec.kind().equals("wave")) {
            double[][] a = TestAnim.angles(spec, info.renderState().getGeckolibData(AGE));
            int segs = a[0].length;
            for (int k = 1; k < segs; k++) {
                final int kk = k;
                bones.ifPresent("seg_" + k, snap -> snap.setRotation((float) a[1][kk], (float) a[0][kk], 0f));
            }
        }
    }

    @Override
    public void submit(EntityRenderState state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera) {
        WormSpec spec = WormSpec.parse(state.getGeckolibData(SPEC));
        if ((spec.kind().equals("chain") || spec.kind().equals("wave")) && spec.mode().equals("loft")) {
            submitLoft(spec, state, poseStack, collector);
            return;
        }
        if (spec.kind().equals("move")) {
            submitMove(spec, state, poseStack, collector, camera);
            return;
        }
        if ((spec.kind().equals("chain") || spec.kind().equals("wave")) && spec.mode().equals("shingle")) {
            submitShingle(spec, state, poseStack, collector);
            return;
        }
        super.submit(state, poseStack, collector, camera);
    }

    /** Closer c: code-generated skin. Every ring is a mitre ring shared by the two segments around a joint. */
    private void submitLoft(WormSpec spec, EntityRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
        int n = WormModels.faces(spec);
        double r = WormMath.circumradius(n, WormMath.FACE_WIDTH);
        int segs = (int) spec.p(1, 12);
        double len = spec.p(4, 2), taper = spec.p(5, 1);
        double[] radius = new double[segs + 1];
        for (int j = 0; j <= segs; j++) radius[j] = r * Math.pow(taper, j);
        double[][] a = TestAnim.angles(spec, state.getGeckolibData(AGE));
        ChainMath chain = new ChainMath(segs, len, r, a[0], a[1], radius);
        Frustum[] skin = new Frustum[segs];
        for (int k = 0; k < segs; k++) {
            skin[k] = Frustum.fromRings(n, chain.miterRing(k, false, n), chain.miterRing(k + 1, true, n));
        }
        int light = LightClient.lightFor(-1, spec, state.lightCoords);
        poseStack.pushPose();
        poseStack.mulPose(Axis.YP.rotationDegrees(-state.getGeckolibData(YAW)));
        collector.submitCustomGeometry(poseStack, RenderTypes.entityCutoutCull(TestWormModel.TEXTURE), (pose, buffer) -> {
            Matrix4f m = pose.pose();
            Matrix3f nm = pose.normal();
            Vector3f out = new Vector3f();
            for (Frustum f : skin) {
                for (int i = 0; i < f.n; i++) {
                    float[] q = f.quads[i];
                    nm.transform(f.normals[i][0], f.normals[i][1], f.normals[i][2], out);
                    for (int k = 0; k < 4; k++) {
                        Vector3f p = m.transformPosition(q[k * 5], q[k * 5 + 1], q[k * 5 + 2], new Vector3f());
                        buffer.addVertex(p.x, p.y, p.z, 0xFFFFFFFF, q[k * 5 + 3], q[k * 5 + 4],
                                net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY, light, out.x, out.y, out.z);
                    }
                }
            }
        });
        poseStack.popPose();
        if (!LOGGED_LOFT) {
            LOGGED_LOFT = true;
            WormsOfArrakis.LOGGER.info("[WormsOfArrakis] exp4 loft skin: submitCustomGeometry, {} segments x {} quads = {} quads per frame (rebuilt every frame)",
                    segs, n, segs * n);
        }
    }

    private static boolean LOGGED_LOFT;

    private static final class Cached {
        String key;
        double[] yaw, pitch;
        ShingleMath.Result res;
    }

    private static final Map<Integer, Cached> CACHE = new HashMap<>();
    private static boolean LOGGED_SHINGLE;

    /**
     * Prompt 02 skin: liner + plates with telescoping lips + rims, built from the chain frames by ShingleMath and drawn
     * with submitCustomGeometry. The built geometry is reused when no bone pose changed since the last frame.
     */
    private void submitShingle(WormSpec spec, EntityRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
        int n = WormModels.faces(spec);
        double r = WormMath.circumradius(n, WormMath.FACE_WIDTH);
        int segs = (int) spec.p(1, 12);
        int per = Math.max(1, (int) spec.p(6, 1));
        double base = spec.p(7, ScaleMath.LIP_LENGTH);
        boolean liner = spec.p(8, 1) > 0;
        boolean liner2 = spec.p(8, 1) >= 1.5;   // liner dark: the old 0x404040 tint
        double[][] a = TestAnim.angles(spec, state.getGeckolibData(AGE));
        Integer id = state.getGeckolibData(ID);
        Cached c = CACHE.get(id);
        String key = spec.serialize() + "|" + TestFlags.visualKey();
        boolean rebuild = c == null || !key.equals(c.key) || !java.util.Arrays.equals(c.yaw, a[0]) || !java.util.Arrays.equals(c.pitch, a[1]);
        long t0 = System.nanoTime();
        if (rebuild) {
            double[] radius = new double[segs + 1];
            java.util.Arrays.fill(radius, r);
            ChainMath chain = new ChainMath(segs, per * ScaleMath.PITCH, r, a[0], a[1], radius);
            c = new Cached();
            c.key = key;
            c.yaw = a[0].clone();
            c.pitch = a[1].clone();
            c.res = ShingleMath.build(chain, n, r, per, visual(ShingleMath.Options.defaults(base, liner), id).withLinerColor(liner2 ? ShingleMath.LINER_DARK : ShingleMath.LINER_TINT));
            if (CACHE.size() > 64) CACHE.clear();
            CACHE.put(id, c);
            if (!LOGGED_SHINGLE || !key.equals(LAST_LOGGED)) {
                LOGGED_SHINGLE = true;
                LAST_LOGGED = key;
                ShingleMath.Result x = c.res;
                WormsOfArrakis.LOGGER.info("[WormsOfArrakis] skin shingle: segments={} perBone={} faces={} liner={} (colour {}, inset {} blocks) quads liner/skin/lip/rimSkin/rimLip={}/{}/{}/{}/{} maxGap={} minGap={} lipBase={} uncoveredVertices={} cutVertices={} intersectionsLeft={}",
                        segs, per, n, liner ? "on" : "off", Integer.toHexString(liner2 ? ShingleMath.LINER_DARK : ShingleMath.LINER_TINT), String.format("%.3f", x.linerInsetUsed),
                        x.byKind[0], x.byKind[1], x.byKind[2], x.byKind[3], x.byKind[4], String.format("%.3f", x.maxGap), String.format("%.3f", x.minGap),
                        base, x.uncovered, x.cutVertices, x.uncutIntersections);
            }
        }
        long buildNs = System.nanoTime() - t0;
        ShingleStats.frame(rebuild, buildNs, c.res, segs, n);
        final ShingleMath.Result res = c.res;
        final int linerColor = liner2 ? ShingleMath.LINER_DARK : ShingleMath.LINER_TINT;
        int light = LightClient.lightFor(-1, spec, state.lightCoords);
        poseStack.pushPose();
        poseStack.mulPose(Axis.YP.rotationDegrees(-state.getGeckolibData(YAW)));
        collector.submitCustomGeometry(poseStack, RenderTypes.entityCutoutCull(TestWormModel.TEXTURE), (pose, buffer) -> {
            long s0 = System.nanoTime();
            Matrix4f m = pose.pose();
            Matrix3f nm = pose.normal();
            Vector3f out = new Vector3f(), p = new Vector3f();
            float[] v = res.v;
            for (int q = 0; q < res.quads; q++) {
                int b = q * 32;
                int color = res.color[q];
                nm.transform(v[b + 5], v[b + 6], v[b + 7], out);
                for (int k = 0; k < 4; k++) {
                    int at = b + k * 8;
                    m.transformPosition(v[at], v[at + 1], v[at + 2], p);
                    buffer.addVertex(p.x, p.y, p.z, color, v[at + 3], v[at + 4],
                            net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY, light, out.x, out.y, out.z);
                }
            }
            ShingleStats.submitted(System.nanoTime() - s0);
        });
        poseStack.popPose();
    }

    private static String LAST_LOGGED = "";
}
