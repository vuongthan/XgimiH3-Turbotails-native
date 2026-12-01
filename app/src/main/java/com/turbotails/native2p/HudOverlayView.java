package com.turbotails.native2p;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;

import java.util.Locale;

public class HudOverlayView extends View implements InputManager.MenuKeyListener, InputManager.CaptureListener {

    private final GameWorld world;
    private final InputManager input;
    private final SoundEngine sound;
    private final GameRenderer renderer;
    private final Runnable exitCallback;

    // Title rows: 0 MODE, 1 TRACK, 2 P1 RACER, 3 P2 RACER, 4 SPLIT, 5 CONTROLLER, 6 START RACE
    private static final int ROW_CONTROLLER = 5, ROW_START = 6, TITLE_ROWS = 7;
    // Pause rows: 0 RESUME, 1 RESTART, 2 SPLIT, 3 AUTO-GAS, 4 SWAP, 5 CONTROLLER SETUP, 6 SOUND, 7 MAIN MENU
    private static final int PAUSE_ROWS = 8;

    // Menu cursors
    private int titleRow = ROW_START; // default on START RACE so OK starts fast!
    private int modeIdx = 1;  // default 2P SPLIT SCREEN! (0=1P, 1=2P, 2=GP1P, 3=GP2P)
    private int pauseRow = 0;
    private long backPressAt = 0L;
    private String exitToast = "";
    private long exitToastUntil = 0L;

    // Controller setup ("CÀI NÚT TAY CẦM"): record one button per action from a single controller
    private boolean setupActive = false;
    private int setupStep = 0;
    private String setupModel = null;
    private String setupDevName = "";
    private final int[] setupBind = new int[PadMapping.COUNT];
    private String setupFlash = "";
    private long setupFlashUntil = 0L;

    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pTextOutline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();
    private final Path mapPath = new Path();
    private final Paint pIcon = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

    // Item slot: last item seen per player and when it arrived (drives the short roulette)
    private final GameWorld.ItemType[] hudItem = {GameWorld.ItemType.NONE, GameWorld.ItemType.NONE};
    private final long[] hudItemAt = new long[2];
    private static final GameWorld.ItemType[] ROULETTE = {GameWorld.ItemType.CHILI, GameWorld.ItemType.ROCKET,
            GameWorld.ItemType.SHIELD, GameWorld.ItemType.STAR, GameWorld.ItemType.BOLT};

    private static final String[] MODE_LABELS = {"1 PLAYER", "2P SPLIT SCREEN", "GRAND PRIX 1P", "GRAND PRIX 2P"};
    private static final String[] ORD = {"1ST", "2ND", "3RD", "4TH", "5TH", "6TH"};

    public HudOverlayView(Context ctx, GameWorld world, InputManager input, SoundEngine sound,
                          GameRenderer renderer, Runnable exitCallback) {
        super(ctx);
        this.world = world;
        this.input = input;
        this.sound = sound;
        this.renderer = renderer;
        this.exitCallback = exitCallback;

        pText.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        pTextOutline.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        pTextOutline.setStyle(Paint.Style.STROKE);
        pTextOutline.setColor(0xFF0D1B4A);
        pStroke.setStyle(Paint.Style.STROKE);
    }

