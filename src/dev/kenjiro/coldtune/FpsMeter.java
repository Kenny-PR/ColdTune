package dev.kenjiro.coldtune;

import android.content.Context;
import android.os.Build;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.view.WindowManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * FPS meter v2 (own implementation, 2026-12-28).
 *
 * Why v2: the old meter divided one layer's totalFrames delta by our
 * wall clock between TimeStats dumps, then held a ghost value through
 * median+EMA smoothing. On a Shadow of the Tomb Raider recomp it sat
 * stuck at 37 FPS while the game itself said 20 or less.
 *
 * Primary signal: real present timestamps from
 * `dumpsys SurfaceFlinger --latency <layer>` for foreground-layer
 * candidates (probed, most recent present wins, SurfaceView/BLAST
 * preferred). FPS over a rolling 2 s window of presents:
 * (frames-1)/(last-first), with idle intervals >= 100 ms excluded
 * from the effective span (menu/loading gaps are not gameplay).
 * No median/EMA on the control signal: the 2 s window is the
 * smoothing. FPS is clamped to the panel refresh, never rejected.
 * Late = interval > target period + half a vsync (relative to the
 * Auto target, not a fixed 25 ms).
 *
 * Stale: if no new presents arrive for > 1.5 s the reading drops to
 * "--" (fps = -1). A brief hold (<= 1.5 s) covers menu pauses, but a
 * value can never stay stuck on screen.
 *
 * Fallback: if --latency yields no usable timestamps at all, the
 * global TimeStats presentToPresent histogram (dump+clear per
 * window, bins < 100 ms snapped to vsync multiples, FPS =
 * 1000/mean interval, clamped to refresh). The active signal is
 * logged in every diagnostic line.
 *
 * Concepts were studied from other projects (observe only, per
 * Kenjiro); all code here is ColdTune's own. The mechanisms
 * (--latency, TimeStats) are Android system diagnostics.
 */
public class FpsMeter {

    public static class LayerWindow {
        public String name;
        public long frames;          // presents in the window
        public double fps;           // clamped FPS shown / fed to Auto (-1 = stale)
        public double avgMs;         // mean active present interval
        public double p50Ms, p90Ms, p99Ms;
        public long late25;          // legacy field: late vs target threshold
        public long late50;          // intervals > 50 ms
        public long dropped = -1;
        public double dumpAvgFps = -1;
        public double rawFps;        // before refresh clamp
        public double histFps = -1;
        public double latePct;       // late / active intervals, target-relative
        public boolean ghost;        // idle/stale: not gameplay evidence
    }

    public static class Snapshot {
        public long atMs;
        public double windowSec;
        public LayerWindow main;
        public List<LayerWindow> top = new ArrayList<>();
        public String refreshStats = "";
        public String error = null;
        public double rawFps = -1;
        /** Kept for API compatibility; v2 has no smoothing, equals fps. */
        public double smoothedFps = -1;
        public boolean ghost = false;
        public boolean stale = false;
        /** v2 clamps instead of rejecting; always false. */
        public boolean rejected = false;
        public long frames = 0;
        public double windowMs = 0;  // present span of the window
        public double refreshHz = 120.0;
        public String signal = "none"; // latency | timestats-global | none
        public String diag = "";
    }

    /** Result of reducing present timestamps to FPS/late. */
    static class Calc {
        double rawFps = -1, fps = -1, avgMs = -1, latePct = 0;
        double p50 = -1, p90 = -1, p99 = -1, spanMs = 0;
        long frames = 0;
        int activeIntervals = 0, idleIntervals = 0, lateIntervals = 0;
        boolean ghost = true;
    }

    private static final long WINDOW_NS = 2_000_000_000L;
    private static final long STALE_MS = 1500L;
    private static final double IDLE_MS = 100.0;

    private final Context ctx;
    private boolean measuring = false;
    private boolean timeStatsOn = false;
    private boolean useFallback = false;
    private long sessionStartMs = 0;
    private int samples = 0;
    private final StringBuilder log = new StringBuilder();

    // Latency state
    private String foregroundPkg = "";
    private List<String> candidates = new ArrayList<>();
    private String currentLayer = "";
    private final TreeSet<Long> presents = new TreeSet<>();
    private long lastNewestPresent = -1;
    private long lastAdvanceUptimeMs = 0;
    private long lastProbeAllMs = 0;
    private int latencyEmptyStreak = 0;
    private int fallbackSamples = 0;
    // Loading-screen recovery (v1.9.1): consecutive ghost/stale/--
    // latency windows, and a force-reprobe latch so a menu->game
    // surface swap is re-resolved on the very next sample instead
    // of waiting out the old 5 s probe throttle.
    private int invalidStreak = 0;
    private boolean forceProbeAll = false;

    // Last good reading, held only briefly (<= STALE_MS).
    private double lastGoodFps = -1, lastGoodRaw = -1, lastGoodLate = 0;
    private double lastGoodAvgMs = -1;
    private long lastGoodAtMs = 0;
    private String lastGoodLayer = "";

    // Session stats
    private double minFps = -1, maxFps = -1, sumFps = 0;
    private double minRawFps = -1, maxRawFps = -1, sumRawFps = 0;
    private int fpsSamples = 0, rawSamples = 0;
    private int ghostSamples = 0, staleSamples = 0, layerSwitches = 0;
    private int latencySamples = 0, timestatsSamples = 0;
    private String lastMainName = "", lastSignal = "none";
    private final java.util.ArrayDeque<String> diagLog = new java.util.ArrayDeque<>();

    private volatile Snapshot latest;
    private Thread samplerThread;
    private volatile boolean samplerRunning;
    private int nonce = 0;

