package dev.kenjiro.coldtune;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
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
 * runs while the toggle is ON and the screen is on. Code70 spacing
 * fix (Kenjiro log 2026-12-29: 63 drops in ~18 min, many freeing
 * 0-35 MB): decisions use MemAvailable first, not MemFree alone;
 * gentle cooldown 60 s, firm 30 s, critical 20 s only when available
 * RAM is truly low; small new-cache amounts are ignored; a drop
 * that frees little doubles the next cooldown (max 5 min) and a
 * drop freeing under 32 MB suppresses non-emergency drops for
 * 5 min. With Memory Shield on, gentle/firm in-app drops are off
 * and only critical (available <384 MB) / emergency (<256 MB)
 * remain, because game+ColdTune are already protected and the root
 * shield watcher is the safety net. A shared timestamp file stops
 * in-app and watchdog cache drops double-firing within 20 s.
 * Only clean file copies are released; originals stay in storage,
 * so no data can be lost. No app killing (that is RAM Clear), no
 * zram/LMK/watermark changes here.
 */
final class CacheGuard {

    private static final String PREFS = "coldtune_prefs";
    private static final String KEY_ENABLED = "cacheGuard";

    static final long POLL_MS = 2000;
    static final long COOLDOWN_MS = 60000;
    static final long FIRM_COOLDOWN_MS = 30000;
    static final long CRITICAL_COOLDOWN_MS = 20000;
    static final long SHARED_COOLDOWN_MS = 20000;
    static final long MAX_COOLDOWN_MS = 300000;
    static final long SUPPRESS_MS = 300000;
    static final String SHARED_DROP_NAME = "cache-drop.state";

    // MemAvailable-first rules (KB), 8 GB Portal.
    private static final long AVAIL_RULE1_KB = 1792L * 1024;
    private static final long NEW_RULE1_KB = 512L * 1024;
    private static final long AVAIL_RULE2_KB = 1280L * 1024;
    private static final long NEW_RULE2_KB = 256L * 1024;
    private static final long AVAIL_RULE3_KB = 768L * 1024;
    private static final long NEW_RULE3_KB = 128L * 1024;
    private static final long AVAIL_RULE4_KB = 384L * 1024;
    private static final long AVAIL_RULE4_FREE_KB = 512L * 1024;
    private static final long FREE_RULE4_KB = 96L * 1024;
    private static final long NEW_RULE4_KB = 96L * 1024;
    private static final long AVAIL_EMERGENCY_KB = 256L * 1024;
    private static final long NEW_EMERGENCY_KB = 32L * 1024;
    static final long AVAIL_RECOVER_KB = 1536L * 1024;

    /** Session stats for the Settings subtitle / notification. */
    static volatile int sessionDrops;
    static volatile long lastFreedMb = -1;
    static volatile long lastDropAtMs;
    static volatile boolean watching;
    /** Adaptive backoff after low-yield drops. */
    static volatile int cooldownMultiplier = 1;
    static volatile long suppressUntilMs;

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
    private static final long[] MEMINFO_OUT = {-1, -1, -1, -1};

    /** MemAvailable, MemFree, Cached, SwapFree in KB from
     *  /proc/meminfo; -1s if unreadable. Returns a reused array. */
    static long[] memInfoKb() {
        for (int i = 0; i < MEMINFO_OUT.length; i++) MEMINFO_OUT[i] = -1;
        try (FileInputStream in = new FileInputStream("/proc/meminfo")) {
            int n = in.read(MEMINFO_BUF);
            if (n <= 0) return MEMINFO_OUT;
            MEMINFO_OUT[0] = parseMeminfoKb(MEMINFO_BUF, n, "MemAvailable:");
            MEMINFO_OUT[1] = parseMeminfoKb(MEMINFO_BUF, n, "\nMemFree:");
            MEMINFO_OUT[2] = parseMeminfoKb(MEMINFO_BUF, n, "\nCached:");
            MEMINFO_OUT[3] = parseMeminfoKb(MEMINFO_BUF, n, "\nSwapFree:");
        } catch (Exception ignored) { }
        return MEMINFO_OUT;
    }