    @Override
    public void onMenuNav(int playerSlot, int keyCode) {
        synchronized (world) {
            sound.playSfx(sound.sfxClick);
            if (setupActive) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) skipSetupStep();
            } else if (world.state == GameWorld.State.TITLE) {
                handleTitleNav(playerSlot, keyCode);
            } else if (world.state == GameWorld.State.PAUSED) {
                handlePauseNav(keyCode);
            } else if (world.state == GameWorld.State.DONE) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER && world.stateTime > 0.8f) {
                    advanceAfterResults();
                }
            }
        }
        postInvalidate();
    }

    private void handleTitleNav(int slot, int keyCode) {
        boolean is2P = (modeIdx == 1 || modeIdx == 3);
        // Allow Player 2 gamepad to pick P2 racer directly left/right when in 2P mode!
        if (slot == 1 && is2P && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            int dir = (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) ? -1 : 1;
            world.p2Racer = (world.p2Racer + dir + 6) % 6;
            if (world.p2Racer == world.p1Racer) world.p2Racer = (world.p2Racer + dir + 6) % 6;
            return;
        }

        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            titleRow = (titleRow + TITLE_ROWS - 1) % TITLE_ROWS;
            if (!is2P && titleRow == 3) titleRow = 2;
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            titleRow = (titleRow + 1) % TITLE_ROWS;
            if (!is2P && titleRow == 3) titleRow = 4;
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int dir = (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) ? -1 : 1;
            if (titleRow == 0) {
                modeIdx = (modeIdx + dir + 4) % 4;
                world.twoPlayer = (modeIdx == 1 || modeIdx == 3);
                world.grandPrix = (modeIdx == 2 || modeIdx == 3);
            } else if (titleRow == 1) {
                world.setupTrack((world.trackCursor + dir + 4) % 4);
            } else if (titleRow == 2) {
                world.p1Racer = (world.p1Racer + dir + 6) % 6;
                if (world.twoPlayer && world.p1Racer == world.p2Racer) {
                    world.p1Racer = (world.p1Racer + dir + 6) % 6;
                }
            } else if (titleRow == 3) {
                world.p2Racer = (world.p2Racer + dir + 6) % 6;
                if (world.p2Racer == world.p1Racer) {
                    world.p2Racer = (world.p2Racer + dir + 6) % 6;
                }
            } else if (titleRow == 4) {
                world.splitTopBottom = !world.splitTopBottom;
            } else if (titleRow == ROW_CONTROLLER) {
                if (dir < 0) resetControllerMapping();
                else startSetup();
            }
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
            if (titleRow == 0) {
                modeIdx = (modeIdx + 1) % 4;
                world.twoPlayer = (modeIdx == 1 || modeIdx == 3);
                world.grandPrix = (modeIdx == 2 || modeIdx == 3);
            } else if (titleRow == 1) {
                world.setupTrack((world.trackCursor + 1) % 4);
            } else if (titleRow == 4) {
                world.splitTopBottom = !world.splitTopBottom;
            } else if (titleRow == ROW_CONTROLLER) {
                startSetup();
            } else {
                startFromMenu();
            }
        }
    }

    private void startFromMenu() {
        boolean twoP = (modeIdx == 1 || modeIdx == 3);
        boolean gp = (modeIdx == 2 || modeIdx == 3);
        int tr = gp ? 0 : world.trackCursor;
        world.gpRaceIndex = 0;
        input.resetRaceState();
        renderer.resetCameras();
        world.startRace(twoP, gp, tr);
    }

    private void handlePauseNav(int keyCode) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            pauseRow = (pauseRow + PAUSE_ROWS - 1) % PAUSE_ROWS;
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            pauseRow = (pauseRow + 1) % PAUSE_ROWS;
        } else if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            switch (pauseRow) {
                case 0: // Resume
                    if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) world.state = GameWorld.State.RACE;
                    break;
                case 1: // Restart
                    if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                        input.resetRaceState();
                        renderer.resetCameras();
                        world.startRace(world.twoPlayer, world.grandPrix, world.trackCursor);
                    }
                    break;
                case 2: // Split Layout
                    world.splitTopBottom = !world.splitTopBottom;
                    break;
                case 3: // Auto-Gas
                    InputManager.AutoGasMode[] vals = InputManager.AutoGasMode.values();
                    input.autoGasMode = vals[(input.autoGasMode.ordinal() + 1) % vals.length];
                    break;
                case 4: // Swap P1/P2 pads
                    input.swapPadsIn2P = !input.swapPadsIn2P;
                    break;
                case 5: // Controller setup
                    if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) startSetup();
                    break;
                case 6: // Sound
                    sound.toggleMute();
                    break;
                case 7: // Main Menu
                    if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                        renderer.resetCameras();
                        world.setupTitleDemo();
                    }
                    break;
            }
        }
    }

    private void advanceAfterResults() {
        if (world.grandPrix && world.gpRaceIndex < 3) {
            world.gpRaceIndex++;
            input.resetRaceState();
            renderer.resetCameras();
            world.startRace(world.twoPlayer, true, world.gpRaceIndex);
        } else {
            renderer.resetCameras();
            world.setupTitleDemo();
        }
    }

    // ================= Controller setup =================

    private void startSetup() {
        setupActive = true;
        setupStep = 0;
        setupModel = null;
        setupDevName = "";
        java.util.Arrays.fill(setupBind, 0);
        setupFlash = "";
        input.startCapture(this);
    }

    /** Remote OK: leave this action without a button and go on. */
    private void skipSetupStep() {
        setupBind[setupStep] = 0;
        advanceSetup();
    }

    private void advanceSetup() {
        setupStep++;
        if (setupStep < PadMapping.COUNT) return;
        input.stopCapture();
        setupActive = false;
        if (setupModel != null) {
            input.getMapping().save(setupModel, setupBind.clone());
            showToast("ĐÃ LƯU NÚT CHO " + setupDevName.toUpperCase(Locale.ROOT));
        } else {
            showToast("CHƯA BẤM NÚT NÀO · GIỮ NÚT MẶC ĐỊNH");
        }
    }

    private void cancelSetup() {
        input.stopCapture();
        setupActive = false;
        showToast("ĐÃ HỦY CÀI NÚT");
    }

    private void resetControllerMapping() {
        input.getMapping().resetAll();
        showToast("TAY CẦM: ĐÃ VỀ NÚT MẶC ĐỊNH");
    }

    private void showToast(String msg) {
        exitToast = msg;
        exitToastUntil = System.currentTimeMillis() + 2500;
    }

    private void flashSetup(String msg) {
        setupFlash = msg;
        setupFlashUntil = System.currentTimeMillis() + 1600;
    }

    /** A gamepad button / trigger pressed while recording (UI thread). */
    @Override
    public void onCaptured(android.view.InputDevice dev, int binding) {
        synchronized (world) {
            if (!setupActive || setupStep >= PadMapping.COUNT) return;
            String model = PadMapping.modelKey(dev);
            if (setupModel == null) {
                setupModel = model;
                setupDevName = dev != null ? dev.getName() : "tay cầm";
            } else if (!model.equals(setupModel)) {
                flashSetup("HÃY DÙNG CÙNG MỘT TAY CẦM");
                postInvalidate();
                return;
            }
            for (int i = 0; i < setupStep; i++) {
                if (setupBind[i] == binding) {
                    flashSetup("NÚT NÀY ĐÃ DÙNG CHO " + PadMapping.LABELS[i]);
                    postInvalidate();
                    return;
                }
            }
            sound.playSfx(sound.sfxClick);
            setupBind[setupStep] = binding;
            advanceSetup();
        }
        postInvalidate();
    }

    @Override
    public void onPausePressed() {
        synchronized (world) {
            if (setupActive) return;
            if (world.state == GameWorld.State.RACE) {
                pauseRow = 0;
                world.state = GameWorld.State.PAUSED;
            } else if (world.state == GameWorld.State.PAUSED) {
                world.state = GameWorld.State.RACE;
            } else if (world.state == GameWorld.State.TITLE) {
                startFromMenu();
            }
        }
        postInvalidate();
    }

    @Override
    public void onBackPressed() {
        synchronized (world) {
            if (setupActive) {
                cancelSetup();
            } else if (world.state == GameWorld.State.RACE) {
                pauseRow = 0;
                world.state = GameWorld.State.PAUSED;
            } else if (world.state == GameWorld.State.PAUSED) {
                world.state = GameWorld.State.RACE;
            } else if (world.state == GameWorld.State.DONE) {
                renderer.resetCameras();
                world.setupTitleDemo();
            } else if (world.state == GameWorld.State.TITLE) {
                long now = System.currentTimeMillis();
                if (now - backPressAt < 2200) {
                    if (exitCallback != null) exitCallback.run();
                } else {
                    backPressAt = now;
                    exitToast = "PRESS BACK AGAIN TO EXIT";
                    exitToastUntil = now + 2000;
                }
            }
        }
        postInvalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        synchronized (world) {
            if (world.state == GameWorld.State.TITLE) {
                drawTitleScreen(c, w, h);
            } else if (world.state == GameWorld.State.INTRO || world.state == GameWorld.State.RACE || world.state == GameWorld.State.PAUSED) {
                if (world.twoPlayer) {
                    // Split divider bar
                    pFill.setColor(0xFF0A1436);
                    if (world.splitTopBottom) {
                        c.drawRect(0, h / 2f - 3f, w, h / 2f + 3f, pFill);
                        drawPlayerHud(c, 0, 0, 0, w, h / 2f - 3f);
                        drawPlayerHud(c, 1, 0, h / 2f + 3f, w, h / 2f - 3f);
                    } else {
                        c.drawRect(w / 2f - 3f, 0, w / 2f + 3f, h, pFill);
                        drawPlayerHud(c, 0, 0, 0, w / 2f - 3f, h);
                        drawPlayerHud(c, 1, w / 2f + 3f, 0, w / 2f - 3f, h);
                    }
                    // Shared countdown / timer
                    drawCenterCountdown(c, w, h);
                } else {
                    drawPlayerHud(c, 0, 0, 0, w, h);
                    drawMinimap(c, w - h * 0.25f, h * 0.72f, h * 0.22f);
                    drawCenterCountdown(c, w, h);
                }
                if (world.state == GameWorld.State.PAUSED) {
                    drawPauseMenu(c, w, h);
                }
            } else if (world.state == GameWorld.State.DONE) {
                drawResults(c, w, h);
            }
        }

        if (setupActive) drawSetupScreen(c, w, h);

        if (System.currentTimeMillis() < exitToastUntil) {
            drawPillToast(c, w / 2f, h * 0.90f, exitToast, h * 0.028f);
        }
    }

    private void drawSetupScreen(Canvas c, int w, int h) {
        pFill.setColor(0xE6060B22);
        c.drawRect(0, 0, w, h, pFill);

        drawOutlinedText(c, "CÀI NÚT TAY CẦM", w / 2f, h * 0.11f, h * 0.06f, 0xFFFFE14A, Paint.Align.CENTER);
        String who = setupModel == null ? "Bấm nút trên tay cầm bạn muốn dùng"
                : "Tay cầm: " + setupDevName + "  (" + setupModel + ")";
        drawOutlinedText(c, who, w / 2f, h * 0.17f, h * 0.026f, 0xFF7BE8FF, Paint.Align.CENTER);

        float bw = w * 0.56f;
        float bx = (w - bw) / 2f;
        float bh = h * 0.082f;
        float y = h * 0.22f;
        for (int i = 0; i < PadMapping.COUNT; i++) {
            boolean cur = i == setupStep;
            boolean done = i < setupStep;
            rf.set(bx, y, bx + bw, y + bh);
            pFill.setColor(cur ? 0xFF2855D8 : 0xCC112055);
            c.drawRoundRect(rf, 18, 18, pFill);
            pStroke.setColor(cur ? 0xFFFFE14A : 0x60FFFFFF);
            pStroke.setStrokeWidth(cur ? 6f : 2f);
            c.drawRoundRect(rf, 18, 18, pStroke);

            float ts = bh * 0.38f;
            drawOutlinedText(c, (i + 1) + ". " + PadMapping.LABELS[i], bx + 26, y + bh * 0.64f, ts,
                    cur ? Color.WHITE : 0xFFD0DCFF, Paint.Align.LEFT);
            String right = done ? (setupBind[i] == 0 ? "bỏ qua" : PadMapping.describe(setupBind[i]))
                    : cur ? "BẤM NÚT…" : "";
            drawOutlinedText(c, right, bx + bw - 26, y + bh * 0.64f, ts,
                    done ? 0xFF66F2A0 : 0xFFFFE14A, Paint.Align.RIGHT);
            y += bh + h * 0.012f;
        }

        if (System.currentTimeMillis() < setupFlashUntil) {
            drawOutlinedText(c, setupFlash, w / 2f, h * 0.83f, h * 0.03f, 0xFFFF7A7A, Paint.Align.CENTER);
        }
        drawOutlinedText(c, "Điều khiển TV:  OK = bỏ qua bước này   ·   BACK = hủy",
                w / 2f, h * 0.90f, h * 0.026f, Color.WHITE, Paint.Align.CENTER);
        drawOutlinedText(c, "Cần analog trái và D-pad luôn dùng để lái và di chuyển trong menu",
                w / 2f, h * 0.95f, h * 0.022f, 0xFFB8C2CC, Paint.Align.CENTER);
    }

    private void drawTitleScreen(Canvas c, int w, int h) {
        // Semi-transparent left panel for clear readability on 3D demo background
        pFill.setColor(0xB8091234);
        c.drawRect(0, 0, w * 0.56f, h, pFill);

        float padX = w * 0.045f;
        float panelW = w * 0.47f;

        // Logo + Version Badge
        drawOutlinedText(c, "TURBO TAILS", padX, h * 0.11f, h * 0.075f, 0xFFFFE14A, Paint.Align.LEFT);
        drawOutlinedText(c, "v2.3.0-native  ·  OpenGL ES 2.0  ·  2P SPLIT-SCREEN", padX, h * 0.16f, h * 0.023f, 0xFF7BE8FF, Paint.Align.LEFT);

        int padCount = input.getGamepadCount();
        String ctrlInfo = padCount >= 2 ? (padCount + " Gamepads Connected (P1 + P2 Ready!)")
                : padCount == 1 ? "1 Gamepad + Remote/Keyboard (2P Ready!)"
                : "Remote / Keyboard Ready (Connect Bluetooth Gamepad for 2P)";
        drawOutlinedText(c, ctrlInfo, padX, h * 0.205f, h * 0.020f, 0xFFB8F5C8, Paint.Align.LEFT);

        float rowH = h * 0.085f;
        float gapY = h * 0.014f;
        float y = h * 0.24f;

        // Row 0: Mode
        drawMenuRow(c, padX, y, panelW, rowH, "MODE", MODE_LABELS[modeIdx], titleRow == 0, 0xFF2855D8);
        y += rowH + gapY;

        // Row 1: Track
        String trLabel = (modeIdx == 2 || modeIdx == 3) ? "ALL 4 TRACKS (CUP)" : world.track.name;
        drawMenuRow(c, padX, y, panelW, rowH, "TRACK", trLabel, titleRow == 1, 0xFF1A7A5E);
        y += rowH + gapY;

        // Row 2: P1 Racer
        drawRacerRow(c, padX, y, panelW, rowH, "P1 RACER", world.p1Racer, titleRow == 2);
        y += rowH + gapY;

        // Row 3: P2 Racer (if 2P)
        boolean is2P = (modeIdx == 1 || modeIdx == 3);
        if (is2P) {
            drawRacerRow(c, padX, y, panelW, rowH, "P2 RACER", world.p2Racer, titleRow == 3);
            y += rowH + gapY;
        }

        // Row 4: Split Layout
        drawMenuRow(c, padX, y, panelW, rowH * 0.85f, "SPLIT",
                world.splitTopBottom ? "TOP / BOTTOM" : "LEFT / RIGHT", titleRow == 4, 0xFF47369E);
        y += rowH * 0.85f + gapY;

        // Row 5: Controller setup (OK / ▶ = record buttons, ◀ = back to defaults)
        drawMenuRow(c, padX, y, panelW, rowH * 0.85f, "TAY CẦM",
                input.getMapping().hasAnyCustom() ? "NÚT RIÊNG · OK CÀI LẠI" : "CÀI NÚT (OK)",
                titleRow == ROW_CONTROLLER, 0xFF8A4B12);
        y += rowH * 0.85f + gapY * 1.3f;

        // Row 6: START RACE
        drawButton(c, padX, y, panelW, rowH * 1.05f, "START RACE", titleRow == ROW_START, 0xFF2FD27A, 0xFF0A2E1A);

        // Right side: turntable of the racer being chosen (3D drawn by GameRenderer under this view)
        boolean showP2 = is2P && titleRow == 3;
        int shown = showP2 ? world.p2Racer : world.p1Racer;
        renderer.setShowcaseRacer(shown);
        float sx = w * 0.60f, sw = w * 0.36f;
        rf.set(sx, h * 0.10f, sx + sw, h * 0.62f);
        pStroke.setColor(GameWorld.RACER_COLORS[shown]);
        pStroke.setStrokeWidth(5f);
        c.drawRoundRect(rf, 22, 22, pStroke);
        drawOutlinedText(c, (showP2 ? "P2 · " : "P1 · ") + GameWorld.RACER_NAMES[shown].toUpperCase(Locale.ROOT),
                sx + sw / 2f, h * 0.085f, h * 0.045f, GameWorld.RACER_COLORS[shown], Paint.Align.CENTER);
        drawOutlinedText(c, "◀ ▶ đổi nhân vật", sx + sw / 2f, h * 0.60f, h * 0.022f, 0xFFD0DCFF, Paint.Align.CENTER);

        // Right-side quick controls card
        float rx = w * 0.60f;
        float rw = w * 0.36f;
        rf.set(rx, h * 0.66f, rx + rw, h * 0.94f);
        pFill.setColor(0xC00A1436);
        c.drawRoundRect(rf, 24, 24, pFill);
        pStroke.setColor(0x88FFFFFF);
        pStroke.setStrokeWidth(3);
        c.drawRoundRect(rf, 24, 24, pStroke);

        float tx = rx + 24;
        float ts = h * 0.023f;
        drawOutlinedText(c, "CONTROLS (XGIMI H3)", tx, h * 0.705f, ts * 1.1f, 0xFFFFE14A, Paint.Align.LEFT);
        drawOutlinedText(c, "Remote: ◀ ▶ Steer · OK Drift · ▲ Turbo · ▼ Item", tx, h * 0.755f, ts * 0.9f, Color.WHITE, Paint.Align.LEFT);
        drawOutlinedText(c, "Gamepad: Stick/D-Pad · ✕/A Gas · □/X Drift · △/Y Turbo · L1 Item", tx, h * 0.80f, ts * 0.9f, Color.WHITE, Paint.Align.LEFT);
        drawOutlinedText(c, "Nút khác? Menu TAY CẦM → bấm lần lượt từng nút", tx, h * 0.845f, ts * 0.9f, 0xFFFFC83D, Paint.Align.LEFT);
        drawOutlinedText(c, "2P: 2 Pads, or Pad + Remote/WASD · Back = Pause", tx, h * 0.89f, ts * 0.9f, 0xFF8BE9FD, Paint.Align.LEFT);
    }

    private void drawMenuRow(Canvas c, float x, float y, float w, float h, String label, String val, boolean focused, int bg) {
        rf.set(x, y, x + w, y + h);
        pFill.setColor(bg);
        c.drawRoundRect(rf, 18, 18, pFill);
        pStroke.setColor(focused ? 0xFFFFE14A : 0x80FFFFFF);
        pStroke.setStrokeWidth(focused ? 6f : 2.5f);
        c.drawRoundRect(rf, 18, 18, pStroke);

        float ts = h * 0.34f;
        drawOutlinedText(c, label, x + 22, y + h * 0.62f, ts, 0xFFD0DCFF, Paint.Align.LEFT);
        drawOutlinedText(c, "◀  " + val + "  ▶", x + w - 22, y + h * 0.62f, ts * 1.05f, Color.WHITE, Paint.Align.RIGHT);
    }

    private void drawRacerRow(Canvas c, float x, float y, float w, float h, String label, int racerIdx, boolean focused) {
        rf.set(x, y, x + w, y + h);
        pFill.setColor(0xCC112055);
        c.drawRoundRect(rf, 18, 18, pFill);
        pStroke.setColor(focused ? 0xFFFFE14A : GameWorld.RACER_COLORS[racerIdx]);
        pStroke.setStrokeWidth(focused ? 6f : 3f);
        c.drawRoundRect(rf, 18, 18, pStroke);

        float ts = h * 0.34f;
        drawOutlinedText(c, label, x + 22, y + h * 0.62f, ts, 0xFFD0DCFF, Paint.Align.LEFT);

        pFill.setColor(GameWorld.RACER_COLORS[racerIdx]);
        c.drawCircle(x + w * 0.56f, y + h * 0.5f, h * 0.25f, pFill);

        drawOutlinedText(c, "◀  " + GameWorld.RACER_NAMES[racerIdx].toUpperCase() + "  ▶",
                x + w - 22, y + h * 0.62f, ts * 1.05f, Color.WHITE, Paint.Align.RIGHT);
    }

    private void drawButton(Canvas c, float x, float y, float w, float h, String text, boolean focused, int bg, int fg) {
        rf.set(x, y, x + w, y + h);
        pFill.setColor(bg);
        c.drawRoundRect(rf, 24, 24, pFill);
        pStroke.setColor(focused ? 0xFFFFE14A : Color.WHITE);
        pStroke.setStrokeWidth(focused ? 7f : 3f);
        c.drawRoundRect(rf, 24, 24, pStroke);
        pText.setColor(fg);
        pText.setTextSize(h * 0.44f);
        pText.setTextAlign(Paint.Align.CENTER);
        c.drawText(text, x + w / 2f, y + h * 0.66f, pText);
    }

    private void drawPlayerHud(Canvas c, int playerIdx, float vx, float vy, float vw, float vh) {
        GameWorld.Kart k = world.getPlayerKart(playerIdx);
        if (k == null) return;

        float s = Math.min(vw / 960f, vh / 540f);
        float pad = 20f * s;

        // Top-left: P1/P2 badge + LAP + Coins
        String pTag = world.twoPlayer ? ("P" + (playerIdx + 1) + " · ") : "";
        drawOutlinedText(c, pTag + "LAP " + k.lap + "/3", vx + pad, vy + 42f * s, 30f * s,
                playerIdx == 0 ? 0xFFFFE14A : 0xFF7BE8FF, Paint.Align.LEFT);
        drawOutlinedText(c, "COINS " + k.coins, vx + pad, vy + 76f * s, 22f * s, 0xFFFFD23F, Paint.Align.LEFT);

        // Top-center: item slot with the item's 3D icon (short roulette after a box, like the web version)
        drawItemSlot(c, playerIdx, k, vx + vw / 2f, vy + 12f * s, s);

        // Bottom-left: Big Rank (1ST..6TH)
        int rIdx = Math.max(0, Math.min(5, k.rank - 1));
        int rankCol = k.rank == 1 ? 0xFFFFE14A : (k.rank <= 3 ? 0xFF66F2A0 : Color.WHITE);
        drawOutlinedText(c, ORD[rIdx], vx + pad, vy + vh - 22f * s, 56f * s, rankCol, Paint.Align.LEFT);

        // Bottom-right (or shifted left of minimap in 1P): Speed + 3-bar Turbo meter
        float spdRight = vx + vw - (world.twoPlayer ? pad : 230f * s);
        int kmh = Math.round(Math.abs(k.speed) * 3.4f);
        drawOutlinedText(c, kmh + " KM/H", spdRight, vy + vh - 46f * s, 28f * s, Color.WHITE, Paint.Align.RIGHT);

        float barW = 48f * s;
        float barH = 12f * s;
        float gap = 6f * s;
        for (int b = 0; b < 3; b++) {
            float bx = spdRight - (3 - b) * (barW + gap) + gap;
            float by = vy + vh - 32f * s;
            rf.set(bx, by, bx + barW, by + barH);
            pFill.setColor(0x66000000);
            c.drawRoundRect(rf, 5f * s, 5f * s, pFill);
            float fill = Math.max(0f, Math.min(1f, k.turbo - b));
            if (fill > 0f) {
                rf.right = bx + barW * fill;
                pFill.setColor(fill >= 1f ? 0xFFFFB400 : 0xFF39D5FF);
                c.drawRoundRect(rf, 5f * s, 5f * s, pFill);
            }
            rf.set(bx, by, bx + barW, by + barH);
            pStroke.setColor(Color.WHITE);
            pStroke.setStrokeWidth(2f * s);
            c.drawRoundRect(rf, 5f * s, 5f * s, pStroke);
        }

        // Per-player toast
        if (k.toastT > 0f && !k.toast.isEmpty()) {
            drawOutlinedText(c, k.toast, vx + vw / 2f, vy + vh * 0.34f, 34f * s, 0xFFFFE14A, Paint.Align.CENTER);
        }
    }

    private void drawItemSlot(Canvas c, int p, GameWorld.Kart k, float cx, float top, float s) {
        long now = SystemClock.uptimeMillis();
        GameWorld.ItemType it = k.item;
        if (it != hudItem[p]) {
            // New pick-up from an empty slot spins the roulette; any other change shows at once
            hudItemAt[p] = hudItem[p] == GameWorld.ItemType.NONE ? now : now - 5000L;
            hudItem[p] = it;
        }
        boolean has = it != GameWorld.ItemType.NONE;
        float box = 80f * s;
        rf.set(cx - box / 2f, top, cx + box / 2f, top + box);
        pFill.setColor(has ? 0xD0122868 : 0x70122868);
        c.drawRoundRect(rf, 18f * s, 18f * s, pFill);
        pStroke.setColor(has ? 0xFFFFE14A : 0x80FFFFFF);
        pStroke.setStrokeWidth(3f * s);
        c.drawRoundRect(rf, 18f * s, 18f * s, pStroke);
        if (!has) return;

        long age = now - hudItemAt[p];
        GameWorld.ItemType show = it;
        float scale = 1f;
        boolean rolling = age < 1000L;
        if (rolling) {
            show = ROULETTE[(int) ((age / 75L) % ROULETTE.length)];
        } else if (age < 1220L) {
            scale = 1f + 0.28f * (1f - (age - 1000L) / 220f);
        }
        Bitmap ic = renderer.itemIcon(show);
        float isz = box * 0.88f * scale;
        float cy = top + box / 2f;
        if (ic != null) {
            rf.set(cx - isz / 2f, cy - isz / 2f, cx + isz / 2f, cy + isz / 2f);
            c.drawBitmap(ic, null, rf, pIcon);
        } else {
            drawOutlinedText(c, show.name(), cx, cy + 7f * s, 18f * s, Color.WHITE, Paint.Align.CENTER);
        }
        if (!rolling) {
            drawOutlinedText(c, itemLabel(it), cx, top + box + 24f * s, 19f * s, 0xFFFFE14A, Paint.Align.CENTER);
        }
    }

    private static String itemLabel(GameWorld.ItemType t) {
        switch (t) {
            case CHILI: return "TURBO CHILI";
            case ROCKET: return "HOMING ROCKET";
            case SHIELD: return "BUBBLE SHIELD";
            case STAR: return "SUPER STAR";
            case BOLT: return "THUNDER BOLT";
            default: return "";
        }
    }

    private void drawCenterCountdown(Canvas c, int w, int h) {
        if (world.state == GameWorld.State.INTRO) {
            int cnt = world.lastCountdown;
            String msg = cnt == 4 ? world.track.name : (cnt > 0 ? String.valueOf(cnt) : "GO!");
            int col = cnt > 0 ? 0xFFFFE14A : 0xFF2FD27A;
            drawOutlinedText(c, msg, w / 2f, h * 0.50f, cnt == 4 ? h * 0.08f : h * 0.16f, col, Paint.Align.CENTER);
        } else if (world.state == GameWorld.State.RACE && world.stateTime < 1.2f) {
            drawOutlinedText(c, "GO!", w / 2f, h * 0.50f, h * 0.16f, 0xFF2FD27A, Paint.Align.CENTER);
        }
        // Top-right race clock
        drawOutlinedText(c, formatTime(world.raceTime), w - 24f, h * 0.055f, h * 0.036f, Color.WHITE, Paint.Align.RIGHT);
    }

    private void drawMinimap(Canvas c, float x, float y, float size) {
        TrackData t = world.track;
        if (t.N == 0) return;
        float minX = 1e9f, maxX = -1e9f, minZ = 1e9f, maxZ = -1e9f;
        for (int i = 0; i < t.N; i += 4) {
            if (t.px[i] < minX) minX = t.px[i];
            if (t.px[i] > maxX) maxX = t.px[i];
            if (t.pz[i] < minZ) minZ = t.pz[i];
            if (t.pz[i] > maxZ) maxZ = t.pz[i];
        }
        float span = Math.max(1f, Math.max(maxX - minX, maxZ - minZ));
        float sc = (size * 0.85f) / span;
        float ox = x + size * 0.075f - minX * sc;
        float oy = y + size * 0.075f - minZ * sc;

        mapPath.reset();
        for (int i = 0; i < t.N; i += 6) {
            float mx = ox + t.px[i] * sc;
            float my = oy + t.pz[i] * sc;
            if (i == 0) mapPath.moveTo(mx, my);
            else mapPath.lineTo(mx, my);
        }
        mapPath.close();

        pStroke.setColor(0xCCFFFFFF);
        pStroke.setStrokeWidth(5f);
        c.drawPath(mapPath, pStroke);

        for (GameWorld.Kart k : world.karts) {
            pFill.setColor(GameWorld.RACER_COLORS[k.racerIdx]);
            c.drawCircle(ox + k.x * sc, oy + k.z * sc, k.isHuman() ? 7f : 4.5f, pFill);
        }
    }

    private void drawPauseMenu(Canvas c, int w, int h) {
        pFill.setColor(0xB8060B22);
        c.drawRect(0, 0, w, h, pFill);

        float bw = w * 0.42f;
        float bx = (w - bw) / 2f;
        float bh = h * 0.075f;
        float gap = h * 0.015f;
        float y = h * 0.16f;

        drawOutlinedText(c, "PAUSED", w / 2f, h * 0.11f, h * 0.065f, 0xFFFFE14A, Paint.Align.CENTER);

        String[] items = {
                "RESUME",
                "RESTART RACE",
                "SPLIT SCREEN: " + (world.splitTopBottom ? "TOP / BOTTOM" : "LEFT / RIGHT"),
                "AUTO-GAS: " + input.autoGasMode.name(),
                "SWAP P1 / P2 CONTROLLERS",
                "CÀI NÚT TAY CẦM",
                "SOUND: " + (sound.isMuted() ? "OFF" : "ON"),
                "MAIN MENU"
        };
        for (int i = 0; i < items.length; i++) {
            boolean foc = (i == pauseRow);
            drawButton(c, bx, y, bw, bh, items[i], foc, foc ? 0xFFFFFFFF : 0xCC162966, foc ? 0xFF0D1B4A : Color.WHITE);
            y += bh + gap;
        }
    }

    private void drawResults(Canvas c, int w, int h) {
        pFill.setColor(0xB8060B22);
        c.drawRect(0, 0, w, h, pFill);

        String title = world.grandPrix ? ("GRAND PRIX · RACE " + (world.gpRaceIndex + 1) + " / 4") : "RACE RESULTS";
        drawOutlinedText(c, title, w / 2f, h * 0.14f, h * 0.06f, 0xFFFFE14A, Paint.Align.CENTER);

        float rw = w * 0.56f;
        float rx = (w - rw) / 2f;
        float rh = h * 0.085f;
        float y = h * 0.21f;

        for (int i = 0; i < world.ranked.size(); i++) {
            GameWorld.Kart k = world.ranked.get(i);
            rf.set(rx, y, rx + rw, y + rh);
            pFill.setColor(k.isHuman() ? 0xEEFFFFFF : 0xB8182C70);
            c.drawRoundRect(rf, 18, 18, pFill);
            pStroke.setColor(GameWorld.RACER_COLORS[k.racerIdx]);
            pStroke.setStrokeWidth(4f);
            c.drawRoundRect(rf, 18, 18, pStroke);

            int textCol = k.isHuman() ? 0xFF0D1B4A : Color.WHITE;
            String tag = k.playerIndex == 0 ? " [P1]" : (k.playerIndex == 1 ? " [P2]" : "");
            pText.setColor(textCol);
            pText.setTextSize(rh * 0.44f);
            pText.setTextAlign(Paint.Align.LEFT);
            c.drawText((i + 1) + ". " + GameWorld.RACER_NAMES[k.racerIdx] + tag, rx + 26, y + rh * 0.64f, pText);

            pText.setTextAlign(Paint.Align.RIGHT);
            String rightTxt = formatTime(k.finishTime);
            if (world.grandPrix) rightTxt += "   ·   " + world.gpScores[k.slot] + " PTS";
            c.drawText(rightTxt, rx + rw - 26, y + rh * 0.64f, pText);
            y += rh + h * 0.016f;
        }

        drawOutlinedText(c, "PRESS OK TO CONTINUE  ·  BACK FOR MENU", w / 2f, h * 0.88f, h * 0.032f, 0xFF7BE8FF, Paint.Align.CENTER);
    }

    private void drawPillToast(Canvas c, float cx, float cy, String msg, float ts) {
        pText.setTextSize(ts);
        float tw = pText.measureText(msg) + 56f;
        rf.set(cx - tw / 2f, cy - ts * 1.1f, cx + tw / 2f, cy + ts * 0.6f);
        pFill.setColor(0xE80A1436);
        c.drawRoundRect(rf, 30, 30, pFill);
        pStroke.setColor(0xFFFFE14A);
        pStroke.setStrokeWidth(3f);
        c.drawRoundRect(rf, 30, 30, pStroke);
        drawOutlinedText(c, msg, cx, cy, ts, Color.WHITE, Paint.Align.CENTER);
    }

    private void drawOutlinedText(Canvas c, String text, float x, float y, float size, int color, Paint.Align align) {
        pTextOutline.setTextSize(size);
        pTextOutline.setStrokeWidth(Math.max(3f, size * 0.16f));
        pTextOutline.setTextAlign(align);
        c.drawText(text, x, y, pTextOutline);

        pText.setTextSize(size);
        pText.setColor(color);
        pText.setTextAlign(align);
        c.drawText(text, x, y, pText);
    }

    private static String formatTime(float sec) {
        int m = (int) (sec / 60f);
        float s = sec - m * 60f;
        return String.format(Locale.US, "%d:%05.2f", m, s);
    }
}
