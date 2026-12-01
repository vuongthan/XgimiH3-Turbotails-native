package com.turbotails.native2p;

import android.content.res.AssetManager;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.HashMap;
import java.util.Map;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

public class GameRenderer implements GLSurfaceView.Renderer {

    private final AssetManager assets;
    private final GameWorld world;
    private final InputManager input;
    private final Runnable onFrameTick;

    private int width = 1280, height = 720;
    private long lastNano = 0L;

    // Main 3D shader program
    private int prog3d;
    private int aPos, aNormal, aUV, aColor;
    private int uMVP, uModel, uCamPos, uSunDir, uFogColor, uFogDensity, uBaseColor, uEmissive, uHasTex, uTex;

    // Sky gradient shader program
    private int progSky;
    private int skyPos, skyCol, uSkyTop, uSkyBot;
    private int skyVbo;

    // Simple cube for item boxes & shield sphere/box
    private int boxVbo, boxIbo, boxICount;

    // Models cache
    private final MeshData[] kartMeshes = new MeshData[6];
    private final Map<String, MeshData> propMeshes = new HashMap<>();

    // Reusable matrices
    private final float[] matProj = new float[16];
    private final float[] matView = new float[16];
    private final float[] matVP = new float[16];
    private final float[] matModel = new float[16];
    private final float[] matNode = new float[16];
    private final float[] matTmp = new float[16];
    private final float[] matMVP = new float[16];

    // Smooth camera state for P1 and P2
    private final float[] camX = new float[2];
    private final float[] camY = new float[2];
    private final float[] camZ = new float[2];
    private final boolean[] camInit = new boolean[2];

