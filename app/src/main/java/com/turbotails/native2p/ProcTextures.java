package com.turbotails.native2p;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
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
