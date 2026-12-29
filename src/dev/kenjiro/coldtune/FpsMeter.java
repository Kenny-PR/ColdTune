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
 * Display validity is separate from Auto validity (code78,
 * Minecraft Dungeons log: 144 ghost + 118 stale of 324 samples,
 * HUD blank in game, touch/exit/panel revived it). The HUD/panel
 * display any credible presenting signal: a ghost latency/global
 * window still displays its computed FPS (clamped to refresh),
 * and the last displayed value holds 5 s while re-probing;
 * "--" only after 5 s with no credible frames. Auto validity
 * (autoValid) stays strict: ghost/display-fallback/hold samples
 * are ghost=true, autoValid=false, and Auto holds, never decides
 * or climbs on them. Panel and HUD read the same snapshot, so
 * opening the panel cannot change display validity.
 *
 * Limitation: the global TimeStats histogram is whole-screen; it
 * cannot exclude ColdTune HUD/panel, system bars or touch/pointer
 * layers. That is why it is display-only fallback evidence and
 * never Auto evidence.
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
        /** What HUD/panel show; >0 even on ghost fallback/hold. */
        public double displayFps = -1;
        /** Strict gameplay evidence for Auto; false on fallback/hold. */
        public boolean autoValid = false;
        public long wallAtMs = 0;
    }

    /** Result of reducing present timestamps to FPS/late. */
    static class Calc {
        double rawFps = -1, fps = -1, avgMs = -1, latePct = 0;
        /** Credible presenting FPS for display even when ghost. */
        double displayFps = -1;
        double p50 = -1, p90 = -1, p99 = -1, spanMs = 0;
        long frames = 0;
        int activeIntervals = 0, idleIntervals = 0, lateIntervals = 0;
        boolean ghost = true;
    }

    private static final long WINDOW_NS = 2_000_000_000L;
    private static final long STALE_MS = 1500L;
    /** Display hold: last displayed FPS stays up to 5 s while the
     *  layer is re-probed (ghost=true, autoValid=false). */
    private static final long HOLD_MS = 5000L;
    /** Re-probe every candidate at least this often, even while the
     *  locked layer looks valid: a touch-only UI layer can look
     *  alive on touch and then go silent while the real game
     *  surface presents underneath (Minecraft Dungeons, code76). */
    private static final long REPROBE_MS = 4000L;
    /** Locked layer silent this long -> probe all next sample. */
    private static final long LAYER_QUIET_MS = 800L;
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
    private String lastProbeReason = "start";
    private long lastSampleAtMs = 0;

    // Last good reading, held only briefly (<= STALE_MS).
    private double lastGoodFps = -1, lastGoodRaw = -1, lastGoodLate = 0;
    private double lastGoodAvgMs = -1;
    private long lastGoodAtMs = 0;
    private String lastGoodLayer = "";
    private double lastDisplayFps = -1;
    private long lastDisplayAtMs = 0;
    private boolean probing = false;
    private String lastCandidateDiag = "none";
    private List<String> excludedLayers = new ArrayList<>();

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
        lastDisplayFps = -1; lastDisplayAtMs = 0; probing = false;
        lastCandidateDiag = "none"; excludedLayers = new ArrayList<>();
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
            // Sampler stalled (slow dumpsys under RAM pressure):
            // hold the last valid value for display up to HOLD_MS
            // (ghost=true keeps Auto from deciding on it), then
            // blank. Never blank a presenting game at 1.5-2 s.
            Snapshot stale = new Snapshot();
            stale.atMs = now;
            stale.ghost = true;
            stale.signal = snap.signal;
            stale.refreshHz = snap.refreshHz;
            double shown = snap.displayFps > 0 ? snap.displayFps
                    : snap.main != null ? snap.main.fps : -1;
            boolean hold = shown > 0 && now - snap.atMs <= HOLD_MS;
            stale.stale = !hold;
            stale.displayFps = hold ? shown : -1;
            stale.autoValid = false;
            stale.wallAtMs = System.currentTimeMillis();
            LayerWindow w = new LayerWindow();
            w.name = lastMainName;
            w.fps = hold ? shown : -1;
            w.avgMs = hold && snap.main != null ? snap.main.avgMs : -1;
            w.ghost = true;
            stale.main = w;
            stale.diag = "FPSdiag signal=" + snap.signal
                    + " layer=" + lastMainName
                    + " fg=" + foregroundPkg
                    + " frames=0 spanMs=0 raw=-1 fps=" + w.fps
                    + " displayed=" + stale.displayFps
                    + " autoValid=false late=-1 verdict="
                    + (hold ? "sampler-hold" : "stale-sampler")
                    + " staleAgeMs=" + (now - snap.atMs)
                    + " consumers=" + consumerSummary();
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
        probing = true;
        Snapshot probe = sampleLatency(new Snapshot());
        probing = false;
        if (probe != null && isValid(probe)) {
            useFallback = false;
            invalidStreak = 0;
            forceProbeAll = false;
            if (timeStatsOn) { runScript("tsdisable"); timeStatsOn = false; }
            log("signal switch timestats-global -> latency layer="
                    + currentLayer);
            probe.refreshHz = snap.refreshHz;
            probe.diag = diagLine(probe, "ok");
            pushDiag(probe.diag);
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
        boolean quiet = lastAdvanceUptimeMs > 0
                && now - lastAdvanceUptimeMs > LAYER_QUIET_MS;
        boolean periodic = lastProbeAllMs == 0
                || now - lastProbeAllMs >= REPROBE_MS;
        boolean needProbeAll = forceProbeAll
                || currentLayer.isEmpty()
                || candidates.isEmpty() || quiet || periodic;
        lastProbeReason = forceProbeAll ? "forced"
                : currentLayer.isEmpty() ? "no-layer"
                : candidates.isEmpty() ? "no-candidates"
                : quiet ? "layer-quiet" : periodic ? "periodic" : "locked";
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
        if (needProbeAll) lastCandidateDiag = candidateDiag(byLayer);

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

        snap.wallAtMs = System.currentTimeMillis();
        if (calc.ghost || calc.fps <= 0) {
            forceProbeAll = true;
            // Display fallback: a ghost window with credible
            // presenting frames still displays its FPS. Auto
            // validity stays false; Auto holds on this sample.
            if (!probing) ghostSamples++;
            snap.ghost = true;
            snap.autoValid = false;
            if (calc.displayFps > 0) {
                w.fps = calc.displayFps;
                snap.displayFps = calc.displayFps;
                snap.smoothedFps = calc.displayFps;
                snap.stale = false;
                lastDisplayFps = calc.displayFps;
                lastDisplayAtMs = snap.atMs;
                snap.diag = diagLine(snap, "ghost-display-fallback");
            } else if (lastDisplayFps > 0
                    && snap.atMs - lastDisplayAtMs <= HOLD_MS) {
                w.fps = lastDisplayFps;
                snap.displayFps = lastDisplayFps;
                snap.smoothedFps = lastDisplayFps;
                snap.stale = false;
                snap.diag = diagLine(snap, "ghost-display-hold");
            } else {
                snap.stale = true;
                w.fps = -1;
                snap.displayFps = -1;
                snap.smoothedFps = -1;
                snap.diag = diagLine(snap, "ghost-stale");
            }
            if (!probing) pushDiag(snap.diag);
            return snap;
        }

        w.fps = calc.fps;
        snap.displayFps = calc.fps;
        snap.autoValid = true;
        snap.smoothedFps = calc.fps;
        snap.ghost = false;
        snap.stale = false;
        if ("latency".equals(signal)) forceProbeAll = false;
        lastGoodFps = calc.fps;
        lastGoodRaw = calc.rawFps;
        lastGoodLate = calc.latePct;
        lastGoodAvgMs = calc.avgMs;
        lastGoodAtMs = snap.atMs;
        lastGoodLayer = layer;
        lastDisplayFps = calc.fps;
        lastDisplayAtMs = snap.atMs;
        snap.diag = diagLine(snap, "ok");
        if (!probing) pushDiag(snap.diag);
        return snap;
    }

    private Snapshot staleSnapshot(Snapshot snap, String signal, String verdict) {
        if ("latency".equals(signal)) forceProbeAll = true;
        if (snap.atMs == 0) snap.atMs = SystemClock.uptimeMillis();
        snap.signal = signal;
        snap.ghost = true;
        snap.autoValid = false;
        snap.wallAtMs = System.currentTimeMillis();
        snap.rawFps = -1;
        snap.frames = 0;
        snap.windowMs = 0;
        // Display hold: stale evidence must not blank a presenting
        // game instantly (the code77 blank path). Hold the last
        // displayed FPS 5 s while re-probing; Auto ignores it.
        boolean hold = lastDisplayFps > 0
                && snap.atMs - lastDisplayAtMs <= HOLD_MS;
        snap.stale = !hold;
        snap.displayFps = hold ? lastDisplayFps : -1;
        snap.smoothedFps = snap.displayFps;
        LayerWindow w = new LayerWindow();
        w.name = currentLayer.isEmpty() ? lastMainName : currentLayer;
        w.fps = snap.displayFps;
        w.rawFps = -1;
        w.avgMs = -1;
        w.ghost = true;
        snap.main = w;
        lastSignal = signal;
        snap.diag = diagLine(snap, hold ? verdict + "-display-hold" : verdict);
        if (!probing) pushDiag(snap.diag);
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
        long staleAge = lastAdvanceUptimeMs > 0
                ? Math.max(0, snap.atMs - lastAdvanceUptimeMs) : -1;
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS",
                Locale.US).format(new Date(snap.wallAtMs > 0
                        ? snap.wallAtMs : System.currentTimeMillis()));
        return String.format(Locale.US,
                "%s FPSdiag signal=%s layer=%s fg=%s frames=%d spanMs=%.0f "
                        + "raw=%.1f fps=%.1f displayed=%.1f autoValid=%s "
                        + "late=%.1f%% target=%d refresh=%.0f verdict=%s "
                        + "consumers=%s staleAgeMs=%d reprobe=%s "
                        + "candidates=[%s]",
                ts, snap.signal,
                w == null ? "?" : w.name,
                foregroundPkg.isEmpty() ? "?" : foregroundPkg,
                snap.frames, snap.windowMs, snap.rawFps,
                w == null ? -1 : w.fps,
                snap.displayFps, snap.autoValid,
                w == null ? -1 : w.latePct,
                targetFps(), snap.refreshHz, verdict,
                consumerSummary(), staleAge, lastProbeReason,
                lastCandidateDiag);
    }

    /** Top probed candidates (full names, presents, score) plus
     *  top excluded layers with reasons, for every re-probe. */
    private String candidateDiag(Map<String, List<Long>> byLayer) {
        long freshest = -1;
        for (List<Long> ps : byLayer.values())
            if (!ps.isEmpty())
                freshest = Math.max(freshest, ps.get(ps.size() - 1));
        List<Map.Entry<String, List<Long>>> entries =
                new ArrayList<>(byLayer.entrySet());
        final long fr = freshest;
        entries.sort((a, b) -> Double.compare(
                layerScore(b.getKey(), b.getValue(), fr),
                layerScore(a.getKey(), a.getValue(), fr)));
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (Map.Entry<String, List<Long>> e : entries) {
            if (n++ >= 5) break;
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append(" presents=")
              .append(e.getValue().size())
              .append(String.format(Locale.US, " score=%.1f",
                      layerScore(e.getKey(), e.getValue(), fr)));
        }
        // Candidates with no presents at all still matter.
        for (String cand : candidates) {
            if (n >= 5) break;
            if (!byLayer.containsKey(cand)) {
                if (sb.length() > 0) sb.append("; ");
                sb.append(cand).append(" presents=0 score=0.0");
                n++;
            }
        }
        int ex = 0;
        for (String e : excludedLayers) {
            if (ex++ >= 5) break;
            if (sb.length() > 0) sb.append("; ");
            sb.append("excluded:").append(e);
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    private void pushDiag(String line) {
        diagLog.addLast(line);
        while (diagLog.size() > 200) diagLog.removeFirst();
    }

    // ---------------- layer candidates ----------------

    private boolean refreshCandidates() {
        String err = runScript("list");
        if (err != null) { log("layer list failed: " + err); return false; }
        String text = readFile(listFile());
        if (text == null || text.isEmpty()) return false;
        List<String> pkgMatches = new ArrayList<>();
        List<String> surfaceFallback = new ArrayList<>();
        List<String> otherFallback = new ArrayList<>();
        List<String> excluded = new ArrayList<>();
        for (String rawLine : text.split("\n")) {
            String name = rawLine.trim();
            if (name.isEmpty()) continue;
            String low = name.toLowerCase(Locale.US);
            String reason = null;
            if (isSystemLayer(name)) reason = "system-or-coldtune";
            else if (low.contains("background for")) reason = "background";
            else if (low.contains("splash")) reason = "splash";
            else if (low.contains("activityrecordinputsink")
                    || low.contains("inputconsumer")
                    || low.contains("input sink")
                    || low.contains("inputsink")) reason = "input-sink";
            else if (low.contains("windowtoken")) reason = "window-token";
            else if (low.contains("snapshot")) reason = "snapshot";
            else if (low.contains("touch") || low.contains("pointer")
                    || low.contains("cursor")) reason = "touch-pointer";
            if (reason != null) {
                if (excluded.size() < 20)
                    excluded.add(name + " reason=" + reason);
                continue;
            }
            if (!foregroundPkg.isEmpty() && name.contains(foregroundPkg)) {
                pkgMatches.add(name);
            } else if (low.contains("surfaceview") || low.contains("blast")) {
                // Unknown presenting surface: a game launched via
                // DroidDeck/Winlator may draw under another package
                // while foreground stays the launcher. Always probe
                // these, even when package layers exist.
                surfaceFallback.add(name);
            } else {
                otherFallback.add(name);
            }
        }
        excludedLayers = excluded;
        List<String> chosen = new ArrayList<>(pkgMatches);
        chosen.addAll(surfaceFallback);
        if (chosen.isEmpty()) chosen.addAll(otherFallback);
        chosen.sort((a, b) -> {
            int r = Integer.compare(layerRank(a), layerRank(b));
            if (r != 0) return r;
            boolean ap = !foregroundPkg.isEmpty() && a.contains(foregroundPkg);
            boolean bp = !foregroundPkg.isEmpty() && b.contains(foregroundPkg);
            return Boolean.compare(bp, ap);
        });
        if (chosen.size() > 12) chosen = new ArrayList<>(chosen.subList(0, 12));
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
    String pickLayer(Map<String, List<Long>> byLayer) {
        long freshest = -1;
        for (List<Long> ps : byLayer.values()) {
            if (!ps.isEmpty())
                freshest = Math.max(freshest, ps.get(ps.size() - 1));
        }
        if (freshest < 0) return null;
        String best = null;
        double bestScore = -1;
        for (Map.Entry<String, List<Long>> e : byLayer.entrySet()) {
            double score = layerScore(e.getKey(), e.getValue(), freshest);
            if (score > bestScore) { bestScore = score; best = e.getKey(); }
        }
        if (best == null) return null;
        // Hysteresis: keep the locked layer while it still presents
        // steadily; switch only to a clearly better surface (game
        // surface class, or far more recent presents). This stops
        // flapping between equal layers on every periodic probe,
        // while still escaping a touch-only UI layer that went
        // quiet: its score collapses as its presents age out.
        List<Long> cur = byLayer.get(currentLayer);
        if (cur != null && !best.equals(currentLayer)) {
            double curScore = layerScore(currentLayer, cur, freshest);
            boolean curFresh = !cur.isEmpty()
                    && freshest - cur.get(cur.size() - 1) <= 500_000_000L;
            if (curFresh && curScore > 0 && bestScore < curScore * 1.6
                    && layerRank(best) >= layerRank(currentLayer)) {
                return currentLayer;
            }
        }
        return best;
    }

    /**
     * Candidate score: presents in the last 2 s (present clock),
     * weighted by surface class. A game SurfaceView presenting at
     * 30 FPS scores far above an activity/UI layer that only
     * presents when touched; a quiet layer scores 0 once its
     * newest present is >1 s behind the freshest layer.
     */
    static double layerScore(String name, List<Long> presentsNs,
                             long freshestNs) {
        if (presentsNs == null || presentsNs.isEmpty()) return 0;
        long newest = presentsNs.get(presentsNs.size() - 1);
        if (freshestNs - newest > 1_000_000_000L) return 0;
        int recent = 0;
        for (long p : presentsNs)
            if (p > freshestNs - WINDOW_NS) recent++;
        double classWeight = layerRank(name) == 0 ? 1.5
                : layerRank(name) == 1 ? 1.35
                : layerRank(name) == 2 ? 1.2 : 1.0;
        double recency = 1.0 - Math.min(1.0,
                (freshestNs - newest) / 1_000_000_000.0) * 0.5;
        return recent * classWeight * recency;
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
        if (c.activeIntervals < 3 || activeSpanMs <= 0) return c;
        c.avgMs = activeSpanMs / c.activeIntervals;
        c.rawFps = 1000.0 / c.avgMs;
        c.displayFps = refreshHz > 0
                ? Math.min(refreshHz, c.rawFps) : c.rawFps;
        if (c.activeIntervals < 4) return c; // display-only burst
        if (c.idleIntervals >= 2 && !steadyDespiteGaps(
                c.activeIntervals, activeSpanMs, c.idleIntervals)) {
            // Idle gaps dominate: ghost for Auto, but displayFps
            // above keeps the HUD showing presenting frames.
            return c;
        }
        c.fps = c.displayFps;
        // Idle gaps count as late so Auto never downshifts on a
        // hitchy window it would otherwise read as clean.
        c.latePct = 100.0 * (c.lateIntervals + c.idleIntervals)
                / Math.max(1, c.activeIntervals + c.idleIntervals);
        java.util.Collections.sort(active);
        c.p50 = percentile(active, 0.50);
        c.p90 = percentile(active, 0.90);
        c.p99 = percentile(active, 0.99);
        c.ghost = false;
        return c;
    }

    /** Steady gameplay despite >=100 ms gaps: enough active frames
     *  covering most of the window. Pure; simulated in tests. */
    static boolean steadyDespiteGaps(int activeIntervals,
                                     double activeSpanMs,
                                     int idleIntervals) {
        return activeIntervals >= 15 && activeSpanMs >= 900.0
                && idleIntervals <= Math.max(2, activeIntervals / 8);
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
        if (activeFrames < 3 || weightedMs <= 0) return c;
        c.avgMs = weightedMs / activeFrames;
        c.spanMs = weightedMs;
        c.rawFps = 1000.0 / c.avgMs;
        c.displayFps = refreshHz > 0
                ? Math.min(refreshHz, c.rawFps) : c.rawFps;
        if (activeFrames < 5) return c; // display-only burst
        if (idleFrames >= 2 && !steadyDespiteGaps(
                (int) Math.min(Integer.MAX_VALUE, activeFrames),
                weightedMs,
                (int) Math.min(Integer.MAX_VALUE, idleFrames))) {
            return c; // ghost for Auto; displayFps keeps HUD alive
        }
        c.fps = c.displayFps;
        c.latePct = 100.0 * (lateFrames + idleFrames)
                / Math.max(1, activeFrames + idleFrames);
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
    private static final java.util.TreeMap<String, Integer> consumers =
            new java.util.TreeMap<>();
    public static synchronized FpsMeter acquire(Context c) {
        return acquire(c, "unknown");
    }
    /** Named consumer (panel/hud/auto): one central sampler is
     *  shared; sampling runs while any consumer holds a reference,
     *  so HUD-only keeps the same 1 Hz cadence as the panel. */
    public static synchronized FpsMeter acquire(Context c, String who) {
        if (shared == null) shared = new FpsMeter(c);
        refs++;
        consumers.put(who, consumers.getOrDefault(who, 0) + 1);
        if (!shared.measuring) shared.start();
        return shared;
    }
    /** HUD/panel heartbeat: if the sampler thread died or a
     *  refcount race stopped measuring while a consumer is still
     *  on screen, restart sampling instead of sitting on "--"
     *  until something else (panel open, touch) revives it. */
    public static synchronized void ensureSampling(String who) {
        if (shared == null) return;
        if (!consumers.containsKey(who)) return;
        if (!shared.measuring) {
            shared.log("sampler restarted by " + who
                    + " (was stopped with consumers " + consumers + ")");
            shared.start();
        } else if (shared.samplerThread == null
                || !shared.samplerThread.isAlive()) {
            shared.log("sampler thread restarted by " + who);
            shared.samplerRunning = false;
            shared.startSampler();
        }
    }
    static synchronized String consumerSummary() {
        return consumers.isEmpty() ? "none" : consumers.toString();
    }
    /** Shed meter state under memory pressure (90% RAM survival):
     *  diagnostics/log/candidates/presents go; session counters
     *  stay so Copy report keeps its summary. Safe while measuring
     *  (sampler rebuilds candidates/presents next window) and
     *  never touches an open panel. */
    public static synchronized void trimMemory() {
        if (shared == null) return;
        // Keep last-200 diag history; it is the evidence trail.
        if (shared.log.length() > 4096) {
            shared.log.delete(0, shared.log.length() - 4096);
        }
        shared.candidates = new ArrayList<>();
        shared.presents.clear();
        shared.forceProbeAll = true;
    }

    public static synchronized void release() { release("unknown"); }
    public static synchronized void release(String who) {
        if (refs > 0) refs--;
        Integer n = consumers.get(who);
        if (n != null) {
            if (n <= 1) consumers.remove(who);
            else consumers.put(who, n - 1);
        }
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
            shared.lastMainName);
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
