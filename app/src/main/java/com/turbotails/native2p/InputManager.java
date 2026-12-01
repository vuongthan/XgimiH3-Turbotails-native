package com.turbotails.native2p;

import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class InputManager {

    public static class KartInput {
        public float steer;      // +1 left, -1 right
        public boolean accel;
        public boolean brake;
        public boolean drift;
        public boolean turboPressed;
        public boolean itemPressed;
    }

    public static class PadState {
        public int deviceId;
        public float axisX;
        public float hatX;
        public float rTrigger;
        public float lTrigger;
        public boolean dpadLeft, dpadRight, dpadUp, dpadDown;
        public boolean btnA, btnB, btnX, btnY, btnL1, btnR1;
        public boolean prevTurbo, prevItem;
    }

    public enum AutoGasMode { AUTO, ON, OFF }
    public AutoGasMode autoGasMode = AutoGasMode.AUTO;
    public boolean swapPadsIn2P = false;

    private final List<Integer> padIds = new ArrayList<>();
    private final Map<Integer, PadState> pads = new HashMap<>();

    // Keyboard / Remote flags
    private boolean kW, kA, kS, kD, kSpace, kLShift, kE;
    private boolean kUp, kDown, kLeft, kRight, kEnter, kRShift, kCtrl;

    public final KartInput p1 = new KartInput();
    public final KartInput p2 = new KartInput();

    public interface MenuKeyListener {
        void onMenuNav(int playerSlot, int keyCode);
        void onBackPressed();
        void onPausePressed();
    }

    private MenuKeyListener menuListener;
    private boolean inRace = false;

    public void setMenuListener(MenuKeyListener l) {
        this.menuListener = l;
    }

    public void setInRace(boolean racing) {
        this.inRace = racing;
    }

    public int getGamepadCount() {
        refreshConnectedPads();
        return padIds.size();
    }

    public void refreshConnectedPads() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice dev = InputDevice.getDevice(id);
            if (dev == null) continue;
            int src = dev.getSources();
            boolean isPad = ((src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD)
                    || ((src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK);
            if (isPad && !dev.isVirtual() && !pads.containsKey(id)) {
                pads.put(id, new PadState());
                pads.get(id).deviceId = id;
                padIds.add(id);
            }
        }
    }

    private PadState ensurePad(int deviceId) {
        PadState ps = pads.get(deviceId);
        if (ps == null) {
            ps = new PadState();
            ps.deviceId = deviceId;
            pads.put(deviceId, ps);
            if (!padIds.contains(deviceId)) padIds.add(deviceId);
        }
        return ps;
    }

    public boolean onGenericMotionEvent(MotionEvent ev) {
        int src = ev.getSource();
        if ((src & InputDevice.SOURCE_JOYSTICK) == 0 && (src & InputDevice.SOURCE_GAMEPAD) == 0) {
            return false;
        }
        PadState ps = ensurePad(ev.getDeviceId());
        float x = ev.getAxisValue(MotionEvent.AXIS_X);
        if (Math.abs(x) < 0.14f) x = 0f;
        ps.axisX = x;
        ps.hatX = ev.getAxisValue(MotionEvent.AXIS_HAT_X);
        ps.rTrigger = Math.max(ev.getAxisValue(MotionEvent.AXIS_RTRIGGER), ev.getAxisValue(MotionEvent.AXIS_GAS));
        ps.lTrigger = Math.max(ev.getAxisValue(MotionEvent.AXIS_LTRIGGER), ev.getAxisValue(MotionEvent.AXIS_BRAKE));

        if (!inRace && menuListener != null) {
            int slot = padSlotFor(ev.getDeviceId());
            if (ps.hatX < -0.5f || ps.axisX < -0.65f) {
                if (!ps.dpadLeft) menuListener.onMenuNav(slot, KeyEvent.KEYCODE_DPAD_LEFT);
                ps.dpadLeft = true;
            } else {
                ps.dpadLeft = false;
            }
            if (ps.hatX > 0.5f || ps.axisX > 0.65f) {
                if (!ps.dpadRight) menuListener.onMenuNav(slot, KeyEvent.KEYCODE_DPAD_RIGHT);
                ps.dpadRight = true;
            } else {
                ps.dpadRight = false;
            }
            float y = Math.abs(ev.getAxisValue(MotionEvent.AXIS_HAT_Y)) > 0.5f
                    ? ev.getAxisValue(MotionEvent.AXIS_HAT_Y)
                    : ev.getAxisValue(MotionEvent.AXIS_Y);
            if (y < -0.6f) {
                if (!ps.dpadUp) menuListener.onMenuNav(slot, KeyEvent.KEYCODE_DPAD_UP);
                ps.dpadUp = true;
            } else {
                ps.dpadUp = false;
            }
            if (y > 0.6f) {
                if (!ps.dpadDown) menuListener.onMenuNav(slot, KeyEvent.KEYCODE_DPAD_DOWN);
                ps.dpadDown = true;
            } else {
                ps.dpadDown = false;
            }
        }
        return true;
    }

    public boolean onKeyEvent(KeyEvent ev, boolean twoPlayerMode) {
        int code = ev.getKeyCode();
        boolean down = ev.getAction() == KeyEvent.ACTION_DOWN;
        boolean repeat = ev.getRepeatCount() > 0;

        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE || code == KeyEvent.KEYCODE_POWER
                || code == KeyEvent.KEYCODE_HOME) {
            return false;
        }

        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
            if (down && !repeat && menuListener != null) menuListener.onBackPressed();
            return true;
        }
        if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_BUTTON_START || code == KeyEvent.KEYCODE_P) {
            if (down && !repeat && menuListener != null) menuListener.onPausePressed();
            return true;
        }

        boolean isPadEvent = ((ev.getSource() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD)
                || KeyEvent.isGamepadButton(code);

        if (isPadEvent) {
            PadState ps = ensurePad(ev.getDeviceId());
            int slot = padSlotFor(ev.getDeviceId());
            switch (code) {
                case KeyEvent.KEYCODE_BUTTON_A: ps.btnA = down; break;
                case KeyEvent.KEYCODE_BUTTON_B: ps.btnB = down; break;
                case KeyEvent.KEYCODE_BUTTON_X: ps.btnX = down; break;
                case KeyEvent.KEYCODE_BUTTON_Y: ps.btnY = down; break;
                case KeyEvent.KEYCODE_BUTTON_L1: ps.btnL1 = down; break;
                case KeyEvent.KEYCODE_BUTTON_R1: ps.btnR1 = down; break;
                case KeyEvent.KEYCODE_DPAD_LEFT: ps.dpadLeft = down; break;
                case KeyEvent.KEYCODE_DPAD_RIGHT: ps.dpadRight = down; break;
                case KeyEvent.KEYCODE_DPAD_UP: ps.dpadUp = down; break;
                case KeyEvent.KEYCODE_DPAD_DOWN: ps.dpadDown = down; break;
            }
            if (!inRace && down && !repeat && menuListener != null) {
                if (code == KeyEvent.KEYCODE_BUTTON_A) menuListener.onMenuNav(slot, KeyEvent.KEYCODE_DPAD_CENTER);
                else if (code == KeyEvent.KEYCODE_BUTTON_B) menuListener.onBackPressed();
                else if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                        || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                    menuListener.onMenuNav(slot, code);
                }
            }
            return true;
        }

        // Keyboard / Xgimi TV Remote
        if (!inRace) {
            if (down && menuListener != null) {
                if (code == KeyEvent.KEYCODE_A || code == KeyEvent.KEYCODE_D
                        || code == KeyEvent.KEYCODE_W || code == KeyEvent.KEYCODE_S
                        || code == KeyEvent.KEYCODE_SPACE) {
                    int mapped = code == KeyEvent.KEYCODE_A ? KeyEvent.KEYCODE_DPAD_LEFT
                            : code == KeyEvent.KEYCODE_D ? KeyEvent.KEYCODE_DPAD_RIGHT
                            : code == KeyEvent.KEYCODE_W ? KeyEvent.KEYCODE_DPAD_UP
                            : code == KeyEvent.KEYCODE_S ? KeyEvent.KEYCODE_DPAD_DOWN
                            : KeyEvent.KEYCODE_DPAD_CENTER;
                    if (!repeat || mapped != KeyEvent.KEYCODE_DPAD_CENTER) {
                        menuListener.onMenuNav(0, mapped);
                    }
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                        || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                        || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                    int slot = (twoPlayerMode && padIds.size() == 0 && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) ? 0 : 0;
                    if (!repeat || (code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER)) {
                        menuListener.onMenuNav(slot, code == KeyEvent.KEYCODE_ENTER ? KeyEvent.KEYCODE_DPAD_CENTER : code);
                    }
                    return true;
                }
            }
            return true;
        }

        // In-race Keyboard / Remote state tracking
        boolean prevEnter = kEnter;
        boolean prevUp = kUp;
        boolean prevDown = kDown;
        boolean prevLShift = kLShift;
        boolean prevE = kE;
        boolean prevRShift = kRShift;
        boolean prevCtrl = kCtrl;

        switch (code) {
            case KeyEvent.KEYCODE_W: kW = down; break;
            case KeyEvent.KEYCODE_A: kA = down; break;
            case KeyEvent.KEYCODE_S: kS = down; break;
            case KeyEvent.KEYCODE_D: kD = down; break;
            case KeyEvent.KEYCODE_SPACE: kSpace = down; break;
            case KeyEvent.KEYCODE_SHIFT_LEFT: kLShift = down; break;
            case KeyEvent.KEYCODE_E: kE = down; break;

            case KeyEvent.KEYCODE_DPAD_UP: kUp = down; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: kDown = down; break;
            case KeyEvent.KEYCODE_DPAD_LEFT: kLeft = down; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: kRight = down; break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER: kEnter = down; break;
            case KeyEvent.KEYCODE_SHIFT_RIGHT:
            case KeyEvent.KEYCODE_SLASH: kRShift = down; break;
            case KeyEvent.KEYCODE_CTRL_RIGHT:
            case KeyEvent.KEYCODE_PERIOD: kCtrl = down; break;
            default: return false;
        }

        // Edge triggers for Turbo / Item
        if (!twoPlayerMode) {
            if (down && !repeat) {
                if ((code == KeyEvent.KEYCODE_SHIFT_LEFT && !prevLShift)
                        || (code == KeyEvent.KEYCODE_SHIFT_RIGHT && !prevRShift)
                        || (code == KeyEvent.KEYCODE_DPAD_UP && !prevUp && isRemoteAutoGas(false))) {
                    p1.turboPressed = true;
                }
                if ((code == KeyEvent.KEYCODE_E && !prevE)
                        || (code == KeyEvent.KEYCODE_CTRL_RIGHT && !prevCtrl)
                        || (code == KeyEvent.KEYCODE_DPAD_DOWN && !prevDown && isRemoteAutoGas(false))) {
                    p1.itemPressed = true;
                }
            }
        } else {
            // 2P Mode: check if P1 is Remote/WASD and P2 is Pad/Arrows
            if (down && !repeat) {
                if (code == KeyEvent.KEYCODE_SHIFT_LEFT && !prevLShift) p1.turboPressed = true;
                if (code == KeyEvent.KEYCODE_E && !prevE) p1.itemPressed = true;
                if (padIds.size() == 1) {
                    // 1 Pad + Remote: Remote controls P1 (or P2 if swapped)
                    KartInput remoteTarget = swapPadsIn2P ? p2 : p1;
                    if (code == KeyEvent.KEYCODE_DPAD_UP && !prevUp) remoteTarget.turboPressed = true;
                    if (code == KeyEvent.KEYCODE_DPAD_DOWN && !prevDown) remoteTarget.itemPressed = true;
                } else if (padIds.isEmpty()) {
                    if (code == KeyEvent.KEYCODE_SHIFT_RIGHT && !prevRShift) p2.turboPressed = true;
                    if (code == KeyEvent.KEYCODE_CTRL_RIGHT && !prevCtrl) p2.itemPressed = true;
                }
            }
        }
        return true;
    }

    private int padSlotFor(int deviceId) {
        int idx = padIds.indexOf(deviceId);
        if (idx < 0) return 0;
        if (padIds.size() >= 2) {
            return (idx == 0) ? (swapPadsIn2P ? 1 : 0) : (swapPadsIn2P ? 0 : 1);
        }
        return swapPadsIn2P ? 0 : 1;
    }

    private boolean isRemoteAutoGas(boolean padConnectedForPlayer) {
        if (autoGasMode == AutoGasMode.ON) return true;
        if (autoGasMode == AutoGasMode.OFF) return false;
        return !padConnectedForPlayer;
    }

    public void updateFrameInputs(boolean twoPlayerMode) {
        refreshConnectedPads();
        if (!twoPlayerMode) {
            PadState gp = padIds.isEmpty() ? null : pads.get(padIds.get(0));
            boolean hasPad = gp != null;
            boolean autoGas = isRemoteAutoGas(hasPad);
            applyRemoteOrKeyboard1P(p1, autoGas);
            if (gp != null) mergePad(p1, gp);
        } else {
            if (padIds.size() >= 2) {
                PadState gpA = pads.get(padIds.get(0));
                PadState gpB = pads.get(padIds.get(1));
                clearContinuous(p1);
                clearContinuous(p2);
                mergePad(swapPadsIn2P ? p2 : p1, gpA);
                mergePad(swapPadsIn2P ? p1 : p2, gpB);
            } else if (padIds.size() == 1) {
                PadState gp = pads.get(padIds.get(0));
                KartInput remoteOut = swapPadsIn2P ? p2 : p1;
                KartInput padOut = swapPadsIn2P ? p1 : p2;
                applyRemoteOrKeyboard1P(remoteOut, isRemoteAutoGas(false));
                clearContinuous(padOut);
                mergePad(padOut, gp);
            } else {
                // 2 players on 1 keyboard
                p1.steer = (kA ? 1f : 0f) - (kD ? 1f : 0f);
                p1.accel = kW || (autoGasMode == AutoGasMode.ON && !kS);
                p1.brake = kS;
                p1.drift = kSpace;

                p2.steer = (kLeft ? 1f : 0f) - (kRight ? 1f : 0f);
                p2.accel = kUp || (autoGasMode == AutoGasMode.ON && !kDown);
                p2.brake = kDown;
                p2.drift = kEnter;
            }
        }
    }

    private void applyRemoteOrKeyboard1P(KartInput out, boolean autoGas) {
        float st = 0f;
        if (kA || kLeft) st += 1f;
        if (kD || kRight) st -= 1f;
        out.steer = Math.max(-1f, Math.min(1f, st));
        out.brake = kS || (!autoGas && kDown);
        out.accel = kW || (!autoGas && kUp) || (autoGas && !out.brake);
        out.drift = kSpace || kEnter;
    }

    private void clearContinuous(KartInput out) {
        out.steer = 0f;
        out.accel = false;
        out.brake = false;
        out.drift = false;
    }

    private void mergePad(KartInput out, PadState gp) {
        float padSteer = 0f;
        if (gp.dpadLeft || gp.hatX < -0.5f) padSteer = 1f;
        else if (gp.dpadRight || gp.hatX > 0.5f) padSteer = -1f;
        else if (Math.abs(gp.axisX) > 0.14f) {
            float norm = (Math.abs(gp.axisX) - 0.14f) / 0.86f;
            padSteer = -Math.signum(gp.axisX) * (float) Math.pow(norm, 1.25);
        }
        if (Math.abs(padSteer) > Math.abs(out.steer)) out.steer = padSteer;
        if (gp.btnA || gp.rTrigger > 0.3f) out.accel = true;
        if (gp.btnB || gp.lTrigger > 0.3f) out.brake = true;
        if (gp.btnR1 || gp.btnX) out.drift = true;

        boolean tNow = gp.btnY;
        if (tNow && !gp.prevTurbo) out.turboPressed = true;
        gp.prevTurbo = tNow;

        boolean iNow = gp.btnL1;
        if (iNow && !gp.prevItem) out.itemPressed = true;
        gp.prevItem = iNow;
    }

    public void resetRaceState() {
        kW = kA = kS = kD = kSpace = kLShift = kE = false;
        kUp = kDown = kLeft = kRight = kEnter = kRShift = kCtrl = false;
        p1.turboPressed = p1.itemPressed = false;
        p2.turboPressed = p2.itemPressed = false;
    }
}
