package dev.kenjiro.coldtune;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

/**
 * ColdTune palette tokens. Every screen (main, setup, quick panel)
 * reads colors from here so one Settings choice re-skins the whole
 * app. Palettes are the curated set Kenjiro approved from the
 * 2026-12-28 theme mockups; Aurora is the original identity.
 *
 * "Match LED color" optionally derives the accent from the saved LED
 * stick RGB (clamped for readability), so the Portal matches: sticks
 * magenta, app magenta. Off by default.
 */
final class Theme {

    static final String[] NAMES = {
            "Aurora", "Ice Blue", "Magenta Neon", "Sunset", "Mono Graphite"};
    static final String[] SUBS = {
            "Green to cyan on navy", "Deep ice blue",
            "Purple to pink night", "Warm orange to red",
            "Stealth graphite, white accent"};

    // bgTop, bgBottom, card, cardLine, accent, accent2, text, muted, onAccent
    private static final int[][] PALETTES = {
            {0xFF14264F, 0xFF0A1028, 0xFF16224A, 0xFF2B4A7A,
             0xFF4ADE80, 0xFF22D3EE, 0xFFEEF2FF, 0xFF9FB0D8, 0xFF06281C},
            {0xFF0A2540, 0xFF04101E, 0xFF0C2138, 0xFF1E4A6E,
             0xFF38BDF8, 0xFFA5F3FC, 0xFFEDF7FF, 0xFF8FB4D4, 0xFF04263B},
            {0xFF2A0A3E, 0xFF12041F, 0xFF22103A, 0xFF4C2566,
             0xFFE879F9, 0xFFF472B6, 0xFFFBF0FF, 0xFFC4A3D9, 0xFF2E0730},
            {0xFF33141F, 0xFF170A10, 0xFF2A1420, 0xFF5C2A35,
             0xFFFB923C, 0xFFF43F5E, 0xFFFFF4EC, 0xFFD9A893, 0xFF331105},
            {0xFF1A1A1E, 0xFF0A0A0C, 0xFF17171B, 0xFF33333A,
             0xFFE5E7EB, 0xFF9CA3AF, 0xFFF4F4F5, 0xFFA1A1AA, 0xFF111111},
    };

    private static int index = 0;
    private static boolean matchLed = false;
    private static int[] cur = PALETTES[0].clone();

    private Theme() { }

    static void load(Context ctx) {
        SharedPreferences ui = ctx.getSharedPreferences("coldtune_ui",
                Context.MODE_PRIVATE);
        index = clampIndex(ui.getInt("theme", 0));
        matchLed = ui.getBoolean("themeMatchLed", false);
        cur = PALETTES[index].clone();
        if (matchLed && LedRestore.hasOwned(ctx)) {
            SharedPreferences prefs = ctx.getSharedPreferences("coldtune_prefs",
                    Context.MODE_PRIVATE);
            int r = prefs.getInt("ledR", 74);
            int g = prefs.getInt("ledG", 222);
            int b = prefs.getInt("ledB", 128);
            // LED off (black or brightness 0) keeps theme accent.
            if (prefs.getInt("ledBrightness", 100) == 0) {
                r = 0; g = 0; b = 0;
            }
            // LED off (black) keeps the theme accent; anything else is
            // clamped so a pale/dark stick color stays readable on navy.
            if (r + g + b > 24) {
                float[] hsv = new float[3];
                Color.RGBToHSV(r, g, b, hsv);
                hsv[1] = Math.max(hsv[1], 0.45f);
                hsv[2] = Math.max(hsv[2], 0.82f);
                cur[4] = Color.HSVToColor(hsv);
                hsv[0] = (hsv[0] + 45f) % 360f;
                cur[5] = Color.HSVToColor(hsv);
                cur[8] = 0xFF101418;
            }
        }
    }

    static int clampIndex(int i) {
        return Math.max(0, Math.min(PALETTES.length - 1, i));
    }

    static int index() { return index; }
    static boolean matchLed() { return matchLed; }
    static int[] palette(int i) { return PALETTES[clampIndex(i)]; }

    static int bgTop() { return cur[0]; }
    static int bgBottom() { return cur[1]; }
    static int card() { return cur[2]; }
    static int cardLine() { return cur[3]; }
    static int accent() { return cur[4]; }
    static int accent2() { return cur[5]; }
    static int text() { return cur[6]; }
    static int muted() { return cur[7]; }
    static int onAccent() { return cur[8]; }
    static int danger() { return Color.rgb(255, 140, 140); }
    static int amber() { return Color.rgb(255, 200, 120); }

    static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color),
                Color.blue(color));
    }

    /** Blend a toward b by t (0 = a, 1 = b), opaque result. */
    static int blend(int a, int b, float t) {
        return Color.rgb(
                Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }
}
