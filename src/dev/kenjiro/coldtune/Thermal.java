package dev.kenjiro.coldtune;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Robust temperature reading (v1.0.2 temp fix).
 *
 * The old code, copy-pasted in four places, only accepted thermal
 * zones whose type contains "cpu" and silently showed "--" when no
 * zone matched or a read failed. Zone names are firmware details:
 * Qualcomm exposes cpu-*, cluster-*, tsens_tz_sensor*, soc-* and
 * more, and permissions vary by build. This reader scans every
 * thermal_zone* type+temp, scores cpu/cluster/prime/core highest,
 * then soc/apu/tsens/qcom, then any other plausible zone except
 * battery/charger/skin, normalizes milli/centi/deci/plain units,
 * keeps the last good value through transient failures, falls back
 * to a PServer (root) dump when direct reads fail, and only then
 * to battery temperature, labeled as battery. "--" only when no
 * valid temperature exists anywhere.
 */
public final class Thermal {

    public static final class Reading {
        public final double celsius;
        public final String label; // "CPU", "SoC", "Battery"
        public final boolean battery;
        Reading(double c, String label, boolean battery) {
            this.celsius = c; this.label = label; this.battery = battery;
        }
        public String text() {
            return String.format(Locale.US, "%.0f°C", celsius);
        }
    }

    private static volatile Reading lastGood;
    private static volatile long lastGoodAtMs;
    private static volatile long lastPServerAtMs;
    private static volatile boolean pServerBusy;

    private Thermal() { }

    /** Best available temperature, or null only if nothing valid. */
    public static Reading read(Context ctx) {
        Reading direct = scanDirect();
        if (direct != null) {
            lastGood = direct;
            lastGoodAtMs = System.currentTimeMillis();
            return direct;
        }
        // Direct sysfs failed (permissions / zone rename): refresh a
        // privileged dump in the background, serve last good meanwhile.
        refreshViaPServer(ctx);
        Reading cached = readPServerDump(ctx);
        if (cached != null) {
            lastGood = cached;
            lastGoodAtMs = System.currentTimeMillis();
            return cached;
        }
        if (lastGood != null
                && System.currentTimeMillis() - lastGoodAtMs < 30000L) {
            return lastGood;
        }
        return battery(ctx);
    }

    /** CPU/SoC temperature only (HUD/Auto logs); -1 if none. */
    public static double cpuCelsius(Context ctx) {
        Reading r = read(ctx);
        return (r != null && !r.battery) ? r.celsius : -1;
    }

    // ---------- scoring ----------

    /** Higher is more CPU-like; -1 = never use for CPU temp. */
    static int score(String type) {
        if (type == null) return 0;
        String t = type.toLowerCase(Locale.US);
        if (t.contains("battery") || t.contains("charger")
                || t.contains("skin") || t.contains("usb")
                || t.contains("display") || t.contains("lcd")
                || t.contains("wlan") || t.contains("wifi")
                || t.contains("modem") || t.contains("camera")) return -1;
        if (t.contains("cpu") || t.contains("cluster")
                || t.contains("prime") || t.contains("core")) return 100;
        if (t.contains("soc") || t.contains("apu")
                || t.contains("tsens") || t.contains("qcom")
                || t.contains("die")) return 80;
        if (t.contains("gpu")) return 60;
        if (t.contains("thermal") || t.contains("temp")) return 40;
        return 20; // unknown name: still a thermal zone, plausible
    }

    static String labelFor(int score) {
        return score >= 100 ? "CPU" : "SoC";
    }

    /** Normalize milli/centi/deci/plain Celsius; NaN if implausible. */
    static double normalize(long raw) {
        double c;
        long a = Math.abs(raw);
        if (a >= 10000) c = raw / 1000.0;       // 35000 -> 35.0
        else if (a >= 1000) c = raw / 100.0;    // 3500  -> 35.0
        else if (a >= 200) c = raw / 10.0;      // 350   -> 35.0
        else c = raw;                           // 35    -> 35.0
        return (c >= 5 && c <= 120) ? c : Double.NaN;
    }

