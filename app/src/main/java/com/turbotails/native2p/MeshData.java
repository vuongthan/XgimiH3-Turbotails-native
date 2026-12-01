package com.turbotails.native2p;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.opengl.Matrix;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class MeshData {

    public static class Submesh {
        public int texIndex;
        public float[] baseColor = new float[4];
        public float[] emissive = new float[3];
        public int vCount;
        public int iCount;
        public int vboId;
        public int iboId;
        public FloatBuffer cpuVerts;
        public ShortBuffer cpuIdx;
    }

    public static class Node {
        public String name;
        public float[] trans = new float[3];
        public float[] rot = new float[4];
        public float[] scale = new float[3];
        public List<Submesh> submeshes = new ArrayList<>();
    }

    public int[] glTextures = new int[0];
    public List<Node> nodes = new ArrayList<>();
    private byte[][] rawTexBlobs = new byte[0][];
    private boolean uploaded = false;

    public static MeshData loadFromAsset(AssetManager assets, String path) throws IOException {
        byte[] bytes;
        try (InputStream is = assets.open(path)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(4096, is.available()));
            byte[] buf = new byte[16384];
            int r;
            while ((r = is.read(buf)) != -1) bos.write(buf, 0, r);
            bytes = bos.toByteArray();
        }

        ByteBuffer bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        byte[] magic = new byte[4];
        bb.get(magic);
        if (magic[0] != 'T' || magic[1] != 'T' || magic[2] != 'M' || magic[3] != 'S') {
            throw new IOException("Invalid ttmesh: " + path);
        }
        int ver = bb.getInt();
        int texCount = bb.getInt();
        int nodeCount = bb.getInt();

        MeshData md = new MeshData();
        md.rawTexBlobs = new byte[texCount][];
        for (int i = 0; i < texCount; i++) {
            int len = bb.getInt();
            byte[] blob = new byte[len];
            bb.get(blob);
            md.rawTexBlobs[i] = blob;
        }

        for (int n = 0; n < nodeCount; n++) {
            Node nd = new Node();
            int nameLen = bb.getShort() & 0xFFFF;
            byte[] nb = new byte[nameLen];
            bb.get(nb);
            nd.name = new String(nb, StandardCharsets.UTF_8);
            for (int k = 0; k < 3; k++) nd.trans[k] = bb.getFloat();
            for (int k = 0; k < 4; k++) nd.rot[k] = bb.getFloat();
            for (int k = 0; k < 3; k++) nd.scale[k] = bb.getFloat();

            int smCount = bb.getInt();
            for (int s = 0; s < smCount; s++) {
                Submesh sm = new Submesh();
                sm.texIndex = bb.getInt();
                for (int k = 0; k < 4; k++) sm.baseColor[k] = bb.getFloat();
                for (int k = 0; k < 3; k++) sm.emissive[k] = bb.getFloat();
                sm.vCount = bb.getInt();
                sm.iCount = bb.getInt();

                float[] vf = new float[sm.vCount * 11];
                bb.asFloatBuffer().get(vf);
                bb.position(bb.position() + vf.length * 4);
                sm.cpuVerts = ByteBuffer.allocateDirect(vf.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
                sm.cpuVerts.put(vf).position(0);

                short[] si = new short[sm.iCount];
                bb.asShortBuffer().get(si);
                bb.position(bb.position() + si.length * 2);
                sm.cpuIdx = ByteBuffer.allocateDirect(si.length * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
                sm.cpuIdx.put(si).position(0);

                nd.submeshes.add(sm);
            }
            md.nodes.add(nd);
        }
        return md;
    }

    public void uploadToGpu() {
        if (uploaded) return;
        uploaded = true;

        if (rawTexBlobs != null && rawTexBlobs.length > 0) {
            glTextures = new int[rawTexBlobs.length];
            GLES20.glGenTextures(rawTexBlobs.length, glTextures, 0);
            for (int i = 0; i < rawTexBlobs.length; i++) {
                byte[] blob = rawTexBlobs[i];
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(blob, 0, blob.length, bounds);
                int sample = 1;
                int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
                while (maxDim / sample > 512) sample *= 2;

                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = sample;
                opts.inPreferredConfig = Bitmap.Config.RGB_565;
                Bitmap bmp = BitmapFactory.decodeByteArray(blob, 0, blob.length, opts);
                if (bmp != null) {
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, glTextures[i]);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT);
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT);
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
                    GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
                    bmp.recycle();
                }
            }
            rawTexBlobs = null;
        }

        int[] ids = new int[2];
        for (Node nd : nodes) {
            for (Submesh sm : nd.submeshes) {
                GLES20.glGenBuffers(2, ids, 0);
                sm.vboId = ids[0];
                sm.iboId = ids[1];

                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, sm.vboId);
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, sm.vCount * 11 * 4, sm.cpuVerts, GLES20.GL_STATIC_DRAW);

                GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, sm.iboId);
                GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, sm.iCount * 2, sm.cpuIdx, GLES20.GL_STATIC_DRAW);

                sm.cpuVerts = null;
                sm.cpuIdx = null;
            }
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0);
    }

    public static void quatToMatrix(float[] m, float qx, float qy, float qz, float qw) {
        float xx = qx * qx, yy = qy * qy, zz = qz * qz;
        float xy = qx * qy, xz = qx * qz, yz = qy * qz;
        float wx = qw * qx, wy = qw * qy, wz = qw * qz;
        Matrix.setIdentityM(m, 0);
        m[0] = 1f - 2f * (yy + zz);
        m[1] = 2f * (xy + wz);
        m[2] = 2f * (xz - wy);
        m[4] = 2f * (xy - wz);
        m[5] = 1f - 2f * (xx + zz);
        m[6] = 2f * (yz + wx);
        m[8] = 2f * (xz + wy);
        m[9] = 2f * (yz - wx);
        m[10] = 1f - 2f * (xx + yy);
    }
}