    public FpsMeter(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    public boolean isMeasuring() { return measuring; }
    public boolean isEnabledByUs() { return timeStatsOn; }

    /** Panel refresh is the physical FPS ceiling (Portal: 120 Hz). */
    public double refreshHz() {
        try {
            WindowManager wm = (WindowManager)
                    ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null && wm.getDefaultDisplay() != null) {
                float hz = wm.getDefaultDisplay().getRefreshRate();
                if (hz >= 30f && hz <= 240f) return hz;
            }
        } catch (Exception ignored) { }
        return 120.0;
    }

    /** Auto target (30/60/120) drives the late threshold. */
    private int targetFps() {
        int t = ctx.getSharedPreferences("coldtune_prefs", Context.MODE_PRIVATE)
                .getInt("autoFpsTarget", 60);
        return t == 30 || t == 120 ? t : 60;
    }

    private void log(String s) {
        log.append(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()))
           .append(' ').append(s).append('\n');
    }

    public synchronized String start() {
        if (measuring) return null;
        measuring = true;
        useFallback = false;
        timeStatsOn = false;
        sessionStartMs = SystemClock.uptimeMillis();
        samples = 0;
        foregroundPkg = "";
        candidates = new ArrayList<>();
        currentLayer = "";
        presents.clear();
        lastNewestPresent = -1;
        lastAdvanceUptimeMs = 0;
        lastProbeAllMs = 0;
        latencyEmptyStreak = 0;
        fallbackSamples = 0;
        invalidStreak = 0;
        forceProbeAll = false;
        lastGoodFps = -1; lastGoodAtMs = 0; lastGoodLayer = "";
        minFps = maxFps = -1; sumFps = 0; fpsSamples = 0;
        minRawFps = maxRawFps = -1; sumRawFps = 0; rawSamples = 0;
        ghostSamples = 0; staleSamples = 0; layerSwitches = 0;
        latencySamples = 0; timestatsSamples = 0;
        diagLog.clear(); latest = null;
        lastMainName = ""; lastSignal = "none";
        log("FPS meter v2 start: --latency present timestamps, "
                + "2 s rolling window, no EMA/median");
        startSampler();
        return null;
    }

    public synchronized void stop() {
        measuring = false;
        samplerRunning = false;
        if (samplerThread != null) samplerThread.interrupt();
        samplerThread = null;
        if (timeStatsOn) {
            String err = runScript("tsdisable");
            log(err == null ? "TimeStats off (-disable)"
                            : "TimeStats disable failed: " + err);
            if (err == null) timeStatsOn = false;
        }
    }

    /** Emergency TimeStats off, even if not measuring. */
    public synchronized String forceDisable() {
        measuring = false;
        samplerRunning = false;
        if (samplerThread != null) samplerThread.interrupt();
        samplerThread = null;
        String err = runScript("tsdisable");
        if (err == null) timeStatsOn = false;
        return err;
    }

    /**
     * Latest centrally-sampled snapshot (panel/HUD/Auto share one
     * 1 Hz stream). If the sampler itself stalls, the value is
     * dropped to stale instead of staying stuck on screen.
     */
    public Snapshot sample() {
        Snapshot snap = latest;
        long now = SystemClock.uptimeMillis();
        if (snap == null) {
            Snapshot empty = new Snapshot();
            empty.atMs = now;
            empty.stale = true;
            empty.ghost = true;
            empty.error = measuring ? "measuring" : "not measuring";
            return empty;
        }
        if (now - snap.atMs > 2500L) {
            Snapshot stale = new Snapshot();
            stale.atMs = now;
            stale.stale = true;
            stale.ghost = true;
            stale.signal = snap.signal;
            stale.refreshHz = snap.refreshHz;
            stale.diag = "FPSdiag signal=" + snap.signal
                    + " layer=" + shortName(lastMainName)
                    + " frames=0 spanMs=0 raw=-1 fps=-1 late=-1"
                    + " verdict=stale-sampler";
            LayerWindow w = new LayerWindow();
            w.name = lastMainName;
            w.fps = -1;
            w.ghost = true;
            stale.main = w;
            return stale;
        }
        return snap;
    }

    private void startSampler() {
        if (samplerRunning) return;
        samplerRunning = true;
        samplerThread = new Thread(() -> {
            while (samplerRunning && measuring) {
                long t0 = SystemClock.uptimeMillis();
                Snapshot snap;
                synchronized (FpsMeter.this) {
                    snap = sampleInternal();
                }
                if (snap != null) latest = snap;
                long wait = 1000L - (SystemClock.uptimeMillis() - t0);
                try { Thread.sleep(Math.max(120L, wait)); }
                catch (InterruptedException e) { return; }
            }
        }, "coldtune-fps-sampler");
        samplerThread.setDaemon(true);
        samplerThread.start();
    }

    // ---------------- sampling ----------------

    private Snapshot sampleInternal() {
        Snapshot snap = new Snapshot();
        snap.refreshHz = refreshHz();
        if (!measuring) {
            snap.atMs = SystemClock.uptimeMillis();
            snap.error = "not measuring";
            snap.stale = true; snap.ghost = true;
            return snap;
        }
        samples++;
        String fg = QuickPanelService.foregroundPackage();
        if (fg == null) fg = "";
        if (!fg.isEmpty() && !fg.equals(foregroundPkg)) {
            foregroundPkg = fg;
            candidates = new ArrayList<>();
            currentLayer = "";
            presents.clear();
            lastNewestPresent = -1;
            lastAdvanceUptimeMs = 0;
            lastGoodFps = -1; lastGoodAtMs = 0;
            latencyEmptyStreak = 0;
            invalidStreak = 0;
            forceProbeAll = true;
            if (useFallback) {
                useFallback = false;
                if (timeStatsOn) { runScript("tsdisable"); timeStatsOn = false; }
                log("foreground changed; retrying --latency for " + fg);
            }
        }

        if (!useFallback) {
            Snapshot lat = sampleLatency(snap);
            if (lat == null) {
                // --latency signal unavailable outright.
                useFallback = true;
                fallbackSamples = 0;
                log("signal switch latency -> timestats-global "
                        + "(latency unavailable)");
                return finish(sampleTimeStatsGlobal(snap));
            }
            if (isValid(lat)) {
                invalidStreak = 0;
                if (timeStatsOn) {
                    // Latency recovered before fallback engaged;
                    // do not leave TimeStats diagnostic state on.
                    runScript("tsdisable");
                    timeStatsOn = false;
                    log("TimeStats pre-warm off (latency recovered)");
                }
                return finish(lat);
            }
            // Ghost/stale/-- window (e.g. menu layer died and the
            // game surface is loading). First invalid window only
            // pre-warms TimeStats so its dump window is already
            // accumulating; the second consecutive invalid window
            // switches the displayed signal to global TimeStats
            // instead of sitting on "--" while the game presents.
            invalidStreak++;
            forceProbeAll = true;
            if (invalidStreak == 1) {
                ensureTimeStatsOn();
                return finish(lat);
            }
            useFallback = true;
            fallbackSamples = 0;
            log("signal switch latency -> timestats-global after "
                    + invalidStreak + " stale/ghost windows");
            return finish(sampleTimeStatsGlobal(snap));
        }
        // Fallback engaged: keep re-probing --latency (with a full
        // candidate refresh) every sample so we switch back the
        // moment the real game surface presents again; until then
        // display the global TimeStats FPS rather than "--".
        fallbackSamples++;
        Snapshot probe = sampleLatency(new Snapshot());
        if (probe != null && isValid(probe)) {
            useFallback = false;
            invalidStreak = 0;
            forceProbeAll = false;
            if (timeStatsOn) { runScript("tsdisable"); timeStatsOn = false; }
            log("signal switch timestats-global -> latency layer="
                    + currentLayer);
            probe.refreshHz = snap.refreshHz;
            return finish(probe);
        }
        forceProbeAll = true;
        return finish(sampleTimeStatsGlobal(snap));
    }

    private static boolean isValid(Snapshot snap) {
        return snap != null && !snap.ghost && !snap.stale
                && snap.main != null && snap.main.fps > 0;
    }

    /** Enable+clear TimeStats once so a fallback dump has a window. */
    private boolean ensureTimeStatsOn() {
        if (timeStatsOn) return true;
        String err = runScript("tsenable");
        if (err != null) {
            log("TimeStats pre-warm failed: " + err);
            return false;
        }
        timeStatsOn = true;
        log("TimeStats pre-warmed (fallback ready if latency stays stale)");
        return true;
    }

    /**
     * One --latency sample. Returns null only when the signal is
     * unavailable (no candidates, script failure, or no timestamp
     * rows at all across probes) so the caller can fall back.
     * A layer that exists but stopped presenting returns a stale
     * snapshot, never a stuck value; the caller counts consecutive
     * stale/ghost windows and engages the global fallback after 2
     * (v1.9.1 loading fix), while this method re-probes every
     * candidate with a fresh layer list on each stale sample.
     */
    private Snapshot sampleLatency(Snapshot snap) {
        long now = SystemClock.uptimeMillis();
        // Re-probe ALL candidates (with a fresh layer list) on
        // every sample while stale/ghost: menu->loading->game swaps
        // the presenting surface under the same package, and the
        // old 5 s throttle + cached candidate list left the meter
        // pinned to a dead menu layer showing "--".
        boolean needProbeAll = forceProbeAll
                || currentLayer.isEmpty()
                || candidates.isEmpty()
                || (lastAdvanceUptimeMs > 0
                    && now - lastAdvanceUptimeMs > STALE_MS);
        if (needProbeAll) {
            List<String> previous = candidates;
            if (!refreshCandidates() && previous.isEmpty()) {
                if (++latencyEmptyStreak >= 2) return null;
                return staleSnapshot(snap, "latency", "no-layer");
            }
            if (candidates.isEmpty()) candidates = previous;
        }
        List<String> toProbe = needProbeAll
                ? candidates
                : java.util.Collections.singletonList(currentLayer);
        if (needProbeAll) lastProbeAllMs = now;
        if (!writeCandidates(toProbe)) return null;
        String err = runScript("latency");
        snap.atMs = SystemClock.uptimeMillis();
        if (err != null) {
            log("latency script failed: " + err);
            if (++latencyEmptyStreak >= 2) return null;
            return staleSnapshot(snap, "latency", "script-error");
        }
        String text = readFile(latencyFile());
        Map<String, List<Long>> byLayer = parseLatency(text);
        if (byLayer.isEmpty()) {
            // No timestamp rows at all: signal unavailable here.
            if (++latencyEmptyStreak >= 2) {
                log("latency unavailable (no timestamp rows); "
                        + "falling back to global TimeStats");
                useFallback = true;
                fallbackSamples = 0;
                return null;
            }
            return staleSnapshot(snap, "latency", "empty");
        }
        latencyEmptyStreak = 0;

        String chosen;
        List<Long> chosenPresents;
        if (needProbeAll) {
            chosen = pickLayer(byLayer);
            if (chosen == null) return staleSnapshot(snap, "latency", "no-presents");
            chosenPresents = byLayer.get(chosen);
            if (!chosen.equals(currentLayer)) {
                if (!currentLayer.isEmpty()) layerSwitches++;
                currentLayer = chosen;
                presents.clear();
                lastNewestPresent = -1;
                lastAdvanceUptimeMs = 0;
            }
        } else {
            chosen = currentLayer;
            chosenPresents = byLayer.get(chosen);
            if (chosenPresents == null || chosenPresents.isEmpty()) {
                forceProbeAll = true; // re-resolve all candidates next sample
                return staleSnapshot(snap, "latency", "layer-gone");
            }
        }

        long newest = chosenPresents.get(chosenPresents.size() - 1);
        if (newest > lastNewestPresent) {
            lastNewestPresent = newest;
            lastAdvanceUptimeMs = snap.atMs;
        }
        for (long p : chosenPresents) presents.add(p);
        long pruneBefore = lastNewestPresent - WINDOW_NS - 1_000_000_000L;
        while (!presents.isEmpty() && presents.first() < pruneBefore)
            presents.pollFirst();

        long sinceAdvance = lastAdvanceUptimeMs > 0
                ? snap.atMs - lastAdvanceUptimeMs : Long.MAX_VALUE;
        if (sinceAdvance > STALE_MS) {
            forceProbeAll = true;
            return staleSnapshot(snap, "latency", "stale");
        }

        // Estimate "now" in present-clock terms so the 2 s window
        // slides even between samples; old presents age out instead
        // of freezing the reading.
        long presentNow = lastNewestPresent
                + Math.max(0, sinceAdvance) * 1_000_000L;
        List<Long> window = new ArrayList<>();
        for (long p : presents) {
            if (p > presentNow - WINDOW_NS && p <= presentNow) window.add(p);
        }
        Calc calc = computeFromPresents(window, targetFps(), snap.refreshHz);
        return snapshotFromCalc(snap, "latency", chosen, calc);
    }

    private Snapshot sampleTimeStatsGlobal(Snapshot snap) {
        if (!timeStatsOn) {
            if (!ensureTimeStatsOn()) {
                snap.atMs = SystemClock.uptimeMillis();
                snap.error = "timestats enable failed";
                return staleSnapshot(snap, "timestats-global", "enable-failed");
            }
            log("signal=timestats-global (dump+clear per window)");
            // First window starts now; report stale until next sample.
            snap.atMs = SystemClock.uptimeMillis();
            return staleSnapshot(snap, "timestats-global", "warming");
        }
        String err = runScript("tsdump");
        snap.atMs = SystemClock.uptimeMillis();
        if (err != null) {
            snap.error = err;
            return staleSnapshot(snap, "timestats-global", "dump-failed");
        }
        String text = readFile(dumpFile());
        Calc calc = computeFromGlobalHistogram(text, targetFps(), snap.refreshHz);
        String layer = foregroundPkg.isEmpty() ? "global" : foregroundPkg;
        return snapshotFromCalc(snap, "timestats-global", layer, calc);
    }

    private Snapshot snapshotFromCalc(Snapshot snap, String signal,
                                      String layer, Calc calc) {
        snap.signal = signal;
        snap.frames = calc.frames;
        snap.windowMs = calc.spanMs;
        snap.windowSec = calc.spanMs / 1000.0;
        snap.rawFps = calc.rawFps;
        LayerWindow w = new LayerWindow();
        w.name = layer;
        w.frames = calc.frames;
        w.rawFps = calc.rawFps;
        w.avgMs = calc.avgMs;
        w.p50Ms = calc.p50; w.p90Ms = calc.p90; w.p99Ms = calc.p99;
        w.latePct = calc.latePct;
        w.late25 = calc.lateIntervals;
        w.ghost = calc.ghost;
        snap.main = w;
        lastMainName = layer;
        lastSignal = signal;

        if (calc.ghost || calc.fps <= 0) {
            forceProbeAll = true;
            // Idle/menu window: hold the last good value only
            // briefly, then drop to "--". Never stuck.
            ghostSamples++;
            snap.ghost = true;
            if (lastGoodFps > 0 && snap.atMs - lastGoodAtMs <= STALE_MS
                    && layer.equals(lastGoodLayer)) {
                w.fps = lastGoodFps;
                w.avgMs = lastGoodAvgMs;
                w.latePct = lastGoodLate;
                snap.smoothedFps = lastGoodFps;
                snap.diag = diagLine(snap, "ghost-hold");
            } else {
                snap.stale = true;
                w.fps = -1;
                snap.smoothedFps = -1;
                snap.diag = diagLine(snap, "ghost-stale");
            }
            pushDiag(snap.diag);
            return snap;
        }

        w.fps = calc.fps;
        snap.smoothedFps = calc.fps;
        snap.ghost = false;
        if ("latency".equals(signal)) forceProbeAll = false;
        lastGoodFps = calc.fps;
        lastGoodRaw = calc.rawFps;
        lastGoodLate = calc.latePct;
        lastGoodAvgMs = calc.avgMs;
        lastGoodAtMs = snap.atMs;
        lastGoodLayer = layer;
        snap.diag = diagLine(snap, "ok");
        pushDiag(snap.diag);
        return snap;
    }

    private Snapshot staleSnapshot(Snapshot snap, String signal, String verdict) {
        if ("latency".equals(signal)) forceProbeAll = true;
        if (snap.atMs == 0) snap.atMs = SystemClock.uptimeMillis();
        snap.signal = signal;
        snap.stale = true;
        snap.ghost = true;
        snap.rawFps = -1;
        snap.smoothedFps = -1;
        snap.frames = 0;
        snap.windowMs = 0;
        LayerWindow w = new LayerWindow();
        w.name = currentLayer.isEmpty() ? lastMainName : currentLayer;
        w.fps = -1;
        w.rawFps = -1;
        w.avgMs = -1;
        w.ghost = true;
        snap.main = w;
        lastSignal = signal;
        snap.diag = diagLine(snap, verdict);
        pushDiag(snap.diag);
        return snap;
    }

    /** Session accounting for every finished snapshot. */
    private Snapshot finish(Snapshot snap) {
        if ("latency".equals(snap.signal)) latencySamples++;
        else if ("timestats-global".equals(snap.signal)) timestatsSamples++;
        if (snap.stale) staleSamples++;
        if (snap.main != null && snap.main.fps > 0 && !snap.ghost) {
            double fps = snap.main.fps;
            if (minFps < 0 || fps < minFps) minFps = fps;
            if (fps > maxFps) maxFps = fps;
            sumFps += fps; fpsSamples++;
            if (snap.rawFps > 0) {
                if (minRawFps < 0 || snap.rawFps < minRawFps) minRawFps = snap.rawFps;
                if (snap.rawFps > maxRawFps) maxRawFps = snap.rawFps;
                sumRawFps += snap.rawFps; rawSamples++;
            }
        }
        return snap;
    }

    private String diagLine(Snapshot snap, String verdict) {
        LayerWindow w = snap.main;
        return String.format(Locale.US,
                "FPSdiag signal=%s layer=%s frames=%d spanMs=%.0f raw=%.1f "
                        + "fps=%.1f late=%.1f%% target=%d refresh=%.0f verdict=%s",
                snap.signal,
                w == null ? "?" : shortName(w.name),
                snap.frames, snap.windowMs, snap.rawFps,
                w == null ? -1 : w.fps,
                w == null ? -1 : w.latePct,
                targetFps(), snap.refreshHz, verdict);
    }

    private void pushDiag(String line) {
        diagLog.addLast(line);
        while (diagLog.size() > 60) diagLog.removeFirst();
    }

    // ---------------- layer candidates ----------------

    private boolean refreshCandidates() {
        String err = runScript("list");
        if (err != null) { log("layer list failed: " + err); return false; }
        String text = readFile(listFile());
        if (text == null || text.isEmpty()) return false;
        List<String> pkgMatches = new ArrayList<>();
        List<String> fallback = new ArrayList<>();
        for (String rawLine : text.split("\n")) {
            String name = rawLine.trim();
            if (name.isEmpty() || isSystemLayer(name)) continue;
            String low = name.toLowerCase(Locale.US);
            if (low.contains("background for") || low.contains("splash")
                    || low.contains("activityrecordinputsink")
                    || low.contains("windowtoken")
                    || low.contains("snapshot")) continue;
            if (!foregroundPkg.isEmpty() && name.contains(foregroundPkg)) {
                pkgMatches.add(name);
            } else if (low.contains("surfaceview") || low.contains("blast")) {
                // DroidDeck/emulators may draw on layers without the
                // package name; keep as fallback candidates.
                fallback.add(name);
            }
        }
        List<String> chosen = !pkgMatches.isEmpty() ? pkgMatches : fallback;
        chosen.sort((a, b) -> Integer.compare(layerRank(a), layerRank(b)));
        if (chosen.size() > 8) chosen = new ArrayList<>(chosen.subList(0, 8));
        candidates = chosen;
        if (!candidates.isEmpty())
            log("FPS candidates for " + foregroundPkg + ": " + candidates);
        return !candidates.isEmpty();
    }

    private static int layerRank(String name) {
        String n = name.toLowerCase(Locale.US);
        boolean sv = n.contains("surfaceview");
        boolean blast = n.contains("blast");
        if (sv && blast) return 0;
        if (sv) return 1;
        if (blast) return 2;
        return 3;
    }

    /**
     * Pick by probing: among candidates whose newest present is
     * recent (within 500 ms of the freshest), prefer the game
     * surface class (SurfaceView/BLAST) over activity/UI layers.
     * A UI layer presenting at 37 must not hide a game surface
     * presenting at 20.
     */
    private String pickLayer(Map<String, List<Long>> byLayer) {
        long freshest = -1;
        for (List<Long> ps : byLayer.values()) {
            if (!ps.isEmpty())
                freshest = Math.max(freshest, ps.get(ps.size() - 1));
        }
        if (freshest < 0) return null;
        String best = null;
        int bestRank = Integer.MAX_VALUE;
        long bestNewest = -1;
        for (Map.Entry<String, List<Long>> e : byLayer.entrySet()) {
            List<Long> ps = e.getValue();
            if (ps.isEmpty()) continue;
            long newest = ps.get(ps.size() - 1);
            if (freshest - newest > 500_000_000L) continue;
            int rank = layerRank(e.getKey());
            if (rank < bestRank || (rank == bestRank && newest > bestNewest)) {
                best = e.getKey();
                bestRank = rank;
                bestNewest = newest;
            }
        }
        return best;
    }

    static boolean isSystemLayer(String name) {
        String n = name.toLowerCase(Locale.US);
        return n.contains("systemui") || n.contains("statusbar")
                || n.contains("navigationbar") || n.contains("inputmethod")
                || n.contains("screendecor")
                || n.contains("dev.kenjiro.coldtune")
                || n.contains("notification") || n.contains("wallpaper");
    }

    static String baseName(String name) {
        return name == null ? "" : name.replaceAll("#\\d+", "#")
                .replaceAll("@\\d+", "@");
    }

    // ---------------- FPS math (own implementation) ----------------

    /** Late threshold: target period + half a vsync, in ms. */
    static double lateThresholdMs(int target, double refreshHz) {
        double period = 1000.0 / Math.max(1, target);
        double halfVsync = refreshHz > 0 ? 500.0 / refreshHz : 0;
        return period + halfVsync;
    }

    /**
     * FPS from present timestamps (ns, ascending) in the window.
     * FPS = activeIntervals / effectiveSpan, which is exactly
     * (frames-1)/(last-first) when no idle gap is excluded; idle
     * intervals >= 100 ms are removed from both span and late
     * denominator so menu/loading pauses do not fake gameplay.
     * Ghost when too few active intervals or idle dominates.
     * Raw FPS is clamped to refresh for display/control, never
     * rejected.
     */
    static Calc computeFromPresents(List<Long> presentsNs, int target,
                                    double refreshHz) {
        Calc c = new Calc();
        if (presentsNs == null || presentsNs.size() < 2) return c;
        c.frames = presentsNs.size();
        c.spanMs = (presentsNs.get(presentsNs.size() - 1)
                - presentsNs.get(0)) / 1_000_000.0;
        double lateMs = lateThresholdMs(target, refreshHz);
        List<Double> active = new ArrayList<>();
        double activeSpanMs = 0;
        for (int i = 1; i < presentsNs.size(); i++) {
            double ms = (presentsNs.get(i) - presentsNs.get(i - 1)) / 1_000_000.0;
            if (ms <= 0) continue;
            if (ms >= IDLE_MS) { c.idleIntervals++; continue; }
            active.add(ms);
            activeSpanMs += ms;
            if (ms > lateMs) c.lateIntervals++;
        }
        c.activeIntervals = active.size();
        if (c.activeIntervals < 4 || activeSpanMs <= 0) return c;
        if (c.idleIntervals >= 2) {
            // Two or more >=100 ms gaps in a 2 s window is not
            // steady gameplay (menu/loading bursts would otherwise
            // read as their burst rate). Hold, do not decide.
            return c;
        }
        c.avgMs = activeSpanMs / c.activeIntervals;
        c.rawFps = 1000.0 / c.avgMs;
        c.fps = refreshHz > 0 ? Math.min(refreshHz, c.rawFps) : c.rawFps;
        c.latePct = 100.0 * c.lateIntervals / c.activeIntervals;
        java.util.Collections.sort(active);
        c.p50 = percentile(active, 0.50);
        c.p90 = percentile(active, 0.90);
        c.p99 = percentile(active, 0.99);
        c.ghost = false;
        return c;
    }

    private static double percentile(List<Double> sorted, double q) {
        if (sorted.isEmpty()) return -1;
        int idx = (int) Math.ceil(q * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, idx)));
    }

    /**
     * Parse `dumpsys SurfaceFlinger --latency` sections written by
     * our script: "===LAYER <name>" then refresh period line, then
     * rows of three ns timestamps (desired, actual present, ready).
     * Column 2 is the real present time; 0 / Long.MAX_VALUE are
     * pending frames and are dropped. Returns only layers with at
     * least one valid present.
     */
    static Map<String, List<Long>> parseLatency(String text) {
        Map<String, List<Long>> out = new java.util.LinkedHashMap<>();
        if (text == null || text.isEmpty()) return out;
        String layer = null;
        TreeSet<Long> presents = new TreeSet<>();
        boolean firstNumeric = true;
        for (String rawLine : text.split("\n")) {
            String line = rawLine.trim();
            if (line.startsWith("===LAYER ")) {
                if (layer != null && !presents.isEmpty())
                    out.put(layer, new ArrayList<>(presents));
                layer = line.substring("===LAYER ".length()).trim();
                presents = new TreeSet<>();
                firstNumeric = true;
                continue;
            }
            if (layer == null || line.isEmpty()) continue;
            String[] cols = line.split("\\s+");
            try {
                if (cols.length == 1) {
                    // Refresh period line; not a frame.
                    Long.parseLong(cols[0]);
                    firstNumeric = false;
                    continue;
                }
                if (cols.length < 2) continue;
                long present = Long.parseLong(cols[1]);
                firstNumeric = false;
                if (present > 0 && present != Long.MAX_VALUE)
                    presents.add(present);
            } catch (NumberFormatException ignored) {
                // Non-numeric noise in the dump; skip the line.
            }
        }
        if (layer != null && !presents.isEmpty())
            out.put(layer, new ArrayList<>(presents));
        return out;
    }

    private static final Pattern HIST_PAIR = Pattern.compile("(\\d+)ms=(\\d+)");

    /**
     * Fallback: global TimeStats presentToPresent histogram from a
     * dump+clear window. Bins >= 100 ms (idle) excluded; remaining
     * bins snapped to the nearest vsync multiple (bin labels are
     * interval floors, so a perfect 60 would otherwise read 62.5).
     * FPS = 1000 / weighted mean interval, clamped to refresh.
     */
    static Calc computeFromGlobalHistogram(String text, int target,
                                           double refreshHz) {
        Calc c = new Calc();
        if (text == null || text.isEmpty()) return c;
        String global = text;
        int layerIdx = text.indexOf("layerName = ");
        if (layerIdx >= 0) global = text.substring(0, layerIdx);
        TreeMap<Integer, Long> hist = parseGlobalHistogram(global);
        if (hist.isEmpty()) return c;
        double vsyncMs = refreshHz > 0 ? 1000.0 / refreshHz : 8.333;
        double lateMs = lateThresholdMs(target, refreshHz);
        long activeFrames = 0, idleFrames = 0, lateFrames = 0;
        double weightedMs = 0;
        List<Double> expanded = new ArrayList<>();
        for (Map.Entry<Integer, Long> e : hist.entrySet()) {
            int bin = e.getKey();
            long count = e.getValue();
            if (count <= 0) continue;
            if (bin >= IDLE_MS) { idleFrames += count; continue; }
            double snapped = Math.max(vsyncMs,
                    Math.round(bin / vsyncMs) * vsyncMs);
            activeFrames += count;
            weightedMs += snapped * count;
            if (snapped > lateMs) lateFrames += count;
            if (expanded.size() < 400) {
                for (long i = 0; i < Math.min(count, 400); i++)
                    expanded.add(snapped);
            }
        }
        c.frames = activeFrames + idleFrames;
        c.activeIntervals = (int) Math.min(Integer.MAX_VALUE, activeFrames);
        c.idleIntervals = (int) Math.min(Integer.MAX_VALUE, idleFrames);
        c.lateIntervals = (int) Math.min(Integer.MAX_VALUE, lateFrames);
        if (activeFrames < 5 || weightedMs <= 0) return c;
        if (idleFrames >= 2) return c; // idle gaps: not steady gameplay
        c.avgMs = weightedMs / activeFrames;
        c.spanMs = weightedMs;
        c.rawFps = 1000.0 / c.avgMs;
        c.fps = refreshHz > 0 ? Math.min(refreshHz, c.rawFps) : c.rawFps;
        c.latePct = 100.0 * lateFrames / activeFrames;
        java.util.Collections.sort(expanded);
        c.p50 = percentile(expanded, 0.50);
        c.p90 = percentile(expanded, 0.90);
        c.p99 = percentile(expanded, 0.99);
        c.ghost = false;
        return c;
    }

    /** Only the first global presentToPresent histogram, exactly once. */
    private static TreeMap<Integer, Long> parseGlobalHistogram(String block) {
        TreeMap<Integer, Long> hist = new TreeMap<>();
        boolean inHist = false;
        boolean done = false;
        for (String rawLine : block.split("\n")) {
            String t = rawLine.trim();
            String low = t.toLowerCase(Locale.US).replace(" ", "");
            if (low.contains("histogramisasbelow")) {
                boolean presentToPresent = low.contains("presenttopresent")
                        || low.contains("present2present");
                inHist = presentToPresent && !done;
                if (inHist) done = true;
                continue;
            }
            if (inHist) {
                Matcher m = HIST_PAIR.matcher(t);
                boolean any = false;
                while (m.find()) {
                    any = true;
                    int ms = Integer.parseInt(m.group(1));
                    long count = Long.parseLong(m.group(2));
                    hist.put(ms, hist.getOrDefault(ms, 0L) + count);
                }
                if (!any && !t.isEmpty()) inHist = false;
            }
        }
        return hist;
    }

    // ---------------- shared instance / reporting ----------------

    private static FpsMeter shared;
    private static int refs;
    public static synchronized FpsMeter acquire(Context c) {
        if (shared == null) shared = new FpsMeter(c);
        refs++;
        if (!shared.measuring) shared.start();
        return shared;
    }
    public static synchronized void release() {
        if (refs > 0) refs--;
        if (refs == 0 && shared != null) shared.stop();
    }
    public static synchronized String sessionSummary() {
        if (shared == null || shared.samples == 0) return "";
        double rawAvg = shared.rawSamples > 0
                ? shared.sumRawFps / shared.rawSamples : -1;
        double avg = shared.fpsSamples > 0
                ? shared.sumFps / shared.fpsSamples : -1;
        return String.format(Locale.US,
            "FPS session (meter v2): avg %.1f · min %.1f · max %.1f | "
            + "raw avg %.1f · min %.1f · max %.1f (%d samples, %d ghost, "
            + "%d stale, %d layer switches) · signal latency=%d "
            + "timestats-global=%d last=%s · layer %s",
            avg, shared.minFps, shared.maxFps,
            rawAvg, shared.minRawFps, shared.maxRawFps,
            shared.samples, shared.ghostSamples, shared.staleSamples,
            shared.layerSwitches, shared.latencySamples,
            shared.timestatsSamples, shared.lastSignal,
            shortName(shared.lastMainName));
    }
    public static synchronized String diagSummary() {
        if (shared == null || shared.diagLog.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("FPS diagnostics (last "
                + shared.diagLog.size() + "):\n");
        for (String l : shared.diagLog) sb.append(l).append('\n');
        return sb.toString();
    }
    public static synchronized boolean hudEnabled(Context c) {
        return c.getSharedPreferences("coldtune_prefs", Context.MODE_PRIVATE)
                .getBoolean("fpsHud", false);
    }
    public static synchronized void setHudEnabled(Context c, boolean on) {
        c.getSharedPreferences("coldtune_prefs", Context.MODE_PRIVATE).edit()
                .putBoolean("fpsHud", on).apply();
    }

    public synchronized String buildReport(float displayHz) {
        StringBuilder sb = new StringBuilder();
        sb.append("ColdTune FPS meter v2 report\n");
        sb.append("Date: ").append(new SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append('\n');
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ')
          .append(Build.MODEL).append(" (").append(Build.DEVICE)
          .append("), Android ").append(Build.VERSION.RELEASE)
          .append(" SDK ").append(Build.VERSION.SDK_INT).append('\n');
        sb.append(String.format(Locale.US, "Panel refresh: %.1f Hz\n\n", displayHz));
        long durSec = sessionStartMs > 0
                ? (SystemClock.uptimeMillis() - sessionStartMs) / 1000 : 0;
        sb.append("Session: ").append(durSec).append(" s · samples ")
          .append(samples).append(" · measuring ").append(measuring)
          .append("\n").append(sessionSummary()).append("\n\n");
        sb.append("Signal: --latency present timestamps (rolling 2 s, "
                + "idle >=100 ms excluded, clamp to refresh, stale "
                + "drops to -- after 1.5 s); fallback global TimeStats "
                + "histogram dump+clear.\n\n");
        sb.append("== FPS diagnostics (last windows)\n");
        for (String l : diagLog) sb.append(l).append('\n');
        sb.append("\n== Log\n").append(log);
        return sb.toString();
    }

    /** Short layer name for HUD/report. */
    public static String shortName(String name) {
        if (name == null || name.isEmpty()) return "?";
        String n = name;
        int slash = n.indexOf('/');
        if (slash > 0) {
            int open = n.lastIndexOf('[', slash);
            if (open >= 0) n = n.substring(open + 1, slash);
        }
        n = n.replaceAll("#\\d+$", "").replaceAll("@\\d+.*$", "");
        if (n.length() > 28) n = n.substring(0, 28);
        return n;
    }

    // ---------------- PServer ----------------

    private File extDir() { return ctx.getExternalFilesDir(null); }
    private File scriptFile() { return new File(extDir(), "fps-meter.sh"); }
    private File dumpFile() { return new File(extDir(), "fps-dump.txt"); }
    private File listFile() { return new File(extDir(), "fps-layers.txt"); }
    private File latencyFile() { return new File(extDir(), "fps-latency.txt"); }
    private File candidatesFile() { return new File(extDir(), "fps-candidates.txt"); }
    private File doneFile() { return new File(extDir(), "fps-done.txt"); }

    private boolean writeCandidates(List<String> layers) {
        try {
            StringBuilder sb = new StringBuilder();
            for (String layer : layers) sb.append(layer).append('\n');
            try (FileOutputStream o = new FileOutputStream(candidatesFile())) {
                o.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
            return true;
        } catch (Exception e) {
            log("candidates write failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Run one script action via PServer and wait for its done
     * marker (action + nonce, so a stale marker cannot pass).
     * Output goes to files: dumps are too large for the shell
     * channel. Returns null on success, error text otherwise.
     */
    private String runScript(String action) {
        try {
            if (extDir() == null) return "no external dir";
            writeScript();
            File done = doneFile();
            if (done.exists()) done.delete();
            int n = ++nonce;
            String cmd = "sh " + scriptFile().getAbsolutePath()
                    + " " + action + " " + n;
            if (cmd.getBytes(StandardCharsets.UTF_8).length > 255)
                return "command too long for PServer";
            if (!pserverTransact(cmd)) return "PServer did not accept command";
            long deadline = SystemClock.uptimeMillis() + 6000;
            while (SystemClock.uptimeMillis() < deadline) {
                if (done.exists()) {
                    String d = readFile(done);
                    if (d != null && d.contains(action + " " + n)) return null;
                }
                Thread.sleep(40);
            }
            return "no response in 6 s (action " + action + ")";
        } catch (Exception e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private void writeScript() throws Exception {
        String dump = dumpFile().getAbsolutePath();
        String list = listFile().getAbsolutePath();
        String lat = latencyFile().getAbsolutePath();
        String cand = candidatesFile().getAbsolutePath();
        String done = doneFile().getAbsolutePath();
        String body = "#!/system/bin/sh\n"
                + "case \"$1\" in\n"
                + "list) dumpsys SurfaceFlinger --list > \"" + list + ".tmp\" 2>/dev/null; "
                + "mv \"" + list + ".tmp\" \"" + list + "\" ;;\n"
                + "latency) : > \"" + lat + ".tmp\"; "
                + "while IFS= read -r layer; do "
                + "[ -n \"$layer\" ] || continue; "
                + "echo \"===LAYER $layer\" >> \"" + lat + ".tmp\"; "
                + "dumpsys SurfaceFlinger --latency \"$layer\" >> \""
                + lat + ".tmp\" 2>/dev/null; "
                + "done < \"" + cand + "\"; "
                + "mv \"" + lat + ".tmp\" \"" + lat + "\" ;;\n"
                + "tsenable) dumpsys SurfaceFlinger --timestats -enable -clear "
                + ">/dev/null 2>&1 ;;\n"
                + "tsdump) dumpsys SurfaceFlinger --timestats -dump > \""
                + dump + ".tmp\" 2>/dev/null; "
                + "mv \"" + dump + ".tmp\" \"" + dump + "\"; "
                + "dumpsys SurfaceFlinger --timestats -clear >/dev/null 2>&1 ;;\n"
                + "tsdisable) dumpsys SurfaceFlinger --timestats -disable "
                + ">/dev/null 2>&1 ;;\n"
                + "esac\n"
                + "echo \"$1 $2 ok\" > \"" + done + "\"\n";
        try (FileOutputStream o = new FileOutputStream(scriptFile())) {
            o.write(body.getBytes(StandardCharsets.UTF_8));
        }
    }

    private boolean pserverTransact(String command) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method check = sm.getMethod("checkService", String.class);
            IBinder binder = (IBinder) check.invoke(null, "PServerBinder");
            if (binder == null || !binder.isBinderAlive()) return false;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInt(2);
                data.writeString(command);
                data.writeString("0");
                return binder.transact(0, data, reply, 0);
            } finally {
                data.recycle();
                reply.recycle();
            }
        } catch (Exception e) { return false; }
    }

    private static String readFile(File f) {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            StringBuilder s = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) s.append(l).append('\n');
            return s.toString();
        } catch (Exception e) { return null; }
    }
}
