package com.turbotails.native2p;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.io.IOException;

public class MainActivity extends Activity {

    private GLSurfaceView glView;
    private HudOverlayView hudView;
    private SoundEngine sound;
    private InputManager input;
    private GameWorld world;
    private GameRenderer renderer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED);

        sound = new SoundEngine(this);
        input = new InputManager(new PadMapping(this));
        try {
            world = new GameWorld(getAssets(), sound);
        } catch (IOException e) {
            throw new RuntimeException("Failed to initialize game world", e);
        }

        glView = new GLSurfaceView(this);
        // GLES 3 for instanced web scenery (Mali-G51 on the H3 supports 3.2); 24-bit depth for the 1.5 km view
        glView.setEGLContextClientVersion(3);
        glView.setEGLConfigChooser(8, 8, 8, 0, 24, 0);
        glView.setPreserveEGLContextOnPause(true);
        glView.getHolder().setFixedSize(1280, 720);

        renderer = new GameRenderer(getAssets(), world, input, () -> {
            if (hudView != null) hudView.postInvalidate();
        });
        glView.setRenderer(renderer);
        glView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);

        hudView = new HudOverlayView(this, world, input, sound, renderer, this::finish);
        input.setMenuListener(hudView);

        FrameLayout root = new FrameLayout(this);
        root.addView(glView);
        root.addView(hudView);
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);
        setContentView(root);
        root.requestFocus();

        applyImmersiveMode();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (input != null && world != null && input.onKeyEvent(event, world.twoPlayer)) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent ev) {
        if (input != null && input.onGenericMotionEvent(ev)) {
            return true;
        }
        return super.dispatchGenericMotionEvent(ev);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersiveMode();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersiveMode();
        if (glView != null) glView.onResume();
        if (sound != null) sound.onResume();
    }

    @Override
    protected void onPause() {
        if (sound != null) sound.onPause();
        if (glView != null) glView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (sound != null) sound.release();
        super.onDestroy();
    }

    private void applyImmersiveMode() {
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        );
    }
}
