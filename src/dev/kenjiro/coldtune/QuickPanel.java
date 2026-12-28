package dev.kenjiro.coldtune;

import android.content.ComponentName;
import android.content.Context;
import android.provider.Settings;
import android.text.TextUtils;

/**
 * Quick panel (M1/M2) shared state: opt-in toggle + permission checks.
 *
 * Proven on Kenjiro's Portal (button diagnostic, 2026-12-28):
 * M1 = KEYCODE_BUTTON_Z (101) scan 309, M2 = KEYCODE_BUTTON_C (98)
 * scan 306, both delivered to an AccessibilityService with key
 * filtering in launcher and in game. The panel feature stays OFF
 * until the user enables it AND both permissions are granted:
 * overlay (draw over games) + accessibility (hear M1/M2).
 */
public final class QuickPanel {

    private static final String PREFS = "coldtune_prefs";
    private static final String KEY_ENABLED = "quickPanel";

    private QuickPanel() { }

    public static boolean isEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false);
    }

    public static void setEnabled(Context ctx, boolean on) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, on).commit();
    }

    public static boolean hasOverlay(Context ctx) {
        return Settings.canDrawOverlays(ctx);
    }

    public static boolean hasAccessibility(Context ctx) {
        String enabled = Settings.Secure.getString(ctx.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(enabled)) return false;
        ComponentName mine = new ComponentName(ctx, QuickPanelService.class);
        for (String part : enabled.split(":")) {
            ComponentName cn = ComponentName.unflattenFromString(part.trim());
            if (mine.equals(cn)) return true;
        }
        return false;
    }

    public static boolean hasWriteSettings(Context ctx) {
        return Settings.System.canWrite(ctx);
    }

    public static boolean ready(Context ctx) {
        return hasOverlay(ctx) && hasAccessibility(ctx);
    }

    /** Plain English status for the Settings row subtitle. */
    public static String statusText(Context ctx) {
        boolean overlay = hasOverlay(ctx);
        boolean access = hasAccessibility(ctx);
        if (overlay && access) {
            return isEnabled(ctx)
                    ? "Ready · M1 or M2 opens and closes the panel"
                    : "Ready · turn it on and use M1 or M2 in game";
        }
        if (!overlay && !access) return "Overlay and accessibility permissions missing";
        if (!overlay) return "Permission to show over games missing";
        return "M1/M2 accessibility not enabled yet";
    }

    /** Respect the app Animations toggle + system animator scale. */
    public static boolean animationsEnabled(Context ctx) {
        boolean pref = ctx.getSharedPreferences("coldtune_ui", Context.MODE_PRIVATE)
                .getBoolean("animations", true);
        if (!pref) return false;
        try {
            return Settings.Global.getFloat(ctx.getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f;
        } catch (Exception e) {
            return true;
        }
    }
}
