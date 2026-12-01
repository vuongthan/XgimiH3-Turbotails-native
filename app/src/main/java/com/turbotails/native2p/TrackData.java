package com.turbotails.native2p;

import android.content.res.AssetManager;
import android.opengl.GLES20;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.List;

public class TrackData {

    public static class PadSpec {
        public float dist;
        public float lat;
        public boolean isRamp;
        public int idx;
        public float x, y, z, heading;
    }

    public static class CoinCluster {
        public float dist;
        public int count;
        public float step;
        public float lat0, lat1;
    }

    public static class LocateResult {
        public int i;
        public float along;
        public float lat;
        public float y;
        public float tx, tz, slope;
    }

    public String id;
    public String name;
    public int N;
    public float length;
    public float seg;
    public boolean noGround;

    public float[] skyTop = new float[3];
    public float[] skyBot = new float[3];
    public float[] fog = new float[3];
    public float[] ground = new float[3];
    public float[] water = new float[3];

    public float[] px, py, pz, tx, ty, tz, wall;
    public byte[] flags; // bit0=gap, bit1=lagoon, bit2=lava

    public float[] boxDists;
    public List<PadSpec> pads = new ArrayList<>();
    public List<CoinCluster> coinClusters = new ArrayList<>();

    // GPU buffers for road + terrain + pads
    public int roadVbo, roadIbo, roadICount;
    public int envVbo, envIbo, envICount;
    public int padVbo, padIbo, padICount;
    private boolean gpuReady = false;

    public static TrackData load(AssetManager assets, String trackId, String displayName) throws IOException {
        byte[] bytes;
        try (InputStream is = assets.open("tracks/" + trackId + ".tttrack")) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(65536);
            byte[] buf = new byte[16384];
            int r;
            while ((r = is.read(buf)) != -1) bos.write(buf, 0, r);
            bytes = bos.toByteArray();
        }
        ByteBuffer bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        byte[] magic = new byte[4];
        bb.get(magic);
        if (magic[0] != 'T' || magic[1] != 'T' || magic[2] != 'T' || magic[3] != 'R') {
            throw new IOException("Invalid tttrack: " + trackId);
        }
        int ver = bb.getInt();
        TrackData td = new TrackData();
        td.id = trackId;
        td.name = displayName;
        td.N = bb.getInt();
        td.length = bb.getFloat();
        td.seg = td.length / td.N;
        td.noGround = bb.getInt() != 0;

        for (int k = 0; k < 3; k++) td.skyTop[k] = bb.getFloat();
        for (int k = 0; k < 3; k++) td.skyBot[k] = bb.getFloat();
        for (int k = 0; k < 3; k++) td.fog[k] = bb.getFloat();
        for (int k = 0; k < 3; k++) td.ground[k] = bb.getFloat();
        for (int k = 0; k < 3; k++) td.water[k] = bb.getFloat();

        int N = td.N;
        td.px = new float[N];
        td.py = new float[N];
        td.pz = new float[N];
        td.tx = new float[N];
        td.ty = new float[N];
        td.tz = new float[N];
        td.wall = new float[N];
        td.flags = new byte[N];

        for (int i = 0; i < N; i++) {
            td.px[i] = bb.getFloat();
            td.py[i] = bb.getFloat();
            td.pz[i] = bb.getFloat();
            td.tx[i] = bb.getFloat();
            td.ty[i] = bb.getFloat();
            td.tz[i] = bb.getFloat();
            td.wall[i] = bb.getFloat();
            td.flags[i] = bb.get();
        }

        int boxCount = bb.getInt();
        td.boxDists = new float[boxCount];
        for (int i = 0; i < boxCount; i++) td.boxDists[i] = bb.getFloat();

        int padCount = bb.getInt();
        for (int i = 0; i < padCount; i++) {
            PadSpec ps = new PadSpec();
            ps.dist = bb.getFloat();
            ps.lat = bb.getFloat();
            ps.isRamp = bb.get() != 0;
            ps.idx = wrapIdx(Math.round(ps.dist / td.seg), N);
            float rx = -td.tz[ps.idx];
            float rz = td.tx[ps.idx];
            ps.x = td.px[ps.idx] + rx * ps.lat;
            ps.y = td.py[ps.idx] + 0.08f;
            ps.z = td.pz[ps.idx] + rz * ps.lat;
            ps.heading = (float) Math.atan2(td.tx[ps.idx], td.tz[ps.idx]);
            td.pads.add(ps);
        }

