package com.turbotails.native2p;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Random;

/**
 * CPU particle pool drawn as GL point sprites (soft dot texture): drift sparks, boost flames,
 * smoke, hit sparks, coin sparkles, confetti. Two layers: additive (glowing) and alpha-blended.
 * Only touched from the GL thread.
 */
final class FxSystem {
    static final int MAX = 900;
    /** Floats per vertex in {@link #buf}: x y z, r g b a, size, u v (u v unused for points). */
    static final int STRIDE = 10;

    private final float[] x = new float[MAX], y = new float[MAX], z = new float[MAX];
    private final float[] vx = new float[MAX], vy = new float[MAX], vz = new float[MAX];
    private final float[] life = new float[MAX], maxLife = new float[MAX];
    private final float[] size0 = new float[MAX], size1 = new float[MAX];
    private final float[] r = new float[MAX], g = new float[MAX], b = new float[MAX], a = new float[MAX];
    private final float[] grav = new float[MAX], drag = new float[MAX];
    private final boolean[] additive = new boolean[MAX];
    private int count = 0;

    final Random rng = new Random();
    final FloatBuffer buf = ByteBuffer.allocateDirect(MAX * STRIDE * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();

    void clear() { count = 0; }

    void emit(float px, float py, float pz, float pvx, float pvy, float pvz, float lifeS,
              float s0, float s1, float cr, float cg, float cb, float ca, float gravity, float dragK, boolean add) {
        if (count >= MAX) return;
        int i = count++;
        x[i] = px; y[i] = py; z[i] = pz;
        vx[i] = pvx; vy[i] = pvy; vz[i] = pvz;
        life[i] = maxLife[i] = lifeS;
        size0[i] = s0; size1[i] = s1;
        r[i] = cr; g[i] = cg; b[i] = cb; a[i] = ca;
        grav[i] = gravity; drag[i] = dragK;
        additive[i] = add;
    }

    private float rnd(float span) { return (rng.nextFloat() - 0.5f) * 2f * span; }

    /** Hot sparks flying out (drift, hits). */
    void sparks(float px, float py, float pz, int n, float speed, float cr, float cg, float cb, float lifeS) {
        for (int k = 0; k < n; k++) {
            emit(px, py, pz, rnd(speed), speed * (0.4f + rng.nextFloat()), rnd(speed),
                    lifeS * (0.6f + rng.nextFloat() * 0.6f), 0.32f, 0.06f, cr, cg, cb, 1f, -14f, 1.5f, true);
        }
    }

    /** Soft puff that rises and grows. */
    void smoke(float px, float py, float pz, int n, float cr, float cg, float cb, float alpha, float s0, float s1, float lifeS) {
        for (int k = 0; k < n; k++) {
            emit(px + rnd(0.3f), py + rnd(0.15f), pz + rnd(0.3f), rnd(0.8f), 0.9f + rng.nextFloat() * 0.8f, rnd(0.8f),
                    lifeS * (0.7f + rng.nextFloat() * 0.5f), s0, s1, cr, cg, cb, alpha, 0.6f, 1.2f, false);
        }
    }

    /** Exhaust flame blowing backwards (dirX/dirZ = kart backward direction). */
    void flame(float px, float py, float pz, float dirX, float dirZ, float power) {
        float sp = 6f + 4f * power;
        emit(px + rnd(0.12f), py + rnd(0.08f), pz + rnd(0.12f), dirX * sp + rnd(0.8f), 0.6f + rnd(0.4f), dirZ * sp + rnd(0.8f),
                0.16f + rng.nextFloat() * 0.1f, 0.55f + 0.25f * power, 0.08f, 1f, 0.55f + rng.nextFloat() * 0.3f, 0.12f, 1f, 0f, 3f, true);
    }

    /** Twinkle around a point (coins, star power). */
    void sparkle(float px, float py, float pz, int n, float radius, float cr, float cg, float cb) {
        for (int k = 0; k < n; k++) {
            emit(px + rnd(radius), py + rnd(radius) * 0.6f, pz + rnd(radius), rnd(1.2f), 1.5f + rng.nextFloat() * 2f, rnd(1.2f),
                    0.45f + rng.nextFloat() * 0.35f, 0.5f, 0.05f, cr, cg, cb, 1f, -2f, 1.2f, true);
        }
    }

    /** Coloured paper raining down (finish line). */
    void confetti(float px, float py, float pz, int n) {
        float[][] cols = {{1f, 0.25f, 0.3f}, {1f, 0.85f, 0.2f}, {0.25f, 0.85f, 0.45f}, {0.3f, 0.6f, 1f}, {0.85f, 0.4f, 1f}, {1f, 1f, 1f}};
        for (int k = 0; k < n; k++) {
            float[] c = cols[rng.nextInt(cols.length)];
            emit(px + rnd(3f), py + rng.nextFloat() * 2f, pz + rnd(3f), rnd(5f), 6f + rng.nextFloat() * 6f, rnd(5f),
                    1.8f + rng.nextFloat() * 1.2f, 0.28f, 0.22f, c[0], c[1], c[2], 1f, -7f, 1.6f, false);
        }
    }

    void update(float dt) {
        int i = 0;
        while (i < count) {
            life[i] -= dt;
            if (life[i] <= 0f) {
                int last = --count;
                if (i != last) copy(last, i);
                continue;
            }
            float d = Math.max(0f, 1f - drag[i] * dt);
            vx[i] *= d; vz[i] *= d;
            vy[i] = vy[i] * d + grav[i] * dt;
            x[i] += vx[i] * dt; y[i] += vy[i] * dt; z[i] += vz[i] * dt;
            i++;
        }
    }

    private void copy(int from, int to) {
        x[to] = x[from]; y[to] = y[from]; z[to] = z[from];
        vx[to] = vx[from]; vy[to] = vy[from]; vz[to] = vz[from];
        life[to] = life[from]; maxLife[to] = maxLife[from];
        size0[to] = size0[from]; size1[to] = size1[from];
        r[to] = r[from]; g[to] = g[from]; b[to] = b[from]; a[to] = a[from];
        grav[to] = grav[from]; drag[to] = drag[from];
        additive[to] = additive[from];
    }

    /** Fills {@link #buf} with the particles of one layer; returns the vertex count. */
    int fill(boolean wantAdditive) {
        buf.clear();
        int n = 0;
        for (int i = 0; i < count; i++) {
            if (additive[i] != wantAdditive) continue;
            float t = 1f - life[i] / maxLife[i];           // 0 = new, 1 = dead
            float fade = t < 0.15f ? t / 0.15f : 1f - (t - 0.15f) / 0.85f;
            buf.put(x[i]).put(y[i]).put(z[i]);
            buf.put(r[i]).put(g[i]).put(b[i]).put(a[i] * Math.max(0f, fade));
            buf.put(size0[i] + (size1[i] - size0[i]) * t);
            buf.put(0f).put(0f);
            n++;
        }
        buf.position(0);
        return n;
    }
}
