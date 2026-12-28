package dev.kenjiro.coldtune;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.FileInputStream;
import java.util.Locale;

/**
 * Cache Guard (Kenjiro 2026-12-28): own implementation of the file-cache
 * mechanism studied in AynRamScript 9.4 (GPL-3.0; mechanism learned, no
 * code copied). Kenjiro's Portal 2 8 GB probe showed all 64 memory
 * blocks online in the Normal zone, so there is no parked RAM to wake;
 * the useful piece is dropping clean file cache before Android's low
 * memory killer panics during a game load.
 *
 * The watcher lives in ColdTuneService (foreground service) and only
 * runs while the toggle is ON and the screen is on. Every 3 s it reads
 * MemFree + Cached from /proc/meminfo, tracks cache accumulated since
 * the last drop (residual cache left behind by a drop is treated as
 * in-use code and never chased again), and drops clean cache through
 * the proven PServer channel when an 8 GB rule fires. Tester log
 * 2026-12-28 (GameNative, 6.5 GB used) showed drops landing AFTER
 * LOW MEMORY kills had already started, so v1.0.1 acts earlier and
 * gentler, before the kill line, with a longer gentle cooldown so
 * repeated drops do not force file re-reads:
 *   free < 1.75 GB and new cache >  512 MB  (gentle, 30 s cooldown)
 *   free < 1.00 GB and new cache >= 256 MB  (gentle, 30 s cooldown)
 *   free <  512 MB and new cache >=  96 MB  (firm,   15 s cooldown)
 *   free <  192 MB and new cache >=  32 MB  (critical, 8 s cooldown)
 * Only clean file copies are released;
 * originals stay in storage, so no data can be lost. No app killing
 * (that is RAM Clear), no zram/LMK/watermark changes.
 */
final class CacheGuard {

    private static final String PREFS = "coldtune_prefs";
    private static final String KEY_ENABLED = "cacheGuard";

    static final long POLL_MS = 2000;
    static final long COOLDOWN_MS = 30000;
    static final long FIRM_COOLDOWN_MS = 15000;
    static final long CRITICAL_COOLDOWN_MS = 8000;

    // 8 GB rules (KB). Thresholds scaled for the 8 GB package in the
    // studied script; benefit on this Portal is plausible, not proven.
    private static final long FREE_RULE1_KB = 1792L * 1024; // 1.75 GB
    private static final long NEW_RULE1_KB = 512L * 1024;
    private static final long FREE_RULE2_KB = 1024L * 1024; // 1.00 GB
    private static final long NEW_RULE2_KB = 256L * 1024;
    private static final long FREE_RULE3_KB = 512L * 1024;
    private static final long NEW_RULE3_KB = 96L * 1024;
    private static final long FREE_RULE4_KB = 192L * 1024;
    private static final long NEW_RULE4_KB = 32L * 1024;

    /** Session stats for the Settings subtitle / notification. */
    static volatile int sessionDrops;
    static volatile long lastFreedMb = -1;
    static volatile long lastDropAtMs;
    static volatile boolean watching;

    private CacheGuard() { }

    static boolean isEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false);
    }

    static void setEnabled(Context ctx, boolean on) {
        SharedPreferences.Editor ed = ctx.getSharedPreferences(
                PREFS, Context.MODE_PRIVATE).edit();
        ed.putBoolean(KEY_ENABLED, on).commit();
    }

    // Reused buffers: the 3 s poll must not churn allocations, which
    // matters exactly when memory pressure is trying to kill us.
    private static final byte[] MEMINFO_BUF = new byte[8192];
    private static final long[] MEMINFO_OUT = {-1, -1};

    /** MemFree and Cached in KB from /proc/meminfo; -1s if unreadable.
     *  Returns a reused array — read values immediately. */
    static long[] memFreeCachedKb() {
        MEMINFO_OUT[0] = -1;
        MEMINFO_OUT[1] = -1;
        try (FileInputStream in = new FileInputStream("/proc/meminfo")) {
            int n = in.read(MEMINFO_BUF);
            if (n <= 0) return MEMINFO_OUT;
            MEMINFO_OUT[0] = parseMeminfoKb(MEMINFO_BUF, n, "MemFree:");
            MEMINFO_OUT[1] = parseMeminfoKb(MEMINFO_BUF, n, "\nCached:");
        } catch (Exception ignored) { }
        return MEMINFO_OUT;
    }

    private static long parseMeminfoKb(byte[] buf, int n, String key) {
        outer:
        for (int i = 0; i + key.length() < n; i++) {
            for (int j = 0; j < key.length(); j++) {
                if (buf[i + j] != (byte) key.charAt(j)) continue outer;
            }
            long v = 0;
            boolean any = false;
            for (int k = i + key.length(); k < n; k++) {
                byte c = buf[k];
                if (c >= '0' && c <= '9') { v = v * 10 + (c - '0'); any = true; }
                else if (any) break;
            }
            return any ? v : -1;
        }
        return -1;
    }

    // ---- survival heartbeat: proves death/restart in Copy report ----
    private static final String KEY_HEARTBEAT = "guardHeartbeatMs";
    private static final String KEY_SESSION_DROPS = "guardSessionDrops";

    static long heartbeatMs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_HEARTBEAT, 0);
    }

    static void beat(Context ctx) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(KEY_HEARTBEAT, System.currentTimeMillis())
                .putInt(KEY_SESSION_DROPS, sessionDrops)
                .commit();
        // Same beat, as a file: the detached revival watchdog
        // script cannot read SharedPreferences, so it watches this
        // file's mtime/content to tell a live service from a kill.
        RevivalWatchdog.beatFile(ctx);
    }

    static int persistedDrops(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_SESSION_DROPS, 0);
    }

    /**
     * Which rule fires, or 0 for none. Pure function of the readings so
     * the thresholds stay auditable in one place.
     */
    static int ruleFor(long freeKb, long newCacheKb,
                       long nowMs, long lastDropMs) {
        if (freeKb < 0 || newCacheKb < 0) return 0;
        long since = lastDropMs > 0 ? nowMs - lastDropMs : Long.MAX_VALUE;
        // Critical pressure may re-drop sooner; gentle rules wait
        // longer so cache is freed early, not chased repeatedly.
        if (freeKb < FREE_RULE4_KB && newCacheKb >= NEW_RULE4_KB
                && since >= CRITICAL_COOLDOWN_MS) return 4;
        if (freeKb < FREE_RULE3_KB && newCacheKb >= NEW_RULE3_KB
                && since >= FIRM_COOLDOWN_MS) return 3;
        if (since < COOLDOWN_MS) return 0;
        if (freeKb < FREE_RULE2_KB && newCacheKb >= NEW_RULE2_KB) return 2;
        if (freeKb < FREE_RULE1_KB && newCacheKb > NEW_RULE1_KB) return 1;
        return 0;
    }

    /** Settings subtitle: stats after drops, plain promise before. */
    static String subtitle() {
        if (sessionDrops > 0) {
            return String.format(Locale.US,
                    "Last drop freed %d MB · %d drop%s this session",
                    Math.max(0, lastFreedMb), sessionDrops,
                    sessionDrops == 1 ? "" : "s");
        }
        return "Frees file cache before games run out of memory";
    }

    /** Short status for the panel hero / notification. */
    static String statusShort() {
        if (sessionDrops > 0) {
            return "Cache Guard on · " + sessionDrops + " drop"
                    + (sessionDrops == 1 ? "" : "s");
        }
        return "Cache Guard on";
    }
}
