package dev.kenjiro.coldtune;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.text.TextUtils;

/**
 * Quick panel shared state: opt-in toggle, panel triggers and
 * permission checks.
 *
 * Proven on Kenjiro's Portal (button diagnostic, 2026-12-28):
 * M1 = KEYCODE_BUTTON_Z (101) scan 309, M2 = KEYCODE_BUTTON_C (98)
 * scan 306, both delivered to an AccessibilityService with key
 * filtering in launcher and in game. The panel feature stays OFF
 * until the user enables it AND both permissions are granted:
 * overlay (draw over games) + accessibility (hear panel buttons).
 *
 * Triggers (code71, Kenjiro approved; mapping code132): the
 * rear buttons are one choice - M1 only, M2 only, M1+M2 (the
 * default) or Off - so the unselected button stays free for
 * the game. L3+R3 is an independent toggle ON by default for
 * devices without rear buttons. The floating button is OFF by
 * default. Compatibility is
 * confirmed on the AYN Odin2 Portal; Odin 2 / Odin 2 Mini are
 * the same hardware family and may work, but are not confirmed;
 * other devices are not confirmed.
 */
public final class QuickPanel {

    private static final String PREFS = "coldtune_prefs";
    private static final String KEY_ENABLED = "quickPanel";
    private static final String KEY_TRIGGER_M1M2 = "panelTriggerM1M2";
    private static final String KEY_TRIGGER_MAP = "panelTriggerMap";
    private static final String KEY_TRIGGER_STICKS = "panelTriggerSticks";
    private static final String KEY_TRIGGER_FLOATING = "panelTriggerFloating";
    private static final String KEY_LAST_TRIGGER = "panelLastTrigger";
    private static final String KEY_FLOAT_X = "panelFloatX";
    private static final String KEY_FLOAT_Y = "panelFloatY";

