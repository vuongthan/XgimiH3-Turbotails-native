package com.turbotails.native2p;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.opengl.GLES20;
import android.opengl.GLES30;
import android.opengl.GLUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Track scenery exported from the web version's three.js scene (terrain, road, trees, rocks,
 * buildings, boats, balloons, crowd, flowers, grass...): one ".ttscene" file per track.
 * Every (geometry, material) pair is a {@link Group} drawn with GLES 3 instancing; instances are
 * culled per frame (frustum + per-group draw distance) and streamed into one instance buffer.
 *
 * File layout (little endian): "TTSC", u32 version,
 *   u32 texCount { u32 len, bytes (PNG), u8 repeat },
 *   u32 matCount { i32 tex, f32 rgb, f32 emissive rgb, f32 opacity, u32 flags, f32 spec },
 *   u32 geomCount { u32 v, u32 i, u8 hasUV, u8 hasColor, u8 idx16, f32 pos[3v], i8 nrm[3v], [f32 uv[2v]], [u8 col[3v]], u16|u32 idx[i] },
 *   u32 drawCount { u32 geom, u32 mat, u32 n, n x { f32 3x4 row-major matrix, u8 rgb } }.
 * Material flags: 1 double sided, 2 transparent, 4 unlit, 8 uses vertex colours, 16 short-range detail.
 */
final class SceneData {

    static final int F_DOUBLE = 1, F_TRANSP = 2, F_UNLIT = 4, F_VCOL = 8, F_DETAIL = 16;
    /** Floats per instance in the stream buffer: three matrix rows + colour. */
    static final int INST_FLOATS = 16;

    static final class Group {
        int vbo, ibo, iCount;
        boolean idx32;
        int tex;            // GL texture id, 0 = none
        float er, eg, eb;
        float opacity, spec;
        int flags;
        int count;
        float[] inst;       // INST_FLOATS per instance
        float[] cx, cy, cz, cr; // world bounding spheres
        float maxDist;
        // per-frame
        int visStart, visCount;
    }

    final List<Group> groups = new ArrayList<>();
    private int[] glTex = new int[0];
    int totalInstances = 0;

