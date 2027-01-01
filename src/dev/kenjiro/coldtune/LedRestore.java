package dev.kenjiro.coldtune;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Saved LED stick color ownership + restore (code96).
 *
 * Kenjiro's report: when the service restarted the LED changed
 * color and he had to re-select it in the menu. Diagnosis: the
 * choice was persisted with apply() only after a successful write
 * AND only if the panel was still open when the callback landed,
 * and nothing anywhere reapplied it on service start, rebind,
 * revival, boot or update. AYN resets the sn3112 nodes to its own
 * color when its service/device restarts; ColdTune stayed silent.
 *
 * Fix: every user change is committed synchronously (owned flag
 * set) before the hardware write, and restore() reapplies the
 * saved color+brightness (including Off and custom RGB) on every
 * revival path. If the user never set an LED color in ColdTune
 * there is no owned choice and AYN's color is never overridden.
 * Pre-code96 installs migrate: persisted led* keys only ever
 * existed after a successful ColdTune LED apply, so their
 * presence means ColdTune owns the choice.
 */
final class LedRestore {

    static final String NODE_L = "/sys/class/sn3112l/led/brightness";
    static final String NODE_R = "/sys/class/sn3112r/led/brightness";

    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static volatile long lastCheckMs;

    private LedRestore() { }

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("coldtune_prefs",
                Context.MODE_PRIVATE);
    }

    static boolean hasOwned(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (p.getBoolean("ledOwned", false)) return true;
        // Migration: keys written by pre-code96 persistLed().
        return p.contains("ledR") && p.contains("ledBrightness");
    }

    /** Durable save of the user's choice, before any hardware
     *  write, so a kill/restart mid-apply still restores it. */
    static void save(Context ctx, int choice, boolean custom,
                     int r, int g, int b, int brightness) {
        prefs(ctx).edit()
                .putBoolean("ledOwned", true)
                .putInt("ledChoice", choice)
                .putBoolean("ledCustom", custom)
                .putInt("ledR", clamp255(r))
                .putInt("ledG", clamp255(g))
                .putInt("ledB", clamp255(b))
                .putInt("ledBrightness",
                        Math.max(0, Math.min(100, brightness)))
                .commit();
    }

    private static int clamp255(int v) {
        return Math.max(0, Math.min(255, v));
    }

    /** Effective RGB after brightness scaling, or null if unowned. */
    static int[] effective(Context ctx) {
        if (!hasOwned(ctx)) return null;
        SharedPreferences p = prefs(ctx);
        int bright = Math.max(0, Math.min(100,
                p.getInt("ledBrightness", 100)));
        return new int[]{
                Math.round(clamp255(p.getInt("ledR", 0)) * bright / 100f),
                Math.round(clamp255(p.getInt("ledG", 0)) * bright / 100f),
                Math.round(clamp255(p.getInt("ledB", 0)) * bright / 100f)};
    }

    static String summary(Context ctx) {
        SharedPreferences p = prefs(ctx);
        int[] eff = effective(ctx);
        return "owned=" + hasOwned(ctx)
                + " choice=" + p.getInt("ledChoice", -1)
                + " custom=" + p.getBoolean("ledCustom", false)
                + " rgb=" + p.getInt("ledR", 0) + ":"
                + p.getInt("ledG", 0) + ":" + p.getInt("ledB", 0)
                + " brightness=" + p.getInt("ledBrightness", 100) + "%"
                + " effective=" + (eff == null ? "none"
                        : eff[0] + ":" + eff[1] + ":" + eff[2])
                + " nodeL=" + oneLine(readNode(NODE_L))
                + " nodeR=" + oneLine(readNode(NODE_R))
                + " lastRestore=" + p.getString("ledLastRestore", "never");
    }

    private static String oneLine(String s) {
        if (s == null || s.isEmpty()) return "unreadable";
        String t = s.replace('\n', ' ').trim();
        return t.length() > 80 ? t.substring(0, 80) : t;
    }

    static String readNode(String path) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String line;
            int lines = 0;
            while ((line = br.readLine()) != null && lines++ < 8) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(line.trim());
            }
        } catch (Exception e) {
            return "";
        }
        return sb.toString();
    }

    static void restoreAsync(Context ctx, String why) {
        restoreAsync(ctx, why, null);
    }

    /**
     * Reapply the saved LED choice if the nodes drifted (AYN
     * reset them). Background thread only; retries briefly so
     * boot/update paths where PServer is not up yet still land.
     * done runs on the worker thread when finished (goAsync).
     */
    static void restoreAsync(Context ctx, String why, Runnable done) {
        final Context app = ctx.getApplicationContext();
        if (!hasOwned(app)) {
            if (done != null) done.run();
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastCheckMs < 1_500 && done == null) return;
        if (!BUSY.compareAndSet(false, true)) {
            if (done != null) done.run();
            return;
        }
        lastCheckMs = now;
        new Thread(() -> {
            String result;
            try {
                result = restoreNow(app, why);
            } catch (Exception e) {
                result = "FAILED " + e.getClass().getSimpleName();
            }
            prefs(app).edit()
                    .putString("ledLastRestore", why + ": " + result)
                    .apply();
            MemoryShield.appendLog(app,
                    "LED restore (" + why + "): " + result + ".");
            BUSY.set(false);
            if (done != null) done.run();
        }, "coldtune-led-restore").start();
    }

    private static String restoreNow(Context ctx, String why)
            throws InterruptedException {
        int[] eff = effective(ctx);
        if (eff == null) return "no saved ColdTune LED choice; left as-is";
        String rgb = eff[0] + ":" + eff[1] + ":" + eff[2];
        if (nodesMatch(rgb)) {
            return "already " + rgb + "; no write needed";
        }
        String cmd = "echo 1-" + rgb + ":255 > " + NODE_L
                + " && echo 2-" + rgb + ":255 > " + NODE_L
                + " && echo 1-" + rgb + ":255 > " + NODE_R
                + " && echo 2-" + rgb + ":255 > " + NODE_R;
        boolean sent = false;
        for (int attempt = 0; attempt < 8; attempt++) {
            // Re-read the saved choice: a newer user pick during
            // retries wins, restore never overwrites it.
            int[] nowEff = effective(ctx);
            if (nowEff == null) return "choice cleared; left as-is";
            String nowRgb = nowEff[0] + ":" + nowEff[1] + ":" + nowEff[2];
            if (!nowRgb.equals(rgb)) {
                return "saved choice changed to " + nowRgb
                        + " during restore; newer pick wins";
            }
            sent = TuneEngine.transactPServer(cmd, null);
            if (sent) {
                Thread.sleep(150);
                if (nodesMatch(rgb)) {
                    return "reapplied " + rgb + " (attempt "
                            + (attempt + 1) + ")";
                }
                // Nodes unreadable but PServer accepted the write:
                // same acceptance rule as the panel apply path.
                if (readNode(NODE_L).isEmpty()
                        && readNode(NODE_R).isEmpty()) {
                    return "reapplied " + rgb
                            + " (nodes unreadable, write accepted)";
                }
            }
            // PServer may not be up yet at boot/update: wait, retry.
            Thread.sleep(1_500);
            if (nodesMatch(rgb)) return "already " + rgb + " after wait";
        }
        return "FAILED to reapply " + rgb + " (sent=" + sent
                + ", nodeL=" + oneLine(readNode(NODE_L))
                + ", nodeR=" + oneLine(readNode(NODE_R)) + ")";
    }

    private static boolean nodesMatch(String rgb) {
        String l = readNode(NODE_L);
        String r = readNode(NODE_R);
        return !l.isEmpty() && !r.isEmpty()
                && l.contains(rgb) && r.contains(rgb);
    }
}