    private QuickPanel() { }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_ENABLED, false);
    }

    public static void setEnabled(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_ENABLED, on).commit();
    }

    // ---------- panel triggers ----------

    /** Rear-button mapping values (code132). */
    public static final int MAP_OFF = 0;
    public static final int MAP_M1 = 1;
    public static final int MAP_M2 = 2;
    public static final int MAP_BOTH = 3;

    /**
     * Which rear button(s) open the panel. Migration from the old
     * M1/M2 boolean toggle: on (or never set) -> M1+M2, off -> Off.
     * The migrated value is written back once so the log and every
     * reader agree; the old boolean is kept in sync on every change
     * so a downgrade still sees a sane toggle.
     */
    public static int triggerMap(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (!p.contains(KEY_TRIGGER_MAP)) {
            int migrated = p.getBoolean(KEY_TRIGGER_M1M2, true)
                    ? MAP_BOTH : MAP_OFF;
            p.edit().putInt(KEY_TRIGGER_MAP, migrated).commit();
            return migrated;
        }
        int map = p.getInt(KEY_TRIGGER_MAP, MAP_BOTH);
        return map >= MAP_OFF && map <= MAP_BOTH ? map : MAP_BOTH;
    }

    public static void setTriggerMap(Context ctx, int map) {
        int safe = map >= MAP_OFF && map <= MAP_BOTH ? map : MAP_BOTH;
        prefs(ctx).edit()
                .putInt(KEY_TRIGGER_MAP, safe)
                .putBoolean(KEY_TRIGGER_M1M2, safe != MAP_OFF)
                .commit();
    }

    public static boolean triggerM1(Context ctx) {
        int map = triggerMap(ctx);
        return map == MAP_M1 || map == MAP_BOTH;
    }

    public static boolean triggerM2(Context ctx) {
        int map = triggerMap(ctx);
        return map == MAP_M2 || map == MAP_BOTH;
    }

    /** True when either rear button opens the panel. */
    public static boolean triggerM1M2(Context ctx) {
        return triggerMap(ctx) != MAP_OFF;
    }

    /** Log/status label: m1-only / m2-only / m1+m2 / off. */
    public static String triggerMapLabel(Context ctx) {
        switch (triggerMap(ctx)) {
            case MAP_M1: return "m1-only";
            case MAP_M2: return "m2-only";
            case MAP_BOTH: return "m1+m2";
            default: return "off";
        }
    }

    /** Plain label: M1 only / M2 only / M1 + M2 / Off. */
    public static String triggerMapText(Context ctx) {
        switch (triggerMap(ctx)) {
            case MAP_M1: return "M1 only";
            case MAP_M2: return "M2 only";
            case MAP_BOTH: return "M1 + M2";
            default: return "Off";
        }
    }

    public static boolean triggerSticks(Context ctx) {
        return prefs(ctx).getBoolean(KEY_TRIGGER_STICKS, true);
    }

    public static void setTriggerSticks(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_TRIGGER_STICKS, on).commit();
    }

    public static boolean triggerFloating(Context ctx) {
        return prefs(ctx).getBoolean(KEY_TRIGGER_FLOATING, false);
    }

    public static void setTriggerFloating(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_TRIGGER_FLOATING, on).commit();
    }

    /** Last trigger that toggled the panel: m1 / m2 / m1m2 /
     *  l3r3 / floating. */
    public static String lastTrigger(Context ctx) {
        return prefs(ctx).getString(KEY_LAST_TRIGGER, "none");
    }

    public static void noteTrigger(Context ctx, String source) {
        prefs(ctx).edit().putString(KEY_LAST_TRIGGER, source).apply();
    }

    /** Floating button position in px; -1 = never placed. */
    public static int floatX(Context ctx) {
        return prefs(ctx).getInt(KEY_FLOAT_X, -1);
    }

    public static int floatY(Context ctx) {
        return prefs(ctx).getInt(KEY_FLOAT_Y, -1);
    }

    public static void saveFloatPos(Context ctx, int x, int y) {
        prefs(ctx).edit().putInt(KEY_FLOAT_X, x).putInt(KEY_FLOAT_Y, y).apply();
    }

    /** Short trigger summary for status text, e.g. "M1/M2 or L3+R3". */
    public static String triggerSummary(Context ctx) {
        StringBuilder sb = new StringBuilder();
        int map = triggerMap(ctx);
        if (map == MAP_M1) sb.append("M1");
        else if (map == MAP_M2) sb.append("M2");
        else if (map == MAP_BOTH) sb.append("M1+M2");
        if (triggerSticks(ctx)) {
            if (sb.length() > 0) sb.append(" or ");
            sb.append("L3+R3");
        }
        if (triggerFloating(ctx)) {
            if (sb.length() > 0) sb.append(" or ");
            sb.append("floating button");
        }
        return sb.length() == 0 ? "no trigger selected" : sb.toString();
    }

    /** Copy-report section: trigger states + last trigger source. */
    public static String reportSection(Context ctx) {
        String ts = LogFmt.now();
        return LogFmt.section("PANEL_TRIGGERS")
                + ts + " I/PanelTriggers: quickPanel=" + isEnabled(ctx)
                + " overlay=" + hasOverlay(ctx)
                + " accessibility=" + hasAccessibility(ctx)
                + " m1m2Map=" + triggerMapLabel(ctx)
                + " m1=" + triggerM1(ctx)
                + " m2=" + triggerM2(ctx)
                + " l3r3=" + triggerSticks(ctx)
                + " floating=" + triggerFloating(ctx)
                + " lastTrigger=" + lastTrigger(ctx)
                + " floatPos=" + floatX(ctx) + "," + floatY(ctx)
                + "\n";
    }

    // ---------- permissions ----------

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
                    ? "Ready · " + triggerSummary(ctx)
                    : "Ready · " + triggerSummary(ctx);
        }
        if (!overlay && !access) return "Overlay and accessibility permissions missing";
        if (!overlay) return "Permission to show over games missing";
        return "Panel accessibility not enabled yet";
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
