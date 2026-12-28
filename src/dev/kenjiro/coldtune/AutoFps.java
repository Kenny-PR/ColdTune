package dev.kenjiro.coldtune;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.PowerManager;

import java.io.File;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Auto FPS (Kenjiro design, 2026-12-28): a fine 8-step ladder between
 * Cold and the real GPU ceiling, one step at a time, driven by real
 * FPS + late frames from FpsMeter. GPU uses exact table steps
 * 475/550/615/680 (Auto ceiling 680; manual Performance stays 615).
 * CPU caps are intermediate table frequencies, never above Stock.
 * Dead zone near target prevents oscillation; the sweet step is
 * remembered per foreground package. Any apply failure falls back to
 * Balanced through the full verified path and stops Auto.
 */
public final class AutoFps {

    private static final String PREFS = "coldtune_prefs";
    private static final String KEY_ON = "autoFpsOn";
    private static final String KEY_TARGET = "autoFpsTarget";
    private static final String KEY_FG = "autoFpsForeground";

    /** Ladder caps[step][policy0/3/7] kHz, step 0 = Cold, 7 = max. */
    public static final long[][] LADDER_CAPS = {
            {1459200L, 1785600L, 1843200L},   // 1 Cold
            {1555200L, 1920000L, 1977600L},   // 2
            {1555200L, 2054400L, 2092800L},   // 3 Balanced
            {1670400L, 2188800L, 2227200L},   // 4 (real policy0 step)
            {1785600L, 2323200L, 2342400L},   // 5
            {1785600L, 2323200L, 2476800L},   // 6 Performance
            {1900800L, 2457600L, 2592000L},   // 7 (real table steps)
            {2016000L, 2592000L, 2726400L}};  // 8 max (CPU still below Stock)
    public static final long[] LADDER_GPU = {
            475000000L, 550000000L, 550000000L, 550000000L,
            615000000L, 615000000L, 615000000L, 680000000L};
    public static final int STEPS = 8;
    public static final int START_STEP = 2; // Balanced

    public static volatile boolean running;
    public static volatile int step = START_STEP;
    public static volatile String lastReason = "starting";
    public static volatile double lastFps = -1;
    public static volatile double lastLatePct = -1;
    public static volatile String lastFailureReason = "";
    // Compact HUD change event: direction -1 colder, 0 hold, +1 more power.
    public static volatile long lastChangeAtMs = 0L;
    public static volatile int lastChangeFromStep = START_STEP;
    public static volatile int lastChangeToStep = START_STEP;
    public static volatile int lastChangeDirection = 0;
    public static volatile String lastChangeLabel = "";

    private static void noteStepChange(int from, int to, String label) {
        lastChangeFromStep = from;
        lastChangeToStep = to;
        lastChangeDirection = Integer.compare(to, from);
        lastChangeLabel = label;
        lastChangeAtMs = System.currentTimeMillis();
    }
    private static final Map<String, Integer> sessionFloor = new HashMap<>();
    private static final Map<String, Long> sessionFloorAt = new HashMap<>();
    private static final Map<String, Integer> sessionCeiling = new HashMap<>();

    private static Thread thread;
    private static volatile boolean stopFlag;

