package com.turbotails.native2p;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.SoundPool;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class SoundEngine {

    private final Context context;
    private MediaPlayer musicPlayer;
    private String currentTrack = "";
    private boolean muted = false;

    private final SoundPool soundPool;
    public final int sfxClick, sfxCount, sfxGo, sfxCoin, sfxItem, sfxBoost, sfxHit, sfxLap, sfxFinish;

    public SoundEngine(Context ctx) {
        this.context = ctx.getApplicationContext();

        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        soundPool = new SoundPool.Builder()
                .setMaxStreams(10)
                .setAudioAttributes(attrs)
                .build();

        sfxClick  = loadSynth("click.wav", 660f, 880f, 0.055f, 0.35f, 0);
        sfxCount  = loadSynth("count.wav", 440f, 440f, 0.14f, 0.55f, 0);
        sfxGo     = loadSynth("go.wav", 880f, 1175f, 0.28f, 0.65f, 0);
        sfxCoin   = loadSynth("coin.wav", 987f, 1318f, 0.14f, 0.50f, 0);
        sfxItem   = loadSynth("item.wav", 523f, 1046f, 0.22f, 0.55f, 0);
        sfxBoost  = loadSynth("boost.wav", 220f, 580f, 0.34f, 0.60f, 1);
        sfxHit    = loadSynth("hit.wav", 180f, 48f, 0.30f, 0.70f, 2);
        sfxLap    = loadSynth("lap.wav", 587f, 1175f, 0.35f, 0.60f, 0);
        sfxFinish = loadSynth("finish.wav", 523f, 1568f, 0.55f, 0.65f, 0);
    }

    private int loadSynth(String name, float f0, float f1, float durSec, float amp, int waveType) {
        try {
            File f = new File(context.getCacheDir(), name);
            if (!f.exists()) {
                writeWav(f, f0, f1, durSec, amp, waveType);
            }
            return soundPool.load(f.getAbsolutePath(), 1);
        } catch (Exception e) {
            return 0;
        }
    }

    // waveType: 0 = sine/square chime, 1 = saw boost, 2 = noise/bass boom
    private static void writeWav(File file, float f0, float f1, float durSec, float amp, int waveType) throws IOException {
        int sr = 22050;
        int samples = Math.max(1, (int) (sr * durSec));
        byte[] pcm = new byte[samples * 2];
        double phase = 0.0;
        long rng = 1234567L;
        for (int i = 0; i < samples; i++) {
            float t = i / (float) samples;
            float env = (1f - t);
            if (i < 120) env *= (i / 120f);
            float freq = f0 + (f1 - f0) * t;
            if (waveType == 0 && t > 0.45f) freq = f1;
            phase += 2.0 * Math.PI * freq / sr;

            double val;
            if (waveType == 0) {
                val = Math.sin(phase) * 0.75 + Math.sin(phase * 2.0) * 0.25;
            } else if (waveType == 1) {
                double saw = ((phase / (2.0 * Math.PI)) % 1.0) * 2.0 - 1.0;
                val = saw * 0.5 + Math.sin(phase) * 0.5;
            } else {
                rng = (rng * 1103515245L + 12345L) & 0x7fffffffL;
                double noise = (rng / (double) 0x3fffffffL) - 1.0;
                val = Math.sin(phase) * 0.65 + noise * 0.35;
            }
            short s = (short) Math.max(-32767, Math.min(32767, val * env * amp * 32767.0));
            pcm[i * 2] = (byte) (s & 0xFF);
            pcm[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
        }

        ByteBuffer hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        hdr.put(new byte[]{'R','I','F','F'});
        hdr.putInt(36 + pcm.length);
        hdr.put(new byte[]{'W','A','V','E','f','m','t',' '});
        hdr.putInt(16);
        hdr.putShort((short) 1);
        hdr.putShort((short) 1);
        hdr.putInt(sr);
        hdr.putInt(sr * 2);
        hdr.putShort((short) 2);
        hdr.putShort((short) 16);
        hdr.put(new byte[]{'d','a','t','a'});
        hdr.putInt(pcm.length);

        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(hdr.array());
            fos.write(pcm);
        }
    }

    public void playSfx(int id) {
        if (!muted && id != 0) {
            soundPool.play(id, 0.85f, 0.85f, 1, 0, 1.0f);
        }
    }

    public void playMusic(String key) {
        String assetName;
        switch (key) {
            case "beach":   assetName = "music/beach.fbd5056a.mp3"; break;
            case "jungle":  assetName = "music/jungle.bde97041.mp3"; break;
            case "volcano": assetName = "music/volcano.fa316314.mp3"; break;
            case "sky":     assetName = "music/sky.92eb5555.mp3"; break;
            default:        assetName = "music/title.5c9d3d01.mp3"; break;
        }
        if (assetName.equals(currentTrack) && musicPlayer != null) {
            if (!muted && !musicPlayer.isPlaying()) {
                try { musicPlayer.start(); } catch (Exception ignored) {}
            }
            return;
        }
        stopMusic();
        currentTrack = assetName;
        try {
            AssetFileDescriptor afd = context.getAssets().openFd(assetName);
            musicPlayer = new MediaPlayer();
            musicPlayer.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            afd.close();
            musicPlayer.setLooping(true);
            float vol = muted ? 0f : 0.42f;
            musicPlayer.setVolume(vol, vol);
            musicPlayer.prepare();
            musicPlayer.start();
        } catch (Exception e) {
            currentTrack = "";
        }
    }

    public void stopMusic() {
        if (musicPlayer != null) {
            try {
                if (musicPlayer.isPlaying()) musicPlayer.stop();
                musicPlayer.release();
            } catch (Exception ignored) {}
            musicPlayer = null;
        }
        currentTrack = "";
    }

    public boolean toggleMute() {
        muted = !muted;
        if (musicPlayer != null) {
            float vol = muted ? 0f : 0.42f;
            try { musicPlayer.setVolume(vol, vol); } catch (Exception ignored) {}
        }
        return muted;
    }

    public boolean isMuted() {
        return muted;
    }

    public void onPause() {
        if (musicPlayer != null) {
            try { if (musicPlayer.isPlaying()) musicPlayer.pause(); } catch (Exception ignored) {}
        }
    }

    public void onResume() {
        if (musicPlayer != null && !muted) {
            try { if (!musicPlayer.isPlaying()) musicPlayer.start(); } catch (Exception ignored) {}
        }
    }

    public void release() {
        stopMusic();
        soundPool.release();
    }
}
