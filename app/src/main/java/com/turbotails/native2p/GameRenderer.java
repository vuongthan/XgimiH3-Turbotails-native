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
        Matrix.scaleM(matModel, 0, 2.7f, 0.12f, 2.7f);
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

        // 1. Sky gradient quad
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        GLES20.glUseProgram(progSky);
        GLES20.glUniform3fv(uSkyTop, 1, world.track.skyTop, 0);
        GLES20.glUniform3fv(uSkyBot, 1, world.track.skyBot, 0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, skyVbo);
        GLES20.glEnableVertexAttribArray(skyPos);
        GLES20.glVertexAttribPointer(skyPos, 2, GLES20.GL_FLOAT, false, 12, 0);
        GLES20.glEnableVertexAttribArray(skyCol);
        GLES20.glVertexAttribPointer(skyCol, 1, GLES20.GL_FLOAT, false, 12, 8);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(skyPos);
        GLES20.glDisableVertexAttribArray(skyCol);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        GLES20.glEnable(GLES20.GL_CULL_FACE);

        // 2. Camera setup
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
        Matrix.perspectiveM(matProj, 0, fov, aspect, 0.5f, 950f);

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

        // 3. Setup 3D shader globals
        GLES20.glUseProgram(prog3d);
        GLES20.glUniform3f(uCamPos, cx, cy, cz);
        GLES20.glUniform3f(uSunDir, 0.45f, 0.78f, 0.42f);
        GLES20.glUniform3fv(uFogColor, 1, world.track.fog, 0);
        GLES20.glUniform1f(uFogDensity, "sky".equals(world.track.id) ? 0.0018f : 0.0024f);
        GLES20.glUniform4f(uBaseColor, 1f, 1f, 1f, 1f);
        GLES20.glUniform3f(uEmissive, 0f, 0f, 0f);

        // 4. Draw Environment + Road + Pads (identity model matrix)
        Matrix.setIdentityM(matModel, 0);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        if (world.track.envICount > 0) {
            drawStaticBuffers(world.track.envVbo, world.track.envIbo, world.track.envICount, matModel);
        }
        drawStaticBuffers(world.track.roadVbo, world.track.roadIbo, world.track.roadICount, matModel);
        if (world.track.padICount > 0) {
            GLES20.glUniform3f(uEmissive, 0.15f, 0.25f, 0.35f);
            drawStaticBuffers(world.track.padVbo, world.track.padIbo, world.track.padICount, matModel);
            GLES20.glUniform3f(uEmissive, 0f, 0f, 0f);
        }
        GLES20.glEnable(GLES20.GL_CULL_FACE);

        // 5. Draw Track Scenery Props (distance culled)
        float maxDist2 = 240f * 240f;
        for (GameWorld.SceneryProp sp : world.props) {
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

        // 7. Draw Spinning Item Boxes
        float boxRot = (world.worldTime * 95f) % 360f;
        for (GameWorld.ItemBoxObj b : world.boxes) {
            if (b.respawnT > 0f) continue;
            float dx = b.x - cx, dz = b.z - cz;
            if (dx * dx + dz * dz > 180f * 180f) continue;
            Matrix.setIdentityM(matModel, 0);
            Matrix.translateM(matModel, 0, b.x, b.y + (float) Math.sin(world.worldTime * 3.5f + b.z) * 0.25f, b.z);
            Matrix.rotateM(matModel, 0, boxRot, 0.7f, 1.0f, 0.4f);
            float pulse = 0.22f + 0.15f * (float) Math.sin(world.worldTime * 6f);
            GLES20.glUniform3f(uEmissive, pulse, pulse * 0.85f, 0.35f);
            drawStaticBuffers(boxVbo, boxIbo, boxICount, matModel);
            GLES20.glUniform3f(uEmissive, 0f, 0f, 0f);
        }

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
        for (GameWorld.Kart k : world.karts) {
            drawKart(k);
        }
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
                verts[b+6] = 0f; verts[b+7] = 0f;
                verts[b+8] = faces[f][3];
                verts[b+9] = faces[f][4];
                verts[b+10] = faces[f][5];
            }
            int ib = f * 6;
            short vb = (short) (f * 4);
            idxs[ib] = vb; idxs[ib+1] = (short)(vb+1); idxs[ib+2] = (short)(vb+2);
            idxs[ib+3] = vb; idxs[ib+4] = (short)(vb+2); idxs[ib+5] = (short)(vb+3);
        }
        boxICount = 36;
        FloatBuffer fb = ByteBuffer.allocateDirect(verts.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        fb.put(verts).position(0);
        ShortBuffer sb = ByteBuffer.allocateDirect(idxs.length * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
        sb.put(idxs).position(0);
        int[] ids = new int[2];
        GLES20.glGenBuffers(2, ids, 0);
        boxVbo = ids[0]; boxIbo = ids[1];
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, boxVbo);
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, verts.length * 4, fb, GLES20.GL_STATIC_DRAW);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, boxIbo);
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, idxs.length * 2, sb, GLES20.GL_STATIC_DRAW);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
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
                "void main() {\n" +
                "  vec4 wp = uModel * vec4(aPos, 1.0);\n" +
                "  vNormal = normalize((uModel * vec4(aNormal, 0.0)).xyz);\n" +
                "  vUV = aUV;\n" +
                "  vColor = aColor;\n" +
                "  vDist = length(uCamPos - wp.xyz);\n" +
                "  gl_Position = uMVP * vec4(aPos, 1.0);\n" +
                "}\n";

        String fs3d =
                "precision mediump float;\n" +
                "uniform vec3 uSunDir;\n" +
                "uniform vec3 uFogColor;\n" +
                "uniform float uFogDensity;\n" +
                "uniform vec4 uBaseColor;\n" +
                "uniform vec3 uEmissive;\n" +
                "uniform float uHasTex;\n" +
                "uniform sampler2D uTex;\n" +
                "varying vec3 vNormal;\n" +
                "varying vec2 vUV;\n" +
                "varying vec3 vColor;\n" +
                "varying float vDist;\n" +
                "void main() {\n" +
                "  vec3 albedo = vColor * uBaseColor.rgb;\n" +
                "  if (uHasTex > 0.5) {\n" +
                "    albedo *= texture2D(uTex, vUV).rgb;\n" +
                "  }\n" +
                "  vec3 n = normalize(vNormal);\n" +
                "  float sun = max(dot(n, normalize(uSunDir)), 0.0);\n" +
                "  float hemi = n.y * 0.25 + 0.75;\n" +
                "  vec3 lit = albedo * (0.48 * hemi + 0.70 * sun) + uEmissive;\n" +
                "  float fogF = 1.0 - exp(-pow(vDist * uFogDensity, 2.0));\n" +
                "  vec3 col = mix(lit, uFogColor, clamp(fogF, 0.0, 1.0));\n" +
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

        String vsSky =
                "attribute vec2 aPos;\n" +
                "attribute float aMix;\n" +
                "varying float vMix;\n" +
                "void main() {\n" +
                "  vMix = aMix;\n" +
                "  gl_Position = vec4(aPos, 0.999, 1.0);\n" +
                "}\n";
        String fsSky =
                "precision mediump float;\n" +
                "uniform vec3 uSkyTop;\n" +
                "uniform vec3 uSkyBot;\n" +
                "varying float vMix;\n" +
                "void main() {\n" +
                "  gl_FragColor = vec4(mix(uSkyBot, uSkyTop, vMix), 1.0);\n" +
                "}\n";
        progSky = linkProgram(vsSky, fsSky);
        skyPos = GLES20.glGetAttribLocation(progSky, "aPos");
        skyCol = GLES20.glGetAttribLocation(progSky, "aMix");
        uSkyTop = GLES20.glGetUniformLocation(progSky, "uSkyTop");
        uSkyBot = GLES20.glGetUniformLocation(progSky, "uSkyBot");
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