    private static Reading pick(int bestScore, double bestTemp) {
        if (bestScore < 0 || Double.isNaN(bestTemp)) return null;
        return new Reading(bestTemp, labelFor(bestScore), false);
    }

    // ---------- direct sysfs scan ----------

    private static Reading scanDirect() {
        int bestScore = -1;
        double bestTemp = Double.NaN;
        try {
            File[] zones = new File(TuneEngine.THERMAL_DIR).listFiles(
                    (dir, name) -> name.startsWith("thermal_zone"));
            if (zones == null) return null;
            for (File z : zones) {
                String type = TuneEngine.readFile(
                        z.getAbsolutePath() + "/type").value;
                int s = score(type);
                if (s < 0 || s < bestScore) continue;
                Long raw = TuneEngine.parseLong(TuneEngine.readFile(
                        z.getAbsolutePath() + "/temp").value);
                if (raw == null) continue;
                double c = normalize(raw);
                if (Double.isNaN(c)) continue;
                if (s > bestScore || Double.isNaN(bestTemp)
                        || c > bestTemp) {
                    bestScore = s;
                    bestTemp = c;
                }
            }
        } catch (Exception ignored) { }
        return pick(bestScore, bestTemp);
    }

    // ---------- PServer fallback dump ----------

    private static File dumpFile(Context ctx) {
        return new File(ctx.getFilesDir(), "thermal-dump.txt");
    }

    private static void refreshViaPServer(Context ctx) {
        long now = System.currentTimeMillis();
        if (pServerBusy || now - lastPServerAtMs < 5000L) return;
        pServerBusy = true;
        lastPServerAtMs = now;
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                File dir = app.getFilesDir();
                File script = new File(dir, "thermal-read.sh");
                String body = "#!/system/bin/sh\n"
                        + "out=\"" + dumpFile(app).getAbsolutePath() + "\"\n"
                        + ": > \"$out.tmp\"\n"
                        + "for z in /sys/class/thermal/thermal_zone*; do\n"
                        + "  t=$(cat \"$z/type\" 2>/dev/null)\n"
                        + "  v=$(cat \"$z/temp\" 2>/dev/null)\n"
                        + "  [ -n \"$v\" ] && echo \"$t=$v\" >> \"$out.tmp\"\n"
                        + "done\n"
                        + "mv \"$out.tmp\" \"$out\"\n";
                try (FileOutputStream fos = new FileOutputStream(script)) {
                    fos.write(body.getBytes(StandardCharsets.UTF_8));
                }
                TuneEngine.transactPServer(
                        "sh " + script.getAbsolutePath(), null);
            } catch (Exception ignored) {
            } finally {
                pServerBusy = false;
            }
        }, "coldtune-thermal").start();
    }

    private static Reading readPServerDump(Context ctx) {
        int bestScore = -1;
        double bestTemp = Double.NaN;
        try {
            String all = TuneEngine.readFile(
                    dumpFile(ctx).getAbsolutePath()).value;
            if (all == null) return null;
            for (String token : all.split("\\s+")) {
                int eq = token.lastIndexOf('=');
                if (eq <= 0) continue;
                int s = score(token.substring(0, eq));
                if (s < 0 || s < bestScore) continue;
                Long raw = TuneEngine.parseLong(token.substring(eq + 1));
                if (raw == null) continue;
                double c = normalize(raw);
                if (Double.isNaN(c)) continue;
                if (s > bestScore || Double.isNaN(bestTemp)
                        || c > bestTemp) {
                    bestScore = s;
                    bestTemp = c;
                }
            }
        } catch (Exception ignored) { }
        return pick(bestScore, bestTemp);
    }

    // ---------- battery last resort, labeled ----------

    private static Reading battery(Context ctx) {
        try {
            Intent batt = ctx.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (batt != null) {
                int bt = batt.getIntExtra(
                        BatteryManager.EXTRA_TEMPERATURE, -1);
                if (bt >= 50 && bt <= 800) {
                    return new Reading(bt / 10.0, "Battery", true);
                }
            }
        } catch (Exception ignored) { }
        return null;
    }
}
