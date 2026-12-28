package dev.kenjiro.coldtune;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Build;
import android.os.IBinder;
import android.os.Parcel;
import android.provider.Settings;
import android.system.Os;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ColdTune core engine (MVP, 4 modes).
 *
 * SAFETY CONTRACT: the only sysfs writes ever made are scaling_min_freq /
 * scaling_max_freq for policy0/3/7 and GPU max_gpuclk, and the only chmods
 * are those same 6 CPU nodes, performed by shell scripts launched through
 * PServer after explicit user confirmation. Mechanism proven on Kenjiro's
 * Portal 2 (v2 test, 2026-12-28): chmod owner-write (orig|0200), write,
 * chmod protected read-only (orig & ~0222) so AYN firmware cannot rewrite;
 * Stock restore writes captured originals and chmods back the exact
 * original modes. GPU max_gpuclk is written with NO chmod (proven in v1).
 * Modes only LOWER caps below Stock; no overclock, no voltages, no
 * governor/fan/settings writes. Originals are captured ONLY from a
 * stock-like state and are NEVER recaptured when switching modes.
 * A PServer transact is never auto-retried; every action is verified by
 * sysfs readback (caps exact, effective min <= cap because QoS votes may
 * raise it, nodes protected). On apply failure: ONE restore attempt.
 * Protocolo PServer estudiado de ClusterTune (MIT); launcher implemented
 * here from the protocol facts, no ClusterTune code copied wholesale.
 */
public final class TuneEngine {

    public static final String CPUFREQ_DIR = "/sys/devices/system/cpu/cpufreq";
    public static final String KGSL_DIR = "/sys/class/kgsl/kgsl-3d0";
    public static final String THERMAL_DIR = "/sys/class/thermal";
    public static final String GPU_NODE = KGSL_DIR + "/max_gpuclk";

    public static final String[] POLICIES = {"policy0", "policy3", "policy7"};
    public static final String[] RELATED = {"0 1 2", "3 4 5 6", "7"};
    public static final String[] CLUSTER_NAMES = {"Eficiencia", "Rendimiento", "Prime"};
    public static final long[] FLOORS = {307200L, 499200L, 595200L};

    public static final int MODE_FRIO = 0;
    public static final int MODE_EQUILIBRADO = 1;
    public static final int MODE_RENDIMIENTO = 2;
    public static final int MODE_STOCK = 3;
    /** Auto FPS (v1.7.0): ladder steps applied via applyCaps; not a fixed mode row. */
    public static final int MODE_AUTO = 4;
    public static final String AUTO_ID = "auto";

    public static final String[] MODE_IDS = {"frio", "equilibrado", "rendimiento", "stock"};
    public static final String[] MODE_NAMES = {"Frío", "Equilibrado", "Rendimiento", "Stock"};
    public static final String[] MODE_DESCS = {
            "Máximo frío y batería. Juegos ligeros y retro.",
            "Recomendado para la mayoría de juegos.",
            "Más potencia, sigue por debajo de Stock.",
            "Valores originales de AYN, sin límites de ColdTune."};
    /** caps[mode][policy], stock row unused (restore uses captured originals). */
    public static final long[][] MODE_CAPS = {
            {1459200L, 1785600L, 1843200L},
            {1555200L, 2054400L, 2092800L},
            {1785600L, 2323200L, 2476800L},
            {0L, 0L, 0L}};
    public static final long[] MODE_GPU = {475000000L, 550000000L, 615000000L, 0L};
    /** Stock caps on Kenjiro's Portal (diagnostic 2026-12-28). Prime may
     *  also read cpuinfo_max 3187200 right after boot, before AYN applies
     *  its 2956800 performance cap; both are Stock variants. */
    public static final long[] STOCK_CAPS = {2016000L, 2803200L, 2956800L};
    public static final long STOCK_PRIME_ALT = 3187200L;
    public static final long STOCK_GPU = 680000000L;
    /** True while any apply/restore (app, tile, boot, notification) runs.
     *  Detection must not recapture originals or clear state mid-apply. */
    public static final AtomicBoolean APPLY_IN_PROGRESS = new AtomicBoolean(false);
    /** Bumped by every apply/restore/Auto step; async re-pin checks only
     *  act when their generation is still current (no fighting a newer
     *  manual/Auto selection). */
    private static final java.util.concurrent.atomic.AtomicLong APPLY_GENERATION =
            new java.util.concurrent.atomic.AtomicLong(0);
    private static volatile String cachedSoc;
    private static volatile String[] cachedRelated;
    private static volatile String[] cachedAvail;
    private static volatile long[] cachedCpuMax;
    private static volatile String cachedGpuAvail;
    private static volatile Snapshot cachedSnapshot;
    private static volatile long cachedSnapshotAt;

    private TuneEngine() { }

    // ---------- state ----------

    public static final class State {
        public final long[] originals = new long[7]; // min0 max0 min3 max3 min7 max7 gpuMax
        public final int[] originalModes = new int[6];
        public boolean hasOriginals;
        public boolean hasOriginalModes;
        public String activeModeId = ""; // "" = none/stock
    }

    public enum Detected { STOCK, MODE, UNKNOWN, UNREGISTERED }

    public static final class Detection {
        public Detected kind;
        public int mode = -1;          // when kind == MODE
        public boolean rebootCleared;  // persisted active but readback stock-like
        public String detail = "";
    }

