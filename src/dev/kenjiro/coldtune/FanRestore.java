package dev.kenjiro.coldtune;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Saved fan-mode ownership + restore (code96 audit).
 *
 * Same structural pattern as the LED bug: applyFan wrote
 * Settings.System fan_mode and verified readback, but ColdTune
 * never persisted that the user chose it here and never
 * reapplied it, so any AYN-side reset of fan_mode on restart
 * silently won. fan_mode itself is a system setting (survives a
 * plain ColdTune service restart), so this is a guard, not a
 * proven reset: only a fan mode the user picked inside ColdTune
 * is owned and restored; a fan mode set elsewhere is never
 * overridden until the user picks one here.
 */
final class FanRestore {

    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static volatile long lastCheckMs;

    private FanRestore() { }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("coldtune_prefs",
                Context.MODE_PRIVATE);
    }

    static boolean hasOwned(Context ctx) {
        return prefs(ctx).getBoolean("fanOwned", false);
    }

    static void save(Context ctx, int fanMode) {
        prefs(ctx).edit()
                .putBoolean("fanOwned", true)
                .putInt("fanChoice", fanMode)
                .commit();
    }

    static int readFanMode(Context ctx) {
        try {
            return Settings.System.getInt(
                    ctx.getContentResolver(), "fan_mode", -1);
        } catch (Exception e) {
            return -1;
        }
    }

    static String summary(Context ctx) {
        return "owned=" + hasOwned(ctx)
                + " choice=" + prefs(ctx).getInt("fanChoice", -1)
                + " fan_mode=" + readFanMode(ctx)
                + " lastRestore="
                + prefs(ctx).getString("fanLastRestore", "never");
    }

    static void restoreAsync(Context ctx, String why) {
        final Context app = ctx.getApplicationContext();
        if (!hasOwned(app)) return;
        long now = System.currentTimeMillis();
        if (now - lastCheckMs < 1_500) return;
        if (!BUSY.compareAndSet(false, true)) return;
        lastCheckMs = now;
        new Thread(() -> {
            String result;
            try {
                result = restoreNow(app);
            } catch (Exception e) {
                result = "FAILED " + e.getClass().getSimpleName();
            }
            prefs(app).edit()
                    .putString("fanLastRestore", why + ": " + result)
                    .apply();
            MemoryShield.appendLog(app,
                    "Fan restore (" + why + "): " + result + ".");
            BUSY.set(false);
        }, "coldtune-fan-restore").start();
    }

    private static String restoreNow(Context ctx)
            throws InterruptedException {
        int want = prefs(ctx).getInt("fanChoice", -1);
        if (want < 0) return "no saved ColdTune fan choice; left as-is";
        if (readFanMode(ctx) == want) {
            return "already fan_mode=" + want + "; no write needed";
        }
        for (int attempt = 0; attempt < 8; attempt++) {
            int nowWant = prefs(ctx).getInt("fanChoice", -1);
            if (nowWant != want) {
                return "saved choice changed to fan_mode=" + nowWant
                        + " during restore; newer pick wins";
            }
            boolean sent = TuneEngine.transactPServer(
                    "settings put system fan_mode " + want, null);
            if (sent) {
                for (int poll = 0; poll < 5; poll++) {
                    if (readFanMode(ctx) == want) {
                        return "reapplied fan_mode=" + want
                                + " (attempt " + (attempt + 1) + ")";
                    }
                    Thread.sleep(200);
                }
            }
            Thread.sleep(1_500); // PServer may not be up yet at boot
            if (readFanMode(ctx) == want) {
                return "already fan_mode=" + want + " after wait";
            }
        }
        return "FAILED to reapply fan_mode=" + want
                + " (now " + readFanMode(ctx) + ")";
    }
}
