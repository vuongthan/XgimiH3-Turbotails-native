package com.turbotails.native2p;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.opengl.GLES20;
import android.opengl.GLUtils;

import java.util.Random;

/**
 * Textures painted in code (same idea as the web version's canvas textures): no image assets needed.
 * All sizes are powers of two so GL_REPEAT and mipmaps work on OpenGL ES 2.0.
 */
final class ProcTextures {

    /** Average brightness of the asphalt / ground textures; vertex colours are divided by it to keep the old tints. */
    static final float ROAD_LUM = 0.47f;
    static final float GROUND_LUM = 0.86f;

    private static final int GL_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE;
    private static final int GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FF;

    private ProcTextures() {}

    /**
     * Road atlas, 256 x 512, tiled along the track (V):
     * u 0..0.1 and 0.9..1 = curb (white, tinted by vertex colour), u 0.1..0.9 = asphalt with
     * white edge lines and a dashed yellow centre line (one dash per tile).
     */
    static int road() {
        int w = 256, h = 512;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint();
        Random r = new Random(7);

        int curb = 26;
        // Asphalt base + speckle noise
        p.setColor(Color.rgb(116, 120, 132));
        c.drawRect(curb, 0, w - curb, h, p);
        for (int i = 0; i < 9000; i++) {
            int g = 70 + r.nextInt(95);
            p.setColor(Color.argb(55 + r.nextInt(80), g, g + 4, g + 12));
            float x = curb + r.nextFloat() * (w - 2 * curb);
            float y = r.nextFloat() * h;
            c.drawRect(x, y, x + 1.6f, y + 1.6f + r.nextFloat() * 2.5f, p);
        }
        // A few darker tyre streaks running along the lane
        for (int i = 0; i < 26; i++) {
            p.setColor(Color.argb(26, 20, 22, 28));
            float x = curb + 20 + r.nextFloat() * (w - 2 * curb - 40);
            c.drawRect(x, 0, x + 3 + r.nextFloat() * 5, h, p);
        }
        // Edge lines
        p.setColor(Color.argb(235, 250, 250, 250));
        c.drawRect(curb + 5, 0, curb + 11, h, p);
        c.drawRect(w - curb - 11, 0, w - curb - 5, h, p);
        // Dashed centre line: first half of the tile
        p.setColor(Color.argb(240, 245, 205, 70));
        c.drawRect(w / 2f - 4, 0, w / 2f + 4, h * 0.5f, p);

        // Curbs: white with a soft bevel, so the red/white vertex colours show through
        for (int side = 0; side < 2; side++) {
            int x0 = side == 0 ? 0 : w - curb;
            for (int x = 0; x < curb; x++) {
                float t = side == 0 ? x / (float) curb : 1f - x / (float) curb;
                int v = (int) (205 + 45 * Math.sin(t * Math.PI));
                p.setColor(Color.rgb(v, v, v));
                c.drawRect(x0 + x, 0, x0 + x + 1, h, p);
            }
        }
        // Light grime over everything
        for (int i = 0; i < 2500; i++) {
            int g = r.nextInt(60);
            p.setColor(Color.argb(30, g, g, g));
            float x = r.nextFloat() * w, y = r.nextFloat() * h;
            c.drawRect(x, y, x + 1.5f, y + 1.5f, p);
        }
        return upload(b, true);
    }

    /** Mottled detail for grass / sand / water / lava: soft grey blotches around {@link #GROUND_LUM}. */
    static int ground() {
        int s = 256;
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Random r = new Random(11);
        c.drawColor(Color.rgb(220, 220, 220));
        for (int i = 0; i < 2600; i++) {
            int g = 165 + r.nextInt(90);
            p.setColor(Color.argb(70, g, g, g));
            float rad = 2 + r.nextFloat() * 9;
            float x = r.nextFloat() * s, y = r.nextFloat() * s;
            // Draw wrapped copies so the texture tiles without seams
            for (int dx = -1; dx <= 1; dx++)
                for (int dy = -1; dy <= 1; dy++)
                    c.drawCircle(x + dx * s, y + dy * s, rad, p);
        }
        return upload(b, true);
    }