    private AutoFps() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context c) {
        return prefs(c).getBoolean(KEY_ON, false);
    }

    public static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_ON, on).apply();
    }

    public static int target(Context c) {
        int t = prefs(c).getInt(KEY_TARGET, 60);
        return t == 30 || t == 120 ? t : 60;
    }

    public static void setTarget(Context c, int t) {
        prefs(c).edit().putInt(KEY_TARGET, t).apply();
    }

    public static int cycleTarget(Context c) {
        synchronized (sessionFloor) { sessionFloor.clear(); sessionCeiling.clear(); sessionFloorAt.clear(); }
        int t = target(c);
        int next = t == 30 ? 60 : t == 60 ? 120 : 30;
        setTarget(c, next);
        return next;
    }

    /** Foreground package tracked by the accessibility service. */
    public static void noteForeground(Context c, String pkg) {
        if (pkg != null && !pkg.isEmpty()) {
            prefs(c).edit().putString(KEY_FG, pkg).apply();
        }
    }

    public static String foreground(Context c) {
        String live = QuickPanelService.foregroundPackage();
        if (live != null && !live.isEmpty()) return live;
        return prefs(c).getString(KEY_FG, "");
    }

    private static String sweetKey(String pkg) {
        return "autoSweet_" + pkg.replaceAll("[^A-Za-z0-9_.]", "_");
    }

    public static int sweetStep(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return START_STEP;
        int s = prefs(c).getInt(sweetKey(pkg), START_STEP);
        return Math.max(0, Math.min(STEPS - 1, s));
    }

    private static void saveSweet(Context c, String pkg, int s) {
        if (pkg == null || pkg.isEmpty()) return;
        prefs(c).edit().putInt(sweetKey(pkg), s).apply();
    }

    public static String statusLine(Context c) {
        return "Auto · step " + (step + 1) + "/" + STEPS
                + " · target " + target(c) + " FPS · " + lastReason;
    }

    public static synchronized void start(final Context ctx,
                                          final TuneEngine.LogSink sink,
                                          final Runnable onChange) {
        if (running) return;
        running = true;
        stopFlag = false;
        final Context app = ctx.getApplicationContext();
        thread = new Thread(() -> loop(app, sink, onChange), "coldtune-auto-fps");
        thread.setDaemon(true);
        thread.start();
    }

    public static synchronized void stop() {
        stopFlag = true;
        running = false;
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
    }

    private static void loop(Context ctx, TuneEngine.LogSink sink,
                             Runnable onChange) {
        String pkg = foreground(ctx);
        step = sweetStep(ctx, pkg);
        lastReason = "starting at remembered step";
        sink.log("Auto FPS on: target " + target(ctx) + " FPS, start step "
                + (step + 1) + "/" + STEPS + " for "
                + (pkg.isEmpty() ? "unknown app" : pkg) + ".");
        if (!applyWithRecovery(ctx, sink, "start", START_STEP, pkg)) return;
        if (onChange != null) onChange.run();

        FpsMeter meter = FpsMeter.acquire(ctx);
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        int stableEvals = 0;
        int downStreak = 0;
        int seenTarget = target(ctx);
        String lastDiag = "";
        long lastDownAt = 0L;
        long lastUpAt = 0L;
        try {
            while (!stopFlag && isEnabled(ctx)) {
                // Collect 4 one-second samples, then evaluate once.
                double fpsSum = 0, lateSum = 0;
                int n = 0;
                int ghostN = 0;
                long lastSnapAt = -1;
                // Up to 6 polls to gather 4 distinct snapshots
                // (sampler/loop phase can repeat a timestamp).
                for (int i = 0; i < 6 && n + ghostN < 4 && !stopFlag; i++) {
                    FpsMeter.Snapshot snap = meter.sample();
                    if (snap.atMs != lastSnapAt) {
                        lastSnapAt = snap.atMs;
                        lastDiag = snap.diag;
                        if (snap.ghost || snap.stale || snap.main == null
                                || snap.main.fps <= 0) {
                            // Menu/loading/stale/-- presents are not
                            // gameplay evidence. Counted even when
                            // fps=-1 (previously "--" windows were
                            // invisible here, so one low menu sample
                            // could step Auto up blind during load).
                            ghostN++;
                        } else {
                            // Meter v2: 2 s present window, no
                            // median/EMA on the control signal.
                            fpsSum += snap.main.fps;
                            lateSum += snap.main.latePct;
                            n++;
                        }
                    }
                    try { Thread.sleep(1000); }
                    catch (InterruptedException e) { return; }
                }
                if (stopFlag || !isEnabled(ctx)) break;
                if (pm != null && !pm.isInteractive()) continue;
                if (ghostN > 0 || n < 3) {
                    // Hold only: never step up (or down, or jump to
                    // a remembered step) on stale/ghost/-- evidence
                    // or on a minority of valid samples. Require at
                    // least 3 clean valid samples in the window.
                    lastReason = ghostN > 0
                            ? "holding: menu/loading or stale frames (ignored)"
                            : "waiting for game frames";
                    stableEvals = 0;
                    downStreak = 0;
                    continue;
                }
                double fps = fpsSum / n;
                double late = lateSum / n;
                lastFps = fps;
                lastLatePct = late;
                int target = target(ctx);
                if (target != seenTarget) {
                    // New target: old floor/cooldown/streak must not
                    // pin Auto at Performance when user asks for 60.
                    seenTarget = target;
                    downStreak = 0;
                    lastDownAt = 0L;
                    synchronized (sessionFloor) {
                        sessionFloor.clear(); sessionFloorAt.clear();
                    }
                    sink.log("Auto FPS target changed to " + target
                            + " FPS; floor/cooldown reset. " + lastDiag);
                }
                // Foreground app changed: jump to its remembered step.
                String nowPkg = foreground(ctx);
                if (!nowPkg.isEmpty() && !nowPkg.equals(pkg)) {
                    saveSweet(ctx, pkg, step);
                    pkg = nowPkg;
                    int sweet = sweetStep(ctx, pkg);
                    sink.log("Auto FPS: foreground now " + pkg
                            + ", remembered step " + (sweet + 1) + "/" + STEPS + ".");
                    if (sweet != step) {
                        int fromSweet = step;
                        step = sweet;
                        lastReason = "remembered step for this game";
                        noteStepChange(fromSweet, step, "Remembered");
                        if (!applyWithRecovery(ctx, sink, "game change", fromSweet, pkg)) return;
                        if (onChange != null) onChange.run();
                    }
                    stableEvals = 0;
                    downStreak = 0;
                    continue;
                }
                int next = step;
                String reason;
                long now = System.currentTimeMillis();
                int floor;
                int ceiling;
                synchronized (sessionFloor) {
                    floor = sessionFloor.getOrDefault(pkg, 0);
                    ceiling = sessionCeiling.getOrDefault(pkg, STEPS - 1);
                    // Floor is anti-oscillation memory, not a life
                    // sentence: it expires after 45 s. Previously it
                    // locked Auto at Performance forever, because
                    // down required step-1 >= floor = step+1.
                    long floorAt = sessionFloorAt.getOrDefault(pkg, 0L);
                    if (floor > 0 && now - floorAt > 45000L) {
                        sessionFloor.remove(pkg);
                        sessionFloorAt.remove(pkg);
                        floor = 0;
                    }
                }
                // A game capped at the target (60) can never show
                // target+3; sustained on-target with low late frames
                // is enough headroom evidence to try one step down.
                double downThreshold = target >= 120 ? 116.0 : target - 2.0;
                boolean wantUp = late > 15.0
                        || (fps < target - 7 && late >= 3.0)
                        || fps < target * 0.55 && late >= 1.0;
                boolean wantDown = fps >= downThreshold && late < 5.0;
                if (wantUp) {
                    downStreak = 0;
                    if (step > 0 && step < STEPS - 1) {
                        synchronized (sessionFloor) {
                            sessionFloor.put(pkg, Math.max(floor, step + 1));
                            sessionFloorAt.put(pkg, now);
                        }
                    }
                    if (now - lastUpAt >= 4000L) {
                        next = Math.min(Math.min(STEPS - 1, ceiling), step + 1);
                    }
                    reason = String.format(Locale.US,
                            "below target (%.0f FPS, %.0f%% late)", fps, late);
                } else if (wantDown) {
                    downStreak++;
                    // Sustained headroom overrides the session floor:
                    // three good evaluations prove the lower step is
                    // worth retrying now.
                    boolean floorBlocks = step - 1 < floor && downStreak < 3;
                    if (downStreak >= 3 && now - lastDownAt >= 12000L
                            && !floorBlocks) {
                        next = Math.max(0, step - 1);
                        synchronized (sessionFloor) {
                            sessionFloor.remove(pkg);
                            sessionFloorAt.remove(pkg);
                        }
                    }
                    reason = String.format(Locale.US,
                            "sustained headroom %d/3 (%.0f FPS, %.0f%% late)",
                            Math.min(3, downStreak), fps, late);
                    if (floorBlocks) {
                        reason = "holding known-good step " + (step + 1)
                                + " for this game (floor expires, "
                                + "headroom " + downStreak + "/3)";
                    }
                } else {
                    downStreak = 0;
                    reason = String.format(Locale.US,
                            "on target (%.0f FPS, %.0f%% late)", fps, late);
                }
                sink.log("Auto FPS eval step " + (step + 1) + "/" + STEPS
                        + " target " + target + " fps "
                        + String.format(Locale.US, "%.1f", fps)
                        + " late " + String.format(Locale.US, "%.1f%%", late)
                        + " floor " + floor + " downStreak " + downStreak
                        + " reason " + reason + " | " + lastDiag);
                if (next == step) {
                    lastReason = reason;
                    if (++stableEvals >= 3) {
                        saveSweet(ctx, pkg, step);
                        stableEvals = 0;
                    }
                    continue;
                }
                stableEvals = 0;
                int from = step;
                step = next;
                lastReason = reason;
                noteStepChange(from, step,
                        next > from ? "More power" : "Colder");
                sink.log("Auto FPS step " + (from + 1) + " -> " + (step + 1)
                        + "/" + STEPS + ": " + reason
                        + " · target " + target
                        + " · temp " + tempLine(ctx)
                        + " · power " + wattsLine(ctx) + ".");
                if (next > from) lastUpAt = now; else lastDownAt = now;
                downStreak = 0;
                if (!applyWithRecovery(ctx, sink, "step " + (step + 1), from, pkg)) {
                    return;
                }
                if (onChange != null) onChange.run();
            }
        } finally {
            FpsMeter.release();
            running = false;
            sink.log("Auto FPS controller stopped at step " + (step + 1)
                    + "/" + STEPS + " (" + lastReason + ").");
        }
    }

    private static TuneEngine.Result applyStep(Context ctx,
                                               TuneEngine.LogSink sink,
                                               String why) {
        String label = "auto-step-" + (step + 1);
        long[] caps = TuneEngine.autoCaps(ctx, step);
        long gpu = TuneEngine.autoGpu(ctx, step);
        TuneEngine.Result r = TuneEngine.applyCaps(ctx, caps, gpu, label, sink);
        StringBuilder capLine = new StringBuilder();
        for (int i = 0; i < caps.length; i++) {
            if (i > 0) capLine.append('/');
            capLine.append(caps[i] / 1000);
        }
        sink.log("Auto FPS apply " + label + " (" + why + "): "
                + (r.success ? "verified" : "FAILED - " + r.message)
                + " · caps " + capLine + " MHz · GPU "
                + gpu / 1000000 + " MHz.");
        return r;
    }

    /**
     * Recovery policy: a refused/unavailable step or a transient
     * detection/readback hiccup never silently kills Auto. Unavailable
     * steps become a session bound and Auto holds the previous step;
     * transient failures retry once. Only a repeated/true apply
     * failure falls back to Balanced, with the exact reason logged
     * and shown in the panel status.
     * Returns false only when the loop must stop.
     */
    private static boolean applyWithRecovery(Context ctx,
                                             TuneEngine.LogSink sink,
                                             String why, int fromStep,
                                             String pkg) {
        int wanted = step;
        TuneEngine.Result r = applyStep(ctx, sink, why);
        if (r.success) { lastFailureReason = ""; return true; }
        if (stopFlag || !isEnabled(ctx)) {
            sink.log("Auto FPS apply superseded by manual selection; "
                    + "no fallback. Reason was: " + r.message);
            return false;
        }
        String msg = r.message == null ? "unknown apply failure" : r.message;
        if (msg.contains("not an available frequency")
                || msg.contains("not a GPU step")) {
            synchronized (sessionFloor) {
                if (wanted > fromStep) sessionCeiling.put(pkg, fromStep);
                else if (wanted < fromStep) sessionFloor.put(pkg, fromStep);
            }
            step = fromStep;
            noteStepChange(wanted, step, "Holding");
            lastFailureReason = msg;
            lastReason = "step " + (wanted + 1) + " unavailable, holding step "
                    + (step + 1);
            sink.log("Auto FPS HOLD (no fallback): " + lastReason
                    + ". Exact reason: " + msg);
            return true;
        }
        boolean transientFailure = msg.contains("no coinciden")
                || msg.contains("Unexpected current values")
                || msg.contains("not verified")
                || msg.contains("PServer unavailable")
                || msg.contains("Battery too low");
        if (transientFailure) {
            lastFailureReason = msg;
            lastReason = "transient apply hiccup, retrying once";
            sink.log("Auto FPS transient failure at step " + (wanted + 1)
                    + ", retrying once in 2 s. Exact reason: " + msg);
            try { Thread.sleep(2000); }
            catch (InterruptedException e) { return false; }
            if (stopFlag || !isEnabled(ctx)) return false;
            r = applyStep(ctx, sink, why + " retry");
            if (r.success) {
                lastFailureReason = "";
                lastReason = "recovered after transient hiccup";
                return true;
            }
            msg = r.message == null ? msg : r.message;
        }
        failToBalanced(ctx, sink, wanted, msg);
        return false;
    }

    private static void failToBalanced(Context ctx, TuneEngine.LogSink sink,
                                       int wantedStep, String exactReason) {
        lastFailureReason = exactReason;
        lastReason = "apply failed at step " + (wantedStep + 1) + ": "
                + exactReason + " Fell back to Balanced.";
        sink.log("Auto FPS FAILED at step " + (wantedStep + 1)
                + ": " + exactReason
                + " Falling back to Balanced and stopping Auto.");
        setEnabled(ctx, false);
        running = false;
        ModeController.applyVerified(ctx, TuneEngine.MODE_EQUILIBRADO, sink);
    }

    static String tempLine(Context ctx) {
        double best = -1;
        try {
            File[] zones = new File(TuneEngine.THERMAL_DIR).listFiles(
                    (dir, name) -> name.startsWith("thermal_zone"));
            if (zones != null) {
                for (File z : zones) {
                    String type = TuneEngine.readFile(
                            z.getAbsolutePath() + "/type").value;
                    if (type == null
                            || !type.toLowerCase(Locale.US).contains("cpu")) continue;
                    Long raw = TuneEngine.parseLong(TuneEngine.readFile(
                            z.getAbsolutePath() + "/temp").value);
                    if (raw == null) continue;
                    double c = raw > 1000 ? raw / 1000.0 : raw;
                    if (c >= 10 && c <= 110 && c > best) best = c;
                }
            }
        } catch (Exception ignored) { }
        return best > 0 ? String.format(Locale.US, "%.0f°C", best) : "—°C";
    }

    static String wattsLine(Context ctx) {
        try {
            Intent batt = ctx.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            BatteryManager bm = (BatteryManager)
                    ctx.getSystemService(Context.BATTERY_SERVICE);
            int microAmps = bm != null
                    ? bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                    : Integer.MIN_VALUE;
            int milliVolts = batt != null
                    ? batt.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) : -1;
            if (microAmps != Integer.MIN_VALUE && microAmps != 0 && milliVolts > 0) {
                double w = Math.abs(microAmps) / 1_000_000.0 * (milliVolts / 1000.0);
                if (w >= 0.1 && w <= 30.0)
                    return String.format(Locale.US, "%.1f W", w);
            }
        } catch (Exception ignored) { }
        return "— W";
    }
}