    public interface LogSink { void log(String line); }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("coldtune", Context.MODE_PRIVATE);
    }

    public static File filesDir(Context ctx) {
        return ctx.getExternalFilesDir(null);
    }

    public static State loadState(Context ctx) {
        State s = new State();
        SharedPreferences p = prefs(ctx);
        boolean ok = true;
        for (int i = 0; i < 7; i++) {
            s.originals[i] = p.getLong("orig" + i, -1);
            if (s.originals[i] <= 0) ok = false;
        }
        s.hasOriginals = ok;
        boolean mok = true;
        for (int i = 0; i < 6; i++) {
            s.originalModes[i] = p.getInt("origMode" + i, -1);
            if (s.originalModes[i] < 0) mok = false;
        }
        s.hasOriginalModes = mok;
        s.activeModeId = p.getString("activeMode", "");
        if (s.activeModeId == null) s.activeModeId = "";
        if (!s.hasOriginals) {
            // Fallback: state file in external files dir.
            State fromFile = loadStateFile(ctx);
            if (fromFile != null && fromFile.hasOriginals) return fromFile;
        }
        return s;
    }

    private static State loadStateFile(Context ctx) {
        try {
            File dir = filesDir(ctx);
            if (dir == null) return null;
            File f = new File(dir, "state.txt");
            if (!f.exists()) return null;
            State s = new State();
            Arrays.fill(s.originals, -1);
            Arrays.fill(s.originalModes, -1);
            try (BufferedReader br = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    int eq = line.indexOf('=');
                    if (eq <= 0) continue;
                    String k = line.substring(0, eq).trim();
                    String v = line.substring(eq + 1).trim();
                    if (k.startsWith("origMode")) {
                        int i = Integer.parseInt(k.substring(8));
                        if (i >= 0 && i < 6) s.originalModes[i] = Integer.parseInt(v);
                    } else if (k.startsWith("orig")) {
                        int i = Integer.parseInt(k.substring(4));
                        if (i >= 0 && i < 7) s.originals[i] = Long.parseLong(v);
                    } else if (k.equals("activeMode")) {
                        s.activeModeId = v;
                    }
                }
            }
            s.hasOriginals = true;
            for (long v : s.originals) if (v <= 0) s.hasOriginals = false;
            s.hasOriginalModes = true;
            for (int v : s.originalModes) if (v < 0) s.hasOriginalModes = false;
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    public static void persistState(Context ctx, State s) {
        SharedPreferences.Editor ed = prefs(ctx).edit();
        for (int i = 0; i < 7; i++) ed.putLong("orig" + i, s.originals[i]);
        for (int i = 0; i < 6; i++) ed.putInt("origMode" + i, s.originalModes[i]);
        ed.putString("activeMode", s.activeModeId == null ? "" : s.activeModeId);
        ed.apply();
        try {
            File dir = filesDir(ctx);
            if (dir == null) return;
            StringBuilder sb = new StringBuilder();
            sb.append("# ColdTune estado (originales capturados en Stock)\n");
            for (int i = 0; i < 7; i++) sb.append("orig").append(i).append('=')
                    .append(s.originals[i]).append('\n');
            for (int i = 0; i < 6; i++) sb.append("origMode").append(i).append('=')
                    .append(s.originalModes[i]).append('\n');
            sb.append("activeMode=").append(s.activeModeId == null ? "" : s.activeModeId)
                    .append('\n');
            try (FileOutputStream out = new FileOutputStream(new File(dir, "state.txt"))) {
                out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) { }
    }

    public static int modeIndex(String id) {
        for (int i = 0; i < MODE_IDS.length; i++) if (MODE_IDS[i].equals(id)) return i;
        return -1;
    }

    // ---------- read helpers (read-only) ----------

    public static final class ReadResult {
        public final String value;
        public final String error;
        ReadResult(String v, String e) { value = v; error = e; }
        public boolean ok() { return value != null; }
        public String display() { return ok() ? value : "no legible (" + error + ")"; }
    }

    public static ReadResult readFile(String path) {
        try {
            File f = new File(path);
            if (!f.exists()) return new ReadResult(null, "no existe");
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(new FileInputStream(f)))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(line.trim());
                }
            }
            return new ReadResult(sb.toString().trim(), null);
        } catch (Exception e) {
            return new ReadResult(null, e.getClass().getSimpleName());
        }
    }

    public static Long parseLong(String s) {
        if (s == null) return null;
        try { return Long.parseLong(s.trim().split("\\s+")[0]); }
        catch (Exception e) { return null; }
    }

    public static int modeOf(String path) {
        try { return Os.stat(path).st_mode & 0777; }
        catch (Exception e) { return -1; }
    }

    public static String octal(int mode) {
        return mode < 0 ? "?" : String.format(Locale.US, "%04o", mode);
    }

    public static long maxOfList(String s) {
        long max = -1;
        if (s == null) return max;
        for (String tok : s.trim().split("\\s+")) {
            Long v = parseLong(tok);
            if (v != null && v > max) max = v;
        }
        return max;
    }

    public static boolean listContains(String list, long value) {
        if (list == null) return false;
        for (String tok : list.trim().split("\\s+")) {
            Long v = parseLong(tok);
            if (v != null && v == value) return true;
        }
        return false;
    }

    public static String getProp(String name) {
        if ("ro.soc.model".equals(name) && cachedSoc != null) return cachedSoc;
        try {
            Process p = new ProcessBuilder("getprop", name)
                    .redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            p.waitFor();
            String v = sb.toString().trim();
            String out = v.isEmpty() ? "(vacío)" : v;
            if ("ro.soc.model".equals(name)) cachedSoc = out;
            return out;
        } catch (Exception e) {
            return "no legible (" + e.getClass().getSimpleName() + ")";
        }
    }

    public static IBinder pServerBinder() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        Method check = sm.getMethod("checkService", String.class);
        Object binder = check.invoke(null, "PServerBinder");
        return binder instanceof IBinder ? (IBinder) binder : null;
    }

    public static boolean pServerAlive() {
        try {
            IBinder b = pServerBinder();
            return b != null && b.isBinderAlive();
        } catch (Exception e) {
            return false;
        }
    }

    public static String probePServer() {
        try {
            IBinder binder = pServerBinder();
            if (binder == null) return "PServerBinder: no presente (checkService devolvió null)";
            return "PServerBinder: presente, vivo=" + binder.isBinderAlive();
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            return "PServerBinder: no legible (" + cause.getClass().getSimpleName()
                    + ": " + cause.getMessage() + ")";
        }
    }

    /** vals[i] = min,max,cur for policy i; vals[3] = gpu clk, gpu max, -1. -1 = unreadable. */
    public static long[][] readVals() {
        long[][] vals = new long[4][3];
        for (int i = 0; i < 3; i++) {
            String base = CPUFREQ_DIR + "/" + POLICIES[i];
            Long min = parseLong(readFile(base + "/scaling_min_freq").value);
            Long max = parseLong(readFile(base + "/scaling_max_freq").value);
            Long cur = parseLong(readFile(base + "/scaling_cur_freq").value);
            vals[i][0] = min != null ? min : -1;
            vals[i][1] = max != null ? max : -1;
            vals[i][2] = cur != null ? cur : -1;
        }
        Long clk = parseLong(readFile(KGSL_DIR + "/gpuclk").value);
        Long gmax = parseLong(readFile(KGSL_DIR + "/max_gpuclk").value);
        vals[3][0] = clk != null ? clk : -1;
        vals[3][1] = gmax != null ? gmax : -1;
        vals[3][2] = -1;
        return vals;
    }

    public static int[] readModes() {
        int[] modes = new int[6];
        for (int i = 0; i < 3; i++) {
            String base = CPUFREQ_DIR + "/" + POLICIES[i];
            modes[i * 2] = modeOf(base + "/scaling_min_freq");
            modes[i * 2 + 1] = modeOf(base + "/scaling_max_freq");
        }
        return modes;
    }

    // ---------- snapshot with privileged (PServer) readback fallback ----------
    //
    // ROOT CAUSE of the post-restart lockout (Kenjiro report 2026-12-28):
    // after a reboot AYN leaves cpufreq nodes at 0660/0664, so the
    // unprivileged app cannot read scaling_min/max (policy0 min/max null,
    // policy3/7 min null) and detection fell to UNKNOWN + restore was
    // rejected in preflight. Before the reboot the nodes were readable
    // only because ColdTune had restored its captured 0644/0444 modes.
    // Fix: when any direct read needed for detection/preflight is
    // missing, read the same nodes through a PServer (root) script that
    // writes readback.txt into our external files dir. Read-only script;
    // writes still go only through apply/restore scripts.

    public static final class Snapshot {
        public final long[][] vals = new long[4][3]; // per policy min,max,cur; [3]=gpu clk,max,-
        public final int[] modes = new int[6];
        public final String[] related = new String[3];
        public final String[] avail = new String[3];
        public final long[] cpuMax = new long[3];
        public String gpuAvail;
        public boolean privileged; // values came from the PServer read script
    }

    private static final Object PRIV_LOCK = new Object();
    private static Snapshot cachedPriv;
    private static long cachedPrivAt;

    private static Snapshot directSnapshot() {
        Snapshot sn = new Snapshot();
        long[][] v = readVals();
        for (int i = 0; i < 4; i++) System.arraycopy(v[i], 0, sn.vals[i], 0, 3);
        System.arraycopy(readModes(), 0, sn.modes, 0, 6);
        // Static topology/tables never change within a boot: cache after
        // first complete read instead of re-reading 10 files per snapshot
        // (detect + preflight + capture each took a snapshot per apply).
        if (cachedRelated != null) {
            System.arraycopy(cachedRelated, 0, sn.related, 0, 3);
            System.arraycopy(cachedAvail, 0, sn.avail, 0, 3);
            System.arraycopy(cachedCpuMax, 0, sn.cpuMax, 0, 3);
            sn.gpuAvail = cachedGpuAvail;
            return sn;
        }
        for (int i = 0; i < 3; i++) {
            String base = CPUFREQ_DIR + "/" + POLICIES[i];
            sn.related[i] = readFile(base + "/related_cpus").value;
            sn.avail[i] = readFile(base + "/scaling_available_frequencies").value;
            Long cm = parseLong(readFile(base + "/cpuinfo_max_freq").value);
            sn.cpuMax[i] = cm != null ? cm : -1;
        }
        sn.gpuAvail = readFile(KGSL_DIR + "/gpu_available_frequencies").value;
        cacheStatic(sn);
        return sn;
    }

    private static boolean snapshotComplete(Snapshot sn) {
        for (int i = 0; i < 3; i++) {
            if (sn.vals[i][0] <= 0 || sn.vals[i][1] <= 0) return false;
            if (sn.modes[i * 2] < 0 || sn.modes[i * 2 + 1] < 0) return false;
            if (sn.related[i] == null || sn.avail[i] == null || sn.cpuMax[i] <= 0) return false;
        }
        return sn.vals[3][1] > 0 && sn.gpuAvail != null;
    }

    private static void cacheStatic(Snapshot sn) {
        if (cachedRelated != null) return;
        for (int i = 0; i < 3; i++) {
            if (sn.related[i] == null || sn.avail[i] == null || sn.cpuMax[i] <= 0) return;
        }
        if (sn.gpuAvail == null) return;
        cachedRelated = sn.related.clone();
        cachedAvail = sn.avail.clone();
        cachedCpuMax = sn.cpuMax.clone();
        cachedGpuAvail = sn.gpuAvail;
    }

    /**
     * Current limits snapshot. Direct sysfs first; if anything needed is
     * unreadable (post-reboot 0660 nodes) and PServer is alive, a root
     * read script fills the gaps. Never UNKNOWN just because the
     * unprivileged read failed while PServer works.
     */
    public static Snapshot readSnapshot(Context ctx) {
        Snapshot cached = cachedSnapshot;
        if (cached != null && System.currentTimeMillis() - cachedSnapshotAt < 250) {
            return cached;
        }
        return readSnapshotFresh(ctx);
    }

    /** Uncached snapshot; verification polling always uses this. */
    public static Snapshot readSnapshotFresh(Context ctx) {
        Snapshot direct = directSnapshot();
        if (ctx == null || snapshotComplete(direct) || !pServerAlive()) {
            cachedSnapshot = direct;
            cachedSnapshotAt = System.currentTimeMillis();
            return direct;
        }
        synchronized (PRIV_LOCK) {
            long now = System.currentTimeMillis();
            if (cachedPriv != null && now - cachedPrivAt < 1200) return cachedPriv;
            Snapshot priv = privilegedSnapshot(ctx, direct);
            if (priv != null) {
                cachedPriv = priv;
                cachedPrivAt = System.currentTimeMillis();
                cacheStatic(priv);
                cachedSnapshot = priv;
                cachedSnapshotAt = System.currentTimeMillis();
                return priv;
            }
            cachedSnapshot = direct;
            cachedSnapshotAt = System.currentTimeMillis();
            return direct;
        }
    }

    private static Snapshot privilegedSnapshot(Context ctx, Snapshot direct) {
        try {
            File dir = filesDir(ctx);
            if (dir == null) return null;
            String token = Long.toString(System.nanoTime());
            StringBuilder sb = new StringBuilder("#!/system/bin/sh\n");
            sb.append("OUT='").append(dir.getAbsolutePath()).append("/readback.txt'\n");
            sb.append("TMP='").append(dir.getAbsolutePath()).append("/readback.tmp'\n");
            sb.append("{\n");
            sb.append("echo token=").append(token).append('\n');
            for (int i = 0; i < 3; i++) {
                String base = CPUFREQ_DIR + "/" + POLICIES[i];
                sb.append("echo ").append(POLICIES[i]).append(".min=$(cat ")
                        .append(base).append("/scaling_min_freq 2>/dev/null)\n");
                sb.append("echo ").append(POLICIES[i]).append(".max=$(cat ")
                        .append(base).append("/scaling_max_freq 2>/dev/null)\n");
                sb.append("echo ").append(POLICIES[i]).append(".cur=$(cat ")
                        .append(base).append("/scaling_cur_freq 2>/dev/null)\n");
                sb.append("echo ").append(POLICIES[i]).append(".related=$(cat ")
                        .append(base).append("/related_cpus 2>/dev/null)\n");
                sb.append("echo ").append(POLICIES[i]).append(".avail=$(cat ")
                        .append(base).append("/scaling_available_frequencies 2>/dev/null)\n");
                sb.append("echo ").append(POLICIES[i]).append(".cpumax=$(cat ")
                        .append(base).append("/cpuinfo_max_freq 2>/dev/null)\n");
                sb.append("echo ").append(POLICIES[i]).append(".minmode=$(stat -c %a ")
                        .append(base).append("/scaling_min_freq 2>/dev/null)\n");
                sb.append("echo ").append(POLICIES[i]).append(".maxmode=$(stat -c %a ")
                        .append(base).append("/scaling_max_freq 2>/dev/null)\n");
            }
            sb.append("echo gpu.clk=$(cat ").append(KGSL_DIR).append("/gpuclk 2>/dev/null)\n");
            sb.append("echo gpu.max=$(cat ").append(KGSL_DIR).append("/max_gpuclk 2>/dev/null)\n");
            sb.append("echo gpu.avail=$(cat ").append(KGSL_DIR)
                    .append("/gpu_available_frequencies 2>/dev/null)\n");
            sb.append("} > \"$TMP\" 2>/dev/null\n");
            sb.append("mv \"$TMP\" \"$OUT\"\n");
            if (!writeTextFile(new File(dir, "read.sh"), sb.toString(), null)) return null;
            if (!transactPServer("sh " + dir.getAbsolutePath() + "/read.sh", null)) return null;
            File out = new File(dir, "readback.txt");
            long deadline = System.currentTimeMillis() + 2000;
            while (System.currentTimeMillis() < deadline) {
                String content = readFile(out.getAbsolutePath()).value;
                if (content != null && content.contains("token=" + token)) {
                    return parseSnapshot(content, direct);
                }
                sleepQuiet(25);
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private static Snapshot parseSnapshot(String content, Snapshot direct) {
        Snapshot sn = new Snapshot();
        sn.privileged = true;
        for (int i = 0; i < 4; i++) System.arraycopy(direct.vals[i], 0, sn.vals[i], 0, 3);
        System.arraycopy(direct.modes, 0, sn.modes, 0, 6);
        for (int i = 0; i < 3; i++) {
            sn.related[i] = direct.related[i];
            sn.avail[i] = direct.avail[i];
            sn.cpuMax[i] = direct.cpuMax[i];
        }
        sn.gpuAvail = direct.gpuAvail;
        for (String line : content.split("\\s+(?=[a-z0-9]+\\.)")) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq).trim();
            String v = line.substring(eq + 1).trim();
            if (v.isEmpty()) continue;
            if (k.equals("gpu.clk")) { Long n = parseLong(v); if (n != null) sn.vals[3][0] = n; }
            else if (k.equals("gpu.max")) { Long n = parseLong(v); if (n != null) sn.vals[3][1] = n; }
            else if (k.equals("gpu.avail")) sn.gpuAvail = v;
            else {
                for (int i = 0; i < 3; i++) {
                    if (!k.startsWith(POLICIES[i] + ".")) continue;
                    String field = k.substring(POLICIES[i].length() + 1);
                    Long n = parseLong(v);
                    switch (field) {
                        case "min": if (n != null) sn.vals[i][0] = n; break;
                        case "max": if (n != null) sn.vals[i][1] = n; break;
                        case "cur": if (n != null) sn.vals[i][2] = n; break;
                        case "cpumax": if (n != null) sn.cpuMax[i] = n; break;
                        case "related": sn.related[i] = v; break;
                        case "avail": sn.avail[i] = v; break;
                        case "minmode":
                            try { sn.modes[i * 2] = Integer.parseInt(v.trim(), 8); }
                            catch (Exception ignored) { }
                            break;
                        case "maxmode":
                            try { sn.modes[i * 2 + 1] = Integer.parseInt(v.trim(), 8); }
                            catch (Exception ignored) { }
                            break;
                        default: break;
                    }
                }
            }
        }
        return sn;
    }

    /** Human caps line for unknown-state messages/reports. */
    public static String capsLine(long[][] vals) {
        StringBuilder sb = new StringBuilder("Techos leídos: ");
        for (int i = 0; i < 3; i++) {
            if (i > 0) sb.append(" / ");
            sb.append(vals[i][1] > 0
                    ? String.format(Locale.US, "%.2f GHz", vals[i][1] / 1_000_000.0)
                    : "no legible");
        }
        sb.append(" · GPU ").append(vals[3][1] > 0
                ? (vals[3][1] / 1_000_000) + " MHz" : "no legible");
        sb.append(" (mínimos ");
        for (int i = 0; i < 3; i++) {
            if (i > 0) sb.append('/');
            sb.append(vals[i][0] > 0
                    ? String.format(Locale.US, "%.2f", vals[i][0] / 1_000_000.0) : "?");
        }
        sb.append(" GHz).");
        return sb.toString();
    }

    public static int batteryPercent(Context ctx) {
        try {
            Intent batt = ctx.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (batt == null) return -1;
            int level = batt.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = batt.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            if (level < 0 || scale <= 0) return -1;
            return level * 100 / scale;
        } catch (Exception e) {
            return -1;
        }
    }

    // ---------- detection ----------

    /**
     * Caps-primary mode match: 3 CPU caps + GPU cap exact. Mins are only
     * a sanity check when readable (effective QoS mins vary); node
     * protection is a verification concern, not classification.
     */
    public static int matchMode(long[][] vals) {
        for (int m = 0; m < 3; m++) {
            boolean ok = vals[3][1] == MODE_GPU[m];
            for (int i = 0; i < 3 && ok; i++) {
                if (vals[i][1] != MODE_CAPS[m][i]) ok = false;
                if (vals[i][0] > MODE_CAPS[m][i]) ok = false; // min above cap: not ours
            }
            if (ok) return m;
        }
        return -1;
    }

    /** Stock caps exactly (prime 2956800 or boot cpuinfo_max 3187200). */
    private static boolean stockCaps(long[][] vals) {
        return vals[0][1] == STOCK_CAPS[0]
                && vals[1][1] == STOCK_CAPS[1]
                && (vals[2][1] == STOCK_CAPS[2] || vals[2][1] == STOCK_PRIME_ALT)
                && vals[3][1] == STOCK_GPU;
    }

    /**
     * Generic stock-like: caps at top available steps (prime may sit at
     * cpuinfo_max), GPU at top step, nothing looks like a ColdTune mode.
     * Mins/modes do not matter: AYN pinning and node permissions differ
     * before/after reboot and between AYN performance settings.
     */
    private static boolean stockLike(Snapshot sn) {
        if (matchMode(sn.vals) >= 0) return false;
        if (stockCaps(sn.vals)) return true;
        long gpuTop = maxOfList(sn.gpuAvail);
        if (gpuTop > 0 && sn.vals[3][1] != gpuTop) return false;
        if (sn.vals[3][1] <= 0) return false;
        for (int i = 0; i < 3; i++) {
            long top = maxOfList(sn.avail[i]);
            long expectedTop = Math.max(top, sn.cpuMax[i] > 0 && i > 0 ? sn.cpuMax[i] : top);
            // policy0 cpuinfo_max is its top step; policy3/7 may read
            // cpuinfo_max above the scaling table top after boot.
            if (i == 0) expectedTop = top;
            if (expectedTop <= 0 || sn.vals[i][1] != expectedTop) return false;
            if (sn.vals[i][0] > sn.vals[i][1]) return false;
        }
        return true;
    }

    /**
     * Refresh recorded original VALUES from a verified stock-like
     * snapshot (stale pre-reboot record self-heals). Recorded original
     * MODES are kept when they exist: refreshing them to post-reboot
     * 0660/0664 would make nodes unreadable again after a restore.
     * Only called with stock-like caps, never from a capped mode.
     */
    private static boolean refreshOriginalsFromStock(State s, Snapshot sn) {
        for (int i = 0; i < 3; i++) {
            if (sn.vals[i][0] <= 0 || sn.vals[i][1] <= 0
                    || sn.vals[i][0] > sn.vals[i][1]) return false;
        }
        if (sn.vals[3][1] <= 0) return false;
        boolean changed = !s.hasOriginals;
        long[] fresh = {sn.vals[0][0], sn.vals[0][1], sn.vals[1][0], sn.vals[1][1],
                sn.vals[2][0], sn.vals[2][1], sn.vals[3][1]};
        // Boot prime may read cpuinfo_max 3187200 before AYN applies its
        // 2956800 cap; never record the higher value as Stock to restore.
        if (fresh[5] == STOCK_PRIME_ALT) fresh[5] = STOCK_CAPS[2];
        for (int i = 0; i < 7; i++) if (s.originals[i] != fresh[i]) changed = true;
        System.arraycopy(fresh, 0, s.originals, 0, 7);
        s.hasOriginals = true;
        if (!s.hasOriginalModes) {
            boolean mok = true;
            for (int i = 0; i < 6; i++) if (sn.modes[i] < 0) mok = false;
            if (mok) {
                System.arraycopy(sn.modes, 0, s.originalModes, 0, 6);
                s.hasOriginalModes = true;
                changed = true;
            }
        }
        return changed;
    }

    /**
     * Detect real state by readback (privileged fallback included).
     * Caps classify; stale persisted records self-heal on Stock; while
     * an apply is in progress nothing is mutated.
     */
    public static Detection detect(Context ctx, State s) {
        Detection d = new Detection();
        Snapshot sn = readSnapshot(ctx);
        long[][] vals = sn.vals;
        int m = matchMode(vals);
        if (m >= 0) {
            if (!s.hasOriginals) {
                d.kind = Detected.UNREGISTERED;
                d.mode = m;
                d.detail = "Parece que ya hay un perfil activo (" + MODE_NAMES[m]
                        + ") sin registro en esta instalación. " + capsLine(vals)
                        + " Reinicia la consola para volver a Stock y abre ColdTune de nuevo.";
                return d;
            }
            d.kind = Detected.MODE;
            d.mode = m;
            if (!APPLY_IN_PROGRESS.get() && !MODE_IDS[m].equals(s.activeModeId)) {
                s.activeModeId = MODE_IDS[m];
                persistState(ctx, s);
            }
            return d;
        }
        if (AUTO_ID.equals(s.activeModeId) && s.hasOriginals && autoCapsSane(vals)) {
            d.kind = Detected.MODE;
            d.mode = MODE_AUTO;
            return d;
        }
        if (stockLike(sn)) {
            d.kind = Detected.STOCK;
            d.mode = MODE_STOCK;
            if (!APPLY_IN_PROGRESS.get()) {
                boolean changed = false;
                if (!s.activeModeId.isEmpty()) {
                    d.rebootCleared = true;
                    d.detail = "La consola se reinició o AYN restableció los límites: estás en Stock.";
                    s.activeModeId = "";
                    changed = true;
                }
                if (refreshOriginalsFromStock(s, sn)) changed = true;
                if (changed) persistState(ctx, s);
            }
            return d;
        }
        d.kind = Detected.UNKNOWN;
        d.detail = (s.hasOriginals
                ? "Los límites actuales no coinciden con ningún modo ni con Stock. "
                        + "Solo puedes restaurar Stock. "
                : "Los límites actuales no coinciden con Stock ni con ningún modo, y no hay "
                        + "originales registrados. Reinicia la consola para volver a Stock "
                        + "y abre ColdTune de nuevo. ")
                + capsLine(vals)
                + (sn.privileged ? " (leído vía PServer)" : "");
        return d;
    }

    // ---------- preflight + capture ----------

    /**
     * Returns null if OK, else plain-Spanish refusal. Uses the snapshot
     * (privileged fallback) so post-reboot unreadable nodes do not block.
     * Restore Stock is always attemptable when PServer is alive: current
     * values being unreadable never rejects a restore to recorded
     * originals (that was the lockout loop).
     */
    public static String preflight(Context ctx, int mode, StringBuilder log) {
        String soc = getProp("ro.soc.model");
        log.append("ro.soc.model=").append(soc).append('\n');
        if (!"QCS8550".equals(soc)) {
            return "Este equipo no reporta QCS8550 (reporta: " + soc
                    + "). ColdTune está hecho para la AYN Portal 2.";
        }
        boolean alive = pServerAlive();
        log.append("PServer vivo=").append(alive).append('\n');
        if (!alive) return "PServer no está disponible o no responde. Sin PServer no puedo cambiar límites sin root.";
        if (mode < 3) {
            int batt = batteryPercent(ctx);
            log.append("batería=").append(batt).append("%\n");
            if (batt >= 0 && batt < 15) {
                return "Batería muy baja (" + batt + "%). Carga hasta al menos 15% y vuelve a intentar.";
            }
        }
        Snapshot sn = readSnapshot(ctx);
        log.append("lectura ").append(sn.privileged ? "privilegiada vía PServer" : "directa")
                .append("; ").append(capsLine(sn.vals)).append('\n');
        boolean restore = mode == MODE_STOCK;
        for (int i = 0; i < 3; i++) {
            String rel = sn.related[i] != null
                    ? sn.related[i].trim().replaceAll("\\s+", " ") : "";
            log.append(POLICIES[i]).append(" related_cpus=").append(rel).append('\n');
            if (!RELATED[i].equals(rel) && !restore) {
                return "El cluster " + CLUSTER_NAMES[i] + " no tiene los núcleos esperados ("
                        + RELATED[i] + "); reporta: " + rel + ". No aplico nada.";
            }
            if (!restore) {
                if (!listContains(sn.avail[i], FLOORS[i])) {
                    return "El piso de " + CLUSTER_NAMES[i] + " no está en sus frecuencias disponibles.";
                }
                if (!listContains(sn.avail[i], MODE_CAPS[mode][i])) {
                    return "El techo de " + MODE_NAMES[mode] + " para " + CLUSTER_NAMES[i]
                            + " no está en sus frecuencias disponibles. No aplico nada.";
                }
            }
            long min = sn.vals[i][0];
            long max = sn.vals[i][1];
            long cpuMax = sn.cpuMax[i];
            log.append(POLICIES[i]).append(" min=").append(min).append(" max=").append(max)
                    .append(" cpuinfo_max=").append(cpuMax).append('\n');
            if (!restore && (min <= 0 || max <= 0 || cpuMax <= 0
                    || min > max || max > cpuMax)) {
                return "Valores actuales raros en " + CLUSTER_NAMES[i] + " (mínimo " + min
                        + ", máximo " + max + "). No aplico nada.";
            }
        }
        long gpuMax = sn.vals[3][1];
        log.append("GPU max_gpuclk=").append(gpuMax).append(" pasos=").append(sn.gpuAvail).append('\n');
        if (!restore && (gpuMax <= 0 || !listContains(sn.gpuAvail, gpuMax))) {
            return "La GPU no reporta escalones válidos (máximo actual: " + gpuMax + ").";
        }
        if (mode < 3 && !listContains(sn.gpuAvail, MODE_GPU[mode])) {
            return "El techo de GPU de " + MODE_NAMES[mode]
                    + " no está en los escalones de la GPU. No aplico nada.";
        }
        return null;
    }

    /** Capture originals from current (stock-like) snapshot. Null = OK.
     *  Recorded original modes are kept when present (see refresh). */
    public static String captureOriginalsInto(Context ctx, State s, StringBuilder log) {
        Snapshot sn = readSnapshot(ctx);
        long[] orig = new long[7];
        int[] omodes = new int[6];
        for (int i = 0; i < 3; i++) {
            long min = sn.vals[i][0];
            long max = sn.vals[i][1];
            long cpuMax = sn.cpuMax[i];
            if (min <= 0 || max <= 0 || cpuMax <= 0 || min > max || max > cpuMax) {
                return "No pude capturar los valores originales seguros de "
                        + CLUSTER_NAMES[i] + ".";
            }
            orig[i * 2] = min;
            orig[i * 2 + 1] = max;
            omodes[i * 2] = s.hasOriginalModes ? s.originalModes[i * 2] : sn.modes[i * 2];
            omodes[i * 2 + 1] = s.hasOriginalModes ? s.originalModes[i * 2 + 1] : sn.modes[i * 2 + 1];
            if (omodes[i * 2] < 0 || omodes[i * 2 + 1] < 0) {
                return "No pude leer los permisos originales de " + CLUSTER_NAMES[i]
                        + ". No aplico nada.";
            }
        }
        long gpuMax = sn.vals[3][1];
        if (gpuMax <= 0 || !listContains(sn.gpuAvail, gpuMax)) {
            return "No pude capturar el máximo original de la GPU.";
        }
        orig[6] = gpuMax;
        if (orig[5] == STOCK_PRIME_ALT) orig[5] = STOCK_CAPS[2];
        System.arraycopy(orig, 0, s.originals, 0, 7);
        System.arraycopy(omodes, 0, s.originalModes, 0, 6);
        s.hasOriginals = true;
        s.hasOriginalModes = true;
        if (log != null) {
            log.append("originales capturados: policy0 min=").append(orig[0])
                    .append(" max=").append(orig[1])
                    .append(" | policy3 min=").append(orig[2])
                    .append(" max=").append(orig[3])
                    .append(" | policy7 min=").append(orig[4])
                    .append(" max=").append(orig[5])
                    .append(" | GPU max=").append(orig[6]).append('\n');
            log.append("permisos originales: policy0 min=").append(octal(omodes[0]))
                    .append(" max=").append(octal(omodes[1]))
                    .append(" | policy3 min=").append(octal(omodes[2]))
                    .append(" max=").append(octal(omodes[3]))
                    .append(" | policy7 min=").append(octal(omodes[4]))
                    .append(" max=").append(octal(omodes[5])).append('\n');
        }
        return null;
    }

    // ---------- scripts (proven v2 shape; roots parameterised for simulation) ----------

    public static String scriptHeader(String dirPath) {
        // NOTE stderr redirect order: 2>"$ERR" must come BEFORE > node, or a
        // failed node open loses the shell error (V1 lesson).
        return "#!/system/bin/sh\n"
                + "LOG='" + dirPath + "/result.log'\n"
                + "ERR='" + dirPath + "/stderr.txt'\n"
                + "log() { echo \"$(date '+%Y-%m-%d %H:%M:%S') $*\" >> \"$LOG\"; }\n"
                + "mode_of() { stat -c %a \"$1\" 2>/dev/null || echo '?'; }\n"
                // Fast script (v1.9.6): stderr files are only cat'ed on
                // failure and only the final node mode is stat'ed; the
                // evidence that matters (rc, readback, final mode) stays.
                + "write_cpu() {\n"
                + "  : > \"$ERR\"; chmod \"$3\" \"$1\" 2>\"$ERR\"; crc=$?; cerr=; [ $crc -ne 0 ] && cerr=$(cat \"$ERR\")\n"
                + "  : > \"$ERR\"; echo \"$2\" 2>\"$ERR\" > \"$1\"; wrc=$?; werr=; [ $wrc -ne 0 ] && werr=$(cat \"$ERR\")\n"
                + "  rb=$(cat \"$1\" 2>/dev/null)\n"
                + "  : > \"$ERR\"; chmod \"$4\" \"$1\" 2>\"$ERR\"; prc=$?; perr=; [ $prc -ne 0 ] && perr=$(cat \"$ERR\")\n"
                + "  after=$(mode_of \"$1\")\n"
                + "  log \"WRITE $5 node=$1 requested=$2 chmod_writable=$3 chmod_rc=$crc chmod_stderr=[$cerr] write_rc=$wrc write_stderr=[$werr] readback=$rb chmod_final=$4 chmod_final_rc=$prc chmod_final_stderr=[$perr] mode_after=$after\"\n"
                + "}\n"
                + "write_plain() {\n"
                + "  : > \"$ERR\"; echo \"$2\" 2>\"$ERR\" > \"$1\"; wrc=$?; werr=; [ $wrc -ne 0 ] && werr=$(cat \"$ERR\")\n"
                + "  rb=$(cat \"$1\" 2>/dev/null)\n"
                + "  after=$(mode_of \"$1\")\n"
                + "  log \"WRITE $3 node=$1 requested=$2 write_rc=$wrc write_stderr=[$werr] readback=$rb mode_after=$after (sin chmod)\"\n"
                + "}\n";
    }

    private static String cpuWrite(String cpuBase, String policy, String node, long value,
                                   int origMode, int finalMode, String label) {
        return "write_cpu " + cpuBase + "/" + policy + "/" + node + " " + value
                + " " + octal(origMode | 0200) + " " + octal(finalMode) + " " + label + "\n";
    }

    public static String buildApplyScript(String dirPath, String cpuBase, String gpuNode,
                                          int mode, State s) {
        StringBuilder sb = new StringBuilder(scriptHeader(dirPath));
        sb.append("log \"APPLY ").append(MODE_IDS[mode]).append(" start id=$(id)\"\n");
        // Floors first (unpin AYN min=max), then caps, then GPU (no chmod).
        for (int i = 0; i < 3; i++) {
            sb.append(cpuWrite(cpuBase, POLICIES[i], "scaling_min_freq", FLOORS[i],
                    s.originalModes[i * 2], s.originalModes[i * 2] & ~0222,
                    "apply-min-" + POLICIES[i]));
        }
        for (int i = 0; i < 3; i++) {
            sb.append(cpuWrite(cpuBase, POLICIES[i], "scaling_max_freq", MODE_CAPS[mode][i],
                    s.originalModes[i * 2 + 1], s.originalModes[i * 2 + 1] & ~0222,
                    "apply-max-" + POLICIES[i]));
        }
        sb.append("write_plain ").append(gpuNode).append(' ')
                .append(MODE_GPU[mode]).append(" apply-gpu\n");
        sb.append("log \"APPLY ").append(MODE_IDS[mode]).append(" done\"\n");
        return sb.toString();
    }

    public static String buildRestoreScript(String dirPath, String cpuBase, String gpuNode,
                                            State s) {
        StringBuilder sb = new StringBuilder(scriptHeader(dirPath));
        sb.append("log \"RESTORE stock start id=$(id)\"\n");
        // Restore order: max first, then min, GPU last; exact original modes.
        for (int i = 0; i < 3; i++) {
            sb.append(cpuWrite(cpuBase, POLICIES[i], "scaling_max_freq", s.originals[i * 2 + 1],
                    s.originalModes[i * 2 + 1], s.originalModes[i * 2 + 1],
                    "restore-max-" + POLICIES[i]));
        }
        for (int i = 0; i < 3; i++) {
            sb.append(cpuWrite(cpuBase, POLICIES[i], "scaling_min_freq", s.originals[i * 2],
                    s.originalModes[i * 2], s.originalModes[i * 2],
                    "restore-min-" + POLICIES[i]));
        }
        sb.append("write_plain ").append(gpuNode).append(' ')
                .append(s.originals[6]).append(" restore-gpu\n");
        sb.append("log \"RESTORE stock done\"\n");
        return sb.toString();
    }

    private static boolean writeTextFile(File f, String content, LogSink sink) {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Exception e) {
            if (sink != null) sink.log("ERROR escribiendo " + f.getName() + ": "
                    + e.getClass().getSimpleName());
            return false;
        }
    }

    /** One PServer transact. Never auto-retried; verified by readback. */
    public static boolean transactPServer(String command, LogSink sink) {
        byte[] bytes = command.getBytes(StandardCharsets.UTF_8);
        if (command.trim().isEmpty() || command.indexOf('\0') >= 0 || bytes.length > 255) {
            if (sink != null) sink.log("ERROR comando PServer inválido (" + bytes.length
                    + " bytes): " + command);
            return false;
        }
        Parcel request = Parcel.obtain();
        Parcel response = Parcel.obtain();
        try {
            IBinder binder = pServerBinder();
            if (binder == null || !binder.isBinderAlive()) {
                if (sink != null) sink.log("ERROR PServer no disponible al enviar: " + command);
                return false;
            }
            request.writeInt(2);
            request.writeString(command);
            request.writeString("0");
            boolean ok = binder.transact(0, request, response, 0);
            if (sink != null) sink.log("PServer transact (" + bytes.length + " bytes) '"
                    + command + "' devolvió " + ok
                    + " (se verifica por readback, sin reintentar)");
            return ok;
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (sink != null) sink.log("ERROR PServer transact '" + command + "': "
                    + cause.getClass().getSimpleName() + ": " + cause.getMessage()
                    + " (resultado incierto; se verifica por readback, sin reintentar)");
            return false;
        } finally {
            request.recycle();
            response.recycle();
        }
    }

    // ---------- verification ----------

    /** "" = mode held exactly (caps exact, min efectivo <= cap, protected, GPU exact). */
    public static String appliedMismatch(int mode, long[][] vals, int[] modes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            if (vals[i][1] != MODE_CAPS[mode][i]) {
                sb.append(POLICIES[i]).append(" max=").append(vals[i][1])
                        .append(" (techo esperado ").append(MODE_CAPS[mode][i]).append(") ");
            }
            if (vals[i][0] <= 0 || vals[i][0] > MODE_CAPS[mode][i]) {
                sb.append(POLICIES[i]).append(" min efectivo=").append(vals[i][0])
                        .append(" (debe ser <= techo ").append(MODE_CAPS[mode][i]).append(") ");
            }
            if (modes[i * 2] < 0 || (modes[i * 2] & 0222) != 0) {
                sb.append(POLICIES[i]).append(" min sin protección (modo ")
                        .append(octal(modes[i * 2])).append(") ");
            }
            if (modes[i * 2 + 1] < 0 || (modes[i * 2 + 1] & 0222) != 0) {
                sb.append(POLICIES[i]).append(" max sin protección (modo ")
                        .append(octal(modes[i * 2 + 1])).append(") ");
            }
        }
        if (vals[3][1] != MODE_GPU[mode]) {
            sb.append("GPU max=").append(vals[3][1])
                    .append(" (esperado ").append(MODE_GPU[mode]).append(") ");
        }
        return sb.toString().trim();
    }

    /** "" = Stock restored exactly (values + original modes). */
    public static String restoreMismatch(State s, long[][] vals, int[] modes) {
        if (!s.hasOriginals) return "sin originales capturados";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            if (vals[i][0] != s.originals[i * 2]) {
                sb.append(POLICIES[i]).append(" min=").append(vals[i][0])
                        .append(" (original ").append(s.originals[i * 2]).append(") ");
            }
            if (vals[i][1] != s.originals[i * 2 + 1]) {
                sb.append(POLICIES[i]).append(" max=").append(vals[i][1])
                        .append(" (original ").append(s.originals[i * 2 + 1]).append(") ");
            }
        }
        if (vals[3][1] != s.originals[6]) {
            sb.append("GPU max=").append(vals[3][1])
                    .append(" (original ").append(s.originals[6]).append(") ");
        }
        if (s.hasOriginalModes) {
            String[] names = {"policy0 min", "policy0 max", "policy3 min",
                    "policy3 max", "policy7 min", "policy7 max"};
            for (int i = 0; i < 6; i++) {
                if (modes[i] != s.originalModes[i]) {
                    sb.append(names[i]).append(" modo=").append(octal(modes[i]))
                            .append(" (original ").append(octal(s.originalModes[i])).append(") ");
                }
            }
        }
        return sb.toString().trim();
    }

    private static String sampleLine(String tag, long[][] vals, int[] modes) {
        StringBuilder line = new StringBuilder(tag);
        for (int i = 0; i < 3; i++) {
            line.append(" | ").append(POLICIES[i])
                    .append(" min=").append(vals[i][0])
                    .append(" cur=").append(vals[i][2])
                    .append(" max=").append(vals[i][1])
                    .append(" modos=").append(octal(modes[i * 2]))
                    .append('/').append(octal(modes[i * 2 + 1]));
        }
        line.append(" | GPU clk=").append(vals[3][0]).append(" max=").append(vals[3][1]);
        return line.toString();
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------- fast verification (v1.9.6) ----------
    //
    // Kenjiro: mode changes felt too long. The old path slept a fixed
    // 1 s + 4 s (manual), 2 s + 3 s (restore) and 1 s (Auto) before
    // looking at readback, even though the script finishes in well
    // under a second. Now we poll fresh readback every 50 ms and
    // return the moment caps/GPU/modes verify exactly. The old t=5 s
    // re-pin guard still runs, but async and non-blocking: if AYN
    // re-pins within 5 s and this apply is still the current
    // generation, one corrective re-apply runs, then Stock restore
    // if that also fails. A newer manual/Auto selection bumps the
    // generation and the stale check does nothing.

    private interface MismatchCheck { String check(Snapshot sn); }

    private static final class PollResult {
        Snapshot sn;
        String mismatch = "";
        long elapsedMs;
    }

    private static PollResult pollVerify(Context ctx, long timeoutMs,
                                         MismatchCheck check) {
        PollResult pr = new PollResult();
        long start = System.nanoTime();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            pr.sn = readSnapshotFresh(ctx);
            pr.mismatch = check.check(pr.sn);
            if (pr.mismatch.isEmpty()
                    || System.currentTimeMillis() >= deadline) break;
            sleepQuiet(50);
        }
        pr.elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        return pr;
    }

    private static void logDuration(LogSink sink, String label, long startNano,
                                    boolean success) {
        if (sink != null) sink.log("Apply duration " + label + ": "
                + ((System.nanoTime() - startNano) / 1_000_000L)
                + " ms (" + (success ? "verified" : "failed") + ").");
    }

    private static void scheduleRepinCheck(Context ctx, long generation,
                                           long[] caps, long gpu, String label,
                                           String expectedActiveId, LogSink sink) {
        final Context app = ctx.getApplicationContext();
        final long[] capsCopy = caps.clone();
        Thread th = new Thread(() -> {
            sleepQuiet(5000);
            if (generation != APPLY_GENERATION.get()
                    || APPLY_IN_PROGRESS.get()) return;
            State s = loadState(app);
            if (!expectedActiveId.equals(s.activeModeId)) return;
            Snapshot sn = readSnapshotFresh(app);
            String mismatch = capsMismatch(capsCopy, gpu, sn.vals, sn.modes);
            if (mismatch.isEmpty()) {
                if (sink != null) sink.log("Async re-pin check " + label
                        + " t=5s: held exactly.");
                return;
            }
            if (sink != null) sink.log("Async re-pin check " + label
                    + " t=5s: MISMATCH " + mismatch
                    + " One corrective re-apply.");
            if (!APPLY_IN_PROGRESS.compareAndSet(false, true)) return;
            try {
                if (generation != APPLY_GENERATION.get()) return;
                File dir = filesDir(app);
                if (dir == null || !s.hasOriginals || !s.hasOriginalModes) return;
                writeTextFile(new File(dir, "apply.sh"),
                        buildApplyCapsScript(dir.getAbsolutePath(), CPUFREQ_DIR,
                                GPU_NODE, capsCopy, gpu, label + "-repin", s), sink);
                transactPServer("sh " + dir.getAbsolutePath() + "/apply.sh", sink);
                PollResult pr = pollVerify(app, 1500,
                        x -> capsMismatch(capsCopy, gpu, x.vals, x.modes));
                if (pr.mismatch.isEmpty()) {
                    if (sink != null) sink.log("Async re-pin corrective "
                            + label + ": verified in " + pr.elapsedMs + " ms.");
                    return;
                }
                if (sink != null) sink.log("Async re-pin corrective " + label
                        + " failed (" + pr.mismatch
                        + "); restoring Stock.");
                writeTextFile(new File(dir, "restore.sh"),
                        buildRestoreScript(dir.getAbsolutePath(), CPUFREQ_DIR,
                                GPU_NODE, s), sink);
                transactPServer("sh " + dir.getAbsolutePath() + "/restore.sh", sink);
                PollResult rr = pollVerify(app, 2500,
                        x -> restoreMismatch(s, x.vals, x.modes));
                if (rr.mismatch.isEmpty()) {
                    s.activeModeId = "";
                    persistState(app, s);
                    ModeController.recordVerifiedMode(app, MODE_STOCK);
                    ModeController.requestTileUpdate(app);
                    try { ColdTuneService.refresh(app); } catch (Exception ignored) { }
                    if (sink != null) sink.log("Async re-pin fallback: "
                            + "Stock restored and verified.");
                } else if (sink != null) {
                    sink.log("Async re-pin fallback restore not verified: "
                            + rr.mismatch);
                }
            } finally {
                APPLY_IN_PROGRESS.set(false);
            }
        }, "coldtune-repin-check");
        th.setDaemon(true);
        th.start();
    }

    // ---------- actions (call from background thread) ----------

    public static final class Result {
        public final boolean success;
        public final String message; // plain Spanish, user-facing
        Result(boolean success, String message) {
            this.success = success;
            this.message = message;
        }
    }

    /**
     * Apply a non-Stock mode. Captures originals ONLY from stock-like state
     * with no active mode; switching modes never recaptures. Polls
     * readback until exact (async t=5s re-pin check); on failure ONE
     * restore-to-originals attempt.
     */
    public static Result applyMode(Context ctx, int mode, LogSink sink) {
        long start = System.nanoTime();
        long generation = APPLY_GENERATION.incrementAndGet();
        APPLY_IN_PROGRESS.set(true);
        try {
            Result r = applyModeInternal(ctx, mode, generation, sink);
            logDuration(sink, MODE_NAMES[mode], start, r.success);
            return r;
        } finally { APPLY_IN_PROGRESS.set(false); }
    }

    private static Result applyModeInternal(Context ctx, int mode,
                                            long generation, LogSink sink) {
        State s = loadState(ctx);
        Detection d = detect(ctx, s);
        if (d.kind == Detected.UNREGISTERED) {
            sink.log("Aplicar rechazado: perfil sin registro. " + d.detail);
            return new Result(false, d.detail);
        }
        if (d.kind == Detected.UNKNOWN) {
            sink.log("Aplicar rechazado: estado desconocido. " + d.detail);
            return new Result(false, d.detail);
        }
        StringBuilder log = new StringBuilder();
        String refusal = preflight(ctx, mode, log);
        sink.log("Preflight aplicar " + MODE_NAMES[mode] + ":\n" + log);
        if (refusal != null) {
            sink.log("Aplicar rechazado en preflight: " + refusal);
            return new Result(false, refusal);
        }
        if (d.kind == Detected.STOCK) {
            // Capture originals from this stock-like state (fresh each time we
            // leave Stock, so AYN config changes between sessions are honored;
            // never captured while a mode is active).
            StringBuilder capLog = new StringBuilder();
            String err = captureOriginalsInto(ctx, s, capLog);
            sink.log(capLog.toString());
            if (err != null) return new Result(false, err);
            s.activeModeId = "";
            persistState(ctx, s);
        } else {
            // Switching modes: originals must already exist; never recapture.
            if (!s.hasOriginals || !s.hasOriginalModes) {
                String msg = "Hay un modo activo pero faltan los originales registrados. "
                        + "Reinicia la consola para volver a Stock y abre ColdTune de nuevo.";
                sink.log("Aplicar rechazado: " + msg);
                return new Result(false, msg);
            }
            sink.log("Cambio de modo desde " + MODE_NAMES[d.mode] + " a " + MODE_NAMES[mode]
                    + "; originales conservados, no se recapturan.");
        }
        File dir = filesDir(ctx);
        if (dir == null) return new Result(false,
                "No hay carpeta de archivos disponible para los scripts.");
        String previousActive = s.activeModeId;
        boolean wrote = writeTextFile(new File(dir, "apply.sh"),
                buildApplyScript(dir.getAbsolutePath(), CPUFREQ_DIR, GPU_NODE, mode, s), sink)
                & writeTextFile(new File(dir, "restore.sh"),
                buildRestoreScript(dir.getAbsolutePath(), CPUFREQ_DIR, GPU_NODE, s), sink);
        if (!wrote) return new Result(false, "No pude escribir los scripts de ColdTune.");
        sink.log("Scripts escritos en " + dir.getAbsolutePath() + " (apply.sh, restore.sh)");
        transactPServer("sh " + dir.getAbsolutePath() + "/apply.sh", sink);
        PollResult pr = pollVerify(ctx, 2500,
                x -> appliedMismatch(mode, x.vals, x.modes));
        sink.log(sampleLine("muestra verificada en " + pr.elapsedMs + " ms",
                pr.sn.vals, pr.sn.modes));
        String mismatch = pr.mismatch;
        if (mismatch.isEmpty()) {
            s.activeModeId = MODE_IDS[mode];
            persistState(ctx, s);
            sink.log("VEREDICTO: " + MODE_NAMES[mode] + " aplicado y verificado.");
            scheduleRepinCheck(ctx, generation, MODE_CAPS[mode], MODE_GPU[mode],
                    MODE_IDS[mode], MODE_IDS[mode], sink);
            return new Result(true, MODE_NAMES[mode] + " activo y verificado. "
                    + "Se queda así hasta que restaures Stock o reinicies la consola.");
        }
        sink.log("Readback NO coincide con " + MODE_NAMES[mode] + ": " + mismatch
                + " Intento UNA restauración a Stock.");
        transactPServer("sh " + dir.getAbsolutePath() + "/restore.sh", sink);
        PollResult rr = pollVerify(ctx, 2500,
                x -> restoreMismatch(s, x.vals, x.modes));
        String rm = rr.mismatch;
        if (rm.isEmpty()) {
            s.activeModeId = "";
            persistState(ctx, s);
            sink.log("VEREDICTO: aplicar falló; restauración verificada, Stock restaurado.");
            return new Result(false, "No se pudo aplicar " + MODE_NAMES[mode]
                    + " como se esperaba (" + mismatch + "). Restauré Stock y quedó "
                    + "verificado. Copia el reporte y pásamelo para revisarlo.");
        }
        s.activeModeId = previousActive;
        persistState(ctx, s);
        sink.log("VEREDICTO: aplicar falló y la restauración no se verificó: " + rm);
        return new Result(false, "No se pudo aplicar " + MODE_NAMES[mode]
                + " y la restauración no se verificó completa (" + rm
                + "). Toca Restaurar Stock otra vez y copia el reporte.");
    }


    /** Auto ladder caps are sane: at/below Stock, at/above floors, GPU <= 680. */
    private static boolean autoCapsSane(long[][] vals) {
        for (int i = 0; i < 3; i++) {
            if (vals[i][1] < FLOORS[i] || vals[i][1] > STOCK_CAPS[i]) return false;
            if (vals[i][0] > vals[i][1]) return false;
        }
        return vals[3][1] > 0 && vals[3][1] <= STOCK_GPU;
    }

    public static String buildApplyCapsScript(String dirPath, String cpuBase,
                                              String gpuNode, long[] caps,
                                              long gpu, String label, State s) {
        StringBuilder sb = new StringBuilder(scriptHeader(dirPath));
        sb.append("log \"APPLY ").append(label).append(" start id=$(id)\"\n");
        for (int i = 0; i < 3; i++) {
            sb.append(cpuWrite(cpuBase, POLICIES[i], "scaling_min_freq", FLOORS[i],
                    s.originalModes[i * 2], s.originalModes[i * 2] & ~0222,
                    "apply-min-" + POLICIES[i]));
        }
        for (int i = 0; i < 3; i++) {
            sb.append(cpuWrite(cpuBase, POLICIES[i], "scaling_max_freq", caps[i],
                    s.originalModes[i * 2 + 1], s.originalModes[i * 2 + 1] & ~0222,
                    "apply-max-" + POLICIES[i]));
        }
        sb.append("write_plain ").append(gpuNode).append(' ')
                .append(gpu).append(" apply-gpu\n");
        sb.append("log \"APPLY ").append(label).append(" done\"\n");
        return sb.toString();
    }

    private static String capsMismatch(long[] caps, long gpu,
                                       long[][] vals, int[] modes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            if (vals[i][1] != caps[i]) sb.append(POLICIES[i]).append(" max=")
                    .append(vals[i][1]).append(" (expected ").append(caps[i]).append(") ");
            if (vals[i][0] <= 0 || vals[i][0] > caps[i]) sb.append(POLICIES[i])
                    .append(" min=").append(vals[i][0]).append(" ");
            if (modes[i * 2] < 0 || (modes[i * 2] & 0222) != 0
                    || modes[i * 2 + 1] < 0 || (modes[i * 2 + 1] & 0222) != 0)
                sb.append(POLICIES[i]).append(" unprotected ");
        }
        if (vals[3][1] != gpu) sb.append("GPU max=").append(vals[3][1])
                .append(" (expected ").append(gpu).append(") ");
        return sb.toString().trim();
    }

    /**
     * Apply one Auto ladder step. Hard safety: every CPU cap must be a
     * real available frequency at/below Stock and at/above the floor;
     * GPU must be a real step at/below 680 MHz. Never overclocks.
     * Originals captured only from Stock, never recaptured mid-Auto.
     * Verified by polled exact readback; on failure the caller falls
     * back to Balanced and logs.
     */
    public static Result applyCaps(Context ctx, long[] caps, long gpu,
                                   String label, LogSink sink) {
        long start = System.nanoTime();
        long generation = APPLY_GENERATION.incrementAndGet();
        APPLY_IN_PROGRESS.set(true);
        try {
            Result r = applyCapsInternal(ctx, caps, gpu, label, generation, sink);
            logDuration(sink, label, start, r.success);
            return r;
        } finally {
            APPLY_IN_PROGRESS.set(false);
        }
    }

    private static Result applyCapsInternal(Context ctx, long[] caps, long gpu,
                                            String label, long generation,
                                            LogSink sink) {
        {
            for (int i = 0; i < 3; i++) {
                if (caps[i] < FLOORS[i] || caps[i] > STOCK_CAPS[i])
                    return new Result(false, "Auto step refused: cap out of safe range.");
            }
            if (gpu <= 0 || gpu > STOCK_GPU)
                return new Result(false, "Auto step refused: GPU above 680 MHz.");
            State s = loadState(ctx);
            Detection d = detect(ctx, s);
            if (d.kind == Detected.UNREGISTERED || d.kind == Detected.UNKNOWN) {
                sink.log("Auto step rejected: " + d.detail);
                return new Result(false, d.detail);
            }
            StringBuilder log = new StringBuilder();
            String refusal = preflightCaps(ctx, caps, gpu, log);
            sink.log("Preflight " + label + ":\n" + log);
            if (refusal != null) return new Result(false, refusal);
            if (d.kind == Detected.STOCK) {
                StringBuilder capLog = new StringBuilder();
                String err = captureOriginalsInto(ctx, s, capLog);
                sink.log(capLog.toString());
                if (err != null) return new Result(false, err);
                s.activeModeId = "";
                persistState(ctx, s);
            } else if (!s.hasOriginals || !s.hasOriginalModes) {
                return new Result(false, "Auto step refused: originals missing.");
            }
            File dir = filesDir(ctx);
            if (dir == null) return new Result(false, "No files folder for scripts.");
            boolean wrote = writeTextFile(new File(dir, "apply.sh"),
                    buildApplyCapsScript(dir.getAbsolutePath(), CPUFREQ_DIR,
                            GPU_NODE, caps, gpu, label, s), sink)
                    & writeTextFile(new File(dir, "restore.sh"),
                    buildRestoreScript(dir.getAbsolutePath(), CPUFREQ_DIR, GPU_NODE, s), sink);
            if (!wrote) return new Result(false, "Could not write Auto scripts.");
            transactPServer("sh " + dir.getAbsolutePath() + "/apply.sh", sink);
            PollResult pr = pollVerify(ctx, 2000,
                    x -> capsMismatch(caps, gpu, x.vals, x.modes));
            sink.log(sampleLine("muestra " + label + " verificada en "
                    + pr.elapsedMs + " ms", pr.sn.vals, pr.sn.modes));
            String mismatch = pr.mismatch;
            if (mismatch.isEmpty()) {
                s.activeModeId = AUTO_ID;
                persistState(ctx, s);
                sink.log("VEREDICTO: " + label + " aplicado y verificado.");
                scheduleRepinCheck(ctx, generation, caps, gpu, label,
                        AUTO_ID, sink);
                return new Result(true, label + " active and verified.");
            }
            sink.log("Auto readback mismatch " + label + ": " + mismatch);
            return new Result(false, "Auto step not verified (" + mismatch + ").");
        }
    }

    private static String preflightCaps(Context ctx, long[] caps, long gpu,
                                        StringBuilder log) {
        String soc = getProp("ro.soc.model");
        log.append("ro.soc.model=").append(soc).append('\n');
        if (!"QCS8550".equals(soc)) return "Not a QCS8550 device (" + soc + ").";
        boolean alive = pServerAlive();
        log.append("PServer vivo=").append(alive).append('\n');
        if (!alive) return "PServer unavailable.";
        int batt = batteryPercent(ctx);
        log.append("bateria=").append(batt).append("%\n");
        if (batt >= 0 && batt < 15) return "Battery too low (" + batt + "%).";
        Snapshot sn = readSnapshot(ctx);
        log.append(capsLine(sn.vals)).append('\n');
        for (int i = 0; i < 3; i++) {
            String rel = sn.related[i] != null
                    ? sn.related[i].trim().replaceAll("\\s+", " ") : "";
            if (!RELATED[i].equals(rel))
                return "Unexpected cores in " + CLUSTER_NAMES[i] + ": " + rel;
            if (!listContains(sn.avail[i], FLOORS[i]))
                return "Floor missing for " + CLUSTER_NAMES[i] + ".";
            if (!listContains(sn.avail[i], caps[i]))
                return "Auto cap " + caps[i] + " is not an available frequency for "
                        + CLUSTER_NAMES[i] + ". Nothing applied.";
            long min = sn.vals[i][0], max = sn.vals[i][1];
            if (min <= 0 || max <= 0 || min > max)
                return "Unexpected current values in " + CLUSTER_NAMES[i] + ".";
        }
        if (!listContains(sn.gpuAvail, gpu))
            return "Auto GPU " + gpu + " is not a GPU step. Nothing applied.";
        return null;
    }

    /** Restore Stock from captured originals; verify values + modes. */
    public static Result restoreStock(Context ctx, LogSink sink) {
        long start = System.nanoTime();
        APPLY_GENERATION.incrementAndGet();
        APPLY_IN_PROGRESS.set(true);
        try {
            Result r = restoreStockInternal(ctx, sink);
            logDuration(sink, "Stock restore", start, r.success);
            return r;
        } finally { APPLY_IN_PROGRESS.set(false); }
    }

    private static Result restoreStockInternal(Context ctx, LogSink sink) {
        State s = loadState(ctx);
        if (!s.hasOriginals || !s.hasOriginalModes) {
            String msg = "No hay originales registrados para restaurar. Reinicia la consola "
                    + "para volver a Stock y abre ColdTune de nuevo.";
            sink.log("Restaurar rechazado: " + msg);
            return new Result(false, msg);
        }
        StringBuilder log = new StringBuilder();
        String refusal = preflight(ctx, MODE_STOCK, log);
        sink.log("Preflight restaurar Stock:\n" + log);
        if (refusal != null) {
            sink.log("Restaurar rechazado en preflight: " + refusal);
            return new Result(false, refusal);
        }
        File dir = filesDir(ctx);
        if (dir == null) return new Result(false,
                "No hay carpeta de archivos disponible para los scripts.");
        if (!writeTextFile(new File(dir, "restore.sh"),
                buildRestoreScript(dir.getAbsolutePath(), CPUFREQ_DIR, GPU_NODE, s), sink)) {
            return new Result(false, "No pude escribir el script de restauración.");
        }
        transactPServer("sh " + dir.getAbsolutePath() + "/restore.sh", sink);
        // Poll until exact; 5 s ceiling only spent if restore is slow.
        PollResult pr = pollVerify(ctx, 5000,
                x -> restoreMismatch(s, x.vals, x.modes));
        sink.log(sampleLine("muestra Stock verificada en " + pr.elapsedMs
                + " ms", pr.sn.vals, pr.sn.modes));
        String rm = pr.mismatch;
        if (rm.isEmpty()) {
            s.activeModeId = "";
            persistState(ctx, s);
            sink.log("VEREDICTO: restauración verificada (valores y permisos): Stock restaurado.");
            return new Result(true, "Stock restaurado y verificado: valores y permisos "
                    + "originales de AYN.");
        }
        sink.log("VEREDICTO: restauración no verificada: " + rm);
        return new Result(false, "La restauración no se verificó completa (" + rm
                + "). Toca Restaurar Stock otra vez y copia el reporte.");
    }

    // ---------- report ----------

    public static String buildReport(Context ctx, String actionLog) {
        StringBuilder sb = new StringBuilder();
        State s = loadState(ctx);
        Detection d = detect(ctx, s);
        sb.append("ColdTune MVP 4 modos + diagnóstico\n");
        sb.append("Fecha: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date())).append('\n');
        sb.append("Fabricante: ").append(Build.MANUFACTURER).append('\n');
        sb.append("Modelo: ").append(Build.MODEL).append('\n');
        sb.append("Device: ").append(Build.DEVICE).append('\n');
        sb.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("ro.soc.model: ").append(getProp("ro.soc.model")).append('\n');
        sb.append(probePServer()).append('\n');
        sb.append("Estado detectado: ").append(d.kind)
                .append(d.mode >= 0 ? " (" + MODE_NAMES[d.mode] + ")" : "")
                .append(d.detail.isEmpty() ? "" : " — " + d.detail).append('\n');
        sb.append("Modo activo persistido: ")
                .append(s.activeModeId.isEmpty() ? "(ninguno)" : s.activeModeId).append('\n');
        sb.append("Originales registrados: ").append(s.hasOriginals
                ? Arrays.toString(s.originals) : "no").append('\n');
        sb.append("Permisos originales: ");
        if (s.hasOriginalModes) {
            for (int i = 0; i < 6; i++) sb.append(octal(s.originalModes[i])).append(' ');
        } else sb.append("no");
        sb.append('\n');

        Snapshot sn = readSnapshot(ctx);
        long[][] vals = sn.vals;
        int[] modes = sn.modes;
        sb.append("Lectura de límites: ")
                .append(sn.privileged ? "privilegiada vía PServer" : "directa").append('\n');
        sb.append("\n-- Límites actuales --\n");
        for (int i = 0; i < 3; i++) {
            String base = CPUFREQ_DIR + "/" + POLICIES[i];
            sb.append(POLICIES[i]).append(" (").append(CLUSTER_NAMES[i]).append(")")
                    .append(" related=").append(readFile(base + "/related_cpus").display())
                    .append(" min=").append(vals[i][0])
                    .append(" cur=").append(vals[i][2])
                    .append(" max=").append(vals[i][1])
                    .append(" modos=").append(octal(modes[i * 2]))
                    .append('/').append(octal(modes[i * 2 + 1]))
                    .append(" governor=").append(readFile(base + "/scaling_governor").display())
                    .append('\n');
        }
        sb.append("GPU clk=").append(vals[3][0]).append(" max=").append(vals[3][1])
                .append(" pasos=").append(readFile(KGSL_DIR + "/gpu_available_frequencies").display())
                .append('\n');

        sb.append("\n-- Batería --\n");
        try {
            Intent batt = ctx.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (batt != null) {
                sb.append("nivel=").append(batt.getIntExtra(BatteryManager.EXTRA_LEVEL, -1))
                        .append('/').append(batt.getIntExtra(BatteryManager.EXTRA_SCALE, -1))
                        .append(" temperatura=")
                        .append(batt.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) / 10.0)
                        .append(" °C voltaje=")
                        .append(batt.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1))
                        .append(" mV\n");
            }
        } catch (Exception ignored) { }
        try {
            String fan = Settings.System.getString(ctx.getContentResolver(), "fan_mode");
            sb.append("fan_mode (solo lectura): ").append(fan == null ? "(no presente)" : fan)
                    .append('\n');
        } catch (Exception ignored) { }

        sb.append("\n-- Registro de acciones (app) --\n");
        String logText = actionLog;
        if (logText == null || logText.isEmpty()) {
            logText = prefs(ctx).getString("lastActionLog", "");
        }
        sb.append(logText == null || logText.isEmpty()
                ? "Todavía no se ha aplicado ningún modo en esta instalación.\n" : logText);

        File dir = filesDir(ctx);
        if (dir != null) {
            sb.append("\n-- result.log de los scripts (últimas líneas) --\n");
            try {
                File logFile = new File(dir, "result.log");
                if (!logFile.exists()) {
                    sb.append("(todavía no existe)\n");
                } else {
                    List<String> lines = new ArrayList<>();
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(
                            new FileInputStream(logFile), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) lines.add(line);
                    }
                    int from = Math.max(0, lines.size() - 80);
                    for (int i = from; i < lines.size(); i++) {
                        sb.append(lines.get(i)).append('\n');
                    }
                }
            } catch (Exception e) {
                sb.append("no legible (").append(e.getClass().getSimpleName()).append(")\n");
            }
        }
        sb.append("\nProtocolo PServer estudiado de ClusterTune (MIT).\n");
        return sb.toString();
    }

    public static String loadActionLog(Context ctx) {
        return prefs(ctx).getString("lastActionLog", "");
    }

    public static void saveActionLog(Context ctx, String log) {
        prefs(ctx).edit().putString("lastActionLog", log).apply();
    }
}