        int ccCount = bb.getInt();
        for (int i = 0; i < ccCount; i++) {
            CoinCluster cc = new CoinCluster();
            cc.dist = bb.getFloat();
            cc.count = bb.getInt();
            cc.step = bb.getInt();
            cc.lat0 = bb.getFloat();
            cc.lat1 = bb.getFloat();
            td.coinClusters.add(cc);
        }
        return td;
    }

    public static int wrapIdx(int idx, int N) {
        int m = idx % N;
        return m < 0 ? m + N : m;
    }

    public boolean inGap(int i) {
        return (flags[wrapIdx(i, N)] & 1) != 0;
    }

    public boolean inLagoon(int i) {
        return (flags[wrapIdx(i, N)] & 2) != 0;
    }

    public boolean inLava(int i) {
        return (flags[wrapIdx(i, N)] & 4) != 0;
    }

    public int gapExit(int i) {
        int cur = wrapIdx(i, N);
        for (int k = 1; k < 120; k++) {
            int probe = wrapIdx(cur + k, N);
            if (!inGap(probe)) return wrapIdx(probe + 8, N);
        }
        return wrapIdx(cur + 12, N);
    }

    public void locate(float x, float z, int hintIdx, LocateResult out) {
        int best = 0;
        float bestD2 = 1e18f;
        if (hintIdx < 0) {
            for (int f = 0; f < N; f += 2) {
                float dx = x - px[f];
                float dz = z - pz[f];
                float d2 = dx * dx + dz * dz;
                if (d2 < bestD2) {
                    bestD2 = d2;
                    best = f;
                }
            }
            hintIdx = best;
        }
        bestD2 = 1e18f;
        for (int off = -36; off <= 36; off++) {
            int f = wrapIdx(hintIdx + off, N);
            float dx = x - px[f];
            float dz = z - pz[f];
            float d2 = dx * dx + dz * dz;
            if (d2 < bestD2) {
                bestD2 = d2;
                best = f;
            }
        }
        float lx = x - px[best];
        float lz = z - pz[best];
        out.i = best;
        out.along = lx * tx[best] + lz * tz[best];
        out.lat = lx * (-tz[best]) + lz * tx[best];
        out.y = py[best] + ty[best] * out.along;
        out.tx = tx[best];
        out.tz = tz[best];
        out.slope = ty[best];
    }

    public void buildGpuGeometry() {
        if (gpuReady) return;
        gpuReady = true;

        buildRoadMesh();
        buildEnvMesh();
        buildPadMesh();
    }

    /** World length of one road texture tile (one centre-line dash + gap). */
    private static final float ROAD_TILE = 12f;

    private void buildRoadMesh() {
        // Build multi-strip road: left curb, road surface, right curb per segment.
        // 6 vertices per slice, plus one closing slice (copy of slice 0) so the texture V runs on
        // continuously round the lap -> 6*(N+1) vertices (~12k max, fits easily in uint16!)
        int slices = N;
        float[] dist = new float[slices + 1];
        for (int s = 1; s <= slices; s++) {
            int a = s - 1, b = s % slices;
            dist[s] = dist[s - 1] + (float) Math.hypot(px[b] - px[a], pz[b] - pz[a]);
        }
        float tile = dist[slices] / Math.max(1, Math.round(dist[slices] / ROAD_TILE));

        float[] verts = new float[(slices + 1) * 6 * 11];
        List<Short> idxList = new ArrayList<>(slices * 30);

        for (int s = 0; s <= slices; s++) {
            int i = s % slices;
            float rx = -tz[i];
            float rz = tx[i];
            float halfW = wall[i];
            float curbW = halfW + 1.15f;
            float y = py[i];
            boolean gap = inGap(i);
            boolean lagoon = inLagoon(i);
            boolean lava = inLava(i);
            boolean startBand = i < 4;

            // Curb color: alternating red/white or volcano orange/dark
            boolean alt = ((i / 3) % 2) == 0;
            float crR, crG, crB;
            if ("volcano".equals(id)) {
                crR = alt ? 1.0f : 0.22f;
                crG = alt ? 0.42f : 0.24f;
                crB = alt ? 0.08f : 0.30f;
            } else if ("sky".equals(id)) {
                crR = alt ? 0.96f : 0.38f;
                crG = alt ? 0.84f : 0.65f;
                crB = alt ? 0.28f : 1.0f;
            } else {
                crR = alt ? 0.92f : 0.96f;
                crG = alt ? 0.20f : 0.96f;
                crB = alt ? 0.22f : 0.98f;
            }

            // Road color
            float rdR = 0.23f, rdG = 0.25f, rdB = 0.30f;
            if (lagoon) {
                rdR = 0.14f; rdG = 0.64f; rdB = 0.78f;
            } else if ("sky".equals(id)) {
                float rainbow = (float) Math.sin(i * 0.06f) * 0.12f;
                rdR = 0.30f + rainbow; rdG = 0.44f; rdB = 0.78f - rainbow;
            } else if (lava) {
                rdR = 0.28f; rdG = 0.22f; rdB = 0.28f;
            }

            // 6 positions across slice: -curbW, -halfW, -0.45, +0.45, +halfW, +curbW
            float[] offsets = {-curbW, -halfW, -0.45f, 0.45f, halfW, curbW};
            float[] ys = {y + 0.18f, y + 0.02f, y + 0.03f, y + 0.03f, y + 0.02f, y + 0.18f};
            // Texture U across the road (see ProcTextures.road): curbs 0..0.1 / 0.9..1, asphalt in between
            float centre = 0.4f * 0.45f / Math.max(1f, halfW);
            float[] us = {0f, 0.1f, 0.5f - centre, 0.5f + centre, 0.9f, 1f};
            float tv = dist[s] / tile;
            for (int c = 0; c < 6; c++) {
                int base = (s * 6 + c) * 11;
                verts[base] = px[i] + rx * offsets[c];
                verts[base + 1] = ys[c];
                verts[base + 2] = pz[i] + rz * offsets[c];
                verts[base + 3] = 0f;
                verts[base + 4] = 1f;
                verts[base + 5] = 0f;
                verts[base + 6] = us[c];
                verts[base + 7] = tv;
                if (c == 0 || c == 5) {
                    verts[base + 8] = crR; verts[base + 9] = crG; verts[base + 10] = crB;
                } else if (startBand && c >= 1 && c <= 4) {
                    boolean chk = ((i + c) % 2) == 0;
                    verts[base + 8] = (chk ? 0.96f : 0.10f) / ProcTextures.ROAD_LUM;
                    verts[base + 9] = (chk ? 0.96f : 0.10f) / ProcTextures.ROAD_LUM;
                    verts[base + 10] = (chk ? 0.98f : 0.12f) / ProcTextures.ROAD_LUM;
                } else {
                    // Lines and the centre dash now come from the texture; vertex colour only tints
                    verts[base + 8] = rdR / ProcTextures.ROAD_LUM;
                    verts[base + 9] = rdG / ProcTextures.ROAD_LUM;
                    verts[base + 10] = rdB / ProcTextures.ROAD_LUM;
                }
            }

            if (s == slices) continue;
            int next = s + 1;
            if (!gap && !inGap(next % slices)) {
                for (int q = 0; q < 5; q++) {
                    short a = (short) (s * 6 + q);
                    short b = (short) (s * 6 + q + 1);
                    short c = (short) (next * 6 + q);
                    short d = (short) (next * 6 + q + 1);
                    idxList.add(a); idxList.add(c); idxList.add(b);
                    idxList.add(b); idxList.add(c); idxList.add(d);
                }
            }
        }

        short[] idxs = new short[idxList.size()];
        for (int i = 0; i < idxs.length; i++) idxs[i] = idxList.get(i);
        roadICount = idxs.length;

        int[] bufs = uploadBuffers(verts, idxs);
        roadVbo = bufs[0];
        roadIbo = bufs[1];
    }

    private void buildEnvMesh() {
        List<Float> v = new ArrayList<>();
        List<Short> idx = new ArrayList<>();

        if (!noGround) {
            // Wide sea / lava / terrain plane below track
            float S = 950f;
            float baseY = "volcano".equals(id) ? -1.5f : -1.2f;
            // Water / lava outer plane
            addQuad(v, idx, -S, baseY, -S, S, baseY, -S, S, baseY, S, -S, baseY, S,
                    water[0] / ProcTextures.GROUND_LUM, water[1] / ProcTextures.GROUND_LUM,
                    water[2] / ProcTextures.GROUND_LUM);

            // Inner island / ground grid with gentle height near track
            int G = 32;
            float span = 420f;
            float cell = 2f * span / G;
            int baseV = v.size() / 11;
            LocateResult lr = new LocateResult();
            // Pass 1: heights and colours, so pass 2 can shade hills with real normals
            float[] hgt = new float[(G + 1) * (G + 1)];
            float[] col = new float[(G + 1) * (G + 1) * 3];
            for (int gz = 0; gz <= G; gz++) {
                float wz = -span + (2f * span * gz) / G;
                for (int gx = 0; gx <= G; gx++) {
                    float wx = -span + (2f * span * gx) / G;
                    locate(wx, wz, -1, lr);
                    float dist = (float) Math.hypot(wx - px[lr.i], wz - pz[lr.i]);
                    float gy;
                    float cr = ground[0], cg = ground[1], cb = ground[2];
                    if (dist < 22f) {
                        gy = py[lr.i] - 0.55f;
                    } else if (dist < 160f) {
                        float t = (dist - 22f) / 138f;
                        gy = (py[lr.i] - 0.55f) * (1f - t) + (-2.4f + 4.5f * (float) Math.sin(wx * 0.04f) * (float) Math.cos(wz * 0.04f)) * t;
                    } else {
                        gy = -4.5f;
                    }
                    if (inLagoon(lr.i) && dist < 35f) {
                        gy = -2.2f;
                    }
                    if ("volcano".equals(id)) {
                        // Central volcano cone
                        float vc = (float) Math.hypot(wx, wz + 55f);
                        if (vc < 60f) {
                            gy = Math.max(gy, 85f * (1f - vc / 65f));
                            cr = 0.30f; cg = 0.25f; cb = 0.34f;
                        }
                    }
                    int gi = gz * (G + 1) + gx;
                    hgt[gi] = gy;
                    col[gi * 3] = cr;
                    col[gi * 3 + 1] = cg;
                    col[gi * 3 + 2] = cb;
                }
            }
            // Pass 2: vertices with slope normals and planar UVs for the detail texture
            for (int gz = 0; gz <= G; gz++) {
                float wz = -span + (2f * span * gz) / G;
                for (int gx = 0; gx <= G; gx++) {
                    float wx = -span + (2f * span * gx) / G;
                    int gi = gz * (G + 1) + gx;
                    float hl = hgt[gz * (G + 1) + Math.max(0, gx - 1)];
                    float hr = hgt[gz * (G + 1) + Math.min(G, gx + 1)];
                    float hd = hgt[Math.max(0, gz - 1) * (G + 1) + gx];
                    float hu = hgt[Math.min(G, gz + 1) * (G + 1) + gx];
                    float nx = hl - hr, ny = 2f * cell, nz = hd - hu;
                    float nl = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                    v.add(wx); v.add(hgt[gi]); v.add(wz);
                    v.add(nx / nl); v.add(ny / nl); v.add(nz / nl);
                    v.add(wx / 9f); v.add(wz / 9f);
                    v.add(col[gi * 3] / ProcTextures.GROUND_LUM);
                    v.add(col[gi * 3 + 1] / ProcTextures.GROUND_LUM);
                    v.add(col[gi * 3 + 2] / ProcTextures.GROUND_LUM);
                }
            }
            for (int gz = 0; gz < G; gz++) {
                for (int gx = 0; gx < G; gx++) {
                    short a = (short) (baseV + gz * (G + 1) + gx);
                    short b = (short) (a + 1);
                    short c = (short) (a + G + 1);
                    short d = (short) (c + 1);
                    idx.add(a); idx.add(c); idx.add(b);
                    idx.add(b); idx.add(c); idx.add(d);
                }
            }
        } else {
            // Sky Castle: fluffy cloud sea beneath the floating track
            float S = 700f;
            addQuad(v, idx, -S, 6f, -S, S, 6f, -S, S, 6f, S, -S, 6f, S,
                    0.82f / ProcTextures.GROUND_LUM, 0.88f / ProcTextures.GROUND_LUM, 0.98f / ProcTextures.GROUND_LUM);
        }

        float[] verts = new float[v.size()];
        for (int i = 0; i < verts.length; i++) verts[i] = v.get(i);
        short[] idxs = new short[idx.size()];
        for (int i = 0; i < idxs.length; i++) idxs[i] = idx.get(i);
        envICount = idxs.length;

        int[] bufs = uploadBuffers(verts, idxs);
        envVbo = bufs[0];
        envIbo = bufs[1];
    }

    private void buildPadMesh() {
        List<Float> v = new ArrayList<>();
        List<Short> idx = new ArrayList<>();
        for (PadSpec ps : pads) {
            float hw = ps.isRamp ? 4.2f : 2.5f;
            float hl = ps.isRamp ? 5.2f : 3.4f;
            float hEnd = ps.isRamp ? 1.95f : 0.06f;
            float s = (float) Math.sin(ps.heading);
            float c = (float) Math.cos(ps.heading);
            float r = ps.isRamp ? 1.0f : 0.10f;
            float g = ps.isRamp ? 0.82f : 0.92f;
            float b = ps.isRamp ? 0.14f : 1.0f;

            // Back-left, back-right, front-right, front-left
            float[] lx = {-hw, hw, hw, -hw};
            float[] lz = {-hl, -hl, hl, hl};
            float[] ly = {0.06f, 0.06f, hEnd, hEnd};
            int base = v.size() / 11;
            for (int k = 0; k < 4; k++) {
                float wx = ps.x + lx[k] * c + lz[k] * s;
                float wz = ps.z - lx[k] * s + lz[k] * c;
                v.add(wx); v.add(ps.y + ly[k]); v.add(wz);
                v.add(0f); v.add(1f); v.add(0f);
                v.add(0f); v.add(0f);
                v.add(r); v.add(g); v.add(b);
            }
            idx.add((short) base); idx.add((short) (base + 1)); idx.add((short) (base + 2));
            idx.add((short) base); idx.add((short) (base + 2)); idx.add((short) (base + 3));
        }
        if (v.isEmpty()) {
            padICount = 0;
            return;
        }
        float[] verts = new float[v.size()];
        for (int i = 0; i < verts.length; i++) verts[i] = v.get(i);
        short[] idxs = new short[idx.size()];
        for (int i = 0; i < idxs.length; i++) idxs[i] = idx.get(i);
        padICount = idxs.length;
        int[] bufs = uploadBuffers(verts, idxs);
        padVbo = bufs[0];
        padIbo = bufs[1];
    }

    private static void addQuad(List<Float> v, List<Short> idx,
                                float x0, float y0, float z0,
                                float x1, float y1, float z1,
                                float x2, float y2, float z2,
                                float x3, float y3, float z3,
                                float r, float g, float b) {
        int base = v.size() / 11;
        float[][] pts = {{x0,y0,z0},{x1,y1,z1},{x2,y2,z2},{x3,y3,z3}};
        for (float[] p : pts) {
            v.add(p[0]); v.add(p[1]); v.add(p[2]);
            v.add(0f); v.add(1f); v.add(0f);
            // Planar UV: big water / cloud planes get the same detail texture as the ground
            v.add(p[0] / 24f); v.add(p[2] / 24f);
            v.add(r); v.add(g); v.add(b);
        }
        idx.add((short) base); idx.add((short) (base + 1)); idx.add((short) (base + 2));
        idx.add((short) base); idx.add((short) (base + 2)); idx.add((short) (base + 3));
    }

    private static int[] uploadBuffers(float[] verts, short[] idxs) {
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
}