    /** White disc fading to transparent: particles, glows and the blob shadow under karts. */
    static int softDot() {
        int s = 64;
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(s / 2f, s / 2f, s / 2f,
                new int[]{0xFFFFFFFF, 0x8CFFFFFF, 0x00FFFFFF}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, s, s, p);
        return upload(b, false);
    }

    /** Item box face like the web version: rainbow gradient, white frame and a big "?". */
    static int itemBox() {
        int s = 256;
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, s, s,
                new int[]{0xFFFF4D6D, 0xFFFFB02E, 0xFFFFE14A, 0xFF3FE08A, 0xFF35B8FF, 0xFFA66BFF, 0xFFFF4DD2},
                null, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, s, s, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(10f);
        p.setColor(0xE6FFFFFF);
        c.drawRect(8, 8, s - 8, s - 8, p);
        p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        p.setTextSize(190f);
        p.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics fm = p.getFontMetrics();
        float by = s / 2f - (fm.ascent + fm.descent) / 2f;
        p.setStrokeWidth(16f);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(0xFF3A2A6A);
        c.drawText("?", s / 2f, by, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.WHITE);
        c.drawText("?", s / 2f, by, p);
        return upload(b, false);
    }

    /** Tileable fractal value noise (grey, full 0..1 range) for the sky shader's drifting cloud layer. */
    static int clouds() {
        int s = 256;
        float[] acc = new float[s * s];
        Random r = new Random(5);
        float amp = 0.5f;
        for (int cells = 4; cells <= 64; cells *= 2) {
            float[] lat = new float[cells * cells];
            for (int i = 0; i < lat.length; i++) lat[i] = r.nextFloat();
            float step = cells / (float) s;
            for (int y = 0; y < s; y++) {
                float fy = y * step;
                int y0 = (int) fy;
                float ty = fy - y0;
                ty = ty * ty * (3f - 2f * ty);
                int y1 = (y0 + 1) % cells;
                for (int x = 0; x < s; x++) {
                    float fx = x * step;
                    int x0 = (int) fx;
                    float tx = fx - x0;
                    tx = tx * tx * (3f - 2f * tx);
                    int x1 = (x0 + 1) % cells;
                    float a = lat[y0 * cells + x0], bb = lat[y0 * cells + x1];
                    float cc = lat[y1 * cells + x0], d = lat[y1 * cells + x1];
                    float top = a + (bb - a) * tx, bot = cc + (d - cc) * tx;
                    acc[y * s + x] += (top + (bot - top) * ty) * amp;
                }
            }
            amp *= 0.5f;
        }
        float mn = 1e9f, mx = -1e9f;
        for (float f : acc) { if (f < mn) mn = f; if (f > mx) mx = f; }
        float span = Math.max(1e-4f, mx - mn);
        int[] px = new int[s * s];
        for (int i = 0; i < px.length; i++) {
            int g = Math.max(0, Math.min(255, (int) ((acc[i] - mn) / span * 255f)));
            px[i] = 0xFF000000 | (g << 16) | (g << 8) | g;
        }
        Bitmap b = Bitmap.createBitmap(px, s, s, Bitmap.Config.ARGB_8888);
        return upload(b, true);
    }

    private static int upload(Bitmap bmp, boolean repeat) {
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        int wrap = repeat ? GLES20.GL_REPEAT : GLES20.GL_CLAMP_TO_EDGE;
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, wrap);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, wrap);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
        // Sharper road at grazing angles when the GPU supports it
        String ext = GLES20.glGetString(GLES20.GL_EXTENSIONS);
        if (repeat && ext != null && ext.contains("GL_EXT_texture_filter_anisotropic")) {
            float[] max = new float[1];
            GLES20.glGetFloatv(GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT, max, 0);
            GLES20.glTexParameterf(GLES20.GL_TEXTURE_2D, GL_TEXTURE_MAX_ANISOTROPY_EXT, Math.min(4f, max[0]));
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
        bmp.recycle();
        return id[0];
    }
}
