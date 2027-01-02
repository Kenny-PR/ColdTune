package dev.kenjiro.coldtune;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Build;
import android.os.IBinder;
import android.os.Looper;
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
 * scaling_max_freq for policy0/3/7, GPU max_gpuclk, and (code119
 * test, Portal only, pinned 8/8 + temp<75C) restoring a pinned-idle
 * KGSL pwrlevel range by writing ONLY max_pwrlevel=0 (fastest bound;
 * min_pwrlevel=lowest slowest bound kept); and
 * the only chmods are those same 6 CPU nodes plus (code117)
 * max_pwrlevel
 * (644 -> write -> 444, restored even on failure), performed by shell
 * scripts launched through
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
    public static final String[] CLUSTER_NAMES = {"Efficiency", "Performance", "Prime"};
    public static final long[] FLOORS = {307200L, 499200L, 595200L};

    public static final int MODE_FRIO = 0;
    public static final int MODE_EQUILIBRADO = 1;
    public static final int MODE_RENDIMIENTO = 2;
    public static final int MODE_STOCK = 3;
    /** Auto FPS (v1.7.0): ladder steps applied via applyCaps; not a fixed mode row. */
    public static final int MODE_AUTO = 4;
    public static final String AUTO_ID = "auto";
    /** Custom tune (code94): one saved user profile, first-class
     *  desired mode like the presets. CPU slider steps are the
     *  real Auto-ladder cluster tuples plus Stock, so all three
     *  clusters scale together on real table frequencies and the
     *  floor is Cold. GPU steps are the real Portal steps. */
    public static final int MODE_CUSTOM = 5;
    public static final String CUSTOM_ID = "custom";
    public static final long[][] CUSTOM_CPU_CAPS = {
            {1459200L, 1785600L, 1843200L},
            {1555200L, 1920000L, 1977600L},
            {1555200L, 2054400L, 2092800L},
            {1670400L, 2188800L, 2227200L},
            {1785600L, 2323200L, 2342400L},
            {1785600L, 2323200L, 2476800L},
            {1900800L, 2457600L, 2592000L},
            {2016000L, 2592000L, 2726400L},
            {2016000L, 2803200L, 2956800L}};
    public static final long[] CUSTOM_GPU_STEPS = {
            348000000L, 401000000L, 475000000L,
            550000000L, 615000000L, 680000000L};
    public static final int CUSTOM_CPU_STEPS = CUSTOM_CPU_CAPS.length;
    public static final int CUSTOM_GPU_STEP_COUNT = CUSTOM_GPU_STEPS.length;
    /** Default Custom = Balanced limits until the user saves. */
    public static final int CUSTOM_DEFAULT_CPU_STEP = 2;
    public static final int CUSTOM_DEFAULT_GPU_STEP = 3;

    public static final String[] MODE_IDS = {"frio", "equilibrado", "rendimiento", "stock"};
    public static final String[] MODE_NAMES = {"Cold", "Balanced", "Performance", "Stock"};
    public static final String[] MODE_DESCS = {
            "Maximum cold and battery. Light and retro games.",
            "Recommended for most games.",
            "More power, still below Stock.",
            "Original AYN values, no ColdTune limits."};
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

    // ---- OP3 beta (v1.1.0-beta-op3, experimental, unconfirmed) ----
    // CQ8725S (Odin 3 / Odin 3 Portal): 2 clusters policy0 (6 cores,
    // 3.53 GHz) + policy6 (2 prime, 4.32 GHz), Adreno 830 to 1100 MHz.
    // Manual caps = ClusterTune bundled CQ8725S profiles (MIT, credited):
    // Large->Cold, Medium->Balanced, Small->Performance. GPU/Auto steps
    // are snapped DOWN to the device's own live available-frequency
    // tables (PULSE concept, own code; no GPL code), never invented and
    // never above stock. QCS8550 values above remain exact/unchanged.
    public static String socModel() { return getProp("ro.soc.model"); }
    private static volatile String[] discoveredPolicies;
    /** Discover actual cpufreq policies from sysfs, sorted numerically.
     *  Tester report 2026-12-28: OP3 exposes policy0+policy6, never
     *  policy3/policy7. Topology is authoritative if the SoC property
     *  is late/unreadable; a topology/SoC mismatch disables tuning. */
    public static String[] discoveredPolicies() {
        String[] cached = discoveredPolicies;
        if (cached != null) return cached.clone();
        java.util.TreeMap<Integer,String> found = new java.util.TreeMap<>();
        try {
            File[] kids = new File(CPUFREQ_DIR).listFiles();
            if (kids != null) for (File f : kids) {
                String n = f.getName();
                if (n.matches("policy[0-9]+")) {
                    try { found.put(Integer.parseInt(n.substring(6)), n); }
                    catch (Exception ignored) { }
                }
            }
        } catch (Exception ignored) { }
        String[] out = found.isEmpty()
                ? ("CQ8725S".equals(socModel()) ? new String[]{"policy0","policy6"} : POLICIES)
                : found.values().toArray(new String[0]);
        discoveredPolicies = out;
        return out.clone();
    }
    private static boolean topologyIs(String... expected) {
        return Arrays.equals(discoveredPolicies(), expected);
    }
    public static boolean isOp3() {
        return "CQ8725S".equals(socModel()) || topologyIs("policy0", "policy6");
    }
    public static boolean tuningSupported() {
        String soc = socModel();
        if (topologyIs("policy0", "policy6"))
            return "CQ8725S".equals(soc) || !("QCS8550".equals(soc));
        if (topologyIs("policy0", "policy3", "policy7"))
            return "QCS8550".equals(soc) || !("CQ8725S".equals(soc));
        return false;
    }
    public static int policyCount() { return policies().length; }
    public static String[] policies() {
        String[] found = discoveredPolicies();
        if (Arrays.equals(found, new String[]{"policy0","policy6"})
                || Arrays.equals(found, POLICIES)) return found;
        return isOp3() ? new String[]{"policy0", "policy6"} : POLICIES;
    }
    public static String[] relatedExpected() {
        return isOp3() ? new String[]{"0 1 2 3 4 5", "6 7"} : RELATED;
    }
    public static String[] clusterNames() {
        return isOp3() ? new String[]{"Performance", "Prime"} : CLUSTER_NAMES;
    }
    public static long[] stockCaps() {
        return isOp3() ? new long[]{3532800L, 4320000L} : STOCK_CAPS;
    }
    public static long stockGpu() { return isOp3() ? 1100000000L : STOCK_GPU; }
    public static long[] modeCaps(int mode) {
        if (!isOp3()) return MODE_CAPS[mode].clone();
        switch (mode) {
            case MODE_FRIO: return new long[]{1785600L, 1958400L};
            case MODE_EQUILIBRADO: return new long[]{2227200L, 2246400L};
            case MODE_RENDIMIENTO: return new long[]{2745600L, 3072000L};
            default: return new long[]{0L, 0L};
        }
    }
    private static long snapDown(String list, long target) {
        long best = 0;
        if (list != null) for (String t : list.trim().split("\\s+")) {
            Long v = parseLong(t);
            if (v != null && v <= target && v > best) best = v;
        }
        return best;
    }
    private static long snapUp(String list, long target) {
        long best = 0;
        if (list != null) for (String t : list.trim().split("\\s+")) {
            Long v = parseLong(t);
            if (v != null && v >= target && (best == 0 || v < best)) best = v;
        }
        return best;
    }
    public static final String OP3_GPU_STEPS =
            "1100000000 1050000000 967000000 900000000 832000000 734000000 "
            + "660000000 607000000 525000000 443000000 389000000 342000000 "
            + "222000000 160000000";
    public static long modeGpu(int mode) {
        if (!isOp3()) return MODE_GPU[mode];
        double frac = mode == MODE_FRIO ? 0.55 : mode == MODE_EQUILIBRADO ? 0.70
                : mode == MODE_RENDIMIENTO ? 0.85 : 0;
        if (frac == 0) return 0;
        return snapDown(cachedGpuAvail != null ? cachedGpuAvail : OP3_GPU_STEPS,
                (long) (stockGpu() * frac));
    }
    public static long floor(int i) {
        if (!isOp3()) return FLOORS[i];
        String avail = cachedAvail != null && i < cachedAvail.length ? cachedAvail[i] : null;
        if (avail == null) avail = readFile(CPUFREQ_DIR + "/" + policies()[i]
                + "/scaling_available_frequencies").value;
        if (avail == null) return Long.MAX_VALUE;
        long low = snapUp(avail, 1);
        return low > 0 ? low : Long.MAX_VALUE;
    }
    /** Auto ladder: QCS8550 exact table in AutoFps; OP3 interpolated
     *  Cold->stock and snapped down to live tables. */
    public static long[] autoCaps(Context ctx, int step) {
        if (!isOp3()) return AutoFps.LADDER_CAPS[step];
        Snapshot sn = readSnapshot(ctx);
        State st = ctx != null ? loadState(ctx) : null;
        long[] cold = modeCaps(MODE_FRIO);
        long[] top = stockCaps();
        double f = step / 7.0;
        long[] caps = new long[2];
        for (int i = 0; i < 2; i++) {
            long target = cold[i] + (long) ((top[i] * 0.92 - cold[i]) * f);
            caps[i] = snapDown(sn.avail[i], target);
            if (caps[i] < cold[i]) caps[i] = cold[i];
            if (st != null && st.hasOriginals)
                caps[i] = Math.min(caps[i], st.originals[i * 2 + 1]);
        }
        return caps;
    }
    public static long autoGpu(Context ctx, int step) {
        if (!isOp3()) return AutoFps.LADDER_GPU[step];
        Snapshot sn = readSnapshot(ctx);
        double frac = 0.55 + 0.45 * (step / 7.0);
        long g = snapDown(sn.gpuAvail != null ? sn.gpuAvail : OP3_GPU_STEPS,
                (long) (stockGpu() * frac));
        if (g <= 0) g = stockGpu();
        State st = ctx != null ? loadState(ctx) : null;
        if (st != null && st.hasOriginals) g = Math.min(g, st.originals[6]);
        return g;
    }
    /** Effective caps never raise above the captured OP3 baseline.
     *  The tester unit sat at policy0 2227200 (ClusterTune Medium cap
     *  or an AYN cap; unproven), so that current state is the restore
     *  baseline and modes/Auto only lower from it. QCS8550 unchanged
     *  because its captured Stock is the hardware stock. */
    public static long[] effectiveModeCaps(int mode, State st) {
        long[] caps = modeCaps(mode);
        // Portal (code114): never silently clamp a requested cap to
        // captured/AYN-intermediate originals and then claim exact
        // verify -- that verified clamped caps detection could not
        // classify, looping desired-mode reapply. OP3 baseline clamp
        // stays (its Stock is unconfirmed).
        if (isOp3() && st != null && st.hasOriginals)
            for (int i = 0; i < caps.length; i++)
                caps[i] = Math.min(caps[i], st.originals[i * 2 + 1]);
        return caps;
    }
    public static long effectiveModeGpu(int mode, State st) {
        long gpu = modeGpu(mode);
        return isOp3() && st != null && st.hasOriginals
                ? Math.min(gpu, st.originals[6]) : gpu;
    }
    // ---------- Custom profile (one saved user tune) ----------

    public static int customCpuStep(Context ctx) {
        int v = prefs(ctx).getInt("customCpuStep", CUSTOM_DEFAULT_CPU_STEP);
        return Math.max(0, Math.min(CUSTOM_CPU_STEPS - 1, v));
    }
    public static int customGpuStep(Context ctx) {
        int v = prefs(ctx).getInt("customGpuStep", CUSTOM_DEFAULT_GPU_STEP);
        return Math.max(0, Math.min(CUSTOM_GPU_STEP_COUNT - 1, v));
    }
    public static boolean customSaved(Context ctx) {
        return prefs(ctx).getBoolean("customSaved", false);
    }
    /** Persist the one Custom profile synchronously: a kill right
     *  after Apply must not lose the user's chosen limits. */
    public static void setCustomProfile(Context ctx, int cpuStep, int gpuStep) {
        prefs(ctx).edit()
                .putInt("customCpuStep",
                        Math.max(0, Math.min(CUSTOM_CPU_STEPS - 1, cpuStep)))
                .putInt("customGpuStep",
                        Math.max(0, Math.min(CUSTOM_GPU_STEP_COUNT - 1, gpuStep)))
                .putBoolean("customSaved", true)
                .commit();
    }
    public static long[] customCapsForStep(Context ctx, int cpuStep) {
        cpuStep = Math.max(0, Math.min(CUSTOM_CPU_STEPS - 1, cpuStep));
        if (!isOp3()) return CUSTOM_CPU_CAPS[cpuStep].clone();
        // OP3 (unconfirmed): interpolate Cold->Stock over the same
        // step count and snap DOWN to the live table, never above
        // Stock; preflight still validates every cap.
        Snapshot sn = readSnapshot(ctx);
        long[] cold = modeCaps(MODE_FRIO);
        long[] top = stockCaps();
        double f = cpuStep / (double) (CUSTOM_CPU_STEPS - 1);
        long[] caps = new long[2];
        for (int i = 0; i < 2; i++) {
            long target = cold[i] + (long) ((top[i] - cold[i]) * f);
            caps[i] = snapDown(sn.avail[i], target);
            if (caps[i] < cold[i]) caps[i] = cold[i];
            if (caps[i] > top[i]) caps[i] = top[i];
        }
        return caps;
    }
    public static long customGpuForStep(Context ctx, int gpuStep) {
        gpuStep = Math.max(0, Math.min(CUSTOM_GPU_STEP_COUNT - 1, gpuStep));
        if (!isOp3()) return CUSTOM_GPU_STEPS[gpuStep];
        double frac = CUSTOM_GPU_STEPS[gpuStep] / (double) STOCK_GPU;
        long g = snapDown(cachedGpuAvail != null ? cachedGpuAvail : OP3_GPU_STEPS,
                (long) (stockGpu() * frac));
        return g > 0 ? g : stockGpu();
    }
    public static long[] customCaps(Context ctx) {
        return customCapsForStep(ctx, customCpuStep(ctx));
    }
    public static long customGpu(Context ctx) {
        return customGpuForStep(ctx, customGpuStep(ctx));
    }
    /** Exact Custom readback (all CPU caps + GPU). */
    public static boolean exactCustom(Context ctx, long[][] vals) {
        long[] caps = customCaps(ctx);
        if (vals[3][1] != customGpu(ctx)) return false;
        for (int i = 0; i < policyCount(); i++)
            if (vals[i][1] != caps[i]) return false;
        return true;
    }
    public static String customSummary(Context ctx) {
        long[] caps = customCaps(ctx);
        return "cpuStep=" + customCpuStep(ctx)
                + " gpuStep=" + customGpuStep(ctx)
                + " saved=" + customSaved(ctx)
                + " capsKhz=" + Arrays.toString(caps)
                + " gpuHz=" + customGpu(ctx);
    }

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

    /** Prime cpuinfo_max 3187200 is a boot Stock variant, never a
     *  restore target: normalize any recorded 3.19 GHz original (older
     *  builds/state files) down to AYN's 2956800 Stock cap. */
    public static boolean normalizePrimeOriginal(State s) {
        if (!isOp3() && s.originals[5] == STOCK_PRIME_ALT) {
            s.originals[5] = STOCK_CAPS[2];
            if (s.originals[4] > STOCK_CAPS[2]) s.originals[4] = STOCK_CAPS[2];
            return true;
        }
        return false;
    }

    public static State loadState(Context ctx) {
        State s = new State();
        SharedPreferences p = prefs(ctx);
        for (int i = 0; i < 7; i++) s.originals[i] = p.getLong("orig" + i, -1);
        for (int i = 0; i < 6; i++) s.originalModes[i] = p.getInt("origMode" + i, -1);
        normalizePrimeOriginal(s);
        s.hasOriginals = originalsValid(s);
        s.hasOriginalModes = originalModesValid(s);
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
            normalizePrimeOriginal(s);
            s.hasOriginals = originalsValid(s);
            s.hasOriginalModes = originalModesValid(s);
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    /** Caps tuple looks like a ColdTune manual/Auto profile (exact, or
     *  at least two CPU caps from the same profile). Such a tuple must
     *  never be recorded as Stock originals: Kenjiro report 2026-12-28
     *  19:57 had originals 1785/2323/2227 MHz + GPU 615 (Performance
     *  caps mixed with an Auto-step prime cap), which then clamped
     *  effective Performance caps and made exact Performance caps
     *  classify UNKNOWN. A single AYN intermediate cap (e.g. Portal
     *  policy3 2.71 GHz, other caps Stock, GPU 680) is not mode-like
     *  and remains a legitimate captured baseline. */
    private static boolean capsModeLike(long[] caps, long gpu) {
        if (!isOp3()) {
            for (int m = 0; m < 3; m++) {
                int same = 0;
                for (int i = 0; i < 3; i++) if (caps[i] == MODE_CAPS[m][i]) same++;
                if (same >= 2) return true;
            }
            for (int step = 0; step < AutoFps.LADDER_CAPS.length; step++) {
                int same = 0;
                for (int i = 0; i < 3; i++)
                    if (caps[i] == AutoFps.LADDER_CAPS[step][i]) same++;
                if (same >= 2) return true;
            }
            return false;
        }
        for (int m = 0; m < 3; m++) {
            long[] mc = modeCaps(m);
            if (caps[0] == mc[0] && caps[1] == mc[1]) return true;
        }
        return false;
    }
    private static long[] originalCaps(State s) {
        long[] caps = new long[policyCount()];
        for (int i = 0; i < policyCount(); i++) caps[i] = s.originals[i * 2 + 1];
        return caps;
    }
    public static boolean originalsValid(State s) {
        for (int i = 0; i < policyCount(); i++) {
            long min = s.originals[i * 2], max = s.originals[i * 2 + 1];
            if (min <= 0 || max <= 0 || min > max || max > stockCaps()[i]) return false;
        }
        if (s.originals[6] <= 0 || s.originals[6] > stockGpu()) return false;
        // Portal 2 Stock is known exactly (code114): recorded caps
        // below the Stock table are mode/Auto/AYN-intermediate
        // leftovers, never Stock originals. Capturing 1555/1651/1248
        // as originals clamped Custom verify to caps detection read
        // as Stock, looping reapply 3x in one second (2026-12-31 log).
        if (!isOp3()) {
            if (s.originals[6] != STOCK_GPU) return false;
            for (int i = 0; i < 3; i++)
                if (s.originals[i * 2 + 1] != STOCK_CAPS[i]) return false;
        }
        if (capsModeLike(originalCaps(s), s.originals[6])) return false;
        return true;
    }
    public static boolean originalModesValid(State s) {
        for (int i = 0; i < policyCount() * 2; i++)
            if (s.originalModes[i] < 0 || s.originalModes[i] > 0777) return false;
        return true;
    }
    public static void persistState(Context ctx, State s) {
        normalizePrimeOriginal(s); // never record 3.19 GHz as Stock
        SharedPreferences.Editor ed = prefs(ctx).edit();
        for (int i = 0; i < 7; i++) ed.putLong("orig" + i, s.originals[i]);
        for (int i = 0; i < 6; i++) ed.putInt("origMode" + i, s.originalModes[i]);
        ed.putString("activeMode", s.activeModeId == null ? "" : s.activeModeId);
        ed.commit(); // synchronous: revival kill must not lose originals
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
            File tmp = new File(dir, "state.txt.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            if (!tmp.renameTo(new File(dir, "state.txt"))) {
                try (FileOutputStream out = new FileOutputStream(new File(dir, "state.txt"))) {
                    out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Exception ignored) { }
    }

    public static int modeIndex(String id) {
        if (AUTO_ID.equals(id)) return MODE_AUTO;
        if (CUSTOM_ID.equals(id)) return MODE_CUSTOM;
        for (int i = 0; i < MODE_IDS.length; i++) if (MODE_IDS[i].equals(id)) return i;
        return -1;
    }
    /** Display name for any mode index incl. Auto/Custom. */
    public static String modeNameForIndex(int mode) {
        if (mode == MODE_AUTO) return "Auto";
        if (mode == MODE_CUSTOM) return "Custom";
        return mode >= 0 && mode < MODE_NAMES.length ? MODE_NAMES[mode] : "Unknown";
    }

    /** English display name for an internal mode id (ids stay stable
     *  for saved state; they are never shown to the user). */
    public static String modeDisplayName(String id) {
        if (AUTO_ID.equals(id)) return "Auto";
        if (CUSTOM_ID.equals(id)) return "Custom";
        int i = modeIndex(id == null ? "" : id);
        return i >= 0 ? MODE_NAMES[i] : "none";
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

    /** Real cap validation (code126): a cap must be a real
     *  scaling_available_frequencies step, EXCEPT the proven Portal
     *  Stock original for that policy. Policy3 Stock cap 2803200 is
     *  the captured AYN original and exact Stock readback, yet its
     *  available table ends at 2707200, so Custom's top tuple was
     *  refused. Only that exact Stock value is exempt; every other
     *  cap (modes, Auto, lower Custom steps) must be a table step.
     *  No clamp: the exact requested cap is written and read back. */
    private static boolean capIsRealStep(int i, String avail, long cap) {
        if (listContains(avail, cap)) return true;
        return !isOp3() && i >= 0 && i < STOCK_CAPS.length
                && cap == STOCK_CAPS[i];
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, String>
            propCache = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * getprop with a hard timeout and caching (code87 ANR fix:
     * this used to spawn a process and waitFor() with no timeout,
     * and callers include main-thread Settings refreshes).
     * ro.* properties never change within a boot, so cache them.
     */
    public static String getProp(String name) {
        if (name.startsWith("ro.")) {
            String hit = propCache.get(name);
            if (hit != null) return hit;
        }
        String out;
        Process p = null;
        try {
            p = new ProcessBuilder("getprop", name)
                    .redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            if (!p.waitFor(600, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                return "no legible (timeout)";
            }
            String v = sb.toString().trim();
            out = v.isEmpty() ? "(vacío)" : v;
        } catch (Exception e) {
            if (p != null) p.destroyForcibly();
            return "no legible (" + e.getClass().getSimpleName() + ")";
        }
        if (name.startsWith("ro.")) propCache.put(name, out);
        if ("ro.soc.model".equals(name)) cachedSoc = out;
        return out;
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
        for (int i = 0; i < policyCount(); i++) {
            String base = CPUFREQ_DIR + "/" + policies()[i];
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

    /** Live prime CPU (kHz) + GPU (Hz) current frequencies for
     *  display dots. Two direct sysfs reads only; -1 when a node
     *  is unreadable so callers hide the dot instead of faking a
     *  value. Never transacts with PServer. */
    public static long[] readLiveFreq() {
        String[] pol = policies();
        Long cpu = parseLong(readFile(CPUFREQ_DIR + "/"
                + pol[pol.length - 1] + "/scaling_cur_freq").value);
        Long gpu = parseLong(readFile(KGSL_DIR + "/gpuclk").value);
        return new long[]{cpu != null ? cpu : -1L,
                gpu != null ? gpu : -1L};
    }

    public static int[] readModes() {
        int[] modes = new int[6];
        for (int i = 0; i < policyCount(); i++) {
            String base = CPUFREQ_DIR + "/" + policies()[i];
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
        public final String[] governors = new String[3];
        public final long[] cpuMax = new long[3];
        public String gpuAvail;
        public boolean privileged; // values came from the PServer read script
    }

    private static final Object PRIV_LOCK = new Object();
    private static volatile Snapshot cachedPriv;
    private static volatile long cachedPrivAt;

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
        for (int i = 0; i < policyCount(); i++) {
            String base = CPUFREQ_DIR + "/" + policies()[i];
            sn.related[i] = readFile(base + "/related_cpus").value;
            sn.avail[i] = readFile(base + "/scaling_available_frequencies").value;
            sn.governors[i] = readFile(base + "/scaling_governor").value;
            Long cm = parseLong(readFile(base + "/cpuinfo_max_freq").value);
            sn.cpuMax[i] = cm != null ? cm : -1;
        }
        sn.gpuAvail = readFile(KGSL_DIR + "/gpu_available_frequencies").value;
        cacheStatic(sn);
        return sn;
    }

    private static boolean snapshotComplete(Snapshot sn) {
        for (int i = 0; i < policyCount(); i++) {
            if (sn.vals[i][0] <= 0 || sn.vals[i][1] <= 0) return false;
            if (sn.modes[i * 2] < 0 || sn.modes[i * 2 + 1] < 0) return false;
            if (sn.related[i] == null || sn.avail[i] == null || sn.cpuMax[i] <= 0) return false;
        }
        return sn.vals[3][1] > 0 && sn.gpuAvail != null;
    }

    private static void cacheStatic(Snapshot sn) {
        if (cachedRelated != null) return;
        for (int i = 0; i < policyCount(); i++) {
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

    private static final AtomicBoolean privWarmRunning = new AtomicBoolean(false);

    /** Uncached snapshot; verification polling always uses this. */
    public static Snapshot readSnapshotFresh(Context ctx) {
        Snapshot direct = directSnapshot();
        if (ctx != null && !snapshotComplete(direct)
                && Looper.myLooper() == Looper.getMainLooper()) {
            // ANR fix (code87): the privileged fallback transacts
            // with PServer and polls up to 2 s. Never do that on
            // the main thread (ticker/updateBars/detection run
            // there every 500 ms-2 s). Return the direct read now
            // and warm the privileged cache in the background;
            // the next tick picks it up.
            Snapshot priv = cachedPriv;
            if (priv != null
                    && System.currentTimeMillis() - cachedPrivAt < 1200) {
                return priv;
            }
            if (privWarmRunning.compareAndSet(false, true)) {
                final Context app = ctx.getApplicationContext();
                new Thread(() -> {
                    try { readSnapshotFresh(app); }
                    finally { privWarmRunning.set(false); }
                }, "coldtune-priv-snapshot").start();
            }
            return direct;
        }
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
                if (priv.avail[0] != null) cachedAvail = priv.avail.clone();
                if (priv.gpuAvail != null) cachedGpuAvail = priv.gpuAvail;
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
            for (int i = 0; i < policyCount(); i++) {
                String base = CPUFREQ_DIR + "/" + policies()[i];
                sb.append("echo ").append(policies()[i]).append(".min=$(cat ")
                        .append(base).append("/scaling_min_freq 2>/dev/null)\n");
                sb.append("echo ").append(policies()[i]).append(".max=$(cat ")
                        .append(base).append("/scaling_max_freq 2>/dev/null)\n");
                sb.append("echo ").append(policies()[i]).append(".cur=$(cat ")
                        .append(base).append("/scaling_cur_freq 2>/dev/null)\n");
                sb.append("echo ").append(policies()[i]).append(".related=$(cat ")
                        .append(base).append("/related_cpus 2>/dev/null)\n");
                sb.append("echo ").append(policies()[i]).append(".avail=$(cat ")
                        .append(base).append("/scaling_available_frequencies 2>/dev/null)\n");
                sb.append("echo ").append(policies()[i]).append(".governor=$(cat ")
                        .append(base).append("/scaling_governor 2>/dev/null)\n");
                sb.append("echo ").append(policies()[i]).append(".cpumax=$(cat ")
                        .append(base).append("/cpuinfo_max_freq 2>/dev/null)\n");
                sb.append("echo ").append(policies()[i]).append(".minmode=$(stat -c %a ")
                        .append(base).append("/scaling_min_freq 2>/dev/null)\n");
                sb.append("echo ").append(policies()[i]).append(".maxmode=$(stat -c %a ")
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
        for (int i = 0; i < policyCount(); i++) {
            sn.related[i] = direct.related[i];
            sn.avail[i] = direct.avail[i];
            sn.governors[i] = direct.governors[i];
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
                for (int i = 0; i < policyCount(); i++) {
                    if (!k.startsWith(policies()[i] + ".")) continue;
                    String field = k.substring(policies()[i].length() + 1);
                    Long n = parseLong(v);
                    switch (field) {
                        case "min": if (n != null) sn.vals[i][0] = n; break;
                        case "max": if (n != null) sn.vals[i][1] = n; break;
                        case "cur": if (n != null) sn.vals[i][2] = n; break;
                        case "cpumax": if (n != null) sn.cpuMax[i] = n; break;
                        case "related": sn.related[i] = v; break;
                        case "governor": sn.governors[i] = v; break;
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
        for (int i = 0; i < policyCount(); i++) {
            if (i > 0) sb.append(" / ");
            sb.append(vals[i][1] > 0
                    ? String.format(Locale.US, "%.2f GHz", vals[i][1] / 1_000_000.0)
                    : "no legible");
        }
        sb.append(" · GPU ").append(vals[3][1] > 0
                ? (vals[3][1] / 1_000_000) + " MHz" : "no legible");
        sb.append(" (mínimos ");
        for (int i = 0; i < policyCount(); i++) {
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
    public static int matchMode(long[][] vals) { return matchMode(vals, null); }
    public static int matchMode(long[][] vals, State st) {
        // Exact profile caps classify first, regardless of mins (QoS
        // votes) and regardless of recorded originals: corrupted
        // originals must never clamp the expected caps away from the
        // real readback (Performance 1785/2323/2476 + GPU 615 read
        // UNKNOWN when originals held prime max 2227).
        for (int m = 0; m < 3; m++) {
            boolean ok = vals[3][1] == modeGpu(m);
            long[] caps = modeCaps(m);
            for (int i = 0; i < policyCount() && ok; i++)
                if (vals[i][1] != caps[i]) ok = false;
            if (ok) return m;
        }
        // Baseline-clamped profiles (OP3/AYN intermediate baseline):
        // effective caps only lower from the captured baseline.
        for (int m = 0; m < 3; m++) {
            boolean ok = vals[3][1] == effectiveModeGpu(m, st);
            long[] caps = effectiveModeCaps(m, st);
            for (int i = 0; i < policyCount() && ok; i++) {
                if (vals[i][1] != caps[i]) ok = false;
                if (vals[i][0] > caps[i]) ok = false;
            }
            if (ok) return m;
        }
        return -1;
    }
    private static int exactAutoStep(long[][] vals) {
        for (int step = 0; step < AutoFps.LADDER_CAPS.length; step++) {
            boolean ok = vals[3][1] == AutoFps.LADDER_GPU[step];
            for (int i = 0; i < 3 && ok; i++)
                if (vals[i][1] != AutoFps.LADDER_CAPS[step][i]) ok = false;
            if (ok) return step;
        }
        return -1;
    }
    private static boolean snapshotModeLike(Snapshot sn) {
        long[] caps = new long[policyCount()];
        for (int i = 0; i < policyCount(); i++) caps[i] = sn.vals[i][1];
        return capsModeLike(caps, sn.vals[3][1]);
    }

    /** Stock caps exactly (prime 2956800 or boot cpuinfo_max 3187200). */
    private static boolean stockCaps(long[][] vals) {
        if (isOp3()) {
            return vals[0][1] == stockCaps()[0] && vals[1][1] == stockCaps()[1]
                    && vals[3][1] == stockGpu();
        }
        return vals[0][1] == stockCaps()[0]
                && vals[1][1] == stockCaps()[1]
                && (vals[2][1] == stockCaps()[2] || vals[2][1] == STOCK_PRIME_ALT)
                && vals[3][1] == stockGpu();
    }

    /**
     * Generic stock-like: caps at top available steps (prime may sit at
     * cpuinfo_max), GPU at top step, nothing looks like a ColdTune mode.
     * Mins/modes do not matter: AYN pinning and node permissions differ
     * before/after reboot and between AYN performance settings.
     */
    /** Coherent baseline-like (both chips): caps on real table steps
     *  at/below hardware stock, GPU on a real step, mins sane, related
     *  CPUs expected, and not a ColdTune mode. AYN may cap below
     *  cpuinfo max (OP3 tester policy0 2227200; Portal 2 tester
     *  policy3 2.71 GHz AYN intermediate cap, 2026-12-28) or another
     *  tuner may be present; either way current state is captured as
     *  the Stock restore baseline and ColdTune only lowers from it
     *  (effective caps/Auto clamp to the baseline), so there is no
     *  UNKNOWN lockout and Stock restores exactly what was found. */
    public static final String PORTAL_GPU_STEPS =
            "680000000 615000000 550000000 475000000 401000000 348000000 "
            + "295000000 220000000 124800000";
    private static boolean coherentBaselineLike(Snapshot sn) {
        if (!tuningSupported()) return false;
        // Exact Stock caps (incl. prime 3187200 boot variant) are Stock
        // by definition: unreadable/odd mins or tables must not reject.
        if (stockCaps(sn.vals)) return true;
        if (matchMode(sn.vals) >= 0 || snapshotModeLike(sn)) return false;
        // Custom caps (incl. Stock CPU + lowered GPU) are a mode,
        // never a Stock baseline to capture as originals.
        // Caps are authoritative. Unreadable mins/tables/related (post-
        // reboot 0660 nodes, PServer readback timeout under RAM pressure,
        // revival) must not turn coherent caps into UNKNOWN/Unregistered:
        // preflight still guards every write with full tables.
        if (sn.vals[3][1] <= 0 || sn.vals[3][1] > stockGpu()
                || !listContains(sn.gpuAvail != null ? sn.gpuAvail
                        : (isOp3() ? OP3_GPU_STEPS : PORTAL_GPU_STEPS),
                        sn.vals[3][1])) return false;
        for (int i = 0; i < policyCount(); i++) {
            long cap = sn.vals[i][1];
            long capLimit = stockCaps()[i];
            if (!isOp3() && i == 2) capLimit = STOCK_PRIME_ALT;
            long floor = floor(i);
            if (cap <= 0 || cap > capLimit
                    || (floor > 0 && floor != Long.MAX_VALUE && cap < floor)
                    || (sn.vals[i][0] > 0 && sn.vals[i][0] > cap)
                    || (sn.avail[i] != null && !capIsRealStep(i, sn.avail[i], cap)
                        && cap != STOCK_PRIME_ALT)) return false;
        }
        return true;
    }
    /** Recovery originals when exact mode caps are found but recorded
     *  originals were lost (kill mid-persist/update). Portal 2 hardware
     *  Stock is known exactly; OP3 baseline is not, so OP3 only gets
     *  mode classification, never invented Stock. */
    private static boolean recoverOriginalsForMode(State s, Snapshot sn) {
        if (isOp3() || (s.hasOriginals && originalsValid(s))) return false;
        for (int i = 0; i < policyCount(); i++) {
            s.originals[i * 2] = FLOORS[i];
            s.originals[i * 2 + 1] = STOCK_CAPS[i];
            s.originalModes[i * 2] = sn.modes[i * 2] >= 0 ? sn.modes[i * 2] : 0444;
            s.originalModes[i * 2 + 1] = sn.modes[i * 2 + 1] >= 0 ? sn.modes[i * 2 + 1] : 0444;
        }
        s.originals[6] = STOCK_GPU;
        s.hasOriginals = true;
        s.hasOriginalModes = true;
        return true;
    }
    private static boolean op3BaselineLike(Snapshot sn) {
        return coherentBaselineLike(sn);
    }
    private static boolean stockLike(Snapshot sn) {
        return coherentBaselineLike(sn);
    }

    /** Recover/refresh originals from exact Stock caps: caps recorded
     *  normalized (prime 2956800, never 3187200), mins from snapshot
     *  when sane else floors, modes kept/snapshot/0444. */
    private static boolean recoverStockOriginals(State s, Snapshot sn) {
        boolean changed = normalizePrimeOriginal(s) || !s.hasOriginals;
        for (int i = 0; i < policyCount(); i++) {
            long cap = stockCaps()[i];
            long min = sn.vals[i][0];
            if (min <= 0 || min > cap) {
                long f = floor(i);
                min = (f > 0 && f != Long.MAX_VALUE && f <= cap) ? f : cap;
            }
            if (s.originals[i * 2] != min || s.originals[i * 2 + 1] != cap) changed = true;
            s.originals[i * 2] = min;
            s.originals[i * 2 + 1] = cap;
        }
        if (s.originals[6] != stockGpu()) changed = true;
        s.originals[6] = stockGpu();
        s.hasOriginals = true;
        if (!s.hasOriginalModes) {
            for (int i = 0; i < policyCount() * 2; i++)
                s.originalModes[i] = sn.modes[i] >= 0 ? sn.modes[i] : 0444;
            s.hasOriginalModes = true;
            changed = true;
        }
        return changed;
    }

    /**
     * Refresh recorded original VALUES from a verified stock-like
     * snapshot (stale pre-reboot record self-heals). Recorded original
     * MODES are kept when they exist: refreshing them to post-reboot
     * 0660/0664 would make nodes unreadable again after a restore.
     * Only called with stock-like caps, never from a capped mode.
     */
    private static boolean refreshOriginalsFromStock(State s, Snapshot sn) {
        if (snapshotModeLike(sn)) return false;
        if (!isOp3() && !stockCaps(sn.vals)) return false;
        for (int i = 0; i < policyCount(); i++) {
            if (sn.vals[i][1] <= 0
                    || (sn.vals[i][0] > 0 && sn.vals[i][0] > sn.vals[i][1])) return false;
        }
        if (sn.vals[3][1] <= 0) return false;
        boolean changed = !s.hasOriginals;
        long[] fresh = {1, 1, 1, 1, 1, 1, sn.vals[3][1]};
        for (int i = 0; i < policyCount(); i++) {
            long f = floor(i);
            fresh[i * 2] = sn.vals[i][0] > 0 ? sn.vals[i][0]
                    : (f > 0 && f != Long.MAX_VALUE ? f : Math.min(384000L, sn.vals[i][1]));
            fresh[i * 2 + 1] = sn.vals[i][1];
        }
        // Boot prime may read cpuinfo_max 3187200 before AYN applies its
        // 2956800 cap; never record the higher value as Stock to restore.
        if (!isOp3() && fresh[5] == STOCK_PRIME_ALT) fresh[5] = STOCK_CAPS[2];
        for (int i = 0; i < policyCount(); i++)
            if (fresh[i * 2] > fresh[i * 2 + 1]) fresh[i * 2] = fresh[i * 2 + 1];
        for (int i = 0; i < 7; i++) if (s.originals[i] != fresh[i]) changed = true;
        System.arraycopy(fresh, 0, s.originals, 0, 7);
        s.hasOriginals = true;
        if (!s.hasOriginalModes) {
            boolean mok = true;
            for (int i = 0; i < policyCount() * 2; i++) if (sn.modes[i] < 0) mok = false;
            if (mok) {
                System.arraycopy(sn.modes, 0, s.originalModes, 0, policyCount() * 2);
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
        // Persisted Custom wins first (code126): Custom top tuple
        // is exact Stock CPU, and with GPU 680 its readback is
        // identical to Stock. The user's persisted Custom choice
        // is the only thing that tells them apart, so exact Custom
        // + persisted Custom stays Custom, never cleared to Stock.
        // Without persisted Custom, identical caps read as Stock.
        // Custom chosen by the user wins over a preset with the
        // same values: exact Custom caps + persisted Custom is
        // Custom, even if it equals Cold/Balanced/Performance.
        if (CUSTOM_ID.equals(s.activeModeId) && exactCustom(ctx, vals)) {
            boolean recovered = recoverOriginalsForMode(s, sn);
            if (recovered) {
                d.detail = "Recovered Stock originals after lost/corrupt state. "
                        + capsLine(vals);
                persistState(ctx, s);
            }
            d.kind = Detected.MODE;
            d.mode = MODE_CUSTOM;
            return d;
        }
        // Exact Stock caps first (Portal 2: 2.016/2.803/2.956-or-3.187
        // GHz + GPU 680): Stock regardless of mins, tables, or lost
        // originals. Prime 3187200 normalizes to 2956800 in originals.
        if (tuningSupported() && stockCaps(vals)) {
            d.kind = Detected.STOCK;
            d.mode = MODE_STOCK;
            if (true) { // known-Stock recovery is safe during apply/restore
                boolean changed = recoverStockOriginals(s, sn);
                if (!s.activeModeId.isEmpty()) {
                    d.rebootCleared = true;
                    d.detail = "La consola se reinició o AYN restableció los límites: estás en Stock.";
                    s.activeModeId = "";
                    changed = true;
                }
                if (changed) persistState(ctx, s);
            }
            return d;
        }
        int m = matchMode(vals, s);
        if (m >= 0) {
            // Exact mode caps are coherent by definition: never
            // UNKNOWN/Unregistered, even if originals were lost or
            // corrupted (mode-like tuple / GPU below Stock). Recover
            // known Portal Stock originals; OP3 classifies the mode
            // and logs caps without inventing a baseline. Recovery
            // only rewrites the recorded originals to known Stock;
            // it never writes caps, so it is safe during apply/restore.
            boolean recovered = recoverOriginalsForMode(s, sn);
            if (!s.hasOriginals && !recovered) {
                d.detail = "Mode caps found without recorded originals; "
                        + "classified by readback. " + capsLine(vals);
            } else if (recovered) {
                d.detail = "Recovered Stock originals after lost/corrupt state. "
                        + capsLine(vals);
            }
            d.kind = Detected.MODE;
            d.mode = m;
            if (recovered || !MODE_IDS[m].equals(s.activeModeId)) {
                s.activeModeId = MODE_IDS[m];
                persistState(ctx, s);
            }
            return d;
        }
        if (!isOp3() && exactAutoStep(vals) >= 0) {
            boolean recovered = recoverOriginalsForMode(s, sn);
            d.kind = Detected.MODE;
            d.mode = MODE_AUTO;
            if (recovered) d.detail = "Recovered Stock originals after lost/corrupt state. "
                    + capsLine(vals);
            if (recovered || !AUTO_ID.equals(s.activeModeId)) {
                s.activeModeId = AUTO_ID;
                persistState(ctx, s);
            }
            return d;
        }
        // Exact saved Custom caps classify as Custom (never as a
        // capturable Stock baseline), even if the persisted active
        // id was lost in a kill.
        if (customSaved(ctx) && exactCustom(ctx, vals)) {
            boolean recovered = recoverOriginalsForMode(s, sn);
            d.kind = Detected.MODE;
            d.mode = MODE_CUSTOM;
            if (recovered || !CUSTOM_ID.equals(s.activeModeId)) {
                s.activeModeId = CUSTOM_ID;
                persistState(ctx, s);
            }
            return d;
        }
        if (!s.hasOriginals && coherentBaselineLike(sn)) {
            d.kind = Detected.STOCK;
            d.mode = MODE_STOCK;
            d.detail = "Baseline captured from current limits (AYN may cap "
                    + "below hardware stock); Stock restores exactly these values. "
                    + capsLine(vals);
            if (!APPLY_IN_PROGRESS.get()) {
                s.activeModeId = "";
                if (!refreshOriginalsFromStock(s, sn) && !isOp3())
                    recoverOriginalsForMode(s, sn);
                persistState(ctx, s);
            }
            return d;
        }
        if (AUTO_ID.equals(s.activeModeId) && autoCapsSane(vals)) {
            if (recoverOriginalsForMode(s, sn)) persistState(ctx, s);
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
                else if (!isOp3() && recoverOriginalsForMode(s, sn)) changed = true;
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
        if (!tuningSupported()) {
            return "Tuning is disabled on this chip (" + soc + "). ColdTune tuning "
                    + "supports QCS8550 (Portal 2) and CQ8725S (Odin 3 Portal, beta). "
                    + "The panel, fan, LED and RAM tools still work.";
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
        for (int i = 0; i < policyCount(); i++) {
            String rel = sn.related[i] != null
                    ? sn.related[i].trim().replaceAll("\\s+", " ") : "";
            log.append(policies()[i]).append(" related_cpus=").append(rel).append('\n');
            if (!relatedExpected()[i].equals(rel) && !restore) {
                return "El cluster " + clusterNames()[i] + " no tiene los núcleos esperados ("
                        + relatedExpected()[i] + "); reporta: " + rel + ". No aplico nada.";
            }
            if (!restore) {
                if (!listContains(sn.avail[i], floor(i))) {
                    return "El piso de " + clusterNames()[i] + " no está en sus frecuencias disponibles.";
                }
                if (!capIsRealStep(i, sn.avail[i],
                        effectiveModeCaps(mode, loadState(ctx))[i])) {
                    return "El techo de " + MODE_NAMES[mode] + " para " + clusterNames()[i]
                            + " no está en sus frecuencias disponibles. No aplico nada.";
                }
            }
            long min = sn.vals[i][0];
            long max = sn.vals[i][1];
            long cpuMax = sn.cpuMax[i];
            log.append(policies()[i]).append(" min=").append(min).append(" max=").append(max)
                    .append(" cpuinfo_max=").append(cpuMax).append('\n');
            if (!restore && (min <= 0 || max <= 0 || cpuMax <= 0
                    || min > max || max > cpuMax)) {
                return "Valores actuales raros en " + clusterNames()[i] + " (mínimo " + min
                        + ", máximo " + max + "). No aplico nada.";
            }
        }
        long gpuMax = sn.vals[3][1];
        log.append("GPU max_gpuclk=").append(gpuMax).append(" pasos=").append(sn.gpuAvail).append('\n');
        if (!restore && (gpuMax <= 0 || !listContains(sn.gpuAvail, gpuMax))) {
            return "La GPU no reporta escalones válidos (máximo actual: " + gpuMax + ").";
        }
        if (mode < 3 && !listContains(sn.gpuAvail, effectiveModeGpu(mode, loadState(ctx)))) {
            return "El techo de GPU de " + MODE_NAMES[mode]
                    + " no está en los escalones de la GPU. No aplico nada.";
        }
        return null;
    }

    /** Capture originals from current (stock-like) snapshot. Null = OK.
     *  Recorded original modes are kept when present (see refresh). */
    public static String captureOriginalsInto(Context ctx, State s, StringBuilder log) {
        Snapshot sn = readSnapshot(ctx);
        // Portal code114: AYN intermediate caps (e.g. 1555/1651/1248,
        // GPU 680) are coherent baseline-like but are NOT Stock.
        // Keep valid known-Stock originals, or recover them; never
        // capture intermediate caps as originals to clamp against.
        if (!isOp3() && !stockCaps(sn.vals)) {
            if (s.hasOriginals && originalsValid(s) && s.hasOriginalModes) {
                if (log != null) log.append(
                        "kept known Stock originals; intermediate caps "
                        + capsLine(sn.vals) + " not captured\n");
                return null;
            }
            if (recoverOriginalsForMode(s, sn)) {
                if (log != null) log.append(
                        "recovered known Stock originals; intermediate caps "
                        + capsLine(sn.vals) + " not captured\n");
                return null;
            }
            return "Current limits are not exact Stock; not capturing "
                    + "them as originals. " + capsLine(sn.vals);
        }
        // Never capture a ColdTune mode/Auto profile as Stock
        // originals, whatever the caller believed the state was.
        if (snapshotModeLike(sn) || matchMode(sn.vals) >= 0
                || (!isOp3() && sn.vals[3][1] != STOCK_GPU)) {
            if (!isOp3() && recoverOriginalsForMode(s, sn)) {
                if (log != null) log.append(
                        "originales recuperados de Stock conocido; no se capturó el modo activo\n");
                return null;
            }
            return "Los límites actuales parecen un modo de ColdTune, no Stock; "
                    + "no los capturo como originales.";
        }
        long[] orig = {1, 1, 1, 1, 1, 1, 1};
        int[] omodes = {0444, 0444, 0444, 0444, 0444, 0444};
        for (int i = 0; i < policyCount(); i++) {
            long min = sn.vals[i][0];
            long max = sn.vals[i][1];
            long cpuMax = sn.cpuMax[i];
            if (min <= 0 || max <= 0 || cpuMax <= 0 || min > max || max > cpuMax) {
                return "No pude capturar los valores originales seguros de "
                        + clusterNames()[i] + ".";
            }
            orig[i * 2] = min;
            orig[i * 2 + 1] = max;
            omodes[i * 2] = s.hasOriginalModes ? s.originalModes[i * 2] : sn.modes[i * 2];
            omodes[i * 2 + 1] = s.hasOriginalModes ? s.originalModes[i * 2 + 1] : sn.modes[i * 2 + 1];
            if (omodes[i * 2] < 0 || omodes[i * 2 + 1] < 0) {
                return "No pude leer los permisos originales de " + clusterNames()[i]
                        + ". No aplico nada.";
            }
        }
        long gpuMax = sn.vals[3][1];
        if (gpuMax <= 0 || !listContains(sn.gpuAvail, gpuMax)) {
            return "No pude capturar el máximo original de la GPU.";
        }
        orig[6] = gpuMax;
        if (!isOp3() && orig[5] == STOCK_PRIME_ALT) orig[5] = STOCK_CAPS[2];
        for (int i = 0; i < policyCount(); i++)
            if (orig[i * 2] > orig[i * 2 + 1]) orig[i * 2] = orig[i * 2 + 1];
        System.arraycopy(orig, 0, s.originals, 0, 7);
        System.arraycopy(omodes, 0, s.originalModes, 0, 6);
        s.hasOriginals = true;
        s.hasOriginalModes = true;
        if (log != null) {
            log.append("originales capturados:");
            for (int i = 0; i < policyCount(); i++)
                log.append(' ').append(policies()[i]).append(" min=").append(orig[i*2])
                        .append(" max=").append(orig[i*2+1]).append(" |");
            log.append(" GPU max=").append(orig[6]).append('\n');
            log.append("permisos originales:");
            for (int i = 0; i < policyCount(); i++)
                log.append(' ').append(policies()[i]).append(" min=")
                        .append(octal(omodes[i*2])).append(" max=")
                        .append(octal(omodes[i*2+1])).append(" |");
            log.append('\n');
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
        sb.append("log \"APPLY ").append(MODE_NAMES[mode]).append(" start id=$(id)\"\n");
        // Floors first (unpin AYN min=max), then caps, then GPU (no chmod).
        for (int i = 0; i < policyCount(); i++) {
            sb.append(cpuWrite(cpuBase, policies()[i], "scaling_min_freq", floor(i),
                    s.originalModes[i * 2], s.originalModes[i * 2] & ~0222,
                    "apply-min-" + policies()[i]));
        }
        for (int i = 0; i < policyCount(); i++) {
            sb.append(cpuWrite(cpuBase, policies()[i], "scaling_max_freq",
                    effectiveModeCaps(mode, s)[i],
                    s.originalModes[i * 2 + 1], s.originalModes[i * 2 + 1] & ~0222,
                    "apply-max-" + policies()[i]));
        }
        sb.append("write_plain ").append(gpuNode).append(' ')
                .append(effectiveModeGpu(mode, s)).append(" apply-gpu\n");
        sb.append("log \"APPLY ").append(MODE_NAMES[mode]).append(" done\"\n");
        return sb.toString();
    }

    public static String buildRestoreScript(String dirPath, String cpuBase, String gpuNode,
                                            State s) {
        normalizePrimeOriginal(s); // restore writes 2956800, never 3187200
        StringBuilder sb = new StringBuilder(scriptHeader(dirPath));
        sb.append("log \"RESTORE stock start id=$(id)\"\n");
        // Restore order: max first, then min, GPU last; exact original modes.
        for (int i = 0; i < policyCount(); i++) {
            sb.append(cpuWrite(cpuBase, policies()[i], "scaling_max_freq", s.originals[i * 2 + 1],
                    s.originalModes[i * 2 + 1], s.originalModes[i * 2 + 1],
                    "restore-max-" + policies()[i]));
        }
        for (int i = 0; i < policyCount(); i++) {
            sb.append(cpuWrite(cpuBase, policies()[i], "scaling_min_freq", s.originals[i * 2],
                    s.originalModes[i * 2], s.originalModes[i * 2],
                    "restore-min-" + policies()[i]));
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
    public static String appliedMismatch(int mode, State st, long[][] vals, int[] modes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < policyCount(); i++) {
            if (vals[i][1] != effectiveModeCaps(mode, st)[i]) {
                sb.append(policies()[i]).append(" max=").append(vals[i][1])
                        .append(" (techo esperado ").append(effectiveModeCaps(mode, st)[i]).append(") ");
            }
            if (vals[i][0] <= 0 || vals[i][0] > effectiveModeCaps(mode, st)[i]) {
                sb.append(policies()[i]).append(" min efectivo=").append(vals[i][0])
                        .append(" (debe ser <= techo ").append(effectiveModeCaps(mode, st)[i]).append(") ");
            }
            if (modes[i * 2] < 0 || (modes[i * 2] & 0222) != 0) {
                sb.append(policies()[i]).append(" min sin protección (modo ")
                        .append(octal(modes[i * 2])).append(") ");
            }
            if (modes[i * 2 + 1] < 0 || (modes[i * 2 + 1] & 0222) != 0) {
                sb.append(policies()[i]).append(" max sin protección (modo ")
                        .append(octal(modes[i * 2 + 1])).append(") ");
            }
        }
        if (vals[3][1] != effectiveModeGpu(mode, st)) {
            sb.append("GPU max=").append(vals[3][1])
                    .append(" (esperado ").append(effectiveModeGpu(mode, st)).append(") ");
        }
        return sb.toString().trim();
    }

    /** "" = Stock restored exactly (values + original modes). */
    public static String restoreMismatch(State s, long[][] vals, int[] modes) {
        normalizePrimeOriginal(s);
        if (!s.hasOriginals) return "sin originales capturados";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < policyCount(); i++) {
            if (vals[i][0] != s.originals[i * 2]) {
                sb.append(policies()[i]).append(" min=").append(vals[i][0])
                        .append(" (original ").append(s.originals[i * 2]).append(") ");
            }
            boolean primeAlt = !isOp3() && i == 2
                    && s.originals[i * 2 + 1] == STOCK_CAPS[2]
                    && vals[i][1] == STOCK_PRIME_ALT;
            if (vals[i][1] != s.originals[i * 2 + 1] && !primeAlt) {
                sb.append(policies()[i]).append(" max=").append(vals[i][1])
                        .append(" (original ").append(s.originals[i * 2 + 1]).append(") ");
            }
        }
        if (vals[3][1] != s.originals[6]) {
            sb.append("GPU max=").append(vals[3][1])
                    .append(" (original ").append(s.originals[6]).append(") ");
        }
        if (s.hasOriginalModes) {
            for (int i = 0; i < policyCount() * 2; i++) {
                if (modes[i] != s.originalModes[i]) {
                    sb.append(policies()[i / 2]).append(i % 2 == 0 ? " min" : " max")
                            .append(" modo=").append(octal(modes[i]))
                            .append(" (original ").append(octal(s.originalModes[i])).append(") ");
                }
            }
        }
        return sb.toString().trim();
    }

    private static String sampleLine(String tag, long[][] vals, int[] modes) {
        StringBuilder line = new StringBuilder(tag);
        for (int i = 0; i < policyCount(); i++) {
            line.append(" | ").append(policies()[i])
                    .append(" min=").append(vals[i][0])
                    .append(" cur=").append(vals[i][2])
                    .append(" max=").append(vals[i][1])
                    .append(" modos=").append(octal(modes[i * 2]))
                    .append('/').append(octal(modes[i * 2 + 1]));
        }
        line.append(" | GPU clk=").append(vals[3][0]).append(" max=").append(vals[3][1]);
        // code115 probe: direct-only devfreq/pwrlevel on apply samples
        line.append(" devfreqCur=").append(probeVal(KGSL_DIR + "/devfreq/cur_freq"))
            .append(" devfreqMin=").append(probeVal(KGSL_DIR + "/devfreq/min_freq"))
            .append(" devfreqMax=").append(probeVal(KGSL_DIR + "/devfreq/max_freq"))
            .append(" minPwrlevel=").append(probeVal(KGSL_DIR + "/min_pwrlevel"))
            .append(" maxPwrlevel=").append(probeVal(KGSL_DIR + "/max_pwrlevel"));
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
            // Desired mode wins (Kenjiro, 2026-12-28 20:10): caps
            // changed while ColdTune was dead (AYN reset/intermediate
            // caps) must not lock the user out of the mode they set.
            // Applying known table caps is safe when originals are
            // valid, or recoverable known Portal Stock; preflight
            // still validates every cap against live tables. Only
            // OP3 with no valid baseline still refuses, because its
            // Stock baseline must never be invented.
            Snapshot sn = readSnapshot(ctx);
            boolean recovered = recoverOriginalsForMode(s, sn);
            if (recovered) persistState(ctx, s);
            if (!s.hasOriginals || !originalsValid(s) || !s.hasOriginalModes) {
                sink.log("Aplicar rechazado: estado desconocido sin originales válidos. " + d.detail);
                return new Result(false, d.detail);
            }
            sink.log("Desired mode wins: unknown caps (" + d.detail
                    + ") do not block applying " + MODE_NAMES[mode]
                    + "; originals kept"
                    + (recovered ? " (recovered known Stock originals)" : "")
                    + ".");
            // Fall through as a mode switch: originals kept below.
            d.kind = Detected.MODE;
            d.mode = mode;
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
            sink.log("Cambio de modo desde " + modeNameForIndex(d.mode) + " a " + MODE_NAMES[mode]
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
                x -> appliedMismatch(mode, s, x.vals, x.modes));
        sink.log(sampleLine("muestra verificada en " + pr.elapsedMs + " ms",
                pr.sn.vals, pr.sn.modes));
        String mismatch = pr.mismatch;
        if (mismatch.isEmpty()) {
            s.activeModeId = MODE_IDS[mode];
            persistState(ctx, s);
            sink.log("VEREDICTO: " + MODE_NAMES[mode] + " aplicado y verificado.");
            unstickPwrlevelIfPinned(ctx, "apply-" + MODE_IDS[mode], true, sink);
            scheduleRepinCheck(ctx, generation, effectiveModeCaps(mode, s), effectiveModeGpu(mode, s),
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
        for (int i = 0; i < policyCount(); i++) {
            if (vals[i][1] < floor(i) || vals[i][1] > stockCaps()[i]) return false;
            if (vals[i][0] > vals[i][1]) return false;
        }
        return vals[3][1] > 0 && vals[3][1] <= stockGpu();
    }

    public static String buildApplyCapsScript(String dirPath, String cpuBase,
                                              String gpuNode, long[] caps,
                                              long gpu, String label, State s) {
        StringBuilder sb = new StringBuilder(scriptHeader(dirPath));
        sb.append("log \"APPLY ").append(label).append(" start id=$(id)\"\n");
        for (int i = 0; i < policyCount(); i++) {
            sb.append(cpuWrite(cpuBase, policies()[i], "scaling_min_freq", floor(i),
                    s.originalModes[i * 2], s.originalModes[i * 2] & ~0222,
                    "apply-min-" + policies()[i]));
        }
        for (int i = 0; i < policyCount(); i++) {
            sb.append(cpuWrite(cpuBase, policies()[i], "scaling_max_freq", caps[i],
                    s.originalModes[i * 2 + 1], s.originalModes[i * 2 + 1] & ~0222,
                    "apply-max-" + policies()[i]));
        }
        sb.append("write_plain ").append(gpuNode).append(' ')
                .append(gpu).append(" apply-gpu\n");
        sb.append("log \"APPLY ").append(label).append(" done\"\n");
        return sb.toString();
    }

    private static String capsMismatch(long[] caps, long gpu,
                                       long[][] vals, int[] modes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < policyCount(); i++) {
            if (vals[i][1] != caps[i]) sb.append(policies()[i]).append(" max=")
                    .append(vals[i][1]).append(" (expected ").append(caps[i]).append(") ");
            if (vals[i][0] <= 0 || vals[i][0] > caps[i]) sb.append(policies()[i])
                    .append(" min=").append(vals[i][0]).append(" ");
            if (modes[i * 2] < 0 || (modes[i * 2] & 0222) != 0
                    || modes[i * 2 + 1] < 0 || (modes[i * 2 + 1] & 0222) != 0)
                sb.append(policies()[i]).append(" unprotected ");
        }
        if (vals[3][1] != gpu) sb.append("GPU max=").append(vals[3][1])
                .append(" (expected ").append(gpu).append(") ");
        return sb.toString().trim();
    }

    /**
     * Apply one Auto ladder step. Hard safety: every CPU cap must be a
     * real available frequency (or the proven Portal Stock original,
     * code126) at/below Stock and at/above the floor;
     * GPU must be a real step at/below 680 MHz. Never overclocks.
     * Originals captured only from Stock, never recaptured mid-Auto.
     * Verified by polled exact readback; on failure the caller falls
     * back to Balanced and logs.
     */
    public static Result applyCaps(Context ctx, long[] caps, long gpu,
                                   String label, LogSink sink) {
        return applyCapsAs(ctx, caps, gpu, label, AUTO_ID, sink);
    }

    /** Apply the saved Custom profile through the same verified
     *  caps path as Auto steps, recorded as Custom. */
    public static Result applyCustom(Context ctx, LogSink sink) {
        long[] caps = customCaps(ctx);
        long gpu = customGpu(ctx);
        sink.log("Custom apply: " + customSummary(ctx));
        return applyCapsAs(ctx, caps, gpu, "Custom", CUSTOM_ID, sink);
    }

    private static Result applyCapsAs(Context ctx, long[] caps, long gpu,
                                      String label, String activeId,
                                      LogSink sink) {
        long start = System.nanoTime();
        long generation = APPLY_GENERATION.incrementAndGet();
        APPLY_IN_PROGRESS.set(true);
        try {
            Result r = applyCapsInternal(ctx, caps, gpu, label, activeId,
                    generation, sink);
            logDuration(sink, label, start, r.success);
            return r;
        } finally {
            APPLY_IN_PROGRESS.set(false);
        }
    }

    private static Result applyCapsInternal(Context ctx, long[] caps, long gpu,
                                            String label, String activeId,
                                            long generation,
                                            LogSink sink) {
        {
            for (int i = 0; i < policyCount(); i++) {
                if (caps[i] < floor(i) || caps[i] > stockCaps()[i])
                    return new Result(false, label + " refused: cap out of safe range.");
            }
            if (gpu <= 0 || gpu > stockGpu())
                return new Result(false, label + " refused: GPU above Stock.");
            State s = loadState(ctx);
            Detection d = detect(ctx, s);
            if (d.kind == Detected.UNREGISTERED) {
                sink.log(label + " rejected: " + d.detail);
                return new Result(false, d.detail);
            }
            if (d.kind == Detected.UNKNOWN) {
                // Desired mode wins (same as applyMode): unknown
                // caps after a kill/AYN reset must not lock out
                // Custom/Auto reapply when originals are valid or
                // recoverable known Portal Stock. Preflight still
                // validates every cap against live tables.
                Snapshot sn0 = readSnapshot(ctx);
                boolean recovered = recoverOriginalsForMode(s, sn0);
                if (recovered) persistState(ctx, s);
                if (!s.hasOriginals || !originalsValid(s)
                        || !s.hasOriginalModes) {
                    sink.log(label + " rejected: unknown caps without "
                            + "valid originals. " + d.detail);
                    return new Result(false, d.detail);
                }
                sink.log("Desired mode wins: unknown caps do not block "
                        + label + "; originals kept.");
                d.kind = Detected.MODE;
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
                return new Result(false, label + " refused: originals missing.");
            }
            // OP3 only: never raise above the captured baseline.
            // Portal code114 applies the exact requested caps and
            // verifies those exact caps; a silent clamp to AYN
            // intermediate originals verified caps detection then
            // read as Stock, looping desired-mode reapply.
            caps = caps.clone();
            if (isOp3()) {
                for (int i = 0; i < policyCount(); i++)
                    caps[i] = Math.min(caps[i], s.originals[i * 2 + 1]);
                gpu = Math.min(gpu, s.originals[6]);
            } else {
                sink.log(label + " exact caps requested cpuKhz="
                        + Arrays.toString(caps) + " gpuHz=" + gpu
                        + " (no baseline clamp on Portal)");
            }
            final long[] stepCaps = caps;
            final long stepGpu = gpu;
            File dir = filesDir(ctx);
            if (dir == null) return new Result(false, "No files folder for scripts.");
            boolean wrote = writeTextFile(new File(dir, "apply.sh"),
                    buildApplyCapsScript(dir.getAbsolutePath(), CPUFREQ_DIR,
                            GPU_NODE, stepCaps, stepGpu, label, s), sink)
                    & writeTextFile(new File(dir, "restore.sh"),
                    buildRestoreScript(dir.getAbsolutePath(), CPUFREQ_DIR, GPU_NODE, s), sink);
            if (!wrote) return new Result(false, "Could not write " + label + " scripts.");
            transactPServer("sh " + dir.getAbsolutePath() + "/apply.sh", sink);
            PollResult pr = pollVerify(ctx, 2000,
                    x -> capsMismatch(stepCaps, stepGpu, x.vals, x.modes));
            sink.log(sampleLine("muestra " + label + " verificada en "
                    + pr.elapsedMs + " ms", pr.sn.vals, pr.sn.modes));
            String mismatch = pr.mismatch;
            if (mismatch.isEmpty()) {
                s.activeModeId = activeId;
                persistState(ctx, s);
                sink.log("VEREDICTO: " + label + " aplicado y verificado.");
                unstickPwrlevelIfPinned(ctx, "apply-" + label, true, sink);
                scheduleRepinCheck(ctx, generation, stepCaps, stepGpu, label,
                        activeId, sink);
                return new Result(true, label + " active and verified.");
            }
            sink.log(label + " readback mismatch: " + mismatch);
            if (CUSTOM_ID.equals(activeId)) {
                // Custom safety: a failed Custom apply never leaves
                // partial caps. Restore Stock verified, same as a
                // failed preset apply.
                sink.log("Custom apply failed; restoring Stock so no "
                        + "partial Custom caps remain.");
                transactPServer("sh " + dir.getAbsolutePath()
                        + "/restore.sh", sink);
                PollResult rr = pollVerify(ctx, 2500,
                        x -> restoreMismatch(s, x.vals, x.modes));
                if (rr.mismatch.isEmpty()) {
                    s.activeModeId = "";
                    persistState(ctx, s);
                    ModeController.recordVerifiedMode(ctx, MODE_STOCK);
                    sink.log("VEREDICTO: Custom failed; Stock restored "
                            + "and verified.");
                    return new Result(false, "Custom could not be applied ("
                            + mismatch + "). Stock was restored and verified.");
                }
                sink.log("Custom failure restore not verified: "
                        + rr.mismatch);
                return new Result(false, "Custom could not be applied ("
                        + mismatch + ") and Stock restore was not verified ("
                        + rr.mismatch + "). Tap Restore Stock.");
            }
            return new Result(false, label + " not verified (" + mismatch + ").");
        }
    }

    private static String preflightCaps(Context ctx, long[] caps, long gpu,
                                        StringBuilder log) {
        String soc = getProp("ro.soc.model");
        log.append("ro.soc.model=").append(soc).append('\n');
        if (!tuningSupported()) return "Tuning disabled on this chip (" + soc + "). Panel, fan, LED and RAM still work.";
        boolean alive = pServerAlive();
        log.append("PServer vivo=").append(alive).append('\n');
        if (!alive) return "PServer unavailable.";
        int batt = batteryPercent(ctx);
        log.append("bateria=").append(batt).append("%\n");
        if (batt >= 0 && batt < 15) return "Battery too low (" + batt + "%).";
        Snapshot sn = readSnapshot(ctx);
        log.append(capsLine(sn.vals)).append('\n');
        for (int i = 0; i < policyCount(); i++) {
            String rel = sn.related[i] != null
                    ? sn.related[i].trim().replaceAll("\\s+", " ") : "";
            if (!relatedExpected()[i].equals(rel))
                return "Unexpected cores in " + clusterNames()[i] + ": " + rel;
            if (!listContains(sn.avail[i], floor(i)))
                return "Floor missing for " + clusterNames()[i] + ".";
            if (!capIsRealStep(i, sn.avail[i], caps[i]))
                return "Cap " + caps[i] + " is not an available frequency for "
                        + clusterNames()[i] + ". Nothing applied.";
            long min = sn.vals[i][0], max = sn.vals[i][1];
            if (min <= 0 || max <= 0 || min > max)
                return "Unexpected current values in " + clusterNames()[i] + ".";
        }
        if (!listContains(sn.gpuAvail, gpu))
            return "GPU " + gpu + " is not a GPU step. Nothing applied.";
        return null;
    }

    /** Portal Stock drift detail, or null when exact Stock / OP3 /
     *  unreadable. Desired-Stock boot fix (code114): AYN may boot
     *  max_gpuclk=615 with Stock CPU caps; detection called that
     *  Stock and wrote nothing. Live gpuclk is not drift. */
    public static String stockDriftDetail(Context ctx) {
        if (isOp3() || !tuningSupported()) return null;
        Snapshot sn = readSnapshotFresh(ctx);
        for (int i = 0; i < 3; i++)
            if (sn.vals[i][1] <= 0) return null;
        if (sn.vals[3][1] <= 0 || stockCaps(sn.vals)) return null;
        return "caps=" + capsLine(sn.vals)
                + " gpuClk=" + sn.vals[3][0] + " gpuMax=" + sn.vals[3][1]
                + " expectedCpuKhz=" + Arrays.toString(STOCK_CAPS)
                + " expectedGpuHz=" + STOCK_GPU;
    }

    /** Make recorded originals true Portal Stock (table CPU + GPU
     *  680) before a Stock restore, keeping sane mins/modes. Old
     *  intermediate originals (1555/1651/1248) must never be the
     *  restore target. Returns false only on OP3. */
    public static boolean prepareTrueStockOriginals(Context ctx) {
        if (isOp3()) return false;
        State s = loadState(ctx);
        Snapshot sn = readSnapshot(ctx);
        boolean changed = false;
        for (int i = 0; i < 3; i++) {
            if (s.originals[i * 2 + 1] != STOCK_CAPS[i]) changed = true;
            s.originals[i * 2 + 1] = STOCK_CAPS[i];
            long min = s.originals[i * 2];
            if (min <= 0 || min > STOCK_CAPS[i]) {
                min = sn.vals[i][0];
                if (min <= 0 || min > STOCK_CAPS[i]) min = FLOORS[i];
                s.originals[i * 2] = min;
                changed = true;
            }
            for (int k = 0; k < 2; k++) {
                if (s.originalModes[i * 2 + k] < 0
                        || s.originalModes[i * 2 + k] > 0777) {
                    s.originalModes[i * 2 + k] =
                            sn.modes[i * 2 + k] >= 0
                                    ? sn.modes[i * 2 + k] : 0444;
                    changed = true;
                }
            }
        }
        if (s.originals[6] != STOCK_GPU) changed = true;
        s.originals[6] = STOCK_GPU;
        s.hasOriginals = true;
        s.hasOriginalModes = true;
        if (changed) persistState(ctx, s);
        return true;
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
            Detection d = detect(ctx, s);
            s = loadState(ctx);
            if (s.hasOriginals && s.hasOriginalModes) {
                sink.log("Originals recovered/captured during detection ("
                        + d.kind + "); restoring Stock from them.");
            } else {
            String msg = "No hay originales registrados para restaurar. Reinicia la consola "
                    + "para volver a Stock y abre ColdTune de nuevo.";
            sink.log("Restaurar rechazado: " + msg);
            return new Result(false, msg);
            }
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
        final State restoreState = s;
        PollResult pr = pollVerify(ctx, 5000,
                x -> restoreMismatch(restoreState, x.vals, x.modes));
        sink.log(sampleLine("muestra Stock verificada en " + pr.elapsedMs
                + " ms", pr.sn.vals, pr.sn.modes));
        String rm = pr.mismatch;
        if (rm.isEmpty()) {
            s.activeModeId = "";
            persistState(ctx, s);
            sink.log("VEREDICTO: restauración verificada (valores y permisos): Stock restaurado.");
            unstickPwrlevelIfPinned(ctx, "restore-stock", true, sink);
            return new Result(true, "Stock restaurado y verificado: valores y permisos "
                    + "originales de AYN.");
        }
        sink.log("VEREDICTO: restauración no verificada: " + rm);
        return new Result(false, "La restauración no se verificó completa (" + rm
                + "). Toca Restaurar Stock otra vez y copia el reporte.");
    }

    // ---------- report ----------

    /** Own footprint for survival reports: PSS/RSS/oom_score_adj,
     *  no new permissions (own process only). -1 = unreadable. */
    private static String ownProcessLine(Context ctx) {
        long pssKb = -1, rssKb = -1;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                android.os.Debug.MemoryInfo[] infos =
                        am.getProcessMemoryInfo(
                                new int[]{android.os.Process.myPid()});
                if (infos != null && infos.length > 0 && infos[0] != null) {
                    pssKb = infos[0].getTotalPss();
                }
            }
        } catch (Exception ignored) { }
        try {
            String status = readFile("/proc/self/status").value;
            if (status != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("VmRSS:\\s*(\\d+)").matcher(status);
                if (m.find()) rssKb = Long.parseLong(m.group(1));
            }
        } catch (Exception ignored) { }
        String oomVal = readFile("/proc/self/oom_score_adj").value;
        String oom = oomVal == null ? "" : oomVal.trim();
        return "pid=" + android.os.Process.myPid()
                + " pssKb=" + pssKb + " rssKb=" + rssKb
                + " oomScoreAdj=" + (oom.isEmpty() ? "unreadable" : oom);
    }

    private static final AtomicBoolean crashCaptureInstalled =
            new AtomicBoolean(false);

    /** Persist any uncaught crash so the next log proves crash vs
     *  LMK kill (2026-12-29 force-close log had neither). */
    static void installCrashCapture(Context ctx) {
        if (!crashCaptureInstalled.compareAndSet(false, true)) return;
        final Context app = ctx.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, err) -> {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                err.printStackTrace(new java.io.PrintWriter(sw));
                String trace = sw.toString();
                if (trace.length() > 6000) trace = trace.substring(0, 6000);
                prefs(app).edit()
                        .putString("lastCrash", System.currentTimeMillis()
                                + " thread=" + thread.getName() + "\n" + trace)
                        .commit();
            } catch (Exception ignored) { }
            if (prev != null) prev.uncaughtException(thread, err);
        });
    }

    /** Last process exits from Android itself: LOW_MEMORY vs CRASH
     *  vs SIGNALED, straight into every report. */
    private static String exitReasonsSection(Context ctx, String ts) {
        StringBuilder sb = new StringBuilder();
        sb.append(LogFmt.section("PROCESS EXITS"));
        try {
            ActivityManager am = (ActivityManager)
                    ctx.getSystemService(Context.ACTIVITY_SERVICE);
            java.util.List<ApplicationExitInfo> exits = am == null ? null
                    : am.getHistoricalProcessExitReasons(
                            ctx.getPackageName(), 0, 3);
            if (exits == null || exits.isEmpty()) {
                sb.append(ts).append(" I/Exit: none recorded\n");
            } else {
                for (ApplicationExitInfo e : exits) {
                    sb.append(ts).append(" I/Exit: reason=")
                            .append(e.getReason())
                            .append(" status=").append(e.getStatus())
                            .append(" ageS=").append((System
                                    .currentTimeMillis()
                                    - e.getTimestamp()) / 1000)
                            .append(" pssKb=").append(e.getPss())
                            .append(" rssKb=").append(e.getRss())
                            .append(" desc=").append(e.getDescription())
                            .append("\n");
                }
            }
        } catch (Exception e) {
            sb.append(ts).append(" I/Exit: unavailable ")
                    .append(e.getClass().getSimpleName()).append("\n");
        }
        String crash = prefs(ctx).getString("lastCrash", "");
        if (crash != null && !crash.isEmpty()) {
            sb.append(ts).append(" E/Crash: lastCrash=").append(crash)
                    .append("\n");
        }
        return sb.toString();
    }


    // ---------- code115 GPU probe (Stage 1, read-only) ----------
    // GPU stuck at 124.8 MHz under 99% busy with a verified 348 cap:
    // distinguish second ceiling (devfreq/max_freq) vs pwrlevel clamp
    // vs stuck governor. NO new GPU writes anywhere in this probe.
    private static String probeVal(String path) {
        ReadResult r = readFile(path);
        return r.ok() && !r.value.isEmpty() ? r.value : "unreadable";
    }

    // ---------- code116/117 pwrlevel unstick (test) ----------
    // code117: code116 writes were permission denied (log 181011,
    // 4 triggers, mode_after=444, still 8/8 clk 124.8, Balanced cap
    // 550, temp 49-52C). pwrlevel nodes are 0444 like the CPU cap
    // nodes, so use the same proven mechanism: chmod 644, write,
    // chmod 444 protect, 444 restored even on failure.
    // Evidence 2026-12-31 log 180231: Stock cap 680, clk 124.8,
    // min_pwrlevel=8 max_pwrlevel=8 default=7, governor
    // msm-adreno-tz, busy 29%, temp 65C. KGSL pwrlevels are inverted:
    // level 0 = fastest step (680), higher = slower, lowest level
    // (steps-1 = 8 on Portal) = idle 124.8. Both pinned at 8 forces
    // the idle level regardless of max_gpuclk cap or load, and Stock
    // restore did not clear it (restart did). ColdTune never wrote
    // pwrlevel before code116; AYN thermal/GMU is the suspected setter.
    // Unstick ONLY that exact pinned-idle state, Portal only, only
    // below 75C so a real thermal clamp is never fought. Never write
    // any other pwrlevel values. OP3 unchanged (unprobed levels).
    // code118 research correction: KGSL kernel _adjust_pwrlevel
    // bounds the allowed range as [max_pwrlevel, min_pwrlevel]
    // (max = fastest bound, min = slowest bound; level 0 fastest),
    // so the normal full range is max=0/min=8. code116/117 wrote
    // the crossed range min=0/max=8 and the kernel ignored it:
    // log 181455 shows chmod writes rc=0 yet readback stays
    // min=8/max=8, clk 124.8, cap 680, busy 94%, temp ~51C.
    // code119 writes ONLY max_pwrlevel=0, keeping min=lowest,
    // and drops the code118 devfreq kick. devfreq/probe diagnostics
    // in the Save log stay read-only.
    private static final AtomicBoolean PWRLEVEL_UNSTICKING =
            new AtomicBoolean(false);
    private static volatile long lastPwrlevelUnstickMs;
    private static volatile int pwrlevelUnstickCount;
    private static final long PWRLEVEL_COOLDOWN_MS = 60_000;
    private static final double PWRLEVEL_THERMAL_GATE_C = 75.0;

    private static Integer probeInt(String path) {
        String v = probeVal(path);
        try { return Integer.valueOf(v.trim()); }
        catch (Exception e) { return null; }
    }

    /** Sync unstick; call off main thread. force=true on apply/restore
     *  (every apply may unstick, count logged); panel/resume/boot
     *  triggers use the 60 s cooldown. Returns true if verified
     *  max=0/min=lowest after the write. */
    public static boolean unstickPwrlevelIfPinned(Context ctx,
            String reason, boolean force, LogSink sink) {
        if (ctx == null || isOp3() || !tuningSupported()) return false;
        Integer min = probeInt(KGSL_DIR + "/min_pwrlevel");
        Integer max = probeInt(KGSL_DIR + "/max_pwrlevel");
        if (min == null || max == null) return false;
        String avail = probeVal(KGSL_DIR + "/gpu_available_frequencies");
        int steps = "unreadable".equals(avail) ? 0
                : avail.trim().split("\\s+").length;
        int lowest = steps - 1;
        if (lowest < 1 || min != lowest || max != lowest) return false;
        double temp = Thermal.cpuCelsius(ctx);
        if (temp < 0 || temp >= PWRLEVEL_THERMAL_GATE_C) {
            if (sink != null) sink.log("Pwrlevel unstick skipped ("
                    + reason + "): pinned min=" + min + " max=" + max
                    + " lowest=" + lowest + " tempC="
                    + (temp < 0 ? "unreadable" : temp)
                    + " thermal gate <" + PWRLEVEL_THERMAL_GATE_C
                    + "C not proven; not fighting a possible thermal"
                    + " clamp.");
            return false;
        }
        long now = System.currentTimeMillis();
        if (!force && now - lastPwrlevelUnstickMs
                < PWRLEVEL_COOLDOWN_MS) {
            if (sink != null) sink.log("Pwrlevel unstick suppressed ("
                    + reason + "): pinned min=" + min + " max=" + max
                    + " but last attempt "
                    + (now - lastPwrlevelUnstickMs)
                    + " ms ago; cooldown " + PWRLEVEL_COOLDOWN_MS
                    + " ms, count=" + pwrlevelUnstickCount + ".");
            return false;
        }
        if (!PWRLEVEL_UNSTICKING.compareAndSet(false, true))
            return false;
        try {
            lastPwrlevelUnstickMs = now;
            int count = ++pwrlevelUnstickCount;
            File dir = filesDir(ctx);
            if (dir == null) {
                if (sink != null) sink.log("Pwrlevel unstick failed ("
                        + reason + "): no files folder. count=" + count);
                return false;
            }
            // code117: same chmod mechanism as CPU caps. No set -e,
            // so the final chmod 444 runs even if chmod/write fails.
            String script = scriptHeader(dir.getAbsolutePath())
                    + "write_pwrlevel() {\n"
                    + "  before=$(mode_of \"$1\")\n"
                    + "  : > \"$ERR\"; chmod 644 \"$1\" 2>\"$ERR\"; crc=$?; cerr=; [ $crc -ne 0 ] && cerr=$(cat \"$ERR\")\n"
                    + "  : > \"$ERR\"; echo \"$2\" 2>\"$ERR\" > \"$1\"; wrc=$?; werr=; [ $wrc -ne 0 ] && werr=$(cat \"$ERR\")\n"
                    + "  rb=$(cat \"$1\" 2>/dev/null)\n"
                    + "  : > \"$ERR\"; chmod 444 \"$1\" 2>\"$ERR\"; prc=$?; perr=; [ $prc -ne 0 ] && perr=$(cat \"$ERR\")\n"
                    + "  after=$(mode_of \"$1\")\n"
                    + "  log \"WRITE $3 node=$1 requested=$2 mode_before=$before chmod_writable=0644 chmod_rc=$crc chmod_stderr=[$cerr] write_rc=$wrc write_stderr=[$werr] readback=$rb chmod_final=0444 chmod_final_rc=$prc chmod_final_stderr=[$perr] mode_after=$after\"\n"
                    + "}\n"
                    + "log \"PWRLEVEL unstick start reason=" + reason
                    + " before min=" + min + " max=" + max
                    + " lowest=" + lowest + " count=" + count + "\"\n"
                    + "write_pwrlevel " + KGSL_DIR + "/max_pwrlevel 0"
                    + " pwrlevel-max\n"
                    + "log \"PWRLEVEL unstick done\"\n";
            boolean wrote = writeTextFile(
                    new File(dir, "pwrlevel.sh"), script, sink);
            boolean transact = wrote && transactPServer(
                    "sh " + dir.getAbsolutePath() + "/pwrlevel.sh", sink);
            Integer afterMin = null, afterMax = null;
            long deadline = System.currentTimeMillis() + 1500;
            while (System.currentTimeMillis() < deadline) {
                afterMin = probeInt(KGSL_DIR + "/min_pwrlevel");
                afterMax = probeInt(KGSL_DIR + "/max_pwrlevel");
                if (afterMin != null && afterMin == lowest
                        && afterMax != null && afterMax == 0) break;
                sleepQuiet(50);
            }
            boolean ok = afterMin != null && afterMin == lowest
                    && afterMax != null && afterMax == 0;
            boolean ignored = afterMin != null && afterMin == lowest
                    && afterMax != null && afterMax == lowest;
            if (sink != null) sink.log("Pwrlevel unstick (" + reason
                    + ") count=" + count + " before min=" + min
                    + " max=" + max + " lowest=" + lowest
                    + " tempC=" + temp + " wrote=" + wrote
                    + " transact=" + transact
                    + " after min=" + afterMin + " max=" + afterMax
                    + " clk=" + probeVal(KGSL_DIR + "/gpuclk")
                    + " verified=" + ok
                    + " pwrlevelWriteIgnored=" + ignored + ".");
            return ok;
        } finally {
            PWRLEVEL_UNSTICKING.set(false);
        }
    }


    /** Async trigger for panel open / app resume / boot desired.
     *  Skips while an apply runs (apply/restore unstick themselves). */
    public static void unstickPwrlevelAsync(Context ctx, String reason) {
        if (ctx == null || isOp3()) return;
        final Context app = ctx.getApplicationContext();
        Thread th = new Thread(() -> {
            if (APPLY_IN_PROGRESS.get()) return;
            LogSink sink = line -> {
                String all = loadActionLog(app);
                saveActionLog(app, (all == null ? "" : all)
                        + line + "\n");
            };
            unstickPwrlevelIfPinned(app, reason, false, sink);
        }, "coldtune-pwrlevel-unstick");
        th.setDaemon(true);
        th.start();
    }

    private static final String[][] GPU_PROBE_NODES = {
        {"gpuclk", KGSL_DIR + "/gpuclk"},
        {"max_gpuclk", KGSL_DIR + "/max_gpuclk"},
        {"devfreq_cur_freq", KGSL_DIR + "/devfreq/cur_freq"},
        {"devfreq_min_freq", KGSL_DIR + "/devfreq/min_freq"},
        {"devfreq_max_freq", KGSL_DIR + "/devfreq/max_freq"},
        {"devfreq_governor", KGSL_DIR + "/devfreq/governor"},
        {"devfreq_available_governors", KGSL_DIR + "/devfreq/available_governors"},
        {"min_pwrlevel", KGSL_DIR + "/min_pwrlevel"},
        {"max_pwrlevel", KGSL_DIR + "/max_pwrlevel"},
        {"default_pwrlevel", KGSL_DIR + "/default_pwrlevel"},
        {"thermal_pwrlevel", KGSL_DIR + "/thermal_pwrlevel"},
        {"num_pwrlevels", KGSL_DIR + "/num_pwrlevels"},
        {"gpu_busy_percentage", KGSL_DIR + "/gpu_busy_percentage"},
    };

    private static String gpuProbeSection(Context ctx, String ts,
            Detection d, State s, Thermal.Reading tr, long gpuCap) {
        java.util.LinkedHashMap<String, String> vals =
                new java.util.LinkedHashMap<>();
        java.util.LinkedHashMap<String, String> src =
                new java.util.LinkedHashMap<>();
        boolean missing = false;
        for (String[] n : GPU_PROBE_NODES) {
            String v = probeVal(n[1]);
            vals.put(n[0], v);
            src.put(n[0], "unreadable".equals(v) ? "unreadable" : "direct");
            if ("unreadable".equals(v)) missing = true;
        }
        // code118 diagnostics: always ask PServer for ls -l + cat
        // (value/rc/stderr) on the devfreq/pwrlevel nodes, because
        // devfreq min/max were unreadable direct and via cat with
        // no reason recorded. Read-only; values only fill gaps.
        java.util.LinkedHashMap<String, String> diag =
                new java.util.LinkedHashMap<>();
        if (ctx != null && pServerAlive()) {
            try {
                File dir = filesDir(ctx);
                if (dir != null) {
                    String token = Long.toString(System.nanoTime());
                    StringBuilder sh = new StringBuilder("#!/system/bin/sh\n");
                    sh.append("OUT='").append(dir.getAbsolutePath())
                      .append("/gpu-probe.txt'\n");
                    sh.append("TMP='").append(dir.getAbsolutePath())
                      .append("/gpu-probe.tmp'\n{\n");
                    sh.append("echo token=").append(token).append('\n');
                    for (String[] n : GPU_PROBE_NODES) {
                        sh.append("echo ls_").append(n[0])
                          .append("=$(ls -l ").append(n[1])
                          .append(" 2>&1)\n");
                        sh.append("v=$(cat ").append(n[1])
                          .append(" 2>'").append(dir.getAbsolutePath())
                          .append("/gpu-probe.err'); rc=$?; echo ")
                          .append(n[0]).append("=$v; echo pserver_")
                          .append(n[0]).append("=$v; echo pserver_")
                          .append(n[0]).append("_rc=$rc; echo pserver_")
                          .append(n[0]).append("_err=$(cat '")
                          .append(dir.getAbsolutePath())
                          .append("/gpu-probe.err' 2>/dev/null)\n");
                    }
                    sh.append("} > \"$TMP\" 2>/dev/null\nmv \"$TMP\" \"$OUT\"\n");
                    if (writeTextFile(new File(dir, "gpu-probe.sh"),
                            sh.toString(), null)
                            && transactPServer("sh " + dir.getAbsolutePath()
                                    + "/gpu-probe.sh", null)) {
                        File out = new File(dir, "gpu-probe.txt");
                        long deadline = System.currentTimeMillis() + 1200;
                        while (System.currentTimeMillis() < deadline) {
                            String content = readFile(out.getAbsolutePath()).value;
                            if (content != null
                                    && content.contains("token=" + token)) {
                                for (String line : content.split("\n")) {
                                    int eq = line.indexOf('=');
                                    if (eq <= 0) continue;
                                    String k = line.substring(0, eq).trim();
                                    String v = line.substring(eq + 1).trim();
                                    if (k.startsWith("ls_")
                                            || k.startsWith("pserver_")) {
                                        diag.put(k, v);
                                    } else if (vals.containsKey(k)
                                            && "unreadable".equals(
                                                    vals.get(k))
                                            && !v.isEmpty()) {
                                        vals.put(k, v);
                                        src.put(k, "pserver");
                                    }
                                }
                                break;
                            }
                            sleepQuiet(25);
                        }
                    }
                }
            } catch (Exception ignored) { }
        }
        StringBuilder sb = new StringBuilder();
        sb.append(LogFmt.section("GPU"));
        sb.append(ts).append(" I/Gpu: probe=stage1-readonly")
          .append(" mode=").append(d.mode >= 0
                ? modeNameForIndex(d.mode) : "unknown")
          .append(" persisted=").append(s.activeModeId.isEmpty()
                ? "none" : modeDisplayName(s.activeModeId))
          .append(" cap=").append(gpuCap)
          .append(" temp=").append(tr == null ? "none"
                : tr.label + ":" + tr.text())
          .append('\n');
        for (String[] n : GPU_PROBE_NODES) {
            sb.append(ts).append(" I/Gpu: ").append(n[0]).append('=')
              .append(vals.get(n[0]))
              .append(" src=").append(src.get(n[0])).append('\n');
        }
        for (String[] n : GPU_PROBE_NODES) {
            if (!diag.containsKey("ls_" + n[0])) continue;
            sb.append(ts).append(" I/Gpu: diag_").append(n[0])
              .append(" ls=[").append(diag.get("ls_" + n[0]))
              .append("] pserverCat=[")
              .append(diag.getOrDefault("pserver_" + n[0], ""))
              .append("] catRc=")
              .append(diag.getOrDefault("pserver_" + n[0] + "_rc", "?"))
              .append(" catStderr=[")
              .append(diag.getOrDefault("pserver_" + n[0] + "_err", ""))
              .append(']')
              .append('\n');
        }
        return sb.toString();
    }

    public static String buildReport(Context ctx, String actionLog) {
        // Proper log format (Kenjiro, 2026-12-28): every line is
        // "yyyy-MM-dd HH:mm:ss.SSS L/Tag: key=value ...", grouped
        // in sections, no prose. All evidence kept.
        StringBuilder sb = new StringBuilder();
        State s = loadState(ctx);
        Detection d = detect(ctx, s);
        String ts = LogFmt.now();
        sb.append(LogFmt.section("DEVICE").substring(1));
        sb.append(ts).append(" I/Device: manufacturer=").append(Build.MANUFACTURER)
                .append(" model=").append(Build.MODEL)
                .append(" device=").append(Build.DEVICE)
                .append(" android=").append(Build.VERSION.RELEASE)
                .append(" sdk=").append(Build.VERSION.SDK_INT)
                .append(" soc=").append(getProp("ro.soc.model")).append('\n');
        sb.append(ts).append(" I/Device: ").append(probePServer()).append('\n');
        Thermal.Reading tr = Thermal.read(ctx);
        sb.append(ts).append(" I/Thermal: source=")
                .append(tr == null ? "none" : tr.label + " value=" + tr.text())
                .append('\n');
        sb.append(ts).append(" I/Process: ").append(ownProcessLine(ctx)).append('\n');
        sb.append(ts).append(" I/Mode: detected=").append(d.kind)
                .append(d.mode >= 0 ? " mode=" + modeNameForIndex(d.mode) : "")
                .append(d.detail.isEmpty() ? "" : " detail=" + d.detail)
                .append(" persisted=")
                .append(s.activeModeId.isEmpty() ? "none" : modeDisplayName(s.activeModeId))
                .append('\n');
        sb.append(ts).append(" I/Mode: policies=")
                .append(Arrays.toString(discoveredPolicies())).append('\n');
        sb.append(ts).append(" I/Mode: originals=");
        if (s.hasOriginals) {
            for (int i = 0; i < policyCount(); i++)
                sb.append(policies()[i]).append('=').append(s.originals[i*2])
                        .append('/').append(s.originals[i*2+1]).append(' ');
            sb.append("GPU=").append(s.originals[6]);
        } else sb.append("none");
        sb.append(" originalModes=");
        if (s.hasOriginalModes) {
            for (int i = 0; i < policyCount() * 2; i++)
                sb.append(octal(s.originalModes[i])).append(' ');
        } else sb.append("none");
        sb.append('\n');

        Snapshot sn = readSnapshot(ctx);
        long[][] vals = sn.vals;
        int[] modes = sn.modes;
        sb.append(LogFmt.section("LIMITS"));
        sb.append(ts).append(" I/Limits: read=")
                .append(sn.privileged ? "privileged-pserver" : "direct").append('\n');
        for (int i = 0; i < policyCount(); i++) {
            String base = CPUFREQ_DIR + "/" + policies()[i];
            sb.append(ts).append(" I/Limits: ").append(policies()[i])
                    .append(" cluster=").append(clusterNames()[i])
                    .append(" related=").append(sn.related[i] != null ? sn.related[i]
                        : readFile(base + "/related_cpus").display())
                    .append(" min=").append(vals[i][0])
                    .append(" cur=").append(vals[i][2])
                    .append(" max=").append(vals[i][1])
                    .append(" modes=").append(octal(modes[i * 2]))
                    .append('/').append(octal(modes[i * 2 + 1]))
                    .append(" governor=").append(sn.governors[i] != null ? sn.governors[i]
                        : readFile(base + "/scaling_governor").display())
                    .append(" avail=").append(sn.avail[i] != null ? sn.avail[i] : "unreadable")
                    .append('\n');
        }
        sb.append(ts).append(" I/Limits: gpu clk=").append(vals[3][0])
                .append(" max=").append(vals[3][1])
                .append(" steps=").append(sn.gpuAvail != null ? sn.gpuAvail
                        : readFile(KGSL_DIR + "/gpu_available_frequencies").display())
                .append('\n');

        sb.append(gpuProbeSection(ctx, ts, d, s, tr, vals[3][1]));
        sb.append(LogFmt.section("CUSTOM"));
        sb.append(ts).append(" I/Custom: ").append(customSummary(ctx))
                .append(" active=").append(CUSTOM_ID.equals(s.activeModeId))
                .append('\n');
        sb.append(LogFmt.section("LED_FAN"));
        sb.append(ts).append(" I/Led: ").append(LedRestore.summary(ctx))
                .append('\n');
        sb.append(ts).append(" I/FanRestore: ")
                .append(FanRestore.summary(ctx)).append('\n');
        sb.append(LogFmt.section("HUD"));
        sb.append(ts).append(" I/Hud: ")
                .append(FpsHudService.hudSummary(ctx)).append('\n');
        sb.append(LogFmt.section("BATTERY"));
        try {
            Intent batt = ctx.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (batt != null) {
                sb.append(ts).append(" I/Battery: level=")
                        .append(batt.getIntExtra(BatteryManager.EXTRA_LEVEL, -1))
                        .append('/').append(batt.getIntExtra(BatteryManager.EXTRA_SCALE, -1))
                        .append(" tempC=")
                        .append(batt.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) / 10.0)
                        .append(" voltageMv=")
                        .append(batt.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1))
                        .append('\n');
            }
        } catch (Exception ignored) { }
        try {
            String fan = Settings.System.getString(ctx.getContentResolver(), "fan_mode");
            sb.append(ts).append(" I/Fan: fan_mode=")
                    .append(fan == null ? "absent" : fan).append('\n');
        } catch (Exception ignored) { }

        sb.append(LogFmt.section("ACTION LOG"));
        String logText = actionLog;
        if (logText == null || logText.isEmpty()) {
            logText = prefs(ctx).getString("lastActionLog", "");
        }
        if (logText == null || logText.trim().isEmpty()) {
            sb.append(ts).append(" I/ColdTune: actionLog=empty\n");
        } else {
            sb.append(LogFmt.normalize(logText, "ColdTune"));
        }
        sb.append(exitReasonsSection(ctx, ts));
        sb.append(QuickPanel.reportSection(ctx));
        sb.append(RevivalWatchdog.reportSection(ctx));
        sb.append(MemoryShield.reportSection(ctx));
        sb.append(NpuEnable.reportSection(ctx));

        File dir = filesDir(ctx);
        if (dir != null) {
            sb.append(LogFmt.section("SCRIPT LOG"));
            try {
                File logFile = new File(dir, "result.log");
                if (!logFile.exists()) {
                    sb.append(ts).append(" W/Script: result.log=absent\n");
                } else {
                    List<String> lines = new ArrayList<>();
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(
                            new FileInputStream(logFile), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) lines.add(line);
                    }
                    int from = Math.max(0, lines.size() - 80);
                    StringBuilder tail = new StringBuilder();
                    for (int i = from; i < lines.size(); i++) {
                        tail.append(lines.get(i)).append('\n');
                    }
                    sb.append(LogFmt.normalize(tail.toString(), "Script"));
                }
            } catch (Exception e) {
                sb.append(ts).append(" E/Script: result.log unreadable=")
                        .append(e.getClass().getSimpleName()).append('\n');
            }
        }
        sb.append(LogFmt.section("END"));
        sb.append(ts).append(" I/ColdTune: pserverProtocol=ClusterTune-MIT\n");
        return sb.toString();
    }

    public static String loadActionLog(Context ctx) {
        return prefs(ctx).getString("lastActionLog", "");
    }

    public static void saveActionLog(Context ctx, String log) {
        prefs(ctx).edit().putString("lastActionLog", log).apply();
    }
}