    // ---- v2.2 visuals (ideas from the web version): painted textures, lighting, particles, shadows ----
    private int roadTex, groundTex, dotTex;
    private int uSpec, uExposure;
    private int progFx, fxPos, fxCol, fxSize, fxUV, uFxVP, uFxScale, uFxTex, uFxPoint;
    private float fxScale = 1f;
    private final FxSystem fx = new FxSystem();
    /** Blob shadows (6 karts x 6 vertices) in FxSystem's vertex layout. */
    private final FloatBuffer quadBuf = ByteBuffer.allocateDirect(6 * 6 * FxSystem.STRIDE * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    /** Additive glow sprites: start lights, item boxes. */
    private final FloatBuffer glowBuf = ByteBuffer.allocateDirect(96 * FxSystem.STRIDE * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private int glowCount = 0;
    private int bunVbo, bunIbo, bunICount;
    private TrackData bunFor = null;
    private final java.util.IdentityHashMap<GameWorld.Kart, boolean[]> kartPrev = new java.util.IdentityHashMap<>();
    private final java.util.IdentityHashMap<GameWorld.ActiveRocket, float[]> rocketPrev = new java.util.IdentityHashMap<>();
    private boolean[] coinPrev = new boolean[0];
    private boolean[] boxPrev = new boolean[0];

    // ---- v2.3: rainbow "?" item boxes, item icons from the 3D models, sky with sun + clouds, distant scenery ----
    private int itemBoxTex, cloudTex;
    private int itemBoxVbo, itemBoxIbo;
    private int uSelfLit;
    private int uSkyHorizon, uSkySun, uSkyInvVP, uSkyCloudTex, uSkyCloudOff, uSkyCloudAmt;
    private final float[] matSkyInv = new float[16];
    private final float[] matViewRot = new float[16];
    private int ringVbo, ringIbo, ringICount;
    private TrackData ringFor = null;
    private float farPlane = 950f;

    // ---- v2.4: full track scenery exported from the web version (GLES 3 instancing) ----
    private boolean gl3 = false;
    private SceneData scene = null;
    private TrackData sceneFor = null;
    private int progInst, uiVP, uiCamPos, uiSunDir, uiFogColor, uiFogDensity, uiEmissive, uiHasTex, uiTex, uiSpec, uiExposure, uiUnlit, uiAlpha;
    private int instVbo;
    private static final int INST_CAP = 24000;
    private final FloatBuffer instBuf = ByteBuffer.allocateDirect(INST_CAP * SceneData.INST_FLOATS * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final Map<String, float[]> propBounds = new HashMap<>();
    private volatile android.graphics.Bitmap[] itemIcons = new android.graphics.Bitmap[GameWorld.ItemType.values().length];

    /** HUD icon for an item (rendered once from the item's 3D model), or null while not ready. */
    public android.graphics.Bitmap itemIcon(GameWorld.ItemType t) {
        android.graphics.Bitmap[] a = itemIcons;
        return (t == null || t.ordinal() >= a.length) ? null : a[t.ordinal()];
    }

    /** Racer shown on the title-screen turntable (set by the HUD from the focused racer row), -1 = none. */
    private volatile int showcaseRacer = -1;

    public void setShowcaseRacer(int racerIdx) { showcaseRacer = racerIdx; }

    public GameRenderer(AssetManager assets, GameWorld world, InputManager input, Runnable onFrameTick) {
        this.assets = assets;
        this.world = world;
        this.input = input;
        this.onFrameTick = onFrameTick;
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        GLES20.glClearColor(0.04f, 0.08f, 0.22f, 1f);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        GLES20.glEnable(GLES20.GL_CULL_FACE);
        GLES20.glCullFace(GLES20.GL_BACK);

        buildShaders();
        buildSkyQuad();
        buildItemBoxCube();
        loadAllAssetsToGpu();
        roadTex = ProcTextures.road();
        groundTex = ProcTextures.ground();
        dotTex = ProcTextures.softDot();
        itemBoxTex = ProcTextures.itemBox();
        cloudTex = ProcTextures.clouds();
        ringFor = null;
        renderItemIcons();
        gl3 = SceneData.gles3();
        if (gl3) buildInstProgram();
        scene = null;      // GL context (re)created: scenery is reloaded on the next frame
        sceneFor = null;
        bunFor = null; // GL context (re)created: rebuild bunting buffers
        fx.clear();
        lastNano = System.nanoTime();
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int w, int h) {
        width = Math.max(1, w);
        height = Math.max(1, h);
    }

    public void resetCameras() {
        camInit[0] = false;
        camInit[1] = false;
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        long now = System.nanoTime();
        float dt = (now - lastNano) / 1e9f;
        lastNano = now;
        if (dt <= 0f || dt > 0.1f) dt = 0.016f;

        synchronized (world) {
            input.setInRace(world.state == GameWorld.State.INTRO || world.state == GameWorld.State.RACE);
            input.updateFrameInputs(world.twoPlayer);
            world.update(dt, input);
            if (onFrameTick != null) onFrameTick.run();

            // Ensure active track GPU buffers are built
            world.track.buildGpuGeometry();
            updateEffects(dt);

            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            GLES20.glViewport(0, 0, width, height);
            GLES20.glClearColor(0.05f, 0.08f, 0.16f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);

            if (world.twoPlayer && world.state != GameWorld.State.TITLE) {
                GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
                int gap = 4;
                if (world.splitTopBottom) {
                    int halfH = height / 2 - gap / 2;
                    // Player 1 = Top half (OpenGL y starts at bottom!)
                    renderViewport(0, 0, height / 2 + gap / 2, width, halfH, dt);
                    // Player 2 = Bottom half
                    renderViewport(1, 0, 0, width, halfH, dt);
                } else {
                    int halfW = width / 2 - gap / 2;
                    // Player 1 = Left half
                    renderViewport(0, 0, 0, halfW, height, dt);
                    // Player 2 = Right half
                    renderViewport(1, width / 2 + gap / 2, 0, halfW, height, dt);
                }
                GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            } else {
                renderViewport(0, 0, 0, width, height, dt);
            }

            if (world.state == GameWorld.State.TITLE && showcaseRacer >= 0) {
                renderShowcase(showcaseRacer);
            }
        }
    }

    /**
     * Title-screen turntable: the selected racer's kart + driver spinning on a podium in the
     * right-hand panel (canvas area x 60..96%, y 10..62%; the HUD draws the name around it).
     */
    private void renderShowcase(int racerIdx) {
        MeshData km = kartMeshes[racerIdx];
        if (km == null) return;
        int vx = Math.round(width * 0.60f);
        int vw = Math.round(width * 0.36f);
        int vy = Math.round(height * 0.38f); // GL origin is bottom-left
        int vh = Math.round(height * 0.52f);
        if (vw <= 0 || vh <= 0) return;

        GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
        GLES20.glViewport(vx, vy, vw, vh);
        GLES20.glScissor(vx, vy, vw, vh);
        int col = GameWorld.RACER_COLORS[racerIdx];
        GLES20.glClearColor(0.03f + ((col >> 16) & 0xFF) / 2550f, 0.05f + ((col >> 8) & 0xFF) / 2550f,
                0.14f + (col & 0xFF) / 2550f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);

        Matrix.perspectiveM(matProj, 0, 36f, vw / (float) vh, 0.3f, 60f);
        float ex = 0f, ey = 2.1f, ez = 6.4f;
        Matrix.setLookAtM(matView, 0, ex, ey, ez, 0f, 0.75f, 0f, 0f, 1f, 0f);
        Matrix.multiplyMM(matVP, 0, matProj, 0, matView, 0);

        GLES20.glUseProgram(prog3d);
        GLES20.glUniform3f(uCamPos, ex, ey, ez);
        GLES20.glUniform3f(uSunDir, 0.35f, 0.85f, 0.55f);
        GLES20.glUniform3fv(uFogColor, 1, world.track.fog, 0);
        GLES20.glUniform1f(uFogDensity, 0f);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);

        // Podium
        Matrix.setIdentityM(matModel, 0);
        Matrix.translateM(matModel, 0, 0f, -0.16f, 0f);
        Matrix.rotateM(matModel, 0, (world.worldTime * 30f) % 360f, 0f, 1f, 0f);
        Matrix.scaleM(matModel, 0, 1.75f, 0.12f, 1.75f);
        GLES20.glUniform3f(uEmissive, 0.05f, 0.05f, 0.08f);
        drawStaticBuffers(boxVbo, boxIbo, boxICount, matModel);
        GLES20.glUniform3f(uEmissive, 0f, 0f, 0f);

        // Kart + driver, slowly turning, wheels rolling and tail wagging
        Matrix.setIdentityM(matModel, 0);
        Matrix.rotateM(matModel, 0, (world.worldTime * 30f + 200f) % 360f, 0f, 1f, 0f);
        float spinDeg = (world.worldTime * 220f) % 360f;
        float steerDeg = (float) Math.sin(world.worldTime * 1.3f) * 18f;
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        for (MeshData.Node nd : km.nodes) {
            Matrix.setIdentityM(matNode, 0);
            Matrix.translateM(matNode, 0, nd.trans[0], nd.trans[1], nd.trans[2]);
            if (nd.name.startsWith("wheel_F")) {
                Matrix.rotateM(matNode, 0, steerDeg, 0f, 1f, 0f);
                Matrix.rotateM(matNode, 0, spinDeg, 1f, 0f, 0f);
            } else if (nd.name.startsWith("wheel_R")) {
                Matrix.rotateM(matNode, 0, spinDeg, 1f, 0f, 0f);
            } else if (nd.name.startsWith("Wob_")) {
                Matrix.rotateM(matNode, 0, (float) Math.sin(world.worldTime * 8f) * 14f, 0f, 1f, 0f);
            }
            Matrix.scaleM(matNode, 0, nd.scale[0], nd.scale[1], nd.scale[2]);
            Matrix.multiplyMM(matTmp, 0, matModel, 0, matNode, 0);
            drawNodeSubmeshes(km, nd, matTmp, 0f, 0f, 0f);
        }
        GLES20.glEnable(GLES20.GL_CULL_FACE);

        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GLES20.glViewport(0, 0, width, height);
    }

    private void renderViewport(int playerSlot, int vx, int vy, int vw, int vh, float dt) {
        if (vw <= 0 || vh <= 0) return;
        GLES20.glViewport(vx, vy, vw, vh);
        GLES20.glScissor(vx, vy, vw, vh);
        GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT);

        // 1-2. Camera setup (the sky needs the view matrix, so it is drawn right after)
        if (ringFor != world.track) buildRing(world.track);
        ensureScene();
        float aspect = vw / (float) vh;
        GameWorld.Kart focus = world.getPlayerKart(playerSlot);
        if (world.state == GameWorld.State.TITLE && showcaseRacer >= 0) {
            // Title demo camera follows the racer currently being chosen
            for (GameWorld.Kart k : world.karts) {
                if (k.racerIdx == showcaseRacer) { focus = k; break; }
            }
        }
        float fov = (focus != null ? 60f + focus.camBoost * 9f : 62f);
        if (world.twoPlayer && world.splitTopBottom) fov += 4f;
        Matrix.perspectiveM(matProj, 0, fov, aspect, 0.5f, farPlane);

        float cx, cy, cz, lx, ly, lz;
        if (world.state == GameWorld.State.TITLE) {
            // Showcase selected kart or follow lead demo kart
            float ang = world.worldTime * 0.32f;
            if (focus != null) {
                cx = focus.x - (float) Math.sin(focus.heading + Math.sin(ang) * 0.5f) * 9.5f;
                cy = focus.y + 3.6f;
                cz = focus.z - (float) Math.cos(focus.heading + Math.sin(ang) * 0.5f) * 9.5f;
                lx = focus.x;
                ly = focus.y + 1.1f;
                lz = focus.z;
            } else {
                cx = 0; cy = 12; cz = 75; lx = 0; ly = 2; lz = 60;
            }
        } else if (focus != null) {
            float distBack = 7.4f + focus.camBoost * 1.1f;
            float targetX = focus.x - (float) Math.sin(focus.heading) * distBack;
            float targetY = focus.y + 3.25f;
            float targetZ = focus.z - (float) Math.cos(focus.heading) * distBack;
            if (!camInit[playerSlot]) {
                camX[playerSlot] = targetX;
                camY[playerSlot] = targetY;
                camZ[playerSlot] = targetZ;
                camInit[playerSlot] = true;
            } else {
                float k = Math.min(1f, dt * 11f);
                camX[playerSlot] += (targetX - camX[playerSlot]) * k;
                camY[playerSlot] += (targetY - camY[playerSlot]) * k;
                camZ[playerSlot] += (targetZ - camZ[playerSlot]) * k;
            }
            cx = camX[playerSlot];
            cy = camY[playerSlot];
            cz = camZ[playerSlot];
            lx = focus.x + (float) Math.sin(focus.heading) * 6.5f;
            ly = focus.y + 1.25f;
            lz = focus.z + (float) Math.cos(focus.heading) * 6.5f;
        } else {
            cx = 0; cy = 10; cz = 75; lx = 0; ly = 2; lz = 60;
        }

        Matrix.setLookAtM(matView, 0, cx, cy, cz, lx, ly, lz, 0f, 1f, 0f);
        Matrix.multiplyMM(matVP, 0, matProj, 0, matView, 0);
        drawSky();

        // 3. Setup 3D shader globals
        GLES20.glUseProgram(prog3d);
        GLES20.glUniform3f(uCamPos, cx, cy, cz);
        GLES20.glUniform3f(uSunDir, 0.45f, 0.78f, 0.42f);
        GLES20.glUniform3fv(uFogColor, 1, world.track.fog, 0);
        GLES20.glUniform1f(uFogDensity, "sky".equals(world.track.id) ? 0.0018f : 0.0024f);
        GLES20.glUniform4f(uBaseColor, 1f, 1f, 1f, 1f);
        GLES20.glUniform3f(uEmissive, 0f, 0f, 0f);
        GLES20.glUniform1f(uExposure, 0.92f);
        GLES20.glUniform1f(uSelfLit, 0f);
        fxScale = vh * matProj[5] * 0.5f;

        // 4. Draw Environment + Road + Pads (identity model matrix)
        Matrix.setIdentityM(matModel, 0);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        if (world.track.envICount > 0) {
            GLES20.glUniform1f(uSpec, 0.05f);
            if (scene != null) {
                // Web terrain replaces the ground grid: keep only the sea / lava / cloud plane (first quad), at the web's water level
                if (!world.track.noGround) Matrix.translateM(matModel, 0, 0f, "volcano".equals(world.track.id) ? 1.5f : 1.2f, 0f);
                drawStaticTex(world.track.envVbo, world.track.envIbo, Math.min(6, world.track.envICount), matModel, groundTex);
                Matrix.setIdentityM(matModel, 0);
            } else {
                drawStaticTex(world.track.envVbo, world.track.envIbo, world.track.envICount, matModel, groundTex);
            }
        }
        if (ringICount > 0) {
            // Distant islands / mountains: lighter fog so they stay visible as a skyline
            GLES20.glUniform1f(uFogDensity, 0.0011f);
            GLES20.glUniform1f(uSpec, 0.03f);
            drawStaticTex(ringVbo, ringIbo, ringICount, matModel, groundTex);
            GLES20.glUniform1f(uFogDensity, "sky".equals(world.track.id) ? 0.0018f : 0.0024f);
        }
        if (scene == null) {
            GLES20.glUniform1f(uSpec, 0.22f);
            drawStaticTex(world.track.roadVbo, world.track.roadIbo, world.track.roadICount, matModel, roadTex);
        }
        if (world.track.padICount > 0) {
            GLES20.glUniform1f(uSpec, 0.4f);
            GLES20.glUniform3f(uEmissive, 0.15f, 0.25f, 0.35f);
            drawStaticBuffers(world.track.padVbo, world.track.padIbo, world.track.padICount, matModel);
            GLES20.glUniform3f(uEmissive, 0f, 0f, 0f);
        }
        GLES20.glEnable(GLES20.GL_CULL_FACE);

        // 4b. Soft blob shadows under karts (drawn on the road, before the karts themselves)
        drawBlobShadows();
        GLES20.glUseProgram(prog3d);
        GLES20.glUniform1f(uSpec, 0.15f);

        // 5. Track scenery: the web version's full scene when available, else the old native props
        if (scene != null) {
            drawScene(cx, cy, cz);
            GLES20.glUseProgram(prog3d);
        }
        float maxDist2 = 240f * 240f;
        for (GameWorld.SceneryProp sp : (scene != null ? java.util.Collections.<GameWorld.SceneryProp>emptyList() : world.props)) {
            float dx = sp.x - cx, dz = sp.z - cz;
            if (dx * dx + dz * dz > maxDist2) continue;
            MeshData md = propMeshes.get(sp.model);
            if (md == null) continue;
            Matrix.setIdentityM(matModel, 0);
            Matrix.translateM(matModel, 0, sp.x, sp.y, sp.z);
            Matrix.rotateM(matModel, 0, (float) Math.toDegrees(sp.rotY), 0f, 1f, 0f);
            Matrix.scaleM(matModel, 0, sp.scale, sp.scale, sp.scale);
            drawMesh(md, matModel, 0f, 0f, 0f);
        }

        // 6. Draw Coins
        MeshData coinMesh = propMeshes.get("coin");
        GLES20.glUniform1f(uSpec, 0.9f);
        if (coinMesh != null) {
            float spinDeg = (world.worldTime * 190f) % 360f;
            for (GameWorld.CoinObj c : world.coins) {
                if (c.respawnT > 0f) continue;
                float dx = c.x - cx, dz = c.z - cz;
                if (dx * dx + dz * dz > 160f * 160f) continue;
                Matrix.setIdentityM(matModel, 0);
                Matrix.translateM(matModel, 0, c.x, c.y + (float) Math.sin(world.worldTime * 4f + c.x) * 0.18f, c.z);
                Matrix.rotateM(matModel, 0, spinDeg, 0f, 1f, 0f);
                Matrix.scaleM(matModel, 0, 1.35f, 1.35f, 1.35f);
                drawMesh(coinMesh, matModel, 0.18f, 0.14f, 0.02f);
            }
        }

        // 7. Draw Spinning Item Boxes: rainbow "?" cubes, self-lit like the web version
        float boxRot = (world.worldTime * 80f) % 360f;
        GLES20.glUniform1f(uSpec, 0.6f);
        for (GameWorld.ItemBoxObj b : world.boxes) {
            if (b.respawnT > 0f) continue;
            float dx = b.x - cx, dz = b.z - cz;
            if (dx * dx + dz * dz > 180f * 180f) continue;
            Matrix.setIdentityM(matModel, 0);
            Matrix.translateM(matModel, 0, b.x, b.y + (float) Math.sin(world.worldTime * 3.5f + b.z) * 0.25f, b.z);
            Matrix.rotateM(matModel, 0, boxRot + b.x * 7f, 0f, 1f, 0f);
            Matrix.rotateM(matModel, 0, 16f, 1f, 0f, 1f);
            GLES20.glUniform1f(uSelfLit, 0.5f + 0.12f * (float) Math.sin(world.worldTime * 6f + b.x));
            drawStaticTex(itemBoxVbo, itemBoxIbo, boxICount, matModel, itemBoxTex);
        }
        GLES20.glUniform1f(uSelfLit, 0f);

        // 8. Draw Active Rockets
        MeshData rocketMesh = propMeshes.get("rocket");
        if (rocketMesh != null) {
            for (GameWorld.ActiveRocket r : world.rockets) {
                Matrix.setIdentityM(matModel, 0);
                Matrix.translateM(matModel, 0, r.x, r.y, r.z);
                Matrix.rotateM(matModel, 0, (float) Math.toDegrees(r.heading), 0f, 1f, 0f);
                Matrix.scaleM(matModel, 0, 1.4f, 1.4f, 1.4f);
                drawMesh(rocketMesh, matModel, 0.35f, 0.12f, 0.04f);
            }
        }

        // 9. Draw Karts (with steering wheels, spinning tires, banking, trick flip, wagging tail!)
        GLES20.glUniform1f(uSpec, 0.55f);
        for (GameWorld.Kart k : world.karts) {
            drawKart(k);
        }

        // 10. Start lights, bunting, then glows and particles (transparent, last)
        glowCount = 0;
        glowBuf.clear();
        GLES20.glUniform1f(uSpec, 0.3f);
        if (scene == null) {
            drawStartLights();
            drawBunting();
        }
        for (GameWorld.ItemBoxObj b : world.boxes) {
            if (b.respawnT > 0f) continue;
            float dx = b.x - cx, dz = b.z - cz;
            if (dx * dx + dz * dz > 140f * 140f) continue;
            addGlow(b.x, b.y, b.z, 3.6f, 1f, 0.9f, 0.55f, 0.32f);
        }
        drawFx(glowBuf, glowCount, GLES20.GL_POINTS, true, true);
        drawFx(fx.buf, fx.fill(false), GLES20.GL_POINTS, false, true);
        drawFx(fx.buf, fx.fill(true), GLES20.GL_POINTS, true, true);
    }

    // ================= v2.2 visuals =================

    private void drawStaticTex(int vbo, int ibo, int iCount, float[] modelM, int tex) {
        Matrix.multiplyMM(matMVP, 0, matVP, 0, modelM, 0);
        GLES20.glUniformMatrix4fv(uMVP, 1, false, matMVP, 0);
        GLES20.glUniformMatrix4fv(uModel, 1, false, modelM, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glUniform1i(uTex, 0);
        GLES20.glUniform1f(uHasTex, 1f);
        GLES20.glUniform4f(uBaseColor, 1f, 1f, 1f, 1f);

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo);
        bindVertexAttribs();
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, iCount, GLES20.GL_UNSIGNED_SHORT, 0);
        unbindVertexAttribs();
    }