    static SceneData load(AssetManager am, String path) throws IOException {
        byte[] bytes;
        try (InputStream is = am.open(path)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(1 << 20);
            byte[] buf = new byte[65536];
            int r;
            while ((r = is.read(buf)) != -1) bos.write(buf, 0, r);
            bytes = bos.toByteArray();
        }
        ByteBuffer bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (bb.get() != 'T' || bb.get() != 'T' || bb.get() != 'S' || bb.get() != 'C') throw new IOException("bad ttscene " + path);
        bb.getInt(); // version

        SceneData sd = new SceneData();

        int texCount = bb.getInt();
        sd.glTex = new int[texCount];
        if (texCount > 0) GLES20.glGenTextures(texCount, sd.glTex, 0);
        for (int t = 0; t < texCount; t++) {
            int len = bb.getInt();
            int off = bb.position();
            bb.position(off + len);
            boolean repeat = bb.get() != 0;
            Bitmap bmp = BitmapFactory.decodeByteArray(bytes, off, len);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sd.glTex[t]);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            int wrap = repeat ? GLES20.GL_REPEAT : GLES20.GL_CLAMP_TO_EDGE;
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, wrap);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, wrap);
            if (bmp != null) {
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
                GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
                bmp.recycle();
            }
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);

        int matCount = bb.getInt();
        int[] mTex = new int[matCount], mFlags = new int[matCount];
        float[] mCol = new float[matCount * 3], mEm = new float[matCount * 3], mOp = new float[matCount], mSpec = new float[matCount];
        for (int m = 0; m < matCount; m++) {
            mTex[m] = bb.getInt();
            for (int k = 0; k < 3; k++) mCol[m * 3 + k] = bb.getFloat();
            for (int k = 0; k < 3; k++) mEm[m * 3 + k] = bb.getFloat();
            mOp[m] = bb.getFloat();
            mFlags[m] = bb.getInt();
            mSpec[m] = bb.getFloat();
        }

        int geomCount = bb.getInt();
        int[] gV = new int[geomCount], gI = new int[geomCount], gPos = new int[geomCount], gNrm = new int[geomCount],
                gUV = new int[geomCount], gCol = new int[geomCount], gIdx = new int[geomCount];
        boolean[] g16 = new boolean[geomCount];
        float[] gC = new float[geomCount * 4]; // local bounding sphere
        for (int g = 0; g < geomCount; g++) {
            int v = bb.getInt(), i = bb.getInt();
            boolean hasUV = bb.get() != 0, hasCol = bb.get() != 0;
            g16[g] = bb.get() != 0;
            gV[g] = v;
            gI[g] = i;
            gPos[g] = bb.position();
            float minX = 1e30f, minY = 1e30f, minZ = 1e30f, maxX = -1e30f, maxY = -1e30f, maxZ = -1e30f;
            for (int k = 0; k < v; k++) {
                float x = bb.getFloat(), y = bb.getFloat(), z = bb.getFloat();
                if (x < minX) minX = x; if (x > maxX) maxX = x;
                if (y < minY) minY = y; if (y > maxY) maxY = y;
                if (z < minZ) minZ = z; if (z > maxZ) maxZ = z;
            }
            float cx = (minX + maxX) * 0.5f, cy = (minY + maxY) * 0.5f, cz = (minZ + maxZ) * 0.5f;
            gC[g * 4] = cx;
            gC[g * 4 + 1] = cy;
            gC[g * 4 + 2] = cz;
            gC[g * 4 + 3] = 0.5f * (float) Math.sqrt((maxX - minX) * (maxX - minX) + (maxY - minY) * (maxY - minY) + (maxZ - minZ) * (maxZ - minZ));
            gNrm[g] = bb.position();
            bb.position(bb.position() + v * 3);
            gUV[g] = hasUV ? bb.position() : -1;
            if (hasUV) bb.position(bb.position() + v * 8);
            gCol[g] = hasCol ? bb.position() : -1;
            if (hasCol) bb.position(bb.position() + v * 3);
            gIdx[g] = bb.position();
            bb.position(bb.position() + i * (g16[g] ? 2 : 4));
        }

        int drawCount = bb.getInt();
        for (int d = 0; d < drawCount; d++) {
            int g = bb.getInt(), m = bb.getInt(), n = bb.getInt();
            Group gr = new Group();
            gr.count = n;
            gr.inst = new float[n * INST_FLOATS];
            gr.cx = new float[n];
            gr.cy = new float[n];
            gr.cz = new float[n];
            gr.cr = new float[n];
            float lcx = gC[g * 4], lcy = gC[g * 4 + 1], lcz = gC[g * 4 + 2], lr = gC[g * 4 + 3];
            float scaleSum = 0f;
            for (int k = 0; k < n; k++) {
                int o = k * INST_FLOATS;
                for (int q = 0; q < 12; q++) gr.inst[o + q] = bb.getFloat();
                gr.inst[o + 12] = (bb.get() & 0xFF) / 255f;
                gr.inst[o + 13] = (bb.get() & 0xFF) / 255f;
                gr.inst[o + 14] = (bb.get() & 0xFF) / 255f;
                gr.inst[o + 15] = 1f;
                float[] a = gr.inst;
                gr.cx[k] = a[o] * lcx + a[o + 1] * lcy + a[o + 2] * lcz + a[o + 3];
                gr.cy[k] = a[o + 4] * lcx + a[o + 5] * lcy + a[o + 6] * lcz + a[o + 7];
                gr.cz[k] = a[o + 8] * lcx + a[o + 9] * lcy + a[o + 10] * lcz + a[o + 11];
                float s0 = (float) Math.sqrt(a[o] * a[o] + a[o + 4] * a[o + 4] + a[o + 8] * a[o + 8]);
                float s1 = (float) Math.sqrt(a[o + 1] * a[o + 1] + a[o + 5] * a[o + 5] + a[o + 9] * a[o + 9]);
                float s2 = (float) Math.sqrt(a[o + 2] * a[o + 2] + a[o + 6] * a[o + 6] + a[o + 10] * a[o + 10]);
                float s = Math.max(s0, Math.max(s1, s2));
                gr.cr[k] = lr * s;
                scaleSum += s;
            }
            int fl = mFlags[m];
            gr.flags = fl;
            gr.tex = (mTex[m] >= 0 && mTex[m] < sd.glTex.length) ? sd.glTex[mTex[m]] : 0;
            gr.er = mEm[m * 3];
            gr.eg = mEm[m * 3 + 1];
            gr.eb = mEm[m * 3 + 2];
            gr.opacity = mOp[m];
            gr.spec = mSpec[m];
            float size = lr * (n > 0 ? scaleSum / n : 1f);
            if ((fl & F_DETAIL) != 0) gr.maxDist = 95f;
            else if (size < 1.5f) gr.maxDist = 190f;
            else if (size < 6f) gr.maxDist = 360f;
            else gr.maxDist = 1e9f;

            // Vertex buffer: pos3 normal3 uv2 colour3 (colour = material colour x vertex colour)
            int v = gV[g];
            float[] vf = new float[v * 11];
            float mr = mCol[m * 3], mg = mCol[m * 3 + 1], mb = mCol[m * 3 + 2];
            boolean useVC = (fl & F_VCOL) != 0 && gCol[g] >= 0;
            for (int k = 0; k < v; k++) {
                int o = k * 11;
                int pp = gPos[g] + k * 12;
                vf[o] = bb.getFloat(pp);
                vf[o + 1] = bb.getFloat(pp + 4);
                vf[o + 2] = bb.getFloat(pp + 8);
                int np = gNrm[g] + k * 3;
                vf[o + 3] = bytes[np] / 127f;
                vf[o + 4] = bytes[np + 1] / 127f;
                vf[o + 5] = bytes[np + 2] / 127f;
                if (gUV[g] >= 0) {
                    vf[o + 6] = bb.getFloat(gUV[g] + k * 8);
                    vf[o + 7] = bb.getFloat(gUV[g] + k * 8 + 4);
                }
                if (useVC) {
                    int cp = gCol[g] + k * 3;
                    vf[o + 8] = mr * (bytes[cp] & 0xFF) / 255f;
                    vf[o + 9] = mg * (bytes[cp + 1] & 0xFF) / 255f;
                    vf[o + 10] = mb * (bytes[cp + 2] & 0xFF) / 255f;
                } else {
                    vf[o + 8] = mr;
                    vf[o + 9] = mg;
                    vf[o + 10] = mb;
                }
            }
            int[] ids = new int[2];
            GLES20.glGenBuffers(2, ids, 0);
            gr.vbo = ids[0];
            gr.ibo = ids[1];
            FloatBuffer fb = ByteBuffer.allocateDirect(vf.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            fb.put(vf).position(0);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, gr.vbo);
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, vf.length * 4, fb, GLES20.GL_STATIC_DRAW);
            int ic = gI[g];
            gr.iCount = ic;
            gr.idx32 = !g16[g];
            int ib = ic * (g16[g] ? 2 : 4);
            ByteBuffer ibuf = ByteBuffer.allocateDirect(ib).order(ByteOrder.nativeOrder());
            if (g16[g]) {
                for (int k = 0; k < ic; k++) ibuf.putShort(bb.getShort(gIdx[g] + k * 2));
            } else {
                for (int k = 0; k < ic; k++) ibuf.putInt(bb.getInt(gIdx[g] + k * 4));
            }
            ibuf.position(0);
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, gr.ibo);
            GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, ib, ibuf, GLES20.GL_STATIC_DRAW);
            sd.groups.add(gr);
            sd.totalInstances += n;
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
        // Opaque first, transparent last
        java.util.Collections.sort(sd.groups, (a, b) -> Integer.compare(a.flags & F_TRANSP, b.flags & F_TRANSP));
        return sd;
    }

    void release() {
        for (Group g : groups) GLES20.glDeleteBuffers(2, new int[]{g.vbo, g.ibo}, 0);
        groups.clear();
        if (glTex.length > 0) GLES20.glDeleteTextures(glTex.length, glTex, 0);
        glTex = new int[0];
    }

    // ---------------- per-frame culling ----------------

    private final float[] planes = new float[24];

    /** Fills {@code out} with the visible instances of every group; returns the number of instances written. */
    int cull(float[] vp, float camX, float camY, float camZ, float distScale, FloatBuffer out) {
        for (int p = 0; p < 6; p++) {
            int row = p >> 1;
            float sgn = (p & 1) == 0 ? 1f : -1f;
            float a = vp[3] + sgn * vp[row], b = vp[7] + sgn * vp[4 + row], c = vp[11] + sgn * vp[8 + row], d = vp[15] + sgn * vp[12 + row];
            float l = (float) Math.sqrt(a * a + b * b + c * c);
            planes[p * 4] = a / l;
            planes[p * 4 + 1] = b / l;
            planes[p * 4 + 2] = c / l;
            planes[p * 4 + 3] = d / l;
        }
        out.clear();
        int total = 0;
        int cap = out.capacity() / INST_FLOATS;
        for (Group g : groups) {
            g.visStart = total;
            int vis = 0;
            float md = g.maxDist * distScale;
            float md2 = md * md;
            for (int k = 0; k < g.count && total < cap; k++) {
                float x = g.cx[k], y = g.cy[k], z = g.cz[k], r = g.cr[k];
                float dx = x - camX, dy = y - camY, dz = z - camZ;
                float d2 = dx * dx + dy * dy + dz * dz;
                if (d2 > md2 && d2 > (md + r) * (md + r)) continue;
                boolean in = true;
                for (int p = 0; p < 6; p++) {
                    if (planes[p * 4] * x + planes[p * 4 + 1] * y + planes[p * 4 + 2] * z + planes[p * 4 + 3] < -r) {
                        in = false;
                        break;
                    }
                }
                if (!in) continue;
                out.put(g.inst, k * INST_FLOATS, INST_FLOATS);
                vis++;
                total++;
            }
            g.visCount = vis;
        }
        out.position(0);
        return total;
    }

    static boolean gles3() {
        try {
            String v = GLES20.glGetString(GLES20.GL_VERSION);
            return v != null && v.contains("OpenGL ES 3");
        } catch (Throwable t) {
            return false;
        }
    }
}
