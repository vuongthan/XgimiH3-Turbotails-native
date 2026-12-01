package com.turbotails.native2p;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * Gamepad button mapping. Standard pads (BUTTON_A/B/X/Y...) and cheap generic USB pads
 * (e.g. "Twin USB Joystick", which send BUTTON_1..BUTTON_12) both work out of the box;
 * the player can also record their own buttons per controller model from the setup screen.
 *
 * A binding is either a key code (> 0) or an axis direction (< 0, see {@link #axisBinding}).
 */
public class PadMapping {

    public static final int GAS = 0, BRAKE = 1, DRIFT = 2, TURBO = 3, ITEM = 4, PAUSE = 5;
    public static final int COUNT = 6;
    public static final String[] LABELS = {"GA (TĂNG TỐC)", "PHANH / LÙI", "DRIFT / NHẢY", "TURBO", "DÙNG ĐỒ", "TẠM DỪNG"};

    // Left stick (X/Y) and the D-pad hat stay reserved for steering and menus.
    private static final int[] AXES = {
            MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
            MotionEvent.AXIS_RX, MotionEvent.AXIS_RY, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER,
            MotionEvent.AXIS_GAS, MotionEvent.AXIS_BRAKE
    };

    private static final int[] NONE = new int[0];

    private final SharedPreferences sp;
    private final java.util.Map<String, int[]> cache = new java.util.HashMap<>();

    public PadMapping(Context ctx) {
        sp = ctx.getSharedPreferences("pad_mapping", Context.MODE_PRIVATE);
    }

    /** Controllers of the same model share one mapping (both halves of a twin USB adapter, two identical pads...). */
    public static String modelKey(InputDevice dev) {
        if (dev == null) return "unknown";
        return String.format("%04x:%04x", dev.getVendorId(), dev.getProductId());
    }

    public static int axisBinding(int axis, float sign) {
        return -(1000 + axis * 2 + (sign > 0 ? 1 : 0));
    }

    public static boolean isAxisBinding(int b) { return b <= -1000; }
    public static int bindingAxis(int b) { return (-b - 1000) / 2; }
    public static float bindingSign(int b) { return ((-b - 1000) % 2 == 1) ? 1f : -1f; }

    public boolean hasCustom(InputDevice dev) {
        return sp.contains("m_" + modelKey(dev));
    }

    public boolean hasAnyCustom() {
        for (String k : sp.getAll().keySet()) if (k.startsWith("m_")) return true;
        return false;
    }

    /** Bindings for each action, or null when this controller model uses the defaults. Called per input event, so cached. */
    public synchronized int[] custom(InputDevice dev) {
        String key = modelKey(dev);
        int[] hit = cache.get(key);
        if (hit != null) return hit == NONE ? null : hit;
        int[] out = parse(sp.getString("m_" + key, null));
        cache.put(key, out == null ? NONE : out);
        return out;
    }

    private static int[] parse(String s) {
        if (s == null) return null;
        String[] parts = s.split(",");
        if (parts.length != COUNT) return null;
        int[] out = new int[COUNT];
        try {
            for (int i = 0; i < COUNT; i++) out[i] = Integer.parseInt(parts[i]);
        } catch (NumberFormatException e) {
            return null;
        }
        return out;
    }

    public synchronized void save(String modelKey, int[] bindings) {
        cache.remove(modelKey);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < COUNT; i++) {
            if (i > 0) sb.append(',');
            sb.append(bindings[i]);
        }
        sp.edit().putString("m_" + modelKey, sb.toString()).apply();
    }

    public synchronized void resetAll() {
        cache.clear();
        SharedPreferences.Editor e = sp.edit();
        for (String k : sp.getAll().keySet()) if (k.startsWith("m_")) e.remove(k);
        e.apply();
    }

    /** Action for a gamepad key, or -1. */
    public int actionForKey(InputDevice dev, int keyCode) {
        int[] c = custom(dev);
        if (c != null) {
            for (int i = 0; i < COUNT; i++) if (c[i] == keyCode) return i;
            return -1;
        }
        switch (keyCode) {
            // Standard Android gamepad layout
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BUTTON_R2: return GAS;
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BUTTON_L2: return BRAKE;
            case KeyEvent.KEYCODE_BUTTON_X:
            case KeyEvent.KEYCODE_BUTTON_R1: return DRIFT;
            case KeyEvent.KEYCODE_BUTTON_Y: return TURBO;
            case KeyEvent.KEYCODE_BUTTON_L1: return ITEM;
            case KeyEvent.KEYCODE_BUTTON_START: return PAUSE;
            // Generic USB pads (DragonRise / "Twin USB Joystick"): 1=△ 2=○ 3=✕ 4=□ 5=L1 6=R1 7=L2 8=R2 9=Select 10=Start
            case KeyEvent.KEYCODE_BUTTON_3:
            case KeyEvent.KEYCODE_BUTTON_8: return GAS;
            case KeyEvent.KEYCODE_BUTTON_2:
            case KeyEvent.KEYCODE_BUTTON_7: return BRAKE;
            case KeyEvent.KEYCODE_BUTTON_4:
            case KeyEvent.KEYCODE_BUTTON_6: return DRIFT;
            case KeyEvent.KEYCODE_BUTTON_1: return TURBO;
            case KeyEvent.KEYCODE_BUTTON_5: return ITEM;
            case KeyEvent.KEYCODE_BUTTON_10: return PAUSE;
            default: return -1;
        }
    }

    /** Is this axis-bound action currently held? Only custom mappings bind actions to axes. */
    public boolean axisActionHeld(int[] custom, int action, MotionEvent ev) {
        if (custom == null) return false;
        int b = custom[action];
        if (!isAxisBinding(b)) return false;
        return ev.getAxisValue(bindingAxis(b)) * bindingSign(b) > 0.5f;
    }

    /** Current value of every axis we can record, used as the resting baseline. */
    public static float[] sampleAxes(MotionEvent ev) {
        float[] out = new float[AXES.length];
        for (int i = 0; i < AXES.length; i++) out[i] = ev.getAxisValue(AXES[i]);
        return out;
    }

    /**
     * First axis moved more than 0.6 away from its resting value (some triggers rest at -1),
     * for recording a trigger/stick as a button, or 0.
     */
    public static int detectAxis(MotionEvent ev, float[] rest) {
        for (int i = 0; i < AXES.length; i++) {
            float d = ev.getAxisValue(AXES[i]) - (rest != null ? rest[i] : 0f);
            if (Math.abs(d) > 0.6f) return axisBinding(AXES[i], d);
        }
        return 0;
    }

    public static String describe(int b) {
        if (b == 0) return "(mặc định)";
        if (isAxisBinding(b)) {
            return MotionEvent.axisToString(bindingAxis(b)).replace("AXIS_", "") + (bindingSign(b) > 0 ? "+" : "-");
        }
        return KeyEvent.keyCodeToString(b).replace("KEYCODE_", "");
    }
}