    /** Shared in-app/watchdog cache-drop timestamp (epoch seconds
     *  in internal files dir, where the root watchdog also looks). */
    static long sharedLastDropMs(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), SHARED_DROP_NAME);
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[128];
                int n = in.read(buf);
                if (n <= 0) return 0;
                String text = new String(buf, 0, n, StandardCharsets.UTF_8).trim();
                String first = text.split("\\s+")[0];
                return Long.parseLong(first) * 1000L;
            }
        } catch (Exception ignored) { return 0; }
    }

    static void markSharedDrop(Context ctx, String source) {
        try {
            File dir = ctx.getFilesDir();
            if (dir == null) return;
            File tmp = new File(dir, SHARED_DROP_NAME + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(((System.currentTimeMillis() / 1000)
                        + " " + source + "\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
            File target = new File(dir, SHARED_DROP_NAME);
            if (!tmp.renameTo(target)) {
                try (FileOutputStream out = new FileOutputStream(target)) {
                    out.write(((System.currentTimeMillis() / 1000)
                            + " " + source + "\n")
                            .getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
            target.setReadable(true, false);
            target.setWritable(true, false);
        } catch (Exception ignored) { }
    }

    static void resetBackoff(String why) {
        cooldownMultiplier = 1;
        suppressUntilMs = 0;
    }

    /** Record yield; returns a log suffix describing backoff. */
    static String noteDropYield(long freedMb, long nowMs) {
        if (freedMb < 32) {
            suppressUntilMs = nowMs + SUPPRESS_MS;
            cooldownMultiplier = Math.min(8, cooldownMultiplier * 2);
            return " Low yield: non-emergency drops suppressed 5 min.";
        }
        if (freedMb < 64) {
            cooldownMultiplier = Math.min(8, cooldownMultiplier * 2);
            return " Low yield: next cooldown x" + cooldownMultiplier + ".";
        }
        cooldownMultiplier = 1;
        return "";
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
     * Which rule fires, or 0. Pure function for audit/tests.
     * 1/2 gentle, 3 firm, 4 critical, 5 emergency.
     */
    static int ruleFor(long availKb, long freeKb, long cachedKb,
                       long newCacheKb, long nowMs, long lastDropMs,
                       boolean shieldOn, long sharedLastDropMs,
                       int multiplier, long suppressUntil) {
        if (availKb < 0 || cachedKb < 0 || newCacheKb < 0) return 0;
        long since = lastDropMs > 0 ? nowMs - lastDropMs : Long.MAX_VALUE;
        long sinceShared = sharedLastDropMs > 0
                ? nowMs - sharedLastDropMs : Long.MAX_VALUE;
        if (sinceShared < SHARED_COOLDOWN_MS) return 0;
        int mult = Math.max(1, Math.min(8, multiplier));
        boolean emergency = availKb < AVAIL_EMERGENCY_KB
                && cachedKb >= 256L * 1024
                && newCacheKb >= NEW_EMERGENCY_KB;
        if (emergency) {
            return since >= CRITICAL_COOLDOWN_MS ? 5 : 0;
        }
        if (nowMs < suppressUntil) return 0;
        boolean critical = newCacheKb >= NEW_RULE4_KB
                && (availKb < AVAIL_RULE4_KB
                    || (!shieldOn && freeKb >= 0
                        && freeKb < FREE_RULE4_KB
                        && availKb < AVAIL_RULE4_FREE_KB));
        if (critical) {
            long cd = Math.min(MAX_COOLDOWN_MS,
                    CRITICAL_COOLDOWN_MS * mult);
            return since >= cd ? 4 : 0;
        }
        if (shieldOn) return 0; // gentle/firm off under shield
        if (availKb < AVAIL_RULE3_KB && newCacheKb >= NEW_RULE3_KB) {
            long cd = Math.min(MAX_COOLDOWN_MS,
                    FIRM_COOLDOWN_MS * mult);
            return since >= cd ? 3 : 0;
        }
        long gentleCd = Math.min(MAX_COOLDOWN_MS, COOLDOWN_MS * mult);
        if (since < gentleCd) return 0;
        if (availKb < AVAIL_RULE2_KB && newCacheKb >= NEW_RULE2_KB) return 2;
        if (availKb < AVAIL_RULE1_KB && newCacheKb > NEW_RULE1_KB) return 1;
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
        return "Frees file cache gently before memory runs out";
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