    /** Item-box cube used as a tinted block (start-light housing and lamps). */
    private void drawTintedBox(float[] modelM, float r, float g, float b, float er, float eg, float eb) {
        Matrix.multiplyMM(matMVP, 0, matVP, 0, modelM, 0);
        GLES20.glUniformMatrix4fv(uMVP, 1, false, matMVP, 0);
        GLES20.glUniformMatrix4fv(uModel, 1, false, modelM, 0);
        GLES20.glUniform1f(uHasTex, 0f);
        GLES20.glUniform4f(uBaseColor, r, g, b, 1f);
        GLES20.glUniform3f(uEmissive, er, eg, eb);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, boxVbo);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, boxIbo);
        bindVertexAttribs();
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, boxICount, GLES20.GL_UNSIGNED_SHORT, 0);
        unbindVertexAttribs();
        GLES20.glUniform4f(uBaseColor, 1f, 1f, 1f, 1f);
        GLES20.glUniform3f(uEmissive, 0f, 0f, 0f);
    }

    private void addGlow(float x, float y, float z, float size, float r, float g, float b, float a) {
        if (glowCount >= 96) return;
        glowBuf.put(x).put(y).put(z).put(r).put(g).put(b).put(a).put(size).put(0f).put(0f);
        glowCount++;
    }

    /** Draws FxSystem-layout vertices (points or textured triangles) with the soft dot texture. */
    private void drawFx(FloatBuffer fb, int verts, int mode, boolean additive, boolean points) {
        if (verts <= 0) return;
        GLES20.glUseProgram(progFx);
        GLES20.glUniformMatrix4fv(uFxVP, 1, false, matVP, 0);
        GLES20.glUniform1f(uFxScale, fxScale);
        GLES20.glUniform1f(uFxPoint, points ? 1f : 0f);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dotTex);
        GLES20.glUniform1i(uFxTex, 0);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, additive ? GLES20.GL_ONE : GLES20.GL_ONE_MINUS_SRC_ALPHA);
        GLES20.glDepthMask(false);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);

        int stride = FxSystem.STRIDE * 4;
        fb.position(0);
        GLES20.glVertexAttribPointer(fxPos, 3, GLES20.GL_FLOAT, false, stride, fb);
        fb.position(3);
        GLES20.glVertexAttribPointer(fxCol, 4, GLES20.GL_FLOAT, false, stride, fb);
        fb.position(7);
        GLES20.glVertexAttribPointer(fxSize, 1, GLES20.GL_FLOAT, false, stride, fb);
        fb.position(8);
        GLES20.glVertexAttribPointer(fxUV, 2, GLES20.GL_FLOAT, false, stride, fb);
        fb.position(0);
        GLES20.glEnableVertexAttribArray(fxPos);
        GLES20.glEnableVertexAttribArray(fxCol);
        GLES20.glEnableVertexAttribArray(fxSize);
        GLES20.glEnableVertexAttribArray(fxUV);
        GLES20.glDrawArrays(mode, 0, verts);
        GLES20.glDisableVertexAttribArray(fxPos);
        GLES20.glDisableVertexAttribArray(fxCol);
        GLES20.glDisableVertexAttribArray(fxSize);
        GLES20.glDisableVertexAttribArray(fxUV);

        GLES20.glEnable(GLES20.GL_CULL_FACE);
        GLES20.glDepthMask(true);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glUseProgram(prog3d);
    }

    private void drawBlobShadows() {
        quadBuf.clear();
        int n = 0;
        TrackData t = world.track;
        for (GameWorld.Kart k : world.karts) {
            if (n >= 36) break;
            float s = k.shrinkT > 0f ? 0.6f : 1f;
            float groundY = (k.trackIdx >= 0 && k.trackIdx < t.N) ? t.py[k.trackIdx] + 0.08f : k.y + 0.06f;
            float lift = Math.max(0f, k.y - groundY);
            float alpha = 0.55f * Math.max(0.15f, 1f - lift / 6f);
            float hw = 1.3f * s, hl = 1.8f * s;
            float sh = (float) Math.sin(k.heading), ch = (float) Math.cos(k.heading);
            float[][] c = {{-hw, -hl, 0f, 0f}, {hw, -hl, 1f, 0f}, {hw, hl, 1f, 1f}, {-hw, hl, 0f, 1f}};
            int[] order = {0, 1, 2, 0, 2, 3};
            for (int o : order) {
                float lx = c[o][0], lz = c[o][1];
                quadBuf.put(k.x + ch * lx + sh * lz).put(groundY).put(k.z - sh * lx + ch * lz);
                quadBuf.put(0f).put(0f).put(0f).put(alpha).put(0f).put(c[o][2]).put(c[o][3]);
                n++;
            }
        }
        GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL);
        GLES20.glPolygonOffset(-1f, -2f);
        drawFx(quadBuf, n, GLES20.GL_TRIANGLES, false, false);
        GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL);
    }

    /** Three-lamp start light above the grid: red one by one with the countdown, then all green. */
    private void drawStartLights() {
        boolean intro = world.state == GameWorld.State.INTRO;
        if (!intro && !(world.state == GameWorld.State.RACE && world.stateTime < 1.6f)) return;
        TrackData t = world.track;
        if (t.N < 4) return;
        int i0 = 2;
        float bx = t.px[i0], by = t.py[i0] + 7.2f, bz = t.pz[i0];
        float headDeg = (float) Math.toDegrees(Math.atan2(t.tx[i0], t.tz[i0]));
        float rx = -t.tz[i0], rz = t.tx[i0];

        Matrix.setIdentityM(matModel, 0);
        Matrix.translateM(matModel, 0, bx, by, bz);
        Matrix.rotateM(matModel, 0, headDeg, 0f, 1f, 0f);
        Matrix.scaleM(matModel, 0, 2.6f, 0.7f, 0.35f);
        drawTintedBox(matModel, 0.08f, 0.08f, 0.1f, 0f, 0f, 0f);

        int cnt = world.lastCountdown;
        boolean green = !intro || cnt <= 0;
        int lit = green ? 3 : Math.max(0, Math.min(3, 4 - cnt));
        for (int l = 0; l < 3; l++) {
            float off = (l - 1) * 1.6f;
            float lx = bx + rx * off - t.tx[i0] * 0.45f;
            float lz = bz + rz * off - t.tz[i0] * 0.45f;
            Matrix.setIdentityM(matModel, 0);
            Matrix.translateM(matModel, 0, lx, by, lz);
            Matrix.rotateM(matModel, 0, headDeg, 0f, 1f, 0f);
            Matrix.scaleM(matModel, 0, 0.5f, 0.5f, 0.2f);
            boolean on = l < lit;
            if (!on) {
                drawTintedBox(matModel, 0.18f, 0.18f, 0.2f, 0f, 0f, 0f);
            } else if (green) {
                drawTintedBox(matModel, 0.2f, 1f, 0.3f, 0.3f, 1.4f, 0.4f);
                addGlow(lx, by, lz, 3.4f, 0.3f, 1f, 0.4f, 0.75f);
            } else {
                drawTintedBox(matModel, 1f, 0.15f, 0.1f, 1.4f, 0.2f, 0.1f);
                addGlow(lx, by, lz, 3.4f, 1f, 0.25f, 0.15f, 0.75f);
            }
        }
    }

    /** Strings of coloured pennants across the track around the start / finish line. */
    private void drawBunting() {
        TrackData t = world.track;
        if (bunFor != t) buildBunting(t);
        if (bunICount <= 0) return;
        Matrix.setIdentityM(matModel, 0);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        GLES20.glUniform3f(uEmissive, 0.22f, 0.22f, 0.22f);
        drawStaticBuffers(bunVbo, bunIbo, bunICount, matModel);
        GLES20.glUniform3f(uEmissive, 0f, 0f, 0f);
        GLES20.glEnable(GLES20.GL_CULL_FACE);
    }

    private void buildBunting(TrackData t) {
        if (bunVbo != 0) GLES20.glDeleteBuffers(2, new int[]{bunVbo, bunIbo}, 0);
        bunVbo = bunIbo = 0;
        bunICount = 0;
        bunFor = t;
        if (t.N < 20) return;
        float[][] pal = {{1f, 0.25f, 0.3f}, {1f, 0.82f, 0.2f}, {0.2f, 0.8f, 0.45f}, {0.25f, 0.55f, 1f}, {0.95f, 0.45f, 0.95f}};
        java.util.List<Float> v = new java.util.ArrayList<>();
        java.util.List<Short> idx = new java.util.ArrayList<>();
        int flags = 12;
        for (int k = -54; k <= 72; k += 9) {
            int i = TrackData.wrapIdx(k, t.N);
            if (t.inGap(i)) continue;
            float half = t.wall[i] + 1.6f;
            float rx = -t.tz[i], rz = t.tx[i];
            float lx = t.px[i] - rx * half, lz = t.pz[i] - rz * half;
            float span = half * 2f;
            float top = t.py[i] + 6.6f;
            for (int f = 0; f < flags; f++) {
                float s0 = f / (float) flags, s1 = (f + 0.8f) / flags, sm = (s0 + s1) * 0.5f;
                float y0 = top - 4f * 1.1f * s0 * (1f - s0);
                float y1 = top - 4f * 1.1f * s1 * (1f - s1);
                float ym = top - 4f * 1.1f * sm * (1f - sm) - 0.95f;
                float[] col = pal[(f + Math.abs(k)) % pal.length];
                int base = v.size() / 11;
                float[][] pts = {
                        {lx + rx * span * s0, y0, lz + rz * span * s0},
                        {lx + rx * span * s1, y1, lz + rz * span * s1},
                        {lx + rx * span * sm, ym, lz + rz * span * sm}};
                for (float[] p : pts) {
                    v.add(p[0]); v.add(p[1]); v.add(p[2]);
                    v.add(-t.tx[i]); v.add(0.3f); v.add(-t.tz[i]);
                    v.add(0f); v.add(0f);
                    v.add(col[0]); v.add(col[1]); v.add(col[2]);
                }
                idx.add((short) base); idx.add((short) (base + 1)); idx.add((short) (base + 2));
            }
        }
        if (idx.isEmpty()) return;
        float[] va = new float[v.size()];
        for (int i = 0; i < va.length; i++) va[i] = v.get(i);
        short[] ia = new short[idx.size()];
        for (int i = 0; i < ia.length; i++) ia[i] = idx.get(i);
        FloatBuffer fb = ByteBuffer.allocateDirect(va.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        fb.put(va).position(0);
        ShortBuffer sb = ByteBuffer.allocateDirect(ia.length * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
        sb.put(ia).position(0);
        int[] ids = new int[2];
        GLES20.glGenBuffers(2, ids, 0);
        bunVbo = ids[0];
        bunIbo = ids[1];
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, bunVbo);
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, va.length * 4, fb, GLES20.GL_STATIC_DRAW);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, bunIbo);
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, ia.length * 2, sb, GLES20.GL_STATIC_DRAW);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
        bunICount = ia.length;
    }

    private int chance(float expected) {
        int n = (int) expected;
        if (fx.rng.nextFloat() < expected - n) n++;
        return n;
    }

    /** Spawns particles from what happened in the world this frame, then moves them. GL thread, world locked. */
    private void updateEffects(float dt) {
        if (world.state == GameWorld.State.PAUSED) return;
        if (!world.karts.isEmpty() && !kartPrev.isEmpty() && !kartPrev.containsKey(world.karts.get(0))) {
            kartPrev.clear(); // new race / title demo: new kart objects
        }
        for (GameWorld.Kart k : world.karts) {
            float sh = (float) Math.sin(k.heading), ch = (float) Math.cos(k.heading);
            float bx = -sh, bz = -ch;          // backwards
            float rxv = ch, rzv = -sh;         // right
            float rearX = k.x + bx * 1.15f, rearZ = k.z + bz * 1.15f;

            if (k.drifting && k.onGround) {
                // Mini-turbo tiers like the web version: white -> blue (0.55 s) -> orange (1.3 s)
                float cr, cg, cb;
                if (k.driftTime > 1.3f) { cr = 1f; cg = 0.5f; cb = 0.1f; }
                else if (k.driftTime > 0.55f) { cr = 0.3f; cg = 0.7f; cb = 1f; }
                else { cr = 1f; cg = 0.95f; cb = 0.75f; }
                for (int side = -1; side <= 1; side += 2) {
                    int n = chance(dt * 30f);
                    if (n > 0) fx.sparks(rearX + rxv * side * 0.85f, k.y + 0.15f, rearZ + rzv * side * 0.85f, n, 3.5f, cr, cg, cb, 0.32f);
                }
                if (fx.rng.nextFloat() < dt * 9f) fx.smoke(rearX, k.y + 0.2f, rearZ, 1, 0.85f, 0.85f, 0.88f, 0.3f, 0.5f, 1.6f, 0.7f);
            }
            if (k.boost > 0f) {
                float pow = Math.min(1f, Math.max(0f, (k.boostPow - 1f) * 2.5f));
                for (int side = -1; side <= 1; side += 2) {
                    int n = chance(dt * 45f);
                    for (int q = 0; q < n; q++) fx.flame(rearX + rxv * side * 0.35f, k.y + 0.55f, rearZ + rzv * side * 0.35f, bx, bz, pow);
                }
                if (fx.rng.nextFloat() < dt * 8f) fx.smoke(rearX, k.y + 0.6f, rearZ, 1, 0.5f, 0.5f, 0.55f, 0.35f, 0.4f, 1.4f, 0.6f);
            }
            if (k.starT > 0f && fx.rng.nextFloat() < dt * 30f) {
                float hue = (world.worldTime * 2f + k.slot) % 1f;
                fx.sparkle(k.x, k.y + 1f, k.z, 1, 1.5f,
                        0.6f + 0.4f * (float) Math.sin(hue * 6.28f), 0.6f + 0.4f * (float) Math.sin(hue * 6.28f + 2.1f),
                        0.6f + 0.4f * (float) Math.sin(hue * 6.28f + 4.2f));
            }

            boolean spin = k.spinT > 0f, shrink = k.shrinkT > 0f, fin = k.finished;
            boolean[] p = kartPrev.get(k);
            if (p == null) {
                kartPrev.put(k, new boolean[]{spin, shrink, fin});
                continue;
            }
            if (spin && !p[0]) {
                fx.sparks(k.x, k.y + 0.8f, k.z, 22, 6f, 1f, 0.85f, 0.3f, 0.5f);
                fx.smoke(k.x, k.y + 0.5f, k.z, 6, 0.6f, 0.6f, 0.65f, 0.5f, 0.8f, 2.4f, 0.9f);
            }
            if (shrink && !p[1]) fx.sparks(k.x, k.y + 1f, k.z, 26, 7f, 0.55f, 0.8f, 1f, 0.6f);
            if (fin && !p[2] && k.isHuman()) fx.confetti(k.x, k.y + 2f, k.z, 120);
            p[0] = spin; p[1] = shrink; p[2] = fin;
        }

        int nc = world.coins.size();
        if (coinPrev.length != nc) {
            coinPrev = new boolean[nc];
            for (int i = 0; i < nc; i++) coinPrev[i] = world.coins.get(i).respawnT > 0f;
        }
        for (int i = 0; i < nc; i++) {
            GameWorld.CoinObj c = world.coins.get(i);
            boolean taken = c.respawnT > 0f;
            if (taken && !coinPrev[i]) fx.sparkle(c.x, c.y + 0.4f, c.z, 10, 0.8f, 1f, 0.85f, 0.25f);
            coinPrev[i] = taken;
        }
        int nb = world.boxes.size();
        if (boxPrev.length != nb) {
            boxPrev = new boolean[nb];
            for (int i = 0; i < nb; i++) boxPrev[i] = world.boxes.get(i).respawnT > 0f;
        }
        for (int i = 0; i < nb; i++) {
            GameWorld.ItemBoxObj b = world.boxes.get(i);
            boolean taken = b.respawnT > 0f;
            if (taken && !boxPrev[i]) {
                fx.sparks(b.x, b.y, b.z, 10, 5f, 1f, 0.85f, 0.3f, 0.6f);
                fx.sparks(b.x, b.y, b.z, 10, 5f, 0.4f, 0.8f, 1f, 0.6f);
            }
            boxPrev[i] = taken;
        }

        // Rockets: flame trail while flying, explosion where they vanish
        java.util.Set<GameWorld.ActiveRocket> alive = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (GameWorld.ActiveRocket r : world.rockets) {
            alive.add(r);
            float[] last = rocketPrev.get(r);
            if (last == null) rocketPrev.put(r, new float[]{r.x, r.y, r.z});
            else { last[0] = r.x; last[1] = r.y; last[2] = r.z; }
            float bxr = -(float) Math.sin(r.heading), bzr = -(float) Math.cos(r.heading);
            for (int q = chance(dt * 40f); q > 0; q--) fx.flame(r.x + bxr * 0.8f, r.y, r.z + bzr * 0.8f, bxr, bzr, 0.4f);
            if (fx.rng.nextFloat() < dt * 25f) fx.smoke(r.x + bxr, r.y, r.z + bzr, 1, 0.7f, 0.7f, 0.72f, 0.4f, 0.4f, 1.3f, 0.6f);
        }
        java.util.Iterator<java.util.Map.Entry<GameWorld.ActiveRocket, float[]>> it = rocketPrev.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<GameWorld.ActiveRocket, float[]> e = it.next();
            if (alive.contains(e.getKey())) continue;
            float[] pos = e.getValue();
            fx.sparks(pos[0], pos[1] + 0.5f, pos[2], 30, 8f, 1f, 0.6f, 0.2f, 0.6f);
            fx.smoke(pos[0], pos[1] + 0.5f, pos[2], 8, 0.45f, 0.45f, 0.48f, 0.6f, 1f, 3f, 1.1f);
            it.remove();
        }

        fx.update(dt);
    }

    // ================= v2.4 web scenery =================

    private void ensureScene() {
        if (sceneFor == world.track) return;
        sceneFor = world.track;
        if (scene != null) {
            scene.release();
            scene = null;
        }
        if (!gl3) return;
        try {
            scene = SceneData.load(assets, "scenes/" + world.track.id + ".ttscene");
        } catch (Throwable e) {
            android.util.Log.w("TurboTails", "no web scenery for " + world.track.id + ": " + e);
            scene = null;
        }
    }

    private void buildInstProgram() {
        String vs =
                "uniform mat4 uVP;\n" +
                "uniform vec3 uCamPos;\n" +
                "attribute vec3 aPos;\n" +
                "attribute vec3 aNormal;\n" +
                "attribute vec2 aUV;\n" +
                "attribute vec3 aColor;\n" +
                "attribute vec4 aI0;\n" +
                "attribute vec4 aI1;\n" +
                "attribute vec4 aI2;\n" +
                "attribute vec4 aIC;\n" +
                "varying vec3 vNormal;\n" +
                "varying vec2 vUV;\n" +
                "varying vec3 vColor;\n" +
                "varying float vDist;\n" +
                "varying vec3 vView;\n" +
                "void main() {\n" +
                "  vec4 p = vec4(aPos, 1.0);\n" +
                "  vec3 wp = vec3(dot(aI0, p), dot(aI1, p), dot(aI2, p));\n" +
                "  vec4 n = vec4(aNormal, 0.0);\n" +
                "  vNormal = vec3(dot(aI0, n), dot(aI1, n), dot(aI2, n));\n" +
                "  vUV = aUV;\n" +
                "  vColor = aColor * aIC.rgb;\n" +
                "  vView = uCamPos - wp;\n" +
                "  vDist = length(vView);\n" +
                "  gl_Position = uVP * vec4(wp, 1.0);\n" +
                "}\n";
        String fs =
                "precision mediump float;\n" +
                "uniform vec3 uSunDir;\n" +
                "uniform vec3 uFogColor;\n" +
                "uniform float uFogDensity;\n" +
                "uniform vec3 uEmissive;\n" +
                "uniform float uHasTex;\n" +
                "uniform sampler2D uTex;\n" +
                "uniform float uSpec;\n" +
                "uniform float uExposure;\n" +
                "uniform float uUnlit;\n" +
                "uniform float uAlpha;\n" +
                "varying vec3 vNormal;\n" +
                "varying vec2 vUV;\n" +
                "varying vec3 vColor;\n" +
                "varying float vDist;\n" +
                "varying vec3 vView;\n" +
                "vec3 aces(vec3 x) {\n" +
                "  return clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0);\n" +
                "}\n" +
                "void main() {\n" +
                "  vec3 albedo = vColor;\n" +
                "  float a = uAlpha;\n" +
                "  if (uHasTex > 0.5) {\n" +
                "    vec4 t = texture2D(uTex, vUV);\n" +
                "    albedo *= t.rgb;\n" +
                "    a *= t.a;\n" +
                "  }\n" +
                "  if (a < 0.03) discard;\n" +
                "  vec3 n = normalize(vNormal);\n" +
                "  if (!gl_FrontFacing) n = -n;\n" +
                "  vec3 L = normalize(uSunDir);\n" +
                "  vec3 V = normalize(vView);\n" +
                "  float sun = max(dot(n, L), 0.0);\n" +
                "  float hemi = n.y * 0.3 + 0.7;\n" +
                "  vec3 lit = albedo * (vec3(0.46, 0.50, 0.58) * hemi + vec3(0.88, 0.83, 0.74) * sun);\n" +
                "  vec3 H = normalize(L + V);\n" +
                "  float spec = pow(max(dot(n, H), 0.0), 40.0) * uSpec * sun;\n" +
                "  float rim = pow(1.0 - max(dot(n, V), 0.0), 3.0) * uSpec * 0.5;\n" +
                "  lit += vec3(spec) + vec3(0.75, 0.85, 1.0) * rim + uEmissive;\n" +
                "  vec3 col = mix(aces(lit * uExposure), albedo + uEmissive, uUnlit);\n" +
                "  float fogF = 1.0 - exp(-pow(vDist * uFogDensity, 2.0));\n" +
                "  col = mix(col, uFogColor, clamp(fogF, 0.0, 1.0));\n" +
                "  gl_FragColor = vec4(col, a);\n" +
                "}\n";
        int v = compileShader(GLES20.GL_VERTEX_SHADER, vs);
        int f = compileShader(GLES20.GL_FRAGMENT_SHADER, fs);
        progInst = GLES20.glCreateProgram();
        GLES20.glAttachShader(progInst, v);
        GLES20.glAttachShader(progInst, f);
        String[] names = {"aPos", "aNormal", "aUV", "aColor", "aI0", "aI1", "aI2", "aIC"};
        for (int i = 0; i < names.length; i++) GLES20.glBindAttribLocation(progInst, i, names[i]);
        GLES20.glLinkProgram(progInst);
        uiVP = GLES20.glGetUniformLocation(progInst, "uVP");
        uiCamPos = GLES20.glGetUniformLocation(progInst, "uCamPos");
        uiSunDir = GLES20.glGetUniformLocation(progInst, "uSunDir");
        uiFogColor = GLES20.glGetUniformLocation(progInst, "uFogColor");
        uiFogDensity = GLES20.glGetUniformLocation(progInst, "uFogDensity");
        uiEmissive = GLES20.glGetUniformLocation(progInst, "uEmissive");
        uiHasTex = GLES20.glGetUniformLocation(progInst, "uHasTex");
        uiTex = GLES20.glGetUniformLocation(progInst, "uTex");
        uiSpec = GLES20.glGetUniformLocation(progInst, "uSpec");
        uiExposure = GLES20.glGetUniformLocation(progInst, "uExposure");
        uiUnlit = GLES20.glGetUniformLocation(progInst, "uUnlit");
        uiAlpha = GLES20.glGetUniformLocation(progInst, "uAlpha");
        int[] id = new int[1];
        GLES20.glGenBuffers(1, id, 0);
        instVbo = id[0];
    }

    /** Culls and draws the web scenery with instancing (one draw call per visible geometry/material group). */
    private void drawScene(float cx, float cy, float cz) {
        int n = scene.cull(matVP, cx, cy, cz, world.twoPlayer ? 0.8f : 1f, instBuf);
        if (n <= 0) return;
        GLES20.glUseProgram(progInst);
        GLES20.glUniformMatrix4fv(uiVP, 1, false, matVP, 0);
        GLES20.glUniform3f(uiCamPos, cx, cy, cz);
        GLES20.glUniform3f(uiSunDir, 0.45f, 0.78f, 0.42f);
        GLES20.glUniform3fv(uiFogColor, 1, world.track.fog, 0);
        GLES20.glUniform1f(uiFogDensity, "sky".equals(world.track.id) ? 0.0018f : 0.0024f);
        GLES20.glUniform1f(uiExposure, 0.92f);
        GLES20.glUniform1i(uiTex, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, instVbo);
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, n * SceneData.INST_FLOATS * 4, instBuf, GLES20.GL_STREAM_DRAW);
        for (int a = 0; a < 8; a++) GLES20.glEnableVertexAttribArray(a);
        for (int a = 4; a < 8; a++) android.opengl.GLES30.glVertexAttribDivisor(a, 1);
        GLES20.glDisable(GLES20.GL_CULL_FACE); // instance matrices may mirror (negative scale)
        boolean blend = false;
        int stride = SceneData.INST_FLOATS * 4;
        for (SceneData.Group g : scene.groups) {
            if (g.visCount == 0) continue;
            if ((g.flags & SceneData.F_TRANSP) != 0 && !blend) {
                blend = true;
                GLES20.glEnable(GLES20.GL_BLEND);
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
                GLES20.glDepthMask(false);
            }
            if (g.tex != 0) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, g.tex);
                GLES20.glUniform1f(uiHasTex, 1f);
            } else {
                GLES20.glUniform1f(uiHasTex, 0f);
            }
            GLES20.glUniform3f(uiEmissive, g.er, g.eg, g.eb);
            GLES20.glUniform1f(uiSpec, g.spec);
            GLES20.glUniform1f(uiUnlit, (g.flags & SceneData.F_UNLIT) != 0 ? 1f : 0f);
            GLES20.glUniform1f(uiAlpha, g.opacity);

            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, instVbo);
            int base = g.visStart * stride;
            for (int r = 0; r < 4; r++) GLES20.glVertexAttribPointer(4 + r, 4, GLES20.GL_FLOAT, false, stride, base + r * 16);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, g.vbo);
            GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, 44, 0);
            GLES20.glVertexAttribPointer(1, 3, GLES20.GL_FLOAT, false, 44, 12);
            GLES20.glVertexAttribPointer(2, 2, GLES20.GL_FLOAT, false, 44, 24);
            GLES20.glVertexAttribPointer(3, 3, GLES20.GL_FLOAT, false, 44, 32);
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, g.ibo);
            android.opengl.GLES30.glDrawElementsInstanced(GLES20.GL_TRIANGLES, g.iCount,
                    g.idx32 ? GLES20.GL_UNSIGNED_INT : GLES20.GL_UNSIGNED_SHORT, 0, g.visCount);
        }
        if (blend) {
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glDepthMask(true);
        }
        for (int a = 4; a < 8; a++) android.opengl.GLES30.glVertexAttribDivisor(a, 0);
        for (int a = 0; a < 8; a++) GLES20.glDisableVertexAttribArray(a);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
        GLES20.glEnable(GLES20.GL_CULL_FACE);
    }

    // ================= v2.3 sky, skyline, item icons =================

    private void drawSky() {
        System.arraycopy(matView, 0, matViewRot, 0, 16);
        matViewRot[12] = 0f;
        matViewRot[13] = 0f;
        matViewRot[14] = 0f;
        Matrix.multiplyMM(matTmp, 0, matProj, 0, matViewRot, 0);
        if (!Matrix.invertM(matSkyInv, 0, matTmp, 0)) return;
        TrackData t = world.track;
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDepthMask(false);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        GLES20.glUseProgram(progSky);
        GLES20.glUniform3fv(uSkyTop, 1, t.skyTop, 0);
        GLES20.glUniform3fv(uSkyBot, 1, t.skyBot, 0);
        GLES20.glUniform3fv(uSkyHorizon, 1, t.fog, 0);
        GLES20.glUniform3f(uSkySun, 0.62f, 0.36f, 0.70f);
        GLES20.glUniformMatrix4fv(uSkyInvVP, 1, false, matSkyInv, 0);
        float tm = world.worldTime;
        GLES20.glUniform2f(uSkyCloudOff, (tm * 0.004f) % 1f, (tm * 0.0015f) % 1f);
        float amt = "sky".equals(t.id) ? 1.4f : "jungle".equals(t.id) ? 1.2f : "volcano".equals(t.id) ? 0.7f : 1f;
        GLES20.glUniform1f(uSkyCloudAmt, amt);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cloudTex);
        GLES20.glUniform1i(uSkyCloudTex, 0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, skyVbo);
        GLES20.glEnableVertexAttribArray(skyPos);
        GLES20.glVertexAttribPointer(skyPos, 2, GLES20.GL_FLOAT, false, 12, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(skyPos);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glDepthMask(true);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        GLES20.glEnable(GLES20.GL_CULL_FACE);
    }

    /** Distant islands (beach), jungle hills or volcanic peaks in a ring around the course; none on the Sky track. */
    private void buildRing(TrackData t) {
        if (ringVbo != 0) GLES20.glDeleteBuffers(2, new int[]{ringVbo, ringIbo}, 0);
        ringVbo = ringIbo = 0;
        ringICount = 0;
        ringFor = t;
        float maxR = 0f;
        for (int i = 0; i < t.N; i++) maxR = Math.max(maxR, (float) Math.hypot(t.px[i], t.pz[i]));
        float R = Math.max(480f, maxR + 240f);
        farPlane = Math.max(950f, R + 180f + maxR + 60f);
        if ("sky".equals(t.id) || t.N < 4) return;
        boolean volcano = "volcano".equals(t.id), jungle = "jungle".equals(t.id);
        float[] cFoot, cMid, cTop;
        if (volcano) {
            cFoot = new float[]{0.16f, 0.13f, 0.15f};
            cMid = new float[]{0.30f, 0.22f, 0.22f};
            cTop = new float[]{0.46f, 0.30f, 0.24f};
        } else if (jungle) {
            cFoot = new float[]{0.22f, 0.42f, 0.22f};
            cMid = new float[]{0.17f, 0.44f, 0.24f};
            cTop = new float[]{0.30f, 0.56f, 0.38f};
        } else {
            cFoot = new float[]{0.95f, 0.87f, 0.64f};
            cMid = new float[]{0.34f, 0.68f, 0.32f};
            cTop = new float[]{0.24f, 0.52f, 0.30f};
        }
        float baseY = volcano ? -1.5f : -1.2f;
        final int SEG = 160, ROWS = 5;
        float[] v = new float[(SEG + 1) * ROWS * 11];
        int o = 0;
        for (int sg = 0; sg <= SEG; sg++) {
            double th = sg * 2.0 * Math.PI / SEG;
            float ux = (float) Math.cos(th), uz = (float) Math.sin(th);
            float n = (float) (0.5 + 0.25 * Math.sin(3 * th + 1.3) + 0.15 * Math.sin(7 * th + 0.4) + 0.10 * Math.sin(17 * th + 2.1));
            float h;
            if (volcano) {
                double dv = Math.abs(Math.atan2(Math.sin(th - 2.2), Math.cos(th - 2.2)));
                h = 45f + 120f * n * n + 170f * (float) Math.max(0.0, 1.0 - dv / 0.2);
            } else if (jungle) {
                h = 35f + 135f * n;
            } else {
                h = Math.max(0f, n - 0.55f) * 260f;
            }
            boolean sunk = h < 2f;
            float[] rad = {R, R + 14f, R + 34f, R + 85f, R + 180f};
            float[] ys = {baseY - 4f,
                    sunk ? baseY - 6f : baseY + Math.min(3f, h * 0.25f),
                    sunk ? baseY - 6f : baseY + h * 0.45f,
                    sunk ? baseY - 6f : baseY + h,
                    baseY - 4f};
            float[][] cols = {cFoot, (volcano || jungle) ? cMid : cFoot, cMid, cTop, cTop};
            float slope = Math.min(2f, h / 70f);
            float nl = (float) Math.sqrt(1f + slope * slope);
            for (int r = 0; r < ROWS; r++) {
                float sl = r == 4 ? -slope : slope;
                v[o++] = ux * rad[r];
                v[o++] = ys[r];
                v[o++] = uz * rad[r];
                v[o++] = -ux * sl / nl;
                v[o++] = 1f / nl;
                v[o++] = -uz * sl / nl;
                v[o++] = (float) (th * R / 14.0);
                v[o++] = ys[r] / 14f + rad[r] / 30f;
                v[o++] = cols[r][0] / ProcTextures.GROUND_LUM;
                v[o++] = cols[r][1] / ProcTextures.GROUND_LUM;
                v[o++] = cols[r][2] / ProcTextures.GROUND_LUM;
            }
        }
        short[] idx = new short[SEG * (ROWS - 1) * 6];
        int q = 0;
        for (int sg = 0; sg < SEG; sg++) {
            for (int r = 0; r < ROWS - 1; r++) {
                short a = (short) (sg * ROWS + r);
                short b = (short) (a + 1);
                short c = (short) (a + ROWS);
                short d = (short) (c + 1);
                idx[q++] = a; idx[q++] = c; idx[q++] = b;
                idx[q++] = b; idx[q++] = c; idx[q++] = d;
            }
        }
        int[] ids = uploadVI(v, idx);
        ringVbo = ids[0];
        ringIbo = ids[1];
        ringICount = idx.length;
    }

    /** Renders each item's 3D model once into an offscreen buffer and keeps it as a HUD icon (the web version does the same). */
    private void renderItemIcons() {
        final int S = 192;
        GameWorld.ItemType[] types = GameWorld.ItemType.values();
        android.graphics.Bitmap[] out = new android.graphics.Bitmap[types.length];
        int[] fbo = new int[1], tex = new int[1], rb = new int[1];
        GLES20.glGenFramebuffers(1, fbo, 0);
        GLES20.glGenTextures(1, tex, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0]);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, S, S, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
        GLES20.glGenRenderbuffers(1, rb, 0);
        GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, rb[0]);
        GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, GLES20.GL_DEPTH_COMPONENT16, S, S);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0]);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex[0], 0);
        GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_RENDERBUFFER, rb[0]);
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) {
            GLES20.glViewport(0, 0, S, S);
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            GLES20.glEnable(GLES20.GL_DEPTH_TEST);
            GLES20.glDisable(GLES20.GL_CULL_FACE);
            GLES20.glUseProgram(prog3d);
            GLES20.glUniform3f(uSunDir, 0.35f, 0.85f, 0.55f);
            GLES20.glUniform3f(uFogColor, 0f, 0f, 0f);
            GLES20.glUniform1f(uFogDensity, 0f);
            GLES20.glUniform1f(uExposure, 1.0f);
            GLES20.glUniform1f(uSpec, 0.5f);
            GLES20.glUniform1f(uSelfLit, 0.12f);
            ByteBuffer px = ByteBuffer.allocateDirect(S * S * 4).order(ByteOrder.nativeOrder());
            int[] argb = new int[S * S];
            for (GameWorld.ItemType it : types) {
                String name;
                switch (it) {
                    case CHILI: name = "chili"; break;
                    case ROCKET: name = "rocket"; break;
                    case SHIELD: name = "shield"; break;
                    case STAR: name = "star"; break;
                    case BOLT: name = "bolt"; break;
                    default: name = null;
                }
                MeshData md = name == null ? null : propMeshes.get(name);
                float[] bd = name == null ? null : propBounds.get(name);
                if (md == null || bd == null || bd[3] < bd[0]) continue;
                float mx = (bd[0] + bd[3]) * 0.5f, my = (bd[1] + bd[4]) * 0.5f, mz = (bd[2] + bd[5]) * 0.5f;
                float dx = bd[3] - bd[0], dy = bd[4] - bd[1], dz = bd[5] - bd[2];
                float rad = 0.5f * (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (rad <= 1e-4f) continue;
                float dist = rad / (float) Math.sin(Math.toRadians(15.0)) * 1.02f;
                float ex = mx + dist * 0.38f, ey = my + dist * 0.40f, ez = mz + dist * 0.834f;
                Matrix.perspectiveM(matProj, 0, 30f, 1f, rad * 0.2f, dist + rad * 4f);
                Matrix.setLookAtM(matView, 0, ex, ey, ez, mx, my, mz, 0f, 1f, 0f);
                Matrix.multiplyMM(matVP, 0, matProj, 0, matView, 0);
                GLES20.glUniform3f(uCamPos, ex, ey, ez);
                GLES20.glClearColor(0f, 0f, 0f, 0f);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
                Matrix.setIdentityM(matModel, 0);
                drawMesh(md, matModel, 0f, 0f, 0f);
                px.position(0);
                GLES20.glReadPixels(0, 0, S, S, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px);
                for (int y = 0; y < S; y++) {
                    int src = (S - 1 - y) * S * 4;
                    for (int x = 0; x < S; x++) {
                        int o = src + x * 4;
                        int r = px.get(o) & 0xFF, g = px.get(o + 1) & 0xFF, b = px.get(o + 2) & 0xFF, a = px.get(o + 3) & 0xFF;
                        argb[y * S + x] = (a << 24) | (r << 16) | (g << 8) | b;
                    }
                }
                android.graphics.Bitmap big = android.graphics.Bitmap.createBitmap(argb, S, S, android.graphics.Bitmap.Config.ARGB_8888);
                out[it.ordinal()] = android.graphics.Bitmap.createScaledBitmap(big, 96, 96, true);
                big.recycle();
            }
            GLES20.glUniform1f(uSelfLit, 0f);
            GLES20.glEnable(GLES20.GL_CULL_FACE);
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glDeleteFramebuffers(1, fbo, 0);
        GLES20.glDeleteRenderbuffers(1, rb, 0);
        GLES20.glDeleteTextures(1, tex, 0);
        GLES20.glViewport(0, 0, width, height);
        itemIcons = out;
    }

    private void drawKart(GameWorld.Kart k) {
        MeshData km = kartMeshes[k.racerIdx];
        if (km == null) return;

        float scale = k.shrinkT > 0f ? 0.58f : 1.0f;
        Matrix.setIdentityM(matModel, 0);
        Matrix.translateM(matModel, 0, k.x, k.y, k.z);
        float driftYaw = k.drifting ? k.driftDir * 0.26f : 0f;
        Matrix.rotateM(matModel, 0, (float) Math.toDegrees(k.heading + driftYaw), 0f, 1f, 0f);
        Matrix.rotateM(matModel, 0, (float) Math.toDegrees(k.bank), 0f, 0f, 1f);
        if (k.trickRot > 0f) {
            Matrix.rotateM(matModel, 0, (float) Math.toDegrees(k.trickRot), 1f, 0f, 0f);
        }
        Matrix.scaleM(matModel, 0, scale, scale, scale);

        float emR = 0f, emG = 0f, emB = 0f;
        if (k.starT > 0f) {
            emR = 0.4f + 0.4f * (float) Math.sin(world.worldTime * 18f);
            emG = 0.4f + 0.4f * (float) Math.sin(world.worldTime * 18f + 2.1f);
            emB = 0.4f + 0.4f * (float) Math.sin(world.worldTime * 18f + 4.2f);
        } else if (k.boost > 0f) {
            emR = 0.22f; emG = 0.14f; emB = 0.03f;
        }

        float steerDeg = (float) Math.toDegrees(k.steerVis * 0.42f * GameWorld.RACER_STEER_MUL[k.racerIdx]);
        float spinDeg = (float) Math.toDegrees(k.wheelSpin);

        for (MeshData.Node nd : km.nodes) {
            Matrix.setIdentityM(matNode, 0);
            Matrix.translateM(matNode, 0, nd.trans[0], nd.trans[1], nd.trans[2]);
            if (nd.name.startsWith("wheel_F")) {
                Matrix.rotateM(matNode, 0, steerDeg, 0f, 1f, 0f);
                Matrix.rotateM(matNode, 0, spinDeg, 1f, 0f, 0f);
            } else if (nd.name.startsWith("wheel_R")) {
                Matrix.rotateM(matNode, 0, spinDeg, 1f, 0f, 0f);
            } else if (nd.name.startsWith("Wob_")) {
                float wag = (float) Math.sin(world.worldTime * 10f + k.slot) * 14f;
                Matrix.rotateM(matNode, 0, wag, 0f, 1f, 0f);
            }
            Matrix.scaleM(matNode, 0, nd.scale[0], nd.scale[1], nd.scale[2]);

            Matrix.multiplyMM(matTmp, 0, matModel, 0, matNode, 0);
            drawNodeSubmeshes(km, nd, matTmp, emR, emG, emB);
        }

        // Draw floating shield mesh around kart if Shield active
        if (k.shieldT > 0f) {
            MeshData sh = propMeshes.get("shield");
            if (sh != null) {
                Matrix.setIdentityM(matTmp, 0);
                Matrix.translateM(matTmp, 0, k.x, k.y + 1.15f, k.z);
                Matrix.rotateM(matTmp, 0, (world.worldTime * 120f) % 360f, 0f, 1f, 0f);
                Matrix.scaleM(matTmp, 0, 1.35f, 1.35f, 1.35f);
                drawMesh(sh, matTmp, 0.08f, 0.35f, 0.55f);
            }
        }
    }

    private void drawStaticBuffers(int vbo, int ibo, int iCount, float[] modelM) {
        Matrix.multiplyMM(matMVP, 0, matVP, 0, modelM, 0);
        GLES20.glUniformMatrix4fv(uMVP, 1, false, matMVP, 0);
        GLES20.glUniformMatrix4fv(uModel, 1, false, modelM, 0);
        GLES20.glUniform1f(uHasTex, 0f);
        GLES20.glUniform4f(uBaseColor, 1f, 1f, 1f, 1f);

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo);
        bindVertexAttribs();
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, iCount, GLES20.GL_UNSIGNED_SHORT, 0);
        unbindVertexAttribs();
    }

    private void drawMesh(MeshData md, float[] modelM, float emR, float emG, float emB) {
        for (MeshData.Node nd : md.nodes) {
            drawNodeSubmeshes(md, nd, modelM, emR, emG, emB);
        }
    }

    private void drawNodeSubmeshes(MeshData md, MeshData.Node nd, float[] modelM, float emR, float emG, float emB) {
        Matrix.multiplyMM(matMVP, 0, matVP, 0, modelM, 0);
        GLES20.glUniformMatrix4fv(uMVP, 1, false, matMVP, 0);
        GLES20.glUniformMatrix4fv(uModel, 1, false, modelM, 0);

        for (MeshData.Submesh sm : nd.submeshes) {
            if (sm.texIndex >= 0 && sm.texIndex < md.glTextures.length && md.glTextures[sm.texIndex] != 0) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, md.glTextures[sm.texIndex]);
                GLES20.glUniform1i(uTex, 0);
                GLES20.glUniform1f(uHasTex, 1f);
            } else {
                GLES20.glUniform1f(uHasTex, 0f);
            }
            GLES20.glUniform4f(uBaseColor, 1f, 1f, 1f, 1f);
            GLES20.glUniform3f(uEmissive, sm.emissive[0] + emR, sm.emissive[1] + emG, sm.emissive[2] + emB);

            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, sm.vboId);
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, sm.iboId);
            bindVertexAttribs();
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, sm.iCount, GLES20.GL_UNSIGNED_SHORT, 0);
            unbindVertexAttribs();
        }
    }

    private void bindVertexAttribs() {
        int stride = 44; // 11 floats * 4
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, stride, 0);
        GLES20.glEnableVertexAttribArray(aNormal);
        GLES20.glVertexAttribPointer(aNormal, 3, GLES20.GL_FLOAT, false, stride, 12);
        GLES20.glEnableVertexAttribArray(aUV);
        GLES20.glVertexAttribPointer(aUV, 2, GLES20.GL_FLOAT, false, stride, 24);
        GLES20.glEnableVertexAttribArray(aColor);
        GLES20.glVertexAttribPointer(aColor, 3, GLES20.GL_FLOAT, false, stride, 32);
    }

    private void unbindVertexAttribs() {
        GLES20.glDisableVertexAttribArray(aPos);
        GLES20.glDisableVertexAttribArray(aNormal);
        GLES20.glDisableVertexAttribArray(aUV);
        GLES20.glDisableVertexAttribArray(aColor);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
    }

    private void loadAllAssetsToGpu() {
        try {
            for (int i = 0; i < GameWorld.RACER_IDS.length; i++) {
                kartMeshes[i] = MeshData.loadFromAsset(assets, "models/kart_" + GameWorld.RACER_IDS[i] + ".ttmesh");
                kartMeshes[i].uploadToGpu();
            }
            String[] props = {
                    "coin", "rocket", "shield", "star", "chili", "bolt",
                    "gantry", "grandstand", "palm1", "palm2", "tree_green", "tree_pink",
                    "tires", "tikihead", "dragonhead", "crystal", "rock1", "trophy"
            };
            for (String p : props) {
                MeshData md = MeshData.loadFromAsset(assets, "models/" + p + ".ttmesh");
                // Bounds (props are drawn without node transforms) for framing the HUD item icons
                float[] bd = {1e9f, 1e9f, 1e9f, -1e9f, -1e9f, -1e9f};
                for (MeshData.Node nd : md.nodes) {
                    for (MeshData.Submesh sm : nd.submeshes) {
                        for (int vi = 0; vi < sm.vCount; vi++) {
                            for (int k = 0; k < 3; k++) {
                                float q = sm.cpuVerts.get(vi * 11 + k);
                                if (q < bd[k]) bd[k] = q;
                                if (q > bd[k + 3]) bd[k + 3] = q;
                            }
                        }
                    }
                }
                propBounds.put(p, bd);
                md.uploadToGpu();
                propMeshes.put(p, md);
            }
        } catch (IOException e) {
            throw new RuntimeException("Failed loading native meshes", e);
        }
        for (TrackData td : world.allTracks) {
            td.buildGpuGeometry();
        }
    }

    private void buildSkyQuad() {
        // x, y, topMix (1=top, 0=bottom)
        float[] v = {
                -1f,  1f, 1f,
                -1f, -1f, 0f,
                 1f,  1f, 1f,
                 1f, -1f, 0f
        };
        FloatBuffer fb = ByteBuffer.allocateDirect(v.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        fb.put(v).position(0);
        int[] id = new int[1];
        GLES20.glGenBuffers(1, id, 0);
        skyVbo = id[0];
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, skyVbo);
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, v.length * 4, fb, GLES20.GL_STATIC_DRAW);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
    }

    private void buildItemBoxCube() {
        int[] plain = buildCube(false);
        boxVbo = plain[0];
        boxIbo = plain[1];
        int[] tex = buildCube(true);
        itemBoxVbo = tex[0];
        itemBoxIbo = tex[1];
        boxICount = 36;
    }

    /** Cube (half size 0.95): coloured faces for the podium / start lights, or white faces with 0..1 UVs for the "?" box. */
    private int[] buildCube(boolean textured) {
        float s = 0.95f;
        float[][] faces = {
                // front, back, left, right, top, bottom
                {0,0,1,  1.0f,0.82f,0.18f},
                {0,0,-1, 0.25f,0.85f,1.0f},
                {-1,0,0, 1.0f,0.35f,0.72f},
                {1,0,0,  0.35f,0.95f,0.52f},
                {0,1,0,  1.0f,0.95f,0.45f},
                {0,-1,0, 0.65f,0.45f,1.0f}
        };
        float[] verts = new float[24 * 11];
        short[] idxs = new short[36];
        float[][][] corners = {
                {{-s,-s, s},{ s,-s, s},{ s, s, s},{-s, s, s}},
                {{ s,-s,-s},{-s,-s,-s},{-s, s,-s},{ s, s,-s}},
                {{-s,-s,-s},{-s,-s, s},{-s, s, s},{-s, s,-s}},
                {{ s,-s, s},{ s,-s,-s},{ s, s,-s},{ s, s, s}},
                {{-s, s, s},{ s, s, s},{ s, s,-s},{-s, s,-s}},
                {{-s,-s,-s},{ s,-s,-s},{ s,-s, s},{-s,-s, s}},
        };
        for (int f = 0; f < 6; f++) {
            for (int c = 0; c < 4; c++) {
                int b = (f * 4 + c) * 11;
                verts[b] = corners[f][c][0];
                verts[b+1] = corners[f][c][1];
                verts[b+2] = corners[f][c][2];
                verts[b+3] = faces[f][0];
                verts[b+4] = faces[f][1];
                verts[b+5] = faces[f][2];
                // corners run BL, BR, TR, TL seen from outside; bitmap v=0 is the top
                verts[b+6] = textured && (c == 1 || c == 2) ? 1f : 0f;
                verts[b+7] = textured && c < 2 ? 1f : 0f;
                verts[b+8] = textured ? 1f : faces[f][3];
                verts[b+9] = textured ? 1f : faces[f][4];
                verts[b+10] = textured ? 1f : faces[f][5];
            }
            int ib = f * 6;
            short vb = (short) (f * 4);
            idxs[ib] = vb; idxs[ib+1] = (short)(vb+1); idxs[ib+2] = (short)(vb+2);
            idxs[ib+3] = vb; idxs[ib+4] = (short)(vb+2); idxs[ib+5] = (short)(vb+3);
        }
        return uploadVI(verts, idxs);
    }

    private static int[] uploadVI(float[] verts, short[] idxs) {
        FloatBuffer fb = ByteBuffer.allocateDirect(verts.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        fb.put(verts).position(0);
        ShortBuffer sb = ByteBuffer.allocateDirect(idxs.length * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
        sb.put(idxs).position(0);
        int[] ids = new int[2];
        GLES20.glGenBuffers(2, ids, 0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, ids[0]);
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, verts.length * 4, fb, GLES20.GL_STATIC_DRAW);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ids[1]);
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, idxs.length * 2, sb, GLES20.GL_STATIC_DRAW);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
        return ids;
    }

    private void buildShaders() {
        String vs3d =
                "uniform mat4 uMVP;\n" +
                "uniform mat4 uModel;\n" +
                "uniform vec3 uCamPos;\n" +
                "attribute vec3 aPos;\n" +
                "attribute vec3 aNormal;\n" +
                "attribute vec2 aUV;\n" +
                "attribute vec3 aColor;\n" +
                "varying vec3 vNormal;\n" +
                "varying vec2 vUV;\n" +
                "varying vec3 vColor;\n" +
                "varying float vDist;\n" +
                "varying vec3 vView;\n" +
                "void main() {\n" +
                "  vec4 wp = uModel * vec4(aPos, 1.0);\n" +
                "  vNormal = normalize((uModel * vec4(aNormal, 0.0)).xyz);\n" +
                "  vUV = aUV;\n" +
                "  vColor = aColor;\n" +
                "  vView = uCamPos - wp.xyz;\n" +
                "  vDist = length(vView);\n" +
                "  gl_Position = uMVP * vec4(aPos, 1.0);\n" +
                "}\n";

        // Warm sun + cool sky fill, Blinn specular and rim light (uSpec per object type),
        // ACES filmic tone mapping before fog so the fog still matches the sky gradient.
        String fs3d =
                "precision mediump float;\n" +
                "uniform vec3 uSunDir;\n" +
                "uniform vec3 uFogColor;\n" +
                "uniform float uFogDensity;\n" +
                "uniform vec4 uBaseColor;\n" +
                "uniform vec3 uEmissive;\n" +
                "uniform float uHasTex;\n" +
                "uniform sampler2D uTex;\n" +
                "uniform float uSpec;\n" +
                "uniform float uExposure;\n" +
                "uniform float uSelfLit;\n" +
                "varying vec3 vNormal;\n" +
                "varying vec2 vUV;\n" +
                "varying vec3 vColor;\n" +
                "varying float vDist;\n" +
                "varying vec3 vView;\n" +
                "vec3 aces(vec3 x) {\n" +
                "  return clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0);\n" +
                "}\n" +
                "void main() {\n" +
                "  vec3 albedo = vColor * uBaseColor.rgb;\n" +
                "  if (uHasTex > 0.5) {\n" +
                "    albedo *= texture2D(uTex, vUV).rgb;\n" +
                "  }\n" +
                "  vec3 n = normalize(vNormal);\n" +
                "  vec3 L = normalize(uSunDir);\n" +
                "  vec3 V = normalize(vView);\n" +
                "  float sun = max(dot(n, L), 0.0);\n" +
                "  float hemi = n.y * 0.3 + 0.7;\n" +
                "  vec3 lit = albedo * (vec3(0.46, 0.50, 0.58) * hemi + vec3(0.88, 0.83, 0.74) * sun);\n" +
                "  vec3 H = normalize(L + V);\n" +
                "  float spec = pow(max(dot(n, H), 0.0), 40.0) * uSpec * sun;\n" +
                "  float rim = pow(1.0 - max(dot(n, V), 0.0), 3.0) * uSpec * 0.5;\n" +
                "  lit += vec3(spec) + vec3(0.75, 0.85, 1.0) * rim + uEmissive;\n" +
                "  lit += albedo * uSelfLit;\n" +
                "  vec3 col = aces(lit * uExposure);\n" +
                "  float fogF = 1.0 - exp(-pow(vDist * uFogDensity, 2.0));\n" +
                "  col = mix(col, uFogColor, clamp(fogF, 0.0, 1.0));\n" +
                "  gl_FragColor = vec4(col, 1.0);\n" +
                "}\n";

        prog3d = linkProgram(vs3d, fs3d);
        aPos = GLES20.glGetAttribLocation(prog3d, "aPos");
        aNormal = GLES20.glGetAttribLocation(prog3d, "aNormal");
        aUV = GLES20.glGetAttribLocation(prog3d, "aUV");
        aColor = GLES20.glGetAttribLocation(prog3d, "aColor");
        uMVP = GLES20.glGetUniformLocation(prog3d, "uMVP");
        uModel = GLES20.glGetUniformLocation(prog3d, "uModel");
        uCamPos = GLES20.glGetUniformLocation(prog3d, "uCamPos");
        uSunDir = GLES20.glGetUniformLocation(prog3d, "uSunDir");
        uFogColor = GLES20.glGetUniformLocation(prog3d, "uFogColor");
        uFogDensity = GLES20.glGetUniformLocation(prog3d, "uFogDensity");
        uBaseColor = GLES20.glGetUniformLocation(prog3d, "uBaseColor");
        uEmissive = GLES20.glGetUniformLocation(prog3d, "uEmissive");
        uHasTex = GLES20.glGetUniformLocation(prog3d, "uHasTex");
        uTex = GLES20.glGetUniformLocation(prog3d, "uTex");
        uSpec = GLES20.glGetUniformLocation(prog3d, "uSpec");
        uExposure = GLES20.glGetUniformLocation(prog3d, "uExposure");
        uSelfLit = GLES20.glGetUniformLocation(prog3d, "uSelfLit");

        // Particles / glows (point sprites) and blob shadows (textured triangles)
        String vsFx =
                "uniform mat4 uVP;\n" +
                "uniform float uScale;\n" +
                "attribute vec3 aPos;\n" +
                "attribute vec4 aCol;\n" +
                "attribute float aSize;\n" +
                "attribute vec2 aUV;\n" +
                "varying vec4 vCol;\n" +
                "varying vec2 vUV;\n" +
                "void main() {\n" +
                "  vCol = aCol;\n" +
                "  vUV = aUV;\n" +
                "  gl_Position = uVP * vec4(aPos, 1.0);\n" +
                "  gl_PointSize = max(1.0, aSize * uScale / max(gl_Position.w, 0.1));\n" +
                "}\n";
        String fsFx =
                "precision mediump float;\n" +
                "uniform sampler2D uTex;\n" +
                "uniform float uPoint;\n" +
                "varying vec4 vCol;\n" +
                "varying vec2 vUV;\n" +
                "void main() {\n" +
                "  vec2 uv = uPoint > 0.5 ? gl_PointCoord : vUV;\n" +
                "  gl_FragColor = texture2D(uTex, uv) * vCol;\n" +
                "}\n";
        progFx = linkProgram(vsFx, fsFx);
        fxPos = GLES20.glGetAttribLocation(progFx, "aPos");
        fxCol = GLES20.glGetAttribLocation(progFx, "aCol");
        fxSize = GLES20.glGetAttribLocation(progFx, "aSize");
        fxUV = GLES20.glGetAttribLocation(progFx, "aUV");
        uFxVP = GLES20.glGetUniformLocation(progFx, "uVP");
        uFxScale = GLES20.glGetUniformLocation(progFx, "uScale");
        uFxTex = GLES20.glGetUniformLocation(progFx, "uTex");
        uFxPoint = GLES20.glGetUniformLocation(progFx, "uPoint");

        // Sky: per-pixel view ray (inverse of projection x view rotation), horizon haze in the fog
        // colour, sun glow + disc, and a drifting cloud layer from the tileable noise texture.
        String vsSky =
                "uniform mat4 uInvVP;\n" +
                "attribute vec2 aPos;\n" +
                "varying vec3 vRay;\n" +
                "void main() {\n" +
                "  vec4 p = uInvVP * vec4(aPos, 0.0, 1.0);\n" +
                "  vRay = p.xyz / p.w;\n" +
                "  gl_Position = vec4(aPos, 0.999, 1.0);\n" +
                "}\n";
        String fsSky =
                "#ifdef GL_FRAGMENT_PRECISION_HIGH\n" +
                "precision highp float;\n" +
                "#else\n" +
                "precision mediump float;\n" +
                "#endif\n" +
                "uniform vec3 uSkyTop;\n" +
                "uniform vec3 uSkyBot;\n" +
                "uniform vec3 uHorizon;\n" +
                "uniform vec3 uSunS;\n" +
                "uniform sampler2D uClouds;\n" +
                "uniform vec2 uCloudOff;\n" +
                "uniform float uCloudAmt;\n" +
                "varying vec3 vRay;\n" +
                "void main() {\n" +
                "  vec3 d = normalize(vRay);\n" +
                "  float h = d.y;\n" +
                "  vec3 col = mix(uSkyBot, uSkyTop, sqrt(clamp(h, 0.0, 1.0)));\n" +
                "  col = mix(col, uHorizon, exp(-max(h, 0.0) * 9.0) * 0.8);\n" +
                "  float s = max(dot(d, uSunS), 0.0);\n" +
                "  col += vec3(1.0, 0.86, 0.62) * (pow(s, 8.0) * 0.16 + pow(s, 90.0) * 0.4);\n" +
                "  if (h > 0.0) {\n" +
                "    vec2 uv = d.xz / (h + 0.1) * 0.18 + uCloudOff;\n" +
                "    float n = texture2D(uClouds, uv).r * 0.65 + texture2D(uClouds, uv * 2.7 + vec2(0.37, 0.61)).r * 0.35;\n" +
                "    float cov = smoothstep(0.62 - uCloudAmt * 0.14, 0.9, n) * smoothstep(0.0, 0.16, h);\n" +
                "    vec3 cc = mix(vec3(0.74, 0.79, 0.9), vec3(1.0), smoothstep(0.55, 0.95, n));\n" +
                "    cc = mix(cc, uHorizon, 0.2) + vec3(1.0, 0.85, 0.6) * pow(s, 5.0) * 0.35;\n" +
                "    col = mix(col, cc, cov * 0.9);\n" +
                "  }\n" +
                "  col += vec3(1.0, 0.97, 0.88) * smoothstep(0.9985, 0.9993, s);\n" +
                "  if (h < 0.0) col = uHorizon;\n" +
                "  gl_FragColor = vec4(col, 1.0);\n" +
                "}\n";
        progSky = linkProgram(vsSky, fsSky);
        skyPos = GLES20.glGetAttribLocation(progSky, "aPos");
        skyCol = -1;
        uSkyTop = GLES20.glGetUniformLocation(progSky, "uSkyTop");
        uSkyBot = GLES20.glGetUniformLocation(progSky, "uSkyBot");
        uSkyHorizon = GLES20.glGetUniformLocation(progSky, "uHorizon");
        uSkySun = GLES20.glGetUniformLocation(progSky, "uSunS");
        uSkyInvVP = GLES20.glGetUniformLocation(progSky, "uInvVP");
        uSkyCloudTex = GLES20.glGetUniformLocation(progSky, "uClouds");
        uSkyCloudOff = GLES20.glGetUniformLocation(progSky, "uCloudOff");
        uSkyCloudAmt = GLES20.glGetUniformLocation(progSky, "uCloudAmt");
    }

    private static int linkProgram(String vsSrc, String fsSrc) {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, vs);
        GLES20.glAttachShader(p, fs);
        GLES20.glLinkProgram(p);
        return p;
    }

    private static int compileShader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        return s;
    }
}
